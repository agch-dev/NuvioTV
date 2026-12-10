package com.nuvio.tv.ui.screens.cast

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.nuvio.tv.R
import com.nuvio.tv.core.tmdb.PersonActingCredit
import com.nuvio.tv.core.tmdb.PersonCreditMediaType
import com.nuvio.tv.core.tmdb.PersonWatchHistory
import com.nuvio.tv.core.tmdb.TmdbPersonAppearancesService
import com.nuvio.tv.domain.model.ContentType
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.domain.model.PosterShape
import com.nuvio.tv.domain.repository.WatchProgressRepository
import com.nuvio.tv.ui.components.GridContentCard
import com.nuvio.tv.ui.components.PosterCardStyle
import com.nuvio.tv.ui.theme.NuvioTheme

/** A card of the "From your history" rail. */
data class PersonHistoryCard(
    /** The title as the Person page shows it (same id, so it opens the same details). */
    val item: MetaPreview,
    /** Whom the person plays in it. */
    val character: String?,
    /** For a series: the watched episodes the person is in; null when unknown or a movie. */
    val watchedEpisodes: Int?
)

/**
 * The person's titles the user has watched, most recently watched first; empty when none.
 * Cards reuse the Person page's own [pageCredits] where they have them.
 */
internal suspend fun loadPersonHistoryCards(
    personId: Int,
    language: String,
    pageCredits: List<MetaPreview>,
    watchProgressRepository: WatchProgressRepository,
    appearancesService: TmdbPersonAppearancesService
): List<PersonHistoryCard> {
    val watched = watchProgressRepository.getWatchHistory()
    if (watched.isEmpty()) return emptyList()
    val credits = appearancesService.credits(personId, language) ?: return emptyList()
    val tmdbIds = appearancesService.resolveTmdbIds(
        watched = PersonWatchHistory.titleRefs(watched),
        credits = credits,
        idSiblings = watchProgressRepository.getShowIdSiblings()
    )
    val appearances = appearancesService.appearances(
        PersonWatchHistory.watchedSeries(credits, watched, tmdbIds)
    )
    val pageItems = pageCredits.associateBy { it.apiType to it.id }
    return PersonWatchHistory.entries(credits, watched, tmdbIds, appearances).map { entry ->
        val credit = entry.credit
        PersonHistoryCard(
            item = pageItems[credit.apiType to credit.contentId] ?: credit.toMetaPreview(),
            character = credit.character,
            watchedEpisodes = entry.watchedEpisodes
        )
    }
}

private val PersonActingCredit.apiType: String
    get() = if (mediaType == PersonCreditMediaType.TV) "series" else "movie"

private fun PersonActingCredit.toMetaPreview() = MetaPreview(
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

/** "Bobby Nash · 12 ep." for a series, "Cobb · 2010" for a movie. */
@Composable
private fun PersonHistoryCard.caption(): String? {
    val parts = buildList {
        character?.takeIf { it.isNotBlank() }?.let(::add)
        val episodes = watchedEpisodes
        if (episodes != null && episodes > 0) {
            add(stringResource(R.string.cast_detail_history_watched_episodes, episodes))
        } else {
            item.releaseInfo?.takeIf { it.isNotBlank() }?.let(::add)
        }
    }
    return parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
}

/** "From your history", below the filmography; nothing when [cards] is empty. */
@Composable
internal fun PersonHistorySection(
    cards: List<PersonHistoryCard>,
    posterCardStyle: PosterCardStyle,
    onItemClick: (MetaPreview) -> Unit,
    onItemLongPress: (MetaPreview) -> Unit,
    isItemWatched: (MetaPreview) -> Boolean,
    isItemUpdating: (MetaPreview) -> Boolean = { false },
    itemWatchProgress: (MetaPreview) -> Float? = { null }
) {
    if (cards.isEmpty()) return
    Column {
        SectionHeader(
            title = stringResource(R.string.cast_detail_from_your_history),
            count = cards.size
        )
        LazyRow(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(
                start = NuvioTheme.spacing.xxxl,
                end = NuvioTheme.spacing.xxxl,
                top = NuvioTheme.spacing.xs,
                bottom = NuvioTheme.spacing.xl
            ),
            horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.md)
        ) {
            items(cards, key = { "${it.item.apiType}:${it.item.id}" }) { card ->
                // The caption takes the release info's place under the title.
                val item = card.item.copy(releaseInfo = card.caption())
                GridContentCard(
                    item = item,
                    onClick = { onItemClick(card.item) },
                    onLongPress = { onItemLongPress(card.item) },
                    isWatched = isItemWatched(card.item),
                    isWatchedUpdating = isItemUpdating(card.item),
                    watchProgressFraction = itemWatchProgress(card.item),
                    posterCardStyle = posterCardStyle,
                    showLabel = true,
                    showReleaseInfo = true
                )
            }
        }
    }
}
