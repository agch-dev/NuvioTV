package com.nuvio.tv.core.insight

import android.graphics.Bitmap
import android.util.Log
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

/** A cast member Actor Recognition places in the current scene. */
data class RecognizedActor(val person: SceneCastCandidate)

/** Tuning for Actor Recognition; the defaults are what the spike validated on the Chromecast 4K. */
data class ActorRecognitionConfig(
    val thresholds: MatchThresholds = MatchThresholds.SFACE_BASELINE,
    /**
     * Calibrate [thresholds] per title from the cast's portraits ([ThresholdCalibration]). Off like
     * tvOS does for SFace: portrait-to-portrait distances tighten acceptance past what video
     * frames reach (the spike's weakest true lead scored 0.37).
     */
    val calibrateThresholds: Boolean = false,
    /** Largest faces embedded per sample: 5 faces took 1.33–1.41 s with 4 threads. */
    val maxFacesPerSample: Int = 5,
)

/**
 * Actor Recognition for one InSight opening: loads the face models, fills the cast references,
 * samples frames (see [InSightSampler]) and publishes who is in the scene in [recognized]. Detect
 * (YuNet) → keep usable faces ([FaceQuality]) → align + embed (SFace) → match ([FaceMatcher]) →
 * track ([ActorTracker]).
 *
 * Lifecycle, all calls from the player's main thread: [start] when InSight opens; forward
 * [onPlaybackPaused], [onPlaybackResumed] and [onSeek]; [close] when it closes, and always before
 * the player is released (mpv's frame grab must not race `releasePlayer()`). [close] stops
 * sampling, waits for a frame grab in flight to leave the player, cancels the reference filling and
 * then frees the models in the background. Every failure (no models, no frame, no references)
 * leaves [recognized] empty or unchanged, so InSight falls back to the TMDB cast.
 *
 * Build it with [ActorRecognition.open].
 */
class ActorRecognitionSession internal constructor(
    private val scope: CoroutineScope,
    private val loadPipeline: () -> FacePipeline?,
    private val prepareReferences: (PortraitEmbedder, CoroutineScope) -> StateFlow<CastReferences>,
    /** One frame from the player, or null when there's none. Must not need the main thread. */
    private val grabFrame: suspend () -> Bitmap?,
    private val isPlaying: () -> Boolean,
    private val positionMs: () -> Long,
    private val config: ActorRecognitionConfig = ActorRecognitionConfig(),
    private val workDispatcher: CoroutineDispatcher = Dispatchers.Default,
    /** Frees a pipeline; blocks while a native call finishes, so production runs it on its own thread. */
    private val release: (FacePipeline) -> Unit = { pipeline -> Thread({ pipeline.close() }, "InSightRelease").start() },
) {
    private class Ready(val pipeline: FacePipeline, val references: StateFlow<CastReferences>)

    private val _recognized = MutableStateFlow<List<RecognizedActor>>(emptyList())
    /** Who is in the current scene, people on screen first; empty when nobody is recognized. */
    val recognized: StateFlow<List<RecognizedActor>> = _recognized.asStateFlow()

    private val tracker = ActorTracker()
    private val sampler = InSightSampler(scope = scope, isPlaying = isPlaying, pass = ::samplePass)
    private val sessionJob = SupervisorJob(scope.coroutineContext[Job])
    private val sessionScope = CoroutineScope(scope.coroutineContext + sessionJob)

    /** Held while a frame is being grabbed from the player, so [close] can wait it out. */
    private val captureGate = Semaphore(1)
    private val lock = Any()
    @Volatile private var closed = false
    private var started = false
    private var loaded: FacePipeline? = null
    private var ready: Deferred<Ready?>? = null
    private var sampledWithReferences = false
    private var calibrated: Pair<Int, MatchThresholds>? = null

    fun start() {
        if (started || closed) return
        started = true
        val ready = sessionScope.async(workDispatcher) { load() }
        this.ready = ready
        sessionScope.launch {
            val references = ready.await()?.references ?: return@launch
            references.first { it.references.isNotEmpty() }
            // A paused open samples once, and may have given up waiting for references: look again.
            if (!sampledWithReferences) sampler.sampleNow()
        }
        sampler.start()
    }

    fun onPlaybackPaused() = sampler.onPaused()

    fun onPlaybackResumed() = sampler.onResumed()

    fun onSeek() {
        if (!started || closed) return
        tracker.reset()
        _recognized.value = emptyList()
        sampler.onSeek()
    }

    /** Stops everything and frees the models. Safe to call more than once, or without [start]. */
    fun close() {
        if (closed) return
        closed = true
        sampler.stop()
        // A grab in flight (mpv's screenshot runs natively and can't be interrupted) must leave the
        // player before the caller releases it.
        if (captureGate.tryAcquire(CAPTURE_DRAIN_MILLIS, TimeUnit.MILLISECONDS)) {
            captureGate.release()
        } else {
            Log.w(TAG, "Frame grab still running after ${CAPTURE_DRAIN_MILLIS} ms at close")
        }
        sessionJob.cancel()
        val pipeline = synchronized(lock) { loaded.also { loaded = null } }
        pipeline?.let(release)
        _recognized.value = emptyList()
    }

    private fun load(): Ready? {
        val pipeline = try {
            loadPipeline()
        } catch (e: Exception) {
            Log.w(TAG, "Face pipeline failed to load: ${e.message}")
            null
        } ?: return null
        synchronized(lock) {
            if (!closed) {
                loaded = pipeline
                val embedder = bitmapPortraitEmbedder(pipeline.modelId) { pipeline.embedLargestFace(it) }
                return Ready(pipeline, prepareReferences(embedder, sessionScope))
            }
        }
        // Closed while loading.
        release(pipeline)
        return null
    }

    private suspend fun samplePass(isPaused: Boolean) {
        val ready = ready?.await() ?: return
        // d10150c81: block only until the first references exist; match against what's there after.
        val references = ready.references.first { it.references.isNotEmpty() || it.isComplete }
        if (references.references.isEmpty()) return
        sampledWithReferences = true
        val sourceTime = positionMs() / 1000.0

        val embeddings = withContext(workDispatcher) {
            val frame = grabGuarded() ?: return@withContext null
            try {
                ready.pipeline.embedFaces(frame) { faces, width, height ->
                    FaceQuality.largest(faces.filter { FaceQuality.isUsable(it, width, height) }, config.maxFacesPerSample)
                }
            } finally {
                frame.recycle()
            }
        }
        if (embeddings == null) {
            // No usable frame (black, HDR, copy failed): the scene keeps who was already in it.
            publish(tracker.current(sourceTime), references)
            return
        }

        val byPerson = references.embeddingsByPerson()
        val thresholds = thresholdsFor(references.references.size, byPerson)
        val matches = embeddings.mapNotNull { FaceMatcher.match(it, byPerson, thresholds) }
        publish(tracker.observe(sourceTime, isPaused, matches), references)
    }

    private suspend fun grabGuarded(): Bitmap? {
        if (closed || !captureGate.tryAcquire()) return null
        return try {
            if (closed) null else grabFrame()
        } finally {
            captureGate.release()
        }
    }

    private fun thresholdsFor(referenceCount: Int, byPerson: Map<Int, List<FloatArray>>): MatchThresholds {
        if (!config.calibrateThresholds) return config.thresholds
        calibrated?.takeIf { it.first == referenceCount }?.let { return it.second }
        val thresholds = ThresholdCalibration.calibrate(byPerson, config.thresholds) ?: config.thresholds
        calibrated = referenceCount to thresholds
        return thresholds
    }

    private fun publish(personIds: List<Int>, references: CastReferences) {
        if (closed) return
        val byId = references.candidates.associateBy { it.tmdbId }
        _recognized.value = personIds.mapNotNull { id -> byId[id]?.let(::RecognizedActor) }
    }

    private companion object {
        const val TAG = "ActorRecognition"
        /** PixelCopy gives up after 2 s; mpv's grab is a single screenshot. */
        const val CAPTURE_DRAIN_MILLIS = 2_500L
    }
}
