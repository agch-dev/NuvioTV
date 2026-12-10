package com.nuvio.tv.core.insight

import android.graphics.Bitmap
import android.util.Log
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A cast member Actor Recognition places in the current scene. */
data class RecognizedActor(val person: CastCandidate)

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

/** State of an [ActorRecognitionSession] so the UI can distinguish loading from "nobody recognized". */
enum class RecognitionSessionStatus {
    /** Loading models, preparing references, or running the initial recognition pass. */
    Loading,
    /** Recognition settled (at least one pass completed, or no cast/frame to match). */
    Ready,
    /** Face models failed to load. */
    Unavailable,
}

/**
 * Actor Recognition for one InSight opening, as the player drives it. All calls from the player's
 * main thread, and none of them blocks it.
 */
interface RecognitionSession {
    /** Who is in the current scene, people on screen first; empty when nobody is recognized. */
    val recognized: StateFlow<List<RecognizedActor>>

    /** Lifecycle status of this session: Loading -> Ready (or Unavailable). */
    val status: StateFlow<RecognitionSessionStatus>

    /** InSight opened, with the player playing or paused. */
    fun start(isPlaying: Boolean)
    fun onPlaybackPaused()
    fun onPlaybackResumed()

    /** The position jumped: the scene starts over. */
    fun onSeek()

    /** Stops sampling and frees the models and the frame source. Safe to call more than once, or without [start]. */
    fun close()
}

/**
 * Actor Recognition for one InSight opening: loads the face models, fills the cast references,
 * samples frames (see [InSightSampler]) and publishes who is in the scene in [recognized]. Detect
 * (YuNet) → keep usable faces ([FaceQuality]) → align + embed (SFace) → match ([FaceMatcher]) →
 * track ([ActorTracker]).
 *
 * [close] when InSight closes, and always before the player is released: it stops sampling and
 * hands the frame source to [releaseFrames] right away (which keeps mpv's native grab from racing
 * `releasePlayer()`), then cancels the reference filling and frees the models in the background.
 * After a minute without sampling (paused with the panel open) the models and references are
 * freed too, and loaded again by the next sample. Every failure (no models, no frame, no
 * references) leaves [recognized] empty or unchanged, so InSight falls back to the TMDB cast.
 *
 * Build it with [ActorRecognition.open].
 */
class ActorRecognitionSession internal constructor(
    private val scope: CoroutineScope,
    private val loadPipeline: () -> FacePipeline?,
    private val prepareReferences: (PortraitEmbedder, CoroutineScope) -> StateFlow<CastReferences>,
    /** One frame from the player, or null when there's none. Must not need the main thread. */
    private val grabFrame: suspend () -> Bitmap?,
    /** Frees what [grabFrame] reads from; called once, on the main thread, by [close]. */
    private val releaseFrames: () -> Unit,
    private val positionMs: () -> Long,
    private val config: ActorRecognitionConfig = ActorRecognitionConfig(),
    private val workDispatcher: CoroutineDispatcher = Dispatchers.Default,
    /** Frees a pipeline; blocks while a native call finishes, so production runs it on its own thread. */
    private val release: (FacePipeline) -> Unit = OpenCvFacePipeline::closeInBackground,
) : RecognitionSession {
    private class Ready(val pipeline: FacePipeline, val references: StateFlow<CastReferences>, val referencesJob: Job)

    private val _recognized = MutableStateFlow<List<RecognizedActor>>(emptyList())
    override val recognized: StateFlow<List<RecognizedActor>> = _recognized.asStateFlow()

    private val _status = MutableStateFlow(RecognitionSessionStatus.Loading)
    override val status: StateFlow<RecognitionSessionStatus> = _status.asStateFlow()

    private val tracker = ActorTracker()
    private val sampler = InSightSampler(scope = scope, onIdle = ::unload, pass = ::samplePass)
    private val sessionJob = SupervisorJob(scope.coroutineContext[Job])
    private val sessionScope = CoroutineScope(scope.coroutineContext + sessionJob)

    private val lock = Any()
    @Volatile private var closed = false
    private var started = false
    private var samplerStarted = false
    private var playing = false
    /** The pipeline loaded and not freed yet; guarded by [lock], as loading runs off the main thread. */
    private var loaded: FacePipeline? = null
    /** The models and references in use, or loading; null before the first sample and after [unload]. */
    private var ready: Deferred<Ready?>? = null
    private var sampledWithReferences = false
    private var completedPasses = 0
    /** Saved face embeddings from a paused still, so incoming cast references can re-match without re-capturing. */
    private var lastPausedSample: Pair<Double, List<FloatArray>>? = null
    private var calibrated: Pair<Int, MatchThresholds>? = null

    override fun start(isPlaying: Boolean) {
        if (started || closed) return
        started = true
        playing = isPlaying
        _status.value = RecognitionSessionStatus.Loading
        val loadingDeferred = loading() ?: return
        // Wait for models + initial references before starting the sampler's 5s pass watchdog,
        // so cold model/reference startup never trips the frame-pass timeout.
        sessionScope.launch {
            val ready = loadingDeferred.await()
            if (closed) return@launch
            if (ready == null) {
                _status.value = RecognitionSessionStatus.Unavailable
                return@launch
            }
            val initialRefs = ready.references.first { it.references.isNotEmpty() || it.isComplete }
            if (closed) return@launch
            if (initialRefs.references.isEmpty() && initialRefs.isComplete) {
                Log.d(TAG, "No cast references available (candidates=${initialRefs.candidates.size})")
                _status.value = RecognitionSessionStatus.Ready
                return@launch
            }
            samplerStarted = true
            sampler.start(playing)
        }
    }

    override fun onPlaybackPaused() {
        playing = false
        if (samplerStarted) sampler.onPaused()
    }

    override fun onPlaybackResumed() {
        playing = true
        lastPausedSample = null
        if (samplerStarted) sampler.onResumed()
    }

    override fun onSeek() {
        if (!started || closed) return
        lastPausedSample = null
        tracker.reset()
        _recognized.value = emptyList()
        if (samplerStarted) sampler.onSeek()
    }

    override fun close() {
        if (closed) return
        closed = true
        sampler.stop()
        releaseFrames()
        sessionJob.cancel()
        ready = null
        lastPausedSample = null
        val pipeline = synchronized(lock) { loaded.also { loaded = null } }
        pipeline?.let(release)
        _recognized.value = emptyList()
    }

    /** The current models and references, loading them first if they were freed. */
    private fun loading(): Deferred<Ready?>? {
        ready?.let { return it }
        if (closed) return null
        val referencesJob = SupervisorJob(sessionJob)
        val loading = sessionScope.async(workDispatcher) { load(CoroutineScope(sessionScope.coroutineContext + referencesJob)) }
        ready = loading
        sessionScope.launch(referencesJob) {
            val referencesFlow = loading.await()?.references ?: return@launch
            referencesFlow.collect { references ->
                if (closed) return@collect
                if (references.references.isNotEmpty() && !sampledWithReferences && samplerStarted) {
                    sampler.sampleNow()
                }
                val paused = lastPausedSample
                if (paused != null && !playing && references.references.isNotEmpty()) {
                    val (sourceTime, embeddings) = paused
                    val byPerson = references.embeddingsByPerson()
                    val thresholds = thresholdsFor(references.references.size, byPerson)
                    val matches = embeddings.mapNotNull { FaceMatcher.match(it, byPerson, thresholds) }
                    if (matches.isNotEmpty() || references.isComplete) {
                        logMatchSummary("paused-rematch", embeddings, references, byPerson, matches)
                        publish(tracker.observe(sourceTime, isPaused = true, matches), references)
                        _status.value = RecognitionSessionStatus.Ready
                    }
                } else if (paused != null && !playing && references.isComplete) {
                    _status.value = RecognitionSessionStatus.Ready
                }
            }
        }
        return loading
    }

    private fun load(referencesScope: CoroutineScope): Ready? {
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
                val job = referencesScope.coroutineContext[Job]!!
                return Ready(pipeline, prepareReferences(embedder, referencesScope), job)
            }
        }
        // Closed while loading.
        release(pipeline)
        return null
    }

    /**
     * Nothing sampled for a while: frees the models and stops filling references until the next
     * sample. A load that failed stays failed, so it isn't retried on every sample.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun unload() {
        val current = ready ?: return
        if (!current.isCompleted) return
        val ready = current.getCompleted() ?: return
        this.ready = null
        ready.referencesJob.cancel()
        synchronized(lock) { if (loaded === ready.pipeline) loaded = null }
        release(ready.pipeline)
        if (_status.value == RecognitionSessionStatus.Loading) {
            _status.value = RecognitionSessionStatus.Ready
        }
    }

    private suspend fun samplePass(isPaused: Boolean) {
        val ready = loading()?.await() ?: run {
            _status.value = RecognitionSessionStatus.Unavailable
            return
        }
        // d10150c81: block only until the first references exist; match against what's there after.
        val initialRefs = ready.references.first { it.references.isNotEmpty() || it.isComplete }
        if (initialRefs.references.isEmpty()) {
            _status.value = RecognitionSessionStatus.Ready
            return
        }
        sampledWithReferences = true
        lastPausedSample = null
        val sourceTime = positionMs() / 1000.0

        val embeddings = withContext(workDispatcher) {
            var frame: Bitmap? = null
            try {
                frame = grabFrame() ?: return@withContext null
                ready.pipeline.embedFaces(frame) { faces, width, height ->
                    FaceQuality.largest(faces.filter { FaceQuality.isUsable(it, width, height) }, config.maxFacesPerSample)
                }
            } finally {
                frame?.recycle()
            }
        }
        val references = ready.references.value
        if (embeddings == null) {
            // No usable frame (black, HDR, copy failed): the scene keeps who was already in it.
            Log.d(TAG, "samplePass(paused=$isPaused): no usable frame at ${"%.1f".format(sourceTime)}s")
            publish(tracker.current(sourceTime), references)
            _status.value = RecognitionSessionStatus.Ready
            return
        }

        if (isPaused && embeddings.isNotEmpty()) {
            lastPausedSample = sourceTime to embeddings
        }
        completedPasses++
        val byPerson = references.embeddingsByPerson()
        val thresholds = thresholdsFor(references.references.size, byPerson)
        val matches = embeddings.mapNotNull { FaceMatcher.match(it, byPerson, thresholds) }
        logMatchSummary("samplePass(paused=$isPaused)", embeddings, references, byPerson, matches)
        val confirmed = tracker.observe(sourceTime, isPaused, matches)
        publish(confirmed, references)

        val settled = confirmed.isNotEmpty() ||
            embeddings.isEmpty() ||
            references.isComplete ||
            (!isPaused && completedPasses >= 2)
        if (settled) {
            _status.value = RecognitionSessionStatus.Ready
        }
    }

    private fun logMatchSummary(
        phase: String,
        embeddings: List<FloatArray>,
        references: CastReferences,
        byPerson: Map<Int, List<FloatArray>>,
        matches: List<FaceMatch>,
    ) {
        val names = references.candidates.associate { it.tmdbId to it.name }
        val topSummary = embeddings.mapIndexed { idx, emb ->
            val top = FaceMatcher.topCandidates(emb, byPerson, limit = 2)
            val detail = top.joinToString(" vs ") { (id, sim) -> "${names[id] ?: id}=${"%.3f".format(sim)}" }
            "f$idx[$detail]"
        }.joinToString(" ")
        Log.d(
            TAG,
            "$phase: faces=${embeddings.size} refs=${references.references.size} " +
                "people=${byPerson.size}/${references.candidates.size} complete=${references.isComplete} " +
                "matches=${matches.map { "${names[it.personId] ?: it.personId}(${"%.3f".format(it.similarity)})" }} $topSummary"
        )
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
    }
}
