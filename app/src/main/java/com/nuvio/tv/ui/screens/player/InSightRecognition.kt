package com.nuvio.tv.ui.screens.player

import android.util.Log
import com.nuvio.tv.core.insight.FaceModelPaths
import com.nuvio.tv.core.insight.RecognitionSession
import com.nuvio.tv.domain.model.MetaCastMember
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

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
    private val openSession: (FaceModelPaths) -> RecognitionSession,
    /** The player's playing state; the first value starts the session, changes forward pause/resume. */
    private val isPlaying: Flow<Boolean>,
    private val publish: (List<MetaCastMember>) -> Unit,
    private val now: () -> Long,
) {
    private var job: Job? = null
    private var session: RecognitionSession? = null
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
                coroutineScope {
                    var startedSession = false
                    launch {
                        isPlaying.distinctUntilChanged().collect { playing ->
                            if (!startedSession) {
                                startedSession = true
                                session.start(playing)
                            } else if (playing) {
                                session.onPlaybackResumed()
                            } else {
                                session.onPlaybackPaused()
                            }
                        }
                    }
                    session.recognized.collect { actors ->
                        publish(actors.map { InSightCast.member(it.person) })
                    }
                }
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

    companion object {
        private const val TAG = "InSightRecognition"
        /** After a failed model download, openings within this window skip recognition. */
        const val MODEL_RETRY_BACKOFF_MS = 2 * 60_000L
    }
}
