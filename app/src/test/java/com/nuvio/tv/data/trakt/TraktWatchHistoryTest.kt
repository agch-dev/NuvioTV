package com.nuvio.tv.data.trakt

import com.nuvio.tv.domain.model.WatchedItem
import org.junit.Assert.assertEquals
import org.junit.Test

class TraktWatchHistoryTest {

    @Test
    fun `watched movies and episodes carry their TMDB id and when they were watched`() {
        val snapshot = TraktSyncSnapshot(
            schemaVersion = TRAKT_SNAPSHOT_SCHEMA_VERSION,
            isInitialized = true,
            watchedMovies = listOf(
                traktMovie("tt1375666", 27205, 16662, "Inception", "2024-05-01T20:00:00Z"),
                traktMovie("tt0000001", 1, 1, "Never played", "2024-05-01T20:00:00Z", plays = 0)
            ),
            watchedShows = listOf(
                traktShow(
                    imdb = "tt7821582",
                    tmdb = 80054,
                    trakt = 152693,
                    title = "Truth Be Told",
                    episodes = listOf(
                        watchedEpisode(1, 1, "2024-06-01T20:00:00Z"),
                        watchedEpisode(1, 2, "2024-06-02T20:00:00Z")
                    )
                )
            )
        )

        assertEquals(
            listOf(
                WatchedItem("tmdb:27205", "movie", "Inception", watchedAt = ms("2024-05-01T20:00:00Z")),
                WatchedItem("tmdb:80054", "series", "Truth Be Told", 1, 1, ms("2024-06-01T20:00:00Z")),
                WatchedItem("tmdb:80054", "series", "Truth Be Told", 1, 2, ms("2024-06-02T20:00:00Z"))
            ),
            snapshot.watchHistory()
        )
    }

    @Test
    fun `a title without a TMDB id keeps its IMDb id, and reset episodes are left out`() {
        val snapshot = TraktSyncSnapshot(
            schemaVersion = TRAKT_SNAPSHOT_SCHEMA_VERSION,
            isInitialized = true,
            watchedShows = listOf(
                traktShow(
                    imdb = "tt0903747",
                    tmdb = null,
                    trakt = 1388,
                    title = "Breaking Bad",
                    resetAt = "2026-01-01T00:00:00Z",
                    episodes = listOf(
                        watchedEpisode(1, 1, "2020-03-01T20:00:00Z"),
                        watchedEpisode(1, 2, "2026-02-01T20:00:00Z")
                    )
                )
            )
        )

        assertEquals(
            listOf(WatchedItem("tt0903747", "series", "Breaking Bad", 1, 2, ms("2026-02-01T20:00:00Z"))),
            snapshot.watchHistory()
        )
    }
}
