package com.nuvio.tv.core.insight

import android.graphics.Bitmap
import com.nuvio.tv.ui.screens.player.insight.FaceModelPaths
import kotlinx.coroutines.CoroutineScope
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Entry point of Actor Recognition: opens an [ActorRecognitionSession] for what's playing, on
 * OpenCV (YuNet + SFace) with the cast references from [CastReferenceStore].
 */
@Singleton
class ActorRecognition @Inject constructor(
    private val castReferences: CastReferenceStore,
) {
    /**
     * A session for [context], not started yet. [models] come from `FaceModels.ensure()`; the
     * models load off the main thread on [ActorRecognitionSession.start].
     *
     * @param scope the player's main scope; the session's work runs in a child of it.
     * @param grabFrame one frame from the player, or null; the session recycles it. Runs off the
     *   main thread and must not need it (e.g. `InSightFrameCapture.capture`).
     * @param isPlaying / [positionMs] read the player's state; called on [scope]'s thread.
     */
    fun open(
        scope: CoroutineScope,
        context: SceneContext,
        models: FaceModelPaths,
        grabFrame: suspend () -> Bitmap?,
        isPlaying: () -> Boolean,
        positionMs: () -> Long,
        config: ActorRecognitionConfig = ActorRecognitionConfig(),
    ): ActorRecognitionSession = ActorRecognitionSession(
        scope = scope,
        loadPipeline = { OpenCvFacePipeline.load(models) },
        prepareReferences = { embedder, referenceScope -> castReferences.prepare(context, embedder, referenceScope) },
        grabFrame = grabFrame,
        isPlaying = isPlaying,
        positionMs = positionMs,
        config = config,
    )
}
