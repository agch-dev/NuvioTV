package com.nuvio.tv.ui.screens.cast

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.res.stringResource
import com.nuvio.tv.R
import com.nuvio.tv.core.tmdb.PersonActingCredit
import com.nuvio.tv.core.tmdb.PersonCompletion
import com.nuvio.tv.core.tmdb.PersonCreditMediaType
import com.nuvio.tv.domain.model.ContentType
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.domain.model.PosterShape
import com.nuvio.tv.ui.components.GridContentCard
import com.nuvio.tv.ui.components.PosterCardStyle
import com.nuvio.tv.ui.theme.NuvioTheme

/** A card of the "To complete" rail. */
data class PersonCompletionCard(
    val item: MetaPreview,
    val entry: PersonCompletion.Entry
)

/**
 * Builds the "To complete" cards when [completion] qualifies (Superfan or >= 75% watched, and
 * something is left). Reuses [pageCredits] where available so custom posters carry over.
 */
internal fun buildToCompleteCards(
    completion: PersonCompletion?,
    pageCredits: List<MetaPreview>
): List<PersonCompletionCard> {
    if (completion == null || !completion.showsToComplete) return emptyList()
    val pageItems = pageCredits.associateBy { it.apiType to it.id }
    return completion.toComplete.map { entry ->
        val credit = entry.credit
        val apiType = if (credit.mediaType == PersonCreditMediaType.TV) "series" else "movie"
        PersonCompletionCard(
            item = pageItems[apiType to credit.contentId] ?: credit.toCompletionMetaPreview(),
            entry = entry
        )
    }
}

private fun PersonActingCredit.toCompletionMetaPreview() = MetaPreview(
    id = contentId,
    type = if (mediaType == PersonCreditMediaType.TV) ContentType.SERIES else ContentType.MOVIE,
    name = title,
    poster = posterUrl,
    posterShape = PosterShape.POSTER,
    background = backdropUrl,
    logo = null,
    description = null,
    releaseInfo = releaseYear,
    released = releaseDate,
    imdbRating = voteAverage?.toFloat(),
    genres = emptyList()
)

/**
 * "Felicity Smoak · 137 ep. left" for a series started, "Vixen · 12 ep." for one not,
 * "Patty McGuire · 2015" for a movie.
 */
@Composable
private fun PersonCompletion.Entry.caption(fallbackReleaseInfo: String?): String? {
    val parts = buildList {
        credit.character?.takeIf { it.isNotBlank() }?.let(::add)
        val remaining = remainingEpisodes
        if (credit.mediaType == PersonCreditMediaType.TV && remaining != null && remaining > 0) {
            if ((watchedEpisodes ?: 0) > 0) {
                add(stringResource(R.string.person_completion_episodes_left, remaining))
            } else {
                add(stringResource(R.string.cast_detail_history_watched_episodes, remaining))
            }
        } else {
            (credit.releaseYear ?: fallbackReleaseInfo)?.takeIf { it.isNotBlank() }?.let(::add)
        }
    }
    return parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
}

/**
 * "To complete", below "From your history" once the user is a Superfan or has watched at least
 * three quarters of the person's titles; hidden otherwise and once everything is watched.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun PersonCompletionSection(
    cards: List<PersonCompletionCard>,
    posterCardStyle: PosterCardStyle,
    onItemClick: (MetaPreview) -> Unit,
    onItemLongPress: (MetaPreview) -> Unit,
    isItemWatched: (MetaPreview) -> Boolean,
    isItemUpdating: (MetaPreview) -> Boolean = { false }
) {
    if (cards.isEmpty()) return
    val firstCardFocusRequester = remember { FocusRequester() }
    Column {
        SectionHeader(
            title = stringResource(R.string.person_completion_rail),
            count = cards.size
        )
        LazyRow(
            modifier = Modifier
                .fillMaxWidth()
                .focusRestorer(firstCardFocusRequester),
            contentPadding = PaddingValues(
                start = NuvioTheme.spacing.xxxl,
                end = NuvioTheme.spacing.xxxl,
                top = NuvioTheme.spacing.xs,
                bottom = NuvioTheme.spacing.xl
            ),
            horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.md)
        ) {
            itemsIndexed(
                items = cards,
                key = { _, card -> "complete:${card.item.apiType}:${card.item.id}" }
            ) { index, card ->
                val item = card.item.copy(releaseInfo = card.entry.caption(card.item.releaseInfo))
                GridContentCard(
                    item = item,
                    onClick = { onItemClick(card.item) },
                    onLongPress = { onItemLongPress(card.item) },
                    isWatched = isItemWatched(card.item),
                    isWatchedUpdating = isItemUpdating(card.item),
                    watchProgressFraction = card.entry.progress.toFloat().takeIf { it > 0f && it < 1f },
                    posterCardStyle = posterCardStyle,
                    showLabel = true,
                    showReleaseInfo = true,
                    focusRequester = if (index == 0) firstCardFocusRequester else null
                )
            }
        }
    }
}
