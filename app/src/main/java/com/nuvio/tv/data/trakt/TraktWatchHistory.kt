package com.nuvio.tv.data.trakt

import com.nuvio.tv.domain.model.WatchedItem

/**
 * Trakt's watched movies and episodes with when each was last watched, keyed by TMDB id when Trakt
 * has one ("tmdb:N"), else by IMDb id. Episodes watched before a show's reset are left out, like
 * everywhere else the app counts them.
 */
internal fun TraktSyncSnapshot.watchHistory(): List<WatchedItem> {
    val movies = watchedMovies.filter { it.plays > 0 }.mapNotNull { movie ->
        WatchedItem(
            contentId = movie.media.ids.historyContentId() ?: return@mapNotNull null,
            contentType = "movie",
            title = movie.media.title.orEmpty(),
            watchedAt = movie.lastWatchedAtMs ?: 0L
        )
    }
    val episodes = watchedShows.flatMap { show ->
        val contentId = show.media.ids.historyContentId() ?: return@flatMap emptyList()
        show.countedEpisodes().map { episode ->
            WatchedItem(
                contentId = contentId,
                contentType = "series",
                title = show.media.title.orEmpty(),
                season = episode.season,
                episode = episode.number,
                watchedAt = episode.lastWatchedAtMs ?: show.lastWatchedAtMs ?: 0L
            )
        }
    }
    return movies + episodes
}

private fun TraktSyncIds.historyContentId(): String? =
    tmdb?.takeIf { it > 0 }?.let { "tmdb:$it" } ?: imdb?.trim()?.takeIf { it.isNotBlank() }
