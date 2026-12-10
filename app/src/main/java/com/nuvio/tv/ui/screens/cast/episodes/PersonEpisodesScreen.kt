package com.nuvio.tv.ui.screens.cast.episodes

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.nuvio.tv.R
import com.nuvio.tv.domain.model.Meta
import com.nuvio.tv.domain.model.Video
import com.nuvio.tv.ui.components.LocalPlaybackAvailability
import com.nuvio.tv.ui.screens.detail.EpisodesRow
import com.nuvio.tv.ui.screens.detail.SeasonTabs
import com.nuvio.tv.ui.screens.detail.requestFocusAfterFrames
import com.nuvio.tv.ui.screens.detail.seasonTabOrder
import com.nuvio.tv.ui.theme.NuvioTheme

/**
 * "Episodes with <person>": the episodes of one series the person is credited in, by season,
 * in the series page's season tabs and episode cards, with its watched marks and playback.
 */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun PersonEpisodesScreen(
    viewModel: PersonEpisodesViewModel = hiltViewModel(),
    onBackPress: () -> Unit,
    onPlayEpisode: (meta: Meta, video: Video, manualSelection: Boolean) -> Unit
) {
    val uiState by viewModel.uiState.collectAsState()
    BackHandler(onBack = onBackPress)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(NuvioTheme.colors.Background)
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            Header(
                title = stringResource(R.string.person_episodes_with, viewModel.personName),
                subtitle = viewModel.seriesName,
                count = (uiState as? PersonEpisodesUiState.Success)?.episodes?.episodeCount
            )
            when (val state = uiState) {
                PersonEpisodesUiState.Loading -> Unit
                PersonEpisodesUiState.Unknown -> Message(
                    stringResource(R.string.person_episodes_unknown, viewModel.seriesName, viewModel.personName)
                )
                is PersonEpisodesUiState.Success -> Episodes(
                    state = state,
                    viewModel = viewModel,
                    onPlayEpisode = onPlayEpisode
                )
            }
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun Episodes(
    state: PersonEpisodesUiState.Success,
    viewModel: PersonEpisodesViewModel,
    onPlayEpisode: (meta: Meta, video: Video, manualSelection: Boolean) -> Unit
) {
    val context = LocalContext.current
    val playbackAvailability = LocalPlaybackAvailability.current
    val watchedEpisodes by viewModel.watchedEpisodes.collectAsState()
    val episodeProgress by viewModel.episodeProgress.collectAsState()
    val pendingKeys by viewModel.pendingEpisodeKeys.collectAsState()
    val cornerRadius by viewModel.posterCardCornerRadiusDp.collectAsState()
    val blurUnwatched by viewModel.blurUnwatchedEpisodes.collectAsState()
    val meta = state.meta

    val seasonNumbers = remember(state.episodes) { state.episodes.seasons.map { it.number } }
    var selectedSeason by rememberSaveable(viewModel.seriesId) {
        mutableStateOf(seasonTabOrder(seasonNumbers).first())
    }
    val season = state.episodes.seasons.firstOrNull { it.number == selectedSeason }
        ?: state.episodes.seasons.first()
    val seasonFocusRequester = remember { FocusRequester() }
    val episodeFocusRequesters = remember(season.number) { mutableMapOf<String, FocusRequester>() }
    val showSeasonTabs = seasonNumbers.size > 1

    LaunchedEffect(Unit) {
        // The row takes the same requester for the card (getOrPut by episode id).
        val firstEpisode = season.episodes.firstOrNull()?.id
        val requester = firstEpisode?.let { episodeFocusRequesters.getOrPut(it) { FocusRequester() } }
        if (requester?.requestFocusAfterFrames() != true && showSeasonTabs) {
            seasonFocusRequester.requestFocusAfterFrames()
        }
    }

    val canPlay: (Video) -> Boolean = { video ->
        playbackAvailability.canStream(meta.apiType, video.id, meta.id, video)
    }
    val play: (Video, Boolean) -> Unit = { video, manual ->
        if (canPlay(video)) {
            onPlayEpisode(meta, video, manual)
        } else {
            Toast.makeText(context, R.string.playback_unavailable_message, Toast.LENGTH_SHORT).show()
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.md)) {
        if (showSeasonTabs) {
            SeasonTabs(
                seasons = seasonNumbers,
                selectedSeason = season.number,
                onSeasonSelected = { selectedSeason = it },
                selectedTabFocusRequester = seasonFocusRequester
            )
        }
        if (season.isRegular) {
            Text(
                text = stringResource(R.string.person_episodes_regular),
                style = MaterialTheme.typography.labelLarge,
                color = NuvioTheme.colors.TextSecondary,
                modifier = Modifier.padding(horizontal = NuvioTheme.spacing.xxxl)
            )
        }
        EpisodesRow(
            episodes = season.episodes,
            episodeProgressMap = episodeProgress,
            watchedEpisodes = watchedEpisodes,
            episodeWatchedPendingKeys = pendingKeys,
            blurUnwatchedEpisodes = blurUnwatched,
            posterCardCornerRadiusDp = cornerRadius,
            onEpisodeClick = { play(it, false) },
            canPlayEpisode = canPlay,
            onEpisodeManualPlayClick = { play(it, true) },
            showManualPlayOption = true,
            onToggleEpisodeWatched = viewModel::toggleEpisodeWatched,
            onMarkSeasonWatched = viewModel::markSeasonWatched,
            onMarkSeasonUnwatched = viewModel::markSeasonUnwatched,
            isSeasonFullyWatched = viewModel.isSeasonFullyWatched(season.number),
            selectedSeason = season.number,
            onMarkPreviousEpisodesWatched = viewModel::markPreviousEpisodesWatched,
            upFocusRequester = if (showSeasonTabs) seasonFocusRequester else null,
            episodeFocusRequesters = episodeFocusRequesters,
            windowResetKey = "${meta.id}:${season.number}"
        )
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun Header(title: String, subtitle: String, count: Int?) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                start = NuvioTheme.spacing.xxxl,
                end = NuvioTheme.spacing.xxxl,
                top = NuvioTheme.spacing.xxl,
                bottom = NuvioTheme.spacing.lg
            )
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = title,
                style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold),
                color = NuvioTheme.colors.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )
            if (count != null) {
                Spacer(modifier = Modifier.width(NuvioTheme.spacing.md))
                Text(
                    text = "$count",
                    style = MaterialTheme.typography.labelMedium,
                    color = NuvioTheme.colors.TextTertiary,
                    modifier = Modifier
                        .background(
                            color = NuvioTheme.colors.SurfaceVariant,
                            shape = RoundedCornerShape(NuvioTheme.radii.xs)
                        )
                        .padding(horizontal = NuvioTheme.spacing.sm, vertical = NuvioTheme.spacing.xxs)
                )
            }
        }
        if (subtitle.isNotBlank()) {
            Spacer(modifier = Modifier.height(NuvioTheme.spacing.xs))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.titleMedium,
                color = NuvioTheme.colors.TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun Message(text: String) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(NuvioTheme.spacing.xxxl),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyLarge,
            color = NuvioTheme.colors.TextSecondary,
            textAlign = TextAlign.Center
        )
    }
}
