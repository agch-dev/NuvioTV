package com.nuvio.tv.core.tmdb

import com.nuvio.tv.domain.model.WatchedItem
import org.junit.Assert.assertEquals
import org.junit.Test

/** Port of the tvOS fork's PersonWatchHistoryRailTests. */
class PersonWatchHistoryTest {

    private fun credit(
        tmdbId: Int,
        title: String,
        mediaType: PersonCreditMediaType,
        character: String? = null,
        year: String? = null,
        episodeCount: Int? = null,
        creditIds: List<String> = emptyList()
    ) = PersonActingCredit(
        tmdbId = tmdbId,
        mediaType = mediaType,
        title = title,
        originalTitle = null,
        character = character,
        releaseDate = year?.let { "$it-01-01" },
        genreIds = emptyList(),
        castOrder = null,
        episodeCount = episodeCount,
        creditIds = creditIds,
        posterUrl = null,
        backdropUrl = null,
        voteAverage = null,
        popularity = null
    )

    private val movie = PersonCreditMediaType.MOVIE
    private val tv = PersonCreditMediaType.TV

    private val krause = PersonCredits(
        personId = 1,
        movies = listOf(
            credit(100, "Unwatched Movie", movie, year = "2015"),
            credit(200, "Watched Movie", movie, character = "Cobb", year = "2010")
        ),
        series = listOf(
            credit(300, "9-1-1", tv, character = "Bobby Nash", year = "2018"),
            // Same TMDB number as a watched movie: types must not be confused.
            credit(200, "Unwatched Series", tv, year = "2001")
        )
    )

    private fun day(n: Int): Long = n * 86_400_000L

    private fun watchedMovie(id: String, title: String, day: Int) =
        WatchedItem(contentId = id, contentType = "movie", title = title, watchedAt = day(day))

    private fun watchedEpisode(id: String, title: String, season: Int, episode: Int, day: Int) =
        WatchedItem(
            contentId = id,
            contentType = "series",
            title = title,
            season = season,
            episode = episode,
            watchedAt = day(day)
        )

    @Test
    fun `mixes watched movies and series, most recently watched first`() {
        val watched = listOf(
            watchedMovie("tmdb:200", "Watched Movie", 5),
            watchedEpisode("tmdb:300", "9-1-1", 1, 1, 9),
            watchedEpisode("tmdb:300", "9-1-1", 1, 2, 10),
            // A second play of the same episode counts once.
            watchedEpisode("tmdb:300", "9-1-1", 1, 2, 3)
        )

        val entries = PersonWatchHistory.entries(krause, watched)

        assertEquals(listOf("9-1-1", "Watched Movie"), entries.map { it.credit.title })
        assertEquals(listOf(tv, movie), entries.map { it.credit.mediaType })
        assertEquals(listOf(2, null), entries.map { it.watchedEpisodes })
        assertEquals(listOf(day(10), day(5)), entries.map { it.lastWatchedAt })
    }

    @Test
    fun `no history without watched credits`() {
        assertEquals(emptyList<PersonHistoryEntry>(), PersonWatchHistory.entries(krause, emptyList()))
        assertEquals(
            emptyList<PersonHistoryEntry>(),
            PersonWatchHistory.entries(krause, listOf(watchedMovie("tmdb:999", "Other", 1)))
        )
    }

    @Test
    fun `a series marked watched whole stays without a count`() {
        val whole = WatchedItem(contentId = "tmdb:300", contentType = "series", title = "9-1-1", watchedAt = day(1))
        val entries = PersonWatchHistory.entries(krause, listOf(whole))
        assertEquals(listOf("9-1-1"), entries.map { it.credit.title })
        assertEquals(listOf<Int?>(null), entries.map { it.watchedEpisodes })
    }

    // Episodes the person is in

    private val guest = PersonCredits(
        personId = 2,
        movies = emptyList(),
        series = listOf(credit(1416, "Grey's Anatomy", tv, character = "Nurse", episodeCount = 1, creditIds = listOf("c1")))
    )

    /** [count] episodes of Grey's Anatomy, 20 a season. */
    private fun greysEpisodes(count: Int): List<WatchedItem> = (1..count).map { index ->
        watchedEpisode("tmdb:1416", "Grey's Anatomy", 1 + (index - 1) / 20, 1 + (index - 1) % 20, index)
    }

    private fun episodesOf(credits: PersonCredits, watched: List<WatchedItem>, appearances: PersonEpisodeAppearances?) =
        PersonWatchHistory.entries(
            credits,
            watched,
            appearances = appearances?.let { mapOf(1416 to it) }.orEmpty()
        ).map { it.watchedEpisodes }

    @Test
    fun `counts only the watched episodes the person is in`() {
        assertEquals(
            listOf<Int?>(1),
            episodesOf(guest, greysEpisodes(300), PersonEpisodeAppearances(episodes = setOf(2 to 5)))
        )
    }

    @Test
    fun `drops a series when none of the person's episodes were watched`() {
        assertEquals(
            emptyList<Int?>(),
            episodesOf(guest, greysEpisodes(10), PersonEpisodeAppearances(episodes = setOf(9 to 1)))
        )
    }

    @Test
    fun `counts a regular's seasons capped at their credited episodes`() {
        val regular = PersonCredits(3, emptyList(), listOf(credit(1416, "Grey's Anatomy", tv, episodeCount = 25, creditIds = listOf("c2"))))
        // 60 watched: seasons 1–3. A regular in seasons 2 and 3 (40 watched), credited in 25.
        assertEquals(
            listOf<Int?>(25),
            episodesOf(regular, greysEpisodes(60), PersonEpisodeAppearances(seasons = setOf(2, 3)))
        )
    }

    @Test
    fun `counts recurring episodes and regular seasons together`() {
        // Like Felicity Smoak in Arrow: recurring in season 1, a regular in 2–4, a guest in 5.
        val rickards = PersonCredits(4, emptyList(), listOf(credit(1416, "Arrow", tv, character = "Felicity Smoak", episodeCount = 70, creditIds = listOf("c3"))))
        // 100 watched: seasons 1–5 in full. Seasons 2–4 (60) and the three credited episodes; not the special.
        assertEquals(
            listOf<Int?>(63),
            episodesOf(
                rickards,
                greysEpisodes(100),
                PersonEpisodeAppearances(
                    episodes = setOf(1 to 3, 1 to 7, 5 to 2, 0 to 1),
                    seasons = setOf(0, 1, 2, 3, 4, 5)
                )
            )
        )
    }

    @Test
    fun `a season listed both ways counts whole only when all of it is watched`() {
        // Like Vixen season 2: a regular's, plus 2x04 credited alone.
        val credits = PersonCredits(5, emptyList(), listOf(credit(1416, "Vixen", tv, episodeCount = 40)))
        val appearances = PersonEpisodeAppearances(
            episodes = setOf(2 to 4),
            seasons = setOf(1, 2),
            seasonSizes = mapOf(2 to 20)
        )
        // Season 1 whole, season 2 half: 20 + the credited 2x04.
        assertEquals(listOf<Int?>(21), episodesOf(credits, greysEpisodes(30), appearances))
        // Both seasons in full.
        assertEquals(listOf<Int?>(40), episodesOf(credits, greysEpisodes(40), appearances))
    }

    @Test
    fun `without appearances the count is capped at the credited episodes`() {
        assertEquals(listOf<Int?>(1), episodesOf(guest, greysEpisodes(300), null))
    }

    @Test
    fun `only series with watched episodes are worth asking TMDB about`() {
        val watched = greysEpisodes(3) + watchedMovie("tmdb:200", "Watched Movie", 1)
        val credits = guest.copy(movies = krause.movies)
        assertEquals(listOf(1416), PersonWatchHistory.watchedSeries(credits, watched).map { it.tmdbId })
    }

    // Titles known only by IMDb id

    private val munroe = PersonCredits(
        personId = 168610,
        movies = emptyList(),
        series = listOf(
            credit(80748, "FBI", tv, character = "Rina Trenholm", episodeCount = 8),
            credit(71790, "S.W.A.T.", tv, character = "Alicia Baldwin", episodeCount = 1)
        )
    )

    @Test
    fun `matches titles known only by IMDb id through their resolved TMDB ids`() {
        // Marked from Cinemeta's pages: IMDb ids only.
        val watched = listOf(
            watchedEpisode("tt7491982", "FBI", 3, 2, 5),
            watchedEpisode("tt6111130", "SWAT", 3, 18, 9),
            watchedEpisode("tt0000002", "Something Else", 1, 1, 1)
        )
        val tmdbIds = mapOf("tt7491982" to 80748, "tt6111130" to 71790)

        val entries = PersonWatchHistory.entries(munroe, watched, tmdbIds)

        assertEquals(listOf("S.W.A.T.", "FBI"), entries.map { it.credit.title })
    }

    @Test
    fun `episodes of one title under both ids add up`() {
        val watched = listOf(
            watchedEpisode("tmdb:80748", "FBI", 1, 1, 1),
            watchedEpisode("tt7491982", "FBI", 3, 2, 2)
        )
        val index = PersonWatchHistory.index(watched, mapOf("tt7491982" to 80748))
        assertEquals(setOf(1 to 1, 3 to 2), index[PersonWatchHistory.key(tv, 80748)]?.episodes)
    }

    @Test
    fun `a resolved id does not match a credit of the other type`() {
        val watched = listOf(watchedMovie("tt9999999", "FBI", 1))
        assertEquals(
            emptyList<PersonHistoryEntry>(),
            PersonWatchHistory.entries(munroe, watched, mapOf("tt9999999" to 80748))
        )
    }

    @Test
    fun `title refs give the resolver one entry per title with its type`() {
        val refs = PersonWatchHistory.titleRefs(
            listOf(
                watchedEpisode("tt7491982", "FBI", 1, 1, 1),
                watchedEpisode("tt7491982", "FBI", 1, 2, 2),
                watchedMovie("tt1375666", "Inception", 3)
            )
        )
        assertEquals(
            listOf(
                WatchedTitleRef("tt7491982", tv, "FBI"),
                WatchedTitleRef("tt1375666", movie, "Inception")
            ),
            refs
        )
    }
}
