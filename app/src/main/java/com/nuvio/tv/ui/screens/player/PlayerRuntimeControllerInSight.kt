package com.nuvio.tv.ui.screens.player

import com.nuvio.tv.domain.model.ContentType
import com.nuvio.tv.domain.model.MetaCastMember
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Opens InSight over the playing video. Playback is left alone: the panel only reads what's
 * playing, and the cast loads in the background the first time it's opened for an episode.
 */
internal fun PlayerRuntimeController.showInSightPanel() {
    hideControlsJob?.cancel()
    cancelPauseOverlay()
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
        )
    }
    loadInSightCast()
}

internal fun PlayerRuntimeController.dismissInSightPanel() {
    _uiState.update { it.copy(showInSightPanel = false) }
    scheduleHideControls()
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
}

/** Back from a Person page: playback continues if it was running when the page opened. */
internal fun PlayerRuntimeController.onReturnFromPersonPage() {
    if (!resumePlaybackAfterPersonPage) return
    resumePlaybackAfterPersonPage = false
    onEvent(PlayerEvent.OnSetPlaybackPaused(paused = false), showPlaybackControls = false)
}

private fun PlayerRuntimeController.loadInSightCast() {
    val type = contentType?.lowercase()
    val isSeries = type in listOf("series", "tv")
    val season = currentSeason
    val episode = currentEpisode
    val key = listOf(contentId, type, season, episode).joinToString(":")
    if (key == inSightCastKey) return
    inSightCastKey = key

    val addonCast = _uiState.value.castMembers
    _uiState.update {
        it.copy(
            inSight = it.inSight.copy(
                cast = InSightCast.pick(isSeries, emptyList(), emptyList(), addonCast),
                isLoadingCast = true
            )
        )
    }

    inSightCastJob?.cancel()
    inSightCastJob = scope.launch {
        val (episodeCast, titleCast) = try {
            fetchInSightTmdbCast(isSeries, season, episode)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList<MetaCastMember>() to emptyList()
        }
        _uiState.update {
            it.copy(
                inSight = it.inSight.copy(
                    cast = mergePauseCast(InSightCast.pick(isSeries, episodeCast, titleCast, it.castMembers)),
                    isLoadingCast = false
                )
            )
        }
    }
}

/**
 * The episode's and the title's TMDB cast, both empty when TMDB doesn't know the title. TMDB is
 * asked even with metadata enrichment off: InSight is built on its cast, and only reads it.
 */
private suspend fun PlayerRuntimeController.fetchInSightTmdbCast(
    isSeries: Boolean,
    season: Int?,
    episode: Int?
): Pair<List<MetaCastMember>, List<MetaCastMember>> {
    val id = contentId
    val type = contentType
    if (id.isNullOrBlank() || type.isNullOrBlank() || type.equals("cloud", ignoreCase = true)) {
        return emptyList<MetaCastMember>() to emptyList()
    }
    val settings = tmdbSettingsDataStore.settings.first()

    val tmdbId = tmdbService.ensureTmdbId(id, type) ?: return emptyList<MetaCastMember>() to emptyList()
    val episodeCast = if (isSeries && season != null && episode != null) {
        tmdbMetadataService.fetchEpisodeCast(tmdbId, season, episode, settings.language)
    } else {
        emptyList()
    }
    val titleCast = if (episodeCast.isEmpty()) {
        tmdbMetadataService.fetchEnrichment(
            tmdbId = tmdbId,
            contentType = if (isSeries) ContentType.SERIES else ContentType.MOVIE,
            language = settings.language
        )?.castMembers.orEmpty()
    } else {
        emptyList()
    }
    return episodeCast to titleCast
}
