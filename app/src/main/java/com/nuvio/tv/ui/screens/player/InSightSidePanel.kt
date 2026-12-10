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
import com.nuvio.tv.ui.theme.NuvioTheme
import kotlinx.coroutines.delay

/**
 * InSight, from the right edge like the other player panels: who is in the current scene, when
 * Actor Recognition has found anyone, then the full cast. Selecting a person opens their Person
 * page. The video keeps playing behind it.
 */
@Composable
internal fun InSightSidePanel(
    state: InSightPanelState,
    focusRequester: FocusRequester,
    onPersonSelected: (MetaCastMember) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    val listState = rememberLazyListState()
    val hasPeople = state.showsInThisScene || state.cast.isNotEmpty()

    // Focus the first person once there is one, or the close button while there's nobody.
    LaunchedEffect(hasPeople) {
        runCatching {
            delay(32)
            focusRequester.requestFocus()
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
                    modifier = if (hasPeople) Modifier else Modifier.focusRequester(focusRequester)
                )
            }

            Spacer(modifier = Modifier.height(NuvioTheme.spacing.lg))

            LazyColumn(
                state = listState,
                verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.sm),
                contentPadding = PaddingValues(vertical = NuvioTheme.spacing.xs),
                modifier = Modifier.fillMaxHeight()
            ) {
                val focusFirst = Modifier.focusRequester(focusRequester)

                // Actor Recognition fills this; it stays out of the way until it has someone.
                if (state.showsInThisScene) {
                    personSection(
                        titleRes = R.string.player_insight_in_this_scene,
                        people = state.inThisScene,
                        keyPrefix = "scene",
                        firstItemModifier = focusFirst,
                        onPersonSelected = onPersonSelected
                    )
                }

                if (state.cast.isNotEmpty()) {
                    personSection(
                        titleRes = R.string.pause_cast_label,
                        people = state.cast,
                        keyPrefix = "cast",
                        firstItemModifier = if (state.showsInThisScene) Modifier else focusFirst,
                        onPersonSelected = onPersonSelected
                    )
                } else {
                    item(key = "cast_status") {
                        Text(
                            text = stringResource(
                                if (state.isLoadingCast) R.string.player_insight_loading_cast
                                else R.string.player_insight_no_cast
                            ),
                            style = MaterialTheme.typography.bodyLarge,
                            color = NuvioTheme.extendedColors.textSecondary,
                            modifier = Modifier.padding(vertical = NuvioTheme.spacing.md)
                        )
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
