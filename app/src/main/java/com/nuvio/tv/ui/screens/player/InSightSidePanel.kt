@file:OptIn(androidx.tv.material3.ExperimentalTvMaterial3Api::class)

package com.nuvio.tv.ui.screens.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Border
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.nuvio.tv.R
import com.nuvio.tv.domain.model.MetaCastMember
import com.nuvio.tv.ui.components.LoadingIndicator
import com.nuvio.tv.ui.theme.NuvioTheme
import kotlinx.coroutines.delay

/**
 * InSight, from the right edge like the other player panels: shows loading while models download
 * or recognition runs, lists who is in the current scene when recognized, or lets the user opt in
 * to reveal the episode/title cast so uncredited scenes don't spoil upcoming actors.
 */
@Composable
internal fun InSightSidePanel(
    state: InSightPanelState,
    focusRequester: FocusRequester,
    onPersonSelected: (MetaCastMember) -> Unit,
    onShowCast: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    val listState = rememberLazyListState()
    val firstCastFocusRequester = remember { FocusRequester() }
    val recognitionActive = state.recognitionStatus != InSightRecognitionStatus.Disabled
    val isDownloadingModels = state.recognitionStatus == InSightRecognitionStatus.DownloadingModels
    val isRecognizing = (state.recognitionStatus == InSightRecognitionStatus.Pending ||
        state.recognitionStatus == InSightRecognitionStatus.Recognizing) && !state.showsInThisScene
    val showCastList = !isDownloadingModels && !isRecognizing && (!recognitionActive || state.showFullCast)
    val showRevealCastButton = !isDownloadingModels && !isRecognizing && recognitionActive &&
        !state.showFullCast && state.cast.isNotEmpty()

    val focusTarget = when {
        state.showFullCast && state.cast.isNotEmpty() -> "cast"
        state.showsInThisScene -> "scene"
        showCastList && state.cast.isNotEmpty() -> "cast"
        showRevealCastButton -> "reveal_cast"
        else -> "close"
    }

    // Move focus to the primary actionable item when the panel content settles (without yanking
    // focus while the user is browsing an explicitly revealed cast list).
    LaunchedEffect(focusTarget) {
        if (state.showFullCast) return@LaunchedEffect
        runCatching {
            delay(32)
            focusRequester.requestFocus()
        }
    }

    // When the user clicks "Show episode cast" / "Show cast", the button is removed and replaced
    // by the cast section; scroll the section into view and focus its first actor so D-pad
    // navigation never drops focus.
    LaunchedEffect(state.showFullCast, state.cast.isNotEmpty()) {
        if (!state.showFullCast || state.cast.isEmpty()) return@LaunchedEffect
        val castHeaderIndex = when {
            state.showsInThisScene -> 1 + state.inThisScene.distinctBy {
                it.tmdbId?.let { id -> "id_$id" } ?: "name_${it.name}"
            }.size
            recognitionActive -> 1
            else -> 0
        }
        listState.scrollToItem(castHeaderIndex)
        for (attempt in 0 until 4) {
            withFrameNanos {}
            if (runCatching { firstCastFocusRequester.requestFocus() }.isSuccess) break
            delay(16)
        }
    }

    Box(
        modifier = modifier
            .fillMaxHeight()
            .width(520.dp)
            .clip(RoundedCornerShape(topStart = NuvioTheme.spacing.lg, bottomStart = NuvioTheme.spacing.lg))
            .background(NuvioTheme.colors.BackgroundElevated)
    ) {
        Column(modifier = Modifier.padding(NuvioTheme.spacing.xl)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.player_insight),
                    style = MaterialTheme.typography.headlineSmall,
                    color = NuvioTheme.colors.TextPrimary
                )
                DialogButton(
                    text = stringResource(R.string.episodes_panel_close),
                    onClick = onClose,
                    isPrimary = false,
                    modifier = if (focusTarget == "close") Modifier.focusRequester(focusRequester) else Modifier
                )
            }

            Spacer(modifier = Modifier.height(NuvioTheme.spacing.lg))

            if (isDownloadingModels || isRecognizing) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.md)
                    ) {
                        LoadingIndicator(modifier = Modifier.size(NuvioTheme.spacing.xl))
                        Text(
                            text = stringResource(
                                if (isDownloadingModels) R.string.player_insight_downloading_models
                                else R.string.player_insight_recognizing
                            ),
                            style = MaterialTheme.typography.bodyLarge,
                            color = NuvioTheme.extendedColors.textSecondary
                        )
                    }
                }
            } else {
                LazyColumn(
                    state = listState,
                    verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.sm),
                    contentPadding = PaddingValues(vertical = NuvioTheme.spacing.xs),
                    modifier = Modifier.fillMaxHeight()
                ) {
                    val focusFirst = Modifier.focusRequester(focusRequester)

                    if (state.showsInThisScene) {
                        personSection(
                            titleRes = R.string.player_insight_in_this_scene,
                            people = state.inThisScene,
                            keyPrefix = "scene",
                            firstItemModifier = if (focusTarget == "scene") focusFirst else Modifier,
                            onPersonSelected = onPersonSelected
                        )
                    } else if (recognitionActive) {
                        item(key = "no_actors_recognized") {
                            Text(
                                text = stringResource(R.string.player_insight_no_actors_recognized),
                                style = MaterialTheme.typography.bodyLarge,
                                color = NuvioTheme.extendedColors.textSecondary,
                                modifier = Modifier.padding(vertical = NuvioTheme.spacing.sm)
                            )
                        }
                    }

                    if (showCastList) {
                        if (state.cast.isNotEmpty()) {
                            val firstCastModifier = if (focusTarget == "cast") {
                                focusFirst.focusRequester(firstCastFocusRequester)
                            } else {
                                Modifier.focusRequester(firstCastFocusRequester)
                            }
                            personSection(
                                titleRes = R.string.pause_cast_label,
                                people = state.cast,
                                keyPrefix = "cast",
                                firstItemModifier = firstCastModifier,
                                onPersonSelected = onPersonSelected
                            )
                        } else {
                            item(key = "cast_status") {
                                Text(
                                    text = stringResource(
                                        when {
                                            state.isLoadingCast -> R.string.player_insight_loading_cast
                                            state.isEpisode -> R.string.player_insight_no_episode_cast
                                            else -> R.string.player_insight_no_cast
                                        }
                                    ),
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = NuvioTheme.extendedColors.textSecondary,
                                    modifier = Modifier.padding(vertical = NuvioTheme.spacing.md)
                                )
                            }
                        }
                    } else if (showRevealCastButton) {
                        item(key = "reveal_cast_button") {
                            Spacer(modifier = Modifier.height(NuvioTheme.spacing.sm))
                            DialogButton(
                                text = stringResource(
                                    if (state.isEpisode) R.string.player_insight_show_episode_cast
                                    else R.string.player_insight_show_cast
                                ),
                                onClick = onShowCast,
                                isPrimary = !state.showsInThisScene,
                                modifier = if (focusTarget == "reveal_cast") focusFirst else Modifier
                            )
                        }
                    } else if (recognitionActive && !state.showsInThisScene) {
                        item(key = "episode_cast_unavailable") {
                            Text(
                                text = stringResource(
                                    when {
                                        state.isLoadingCast -> R.string.player_insight_loading_cast
                                        state.isEpisode -> R.string.player_insight_no_episode_cast
                                        else -> R.string.player_insight_no_cast
                                    }
                                ),
                                style = MaterialTheme.typography.bodyMedium,
                                color = NuvioTheme.extendedColors.textTertiary,
                                modifier = Modifier.padding(top = NuvioTheme.spacing.xs)
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun LazyListScope.personSection(
    titleRes: Int,
    people: List<MetaCastMember>,
    keyPrefix: String,
    firstItemModifier: Modifier,
    onPersonSelected: (MetaCastMember) -> Unit
) {
    item(key = "${keyPrefix}_title") {
        Text(
            text = stringResource(titleRes),
            style = MaterialTheme.typography.titleSmall,
            color = NuvioTheme.extendedColors.textTertiary,
            modifier = Modifier.padding(top = NuvioTheme.spacing.sm, bottom = NuvioTheme.spacing.xs)
        )
    }
    val uniquePeople = people.distinctBy { it.tmdbId?.let { id -> "id_$id" } ?: "name_${it.name}" }
    itemsIndexed(
        uniquePeople,
        key = { _, person -> "${keyPrefix}_${person.tmdbId?.let { "id_$it" } ?: "name_${person.name}"}" }
    ) { index, person ->
        InSightPersonItem(
            person = person,
            modifier = if (index == 0) firstItemModifier else Modifier,
            onClick = { onPersonSelected(person) }
        )
    }
}

@Composable
private fun InSightPersonItem(
    person: MetaCastMember,
    modifier: Modifier,
    onClick: () -> Unit
) {
    Card(
        onClick = onClick,
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.colors(
            containerColor = NuvioTheme.colors.BackgroundCard,
            focusedContainerColor = NuvioTheme.colors.FocusBackground
        ),
        border = CardDefaults.border(
            focusedBorder = Border(
                border = NuvioTheme.focusRing.border(NuvioTheme.spacing.xxs),
                shape = RoundedCornerShape(NuvioTheme.radii.xl)
            )
        ),
        scale = CardDefaults.scale(focusedScale = 1.01f),
        shape = CardDefaults.shape(shape = RoundedCornerShape(NuvioTheme.radii.xl))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.12f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.Person,
                    contentDescription = null,
                    tint = Color.White.copy(alpha = 0.4f),
                    modifier = Modifier.size(28.dp)
                )
                if (!person.photo.isNullOrBlank()) {
                    AsyncImage(
                        model = ImageRequest.Builder(LocalContext.current)
                            .data(person.photo)
                            .crossfade(true)
                            .build(),
                        contentDescription = person.name,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(56.dp)
                            .clip(CircleShape)
                    )
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = person.name,
                    style = MaterialTheme.typography.titleMedium,
                    color = NuvioTheme.colors.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (!person.character.isNullOrBlank()) {
                    Text(
                        text = person.character,
                        style = MaterialTheme.typography.bodyMedium,
                        color = NuvioTheme.extendedColors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}
