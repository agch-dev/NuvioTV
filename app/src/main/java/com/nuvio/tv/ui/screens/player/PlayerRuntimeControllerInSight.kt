package com.nuvio.tv.ui.screens.player

import android.os.SystemClock
import com.nuvio.tv.core.insight.CastCandidate
import com.nuvio.tv.core.insight.FaceModelPaths
import com.nuvio.tv.core.insight.PlayingTitle
import com.nuvio.tv.core.insight.RecognitionSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Opens InSight over the playing video. Playback is left alone: the panel only reads what's
 * playing, and the cast loads in the background the first time it's opened for an episode.
 */
internal fun PlayerRuntimeController.showInSightPanel() {
    hideControlsJob?.cancel()
    cancelPauseOverlay()
    val isEpisode = currentPlayingTitle()?.isSeriesEpisode
        ?: (currentSeason != null && currentEpisode != null)
    _uiState.update {
        it.copy(
            showInSightPanel = true,
            showControls = true,
            showPauseOverlay = false,
            showMoreDialog = false,
            showAudioOverlay = false,
            showSubtitleOverlay = false,
            showSubtitleStylePanel = false,
            showSubtitleTimingDialog = false,
            showSpeedDialog = false,
            showSourcesPanel = false,
            showEpisodesPanel = false,
            showEpisodeStreams = false,
            showChaptersPanel = false,
            showPartyPanel = false,
            inSight = it.inSight.copy(
                inThisScene = emptyList(),
                isEpisode = isEpisode,
                recognitionStatus = InSightRecognitionStatus.Pending,
                showFullCast = false,
            ),
        )
    }
    loadInSightCast()
    inSightRecognition.open()
}

internal fun PlayerRuntimeController.revealInSightCast() {
    _uiState.update { it.copy(inSight = it.inSight.copy(showFullCast = true)) }
}

internal fun PlayerRuntimeController.dismissInSightPanel() {
    // Flip showInSightPanel first so closing the session doesn't mutate the panel while it slides out.
    _uiState.update { it.copy(showInSightPanel = false) }
    inSightRecognition.close()
    scheduleHideControls()
}

/**
 * Closes InSight before the player is released, switched or backgrounded: Actor Recognition must
 * stop grabbing frames before mpv's `releasePlayer()`, and holds no models while InSight is closed.
 */
internal fun PlayerRuntimeController.closeInSightForPlayerChange() {
    if (_uiState.value.showInSightPanel) {
        _uiState.update { it.copy(showInSightPanel = false) }
    }
    inSightRecognition.close()
}

/** Seeks reset the scene: who was on screen before isn't there anymore. */
internal fun PlayerRuntimeController.onInSightSeek() {
    if (_uiState.value.showInSightPanel) inSightRecognition.onSeek()
}

internal fun PlayerRuntimeController.createInSightRecognition() = InSightRecognition(
    scope = scope,
    isEnabled = { playerSettingsDataStore.playerSettings.first().recognizeActorsEnabled },
    ensureModels = { faceModels.ensure() },
    openSession = { models -> openActorRecognitionSession(models) },
    isPlaying = _uiState.map { it.isPlaying }.distinctUntilChanged(),
    publish = { actors ->
        _uiState.update { state ->
            if (state.showInSightPanel) state.copy(inSight = state.inSight.copy(inThisScene = actors)) else state
        }
    },
    now = SystemClock::elapsedRealtime,
    modelsReady = { faceModels.ready() },
    publishStatus = { status ->
        _uiState.update { state ->
            if (state.showInSightPanel) state.copy(inSight = state.inSight.copy(recognitionStatus = status)) else state
        }
    },
)

private fun PlayerRuntimeController.openActorRecognitionSession(models: FaceModelPaths): RecognitionSession {
    val playingTitle = currentPlayingTitle()
        ?: throw IllegalStateException("No title to recognize actors for")
    val cast = inSightCastFor(playingTitle)
    val capture = InSightFrameCapture()
    return actorRecognition.open(
        scope = scope,
        cast = { cast.await() },
        models = models,
        grabFrame = { (capture.capture(inSightFrameSource()) as? InSightFrame.Captured)?.bitmap },
        releaseFrames = { capture.release() },
        positionMs = { currentPlaybackPositionMs() ?: 0L },
    )
}

/**
 * Called as a Person page opens from InSight, before the player screen leaves. MPV gets a new
 * surface on return, so it's told where to pick up; Exo keeps its position by itself.
 */
internal fun PlayerRuntimeController.onOpenPersonPageFromInSight() {
    resumePlaybackAfterPersonPage = _uiState.value.isPlaying
    if (isUsingMpvEngine()) {
        val position = currentPlaybackPositionMs()
        if (position != null && position > 0L) {
            _uiState.update { it.copy(pendingSeekPosition = position) }
        }
    }
    _uiState.update { it.copy(showInSightPanel = false) }
    inSightRecognition.close()
}

/** Back from a Person page: playback continues if it was running when the page opened. */
internal fun PlayerRuntimeController.onReturnFromPersonPage() {
    if (!resumePlaybackAfterPersonPage) return
    resumePlaybackAfterPersonPage = false
    onEvent(PlayerEvent.OnSetPlaybackPaused(paused = false), showPlaybackControls = false)
}

private fun PlayerRuntimeController.currentPlayingTitle(): PlayingTitle? {
    val id = contentId
    val type = contentType
    val fallbackImdbId = if (!id.isNullOrBlank() && !type.isNullOrBlank()) {
        runCatching { metaRepository.getCachedMeta(type, id)?.imdbId }
            .getOrNull()
            ?.takeIf { it.startsWith("tt") }
    } else {
        null
    }
    return PlayingTitle.of(
        contentId = id,
        contentType = type,
        title = contentName ?: title,
        season = currentSeason,
        episode = currentEpisode,
        fallbackImdbId = fallbackImdbId,
    )
}

/**
 * One shared TMDB cast lookup for [playingTitle]: both InSight's cast list and Actor Recognition
 * read from the same request, so "In this scene" always matches the cast below.
 */
@OptIn(ExperimentalCoroutinesApi::class)
private fun PlayerRuntimeController.inSightCastFor(playingTitle: PlayingTitle): Deferred<List<CastCandidate>> {
    val existing = inSightCastDeferred
    if (playingTitle.key == inSightCastKey && existing != null && !existing.isCancelled) {
        val reusable = existing.isActive ||
            (existing.isCompleted && runCatching { existing.getCompleted() }.getOrNull().orEmpty().isNotEmpty())
        if (reusable) return existing
    }
    existing?.cancel()
    inSightCastKey = playingTitle.key
    return scope.async {
        try {
            // TMDB is queried even with metadata enrichment off: InSight is built on its cast.
            val language = tmdbSettingsDataStore.settings.first().language
            inSightCastProvider.fetchCast(playingTitle, language)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
    }.also { inSightCastDeferred = it }
}

private fun PlayerRuntimeController.loadInSightCast() {
    val playingTitle = currentPlayingTitle()
    val addonCast = _uiState.value.castMembers
    val isEpisode = playingTitle?.isSeriesEpisode
        ?: (currentSeason != null && currentEpisode != null)
    val allowAddonFallback = !isEpisode
    if (playingTitle == null) {
        inSightCastJob?.cancel()
        inSightCastDeferred?.cancel()
        inSightCastDeferred = null
        inSightCastKey = null
        _uiState.update {
            it.copy(
                inSight = it.inSight.copy(
                    cast = mergePauseCast(InSightCast.pick(emptyList(), addonCast, allowAddonFallback = allowAddonFallback)),
                    isLoadingCast = false,
                    isEpisode = isEpisode,
                )
            )
        }
        return
    }

    val previous = inSightCastDeferred
    val deferred = inSightCastFor(playingTitle)
    if (deferred === previous && _uiState.value.inSight.cast.isNotEmpty() && !_uiState.value.inSight.isLoadingCast) {
        return
    }

    _uiState.update {
        it.copy(
            inSight = it.inSight.copy(
                cast = if (allowAddonFallback) {
                    mergePauseCast(InSightCast.pick(emptyList(), addonCast, allowAddonFallback = true))
                } else {
                    emptyList()
                },
                isLoadingCast = true,
                isEpisode = isEpisode,
            )
        )
    }

    inSightCastJob?.cancel()
    inSightCastJob = scope.launch {
        val tmdbCast = try {
            deferred.await()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
        _uiState.update {
            it.copy(
                inSight = it.inSight.copy(
                    cast = mergePauseCast(
                        InSightCast.pick(tmdbCast, it.castMembers, allowAddonFallback = allowAddonFallback)
                    ),
                    isLoadingCast = false,
                    isEpisode = isEpisode,
                )
            )
        }
    }
}
