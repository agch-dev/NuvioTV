package com.nuvio.tv.core.insight

import android.graphics.Bitmap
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
     * A session for the title whose [cast] InSight lists, not started yet. [models] come from
     * `FaceModels.ensure()`; the models load off the main thread once the session starts.
     *
     * @param scope the player's main scope; the session's work runs in a child of it.
     * @param cast the cast InSight loaded for the panel (see [InSightCastProvider.fetchCast]), so
     *   both come from the same TMDB requests.
     * @param grabFrame one frame from the player, or null; the session recycles it. Runs off the
     *   main thread and must not need it (e.g. `InSightFrameCapture.capture`).
     * @param releaseFrames frees what [grabFrame] reads from, when the session closes.
     * @param positionMs reads the player's position; called on [scope]'s thread.
     */
    fun open(
        scope: CoroutineScope,
        cast: suspend () -> List<CastCandidate>,
        models: FaceModelPaths,
        grabFrame: suspend () -> Bitmap?,
        releaseFrames: () -> Unit,
        positionMs: () -> Long,
    ): ActorRecognitionSession = ActorRecognitionSession(
        scope = scope,
        loadPipeline = { OpenCvFacePipeline.load(models) },
        prepareReferences = { embedder, referenceScope -> castReferences.prepare(cast, embedder, referenceScope) },
        grabFrame = grabFrame,
        releaseFrames = releaseFrames,
        positionMs = positionMs,
    )
}
