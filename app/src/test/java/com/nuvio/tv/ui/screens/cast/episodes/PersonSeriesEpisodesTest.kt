package com.nuvio.tv.ui.screens.cast.episodes

import com.nuvio.tv.core.tmdb.PersonEpisodeAppearances
import com.nuvio.tv.domain.model.Video
import org.junit.Assert.assertEquals
import org.junit.Test

/** Port of tvOS `PersonSeriesEpisodesTests.swift`. */
class PersonSeriesEpisodesTest {

    private fun video(season: Int, episode: Int) = Video(
        id = "tt300:$season:$episode",
        title = "S${season}E$episode",
        released = null,
        thumbnail = null,
        season = season,
        episode = episode,
        overview = null
    )

    private fun guide(seasons: IntRange, episodes: Int): List<Video> =
        seasons.flatMap { season -> (1..episodes).map { video(season, it) } }

    private fun keys(result: PersonSeriesEpisodes): List<String> =
        result.seasons.flatMap { it.episodes }.map { "${it.season}:${it.episode}" }

    @Test
    fun `a guest keeps only the credited episodes`() {
        val appearances = PersonEpisodeAppearances(
            episodes = setOf(2 to 3, 1 to 5, 2 to 1),
            seasons = setOf(1, 2)
        )

        val result = PersonSeriesEpisodes.make("tmdb:300", appearances, guide(1..2, 6))

        assertEquals(listOf(1, 2), result.seasons.map { it.number })
        assertEquals(listOf(false, false), result.seasons.map { it.isRegular })
        assertEquals(listOf("1:5", "2:1", "2:3"), keys(result))
        assertEquals(3, result.episodeCount)
    }

    @Test
    fun `a regular keeps every episode of their seasons`() {
        val appearances = PersonEpisodeAppearances(episodes = emptySet(), seasons = setOf(2, 3))

        val result = PersonSeriesEpisodes.make("tmdb:300", appearances, guide(1..3, 2))

        assertEquals(listOf(2, 3), result.seasons.map { it.number })
        assertEquals(listOf(true, true), result.seasons.map { it.isRegular })
        assertEquals(listOf("2:1", "2:2", "3:1", "3:2"), keys(result))
    }

    @Test
    fun `a regular in one season and a guest in another`() {
        val appearances = PersonEpisodeAppearances(episodes = setOf(3 to 2), seasons = setOf(1, 3))

        val result = PersonSeriesEpisodes.make("tmdb:300", appearances, guide(1..3, 3))

        assertEquals(listOf(1, 3), result.seasons.map { it.number })
        assertEquals(listOf(true, false), result.seasons.map { it.isRegular })
        assertEquals(listOf("1:1", "1:2", "1:3", "3:2"), keys(result))
    }

    @Test
    fun `specials come last and only when credited`() {
        // Season 0 as a regular's season is ignored: it would list every special.
        val regularSpecials = PersonSeriesEpisodes.make(
            "tmdb:300",
            PersonEpisodeAppearances(episodes = emptySet(), seasons = setOf(0, 1)),
            guide(0..1, 2)
        )
        assertEquals(listOf(1), regularSpecials.seasons.map { it.number })

        val creditedSpecial = PersonSeriesEpisodes.make(
            "tmdb:300",
            PersonEpisodeAppearances(episodes = setOf(0 to 2, 1 to 1), seasons = emptySet()),
            guide(0..1, 2)
        )
        assertEquals(listOf(1, 0), creditedSpecial.seasons.map { it.number })
    }

    @Test
    fun `a credited episode missing from the listings still shows`() {
        val result = PersonSeriesEpisodes.make(
            "tmdb:300",
            PersonEpisodeAppearances(episodes = setOf(4 to 7), seasons = emptySet()),
            emptyList()
        )

        assertEquals(listOf("4:7"), keys(result))
        assertEquals("tmdb:300:4:7", result.seasons.first().episodes.first().id)
    }

    @Test
    fun `the seasons to fetch join the credited episodes' and the regular's seasons`() {
        val appearances = PersonEpisodeAppearances(
            episodes = setOf(5 to 1, 2 to 4, 2 to 5),
            seasons = setOf(1, 2)
        )
        assertEquals(listOf(1, 2, 5), PersonSeriesEpisodes.seasonsToFetch(appearances))
    }

    @Test
    fun `an episode listed twice shows once`() {
        val result = PersonSeriesEpisodes.make(
            "tmdb:300",
            PersonEpisodeAppearances(episodes = setOf(1 to 1), seasons = emptySet()),
            listOf(video(1, 1), video(1, 1))
        )

        assertEquals(listOf("1:1"), keys(result))
    }
}
