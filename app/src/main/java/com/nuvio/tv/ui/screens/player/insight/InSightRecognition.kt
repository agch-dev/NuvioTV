package com.nuvio.tv.ui.screens.player.insight

import android.util.Log
import com.nuvio.tv.core.insight.FaceModelPaths
import com.nuvio.tv.core.insight.RecognizedActor
import com.nuvio.tv.domain.model.MetaCastMember
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

/** One InSight opening's Actor Recognition, as the player drives it. */
internal interface InSightRecognitionSession {
    val recognized: StateFlow<List<RecognizedActor>>
    fun start()
    fun onPlaybackPaused()
    fun onPlaybackResumed()
    fun onSeek()
    /** Stops sampling and frees the models and the frame capture; synchronous, before the player is released. */
    fun close()
}

/**
 * Fills InSight's "In this scene" while the panel is open, when "Recognize actors" is on.
 *
 * [open] when the panel opens: checks the setting, gets the face models (downloading them the first
 * time) and starts a session whose recognized actors go to [publish]. [close] on every way out of
 * the panel and before the player is released: the models are only loaded while InSight is open.
 * Every failure leaves "In this scene" empty, so the panel shows only the TMDB cast.
 *
 * All calls from the player's main thread.
 */
internal class InSightRecognition(
    private val scope: CoroutineScope,
    private val isEnabled: suspend () -> Boolean,
    private val ensureModels: suspend () -> FaceModelPaths?,
    private val openSession: (FaceModelPaths) -> InSightRecognitionSession,
    /** The player's playing state; changes are forwarded as pause/resume. */
    private val isPlaying: Flow<Boolean>,
    private val publish: (List<MetaCastMember>) -> Unit,
    private val now: () -> Long,
) {
    private var job: Job? = null
    private var session: InSightRecognitionSession? = null
    /** When the models last failed to download; offline, each opening would otherwise try again. */
    private var modelsFailedAt: Long? = null

    fun open() {
        if (job != null) return
        job = scope.launch {
            try {
                if (!isEnabled()) return@launch
                val failedAt = modelsFailedAt
                if (failedAt != null && now() - failedAt < MODEL_RETRY_BACKOFF_MS) return@launch
                val models = ensureModels()
                if (models == null) {
                    modelsFailedAt = now()
                    return@launch
                }
                modelsFailedAt = null
                val session = openSession(models)
                this@InSightRecognition.session = session
                session.start()
                launch {
                    isPlaying.distinctUntilChanged().drop(1).collect { playing ->
                        if (playing) session.onPlaybackResumed() else session.onPlaybackPaused()
                    }
                }
                session.recognized.collect { actors -> publish(actors.map(::toCastMember)) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Actor Recognition unavailable: ${e.message}")
                closeSession()
                publish(emptyList())
            }
        }
    }

    fun onSeek() {
        session?.onSeek()
    }

    /** Safe to call more than once, or without [open]. */
    fun close() {
        job?.cancel()
        job = null
        closeSession()
        publish(emptyList())
    }

    private fun closeSession() {
        val session = session ?: return
        this.session = null
        try {
            session.close()
        } catch (e: Exception) {
            Log.w(TAG, "Actor Recognition close failed: ${e.message}")
        }
    }

    private fun toCastMember(actor: RecognizedActor) = MetaCastMember(
        name = actor.person.name,
        character = actor.person.character,
        photo = actor.person.portraitUrls.firstOrNull(),
        tmdbId = actor.person.tmdbId,
    )

    companion object {
        private const val TAG = "InSightRecognition"
        /** After a failed model download, openings within this window skip recognition. */
        const val MODEL_RETRY_BACKOFF_MS = 2 * 60_000L
    }
}
