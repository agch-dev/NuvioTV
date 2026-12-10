package com.nuvio.tv.core.tmdb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** Port of the tvOS fork's `PersonCompletionTests.swift`. */
class PersonCompletionTest {

    private val today = LocalDate.of(2025, 12, 6)

    private fun movie(
        id: Int,
        title: String,
        character: String? = "Someone",
        date: String? = "2015-01-01",
        genres: List<Int> = listOf(18),
        order: Int? = null
    ) = PersonActingCredit(
        tmdbId = id, mediaType = PersonCreditMediaType.MOVIE, title = title, originalTitle = null,
        character = character, releaseDate = date, genreIds = genres, castOrder = order,
        episodeCount = null, creditIds = emptyList(), posterUrl = null, backdropUrl = null,
        voteAverage = null, popularity = null
    )

    private fun series(
        id: Int,
        title: String,
        episodes: Int,
        character: String? = "Someone",
        date: String? = "2012-10-10",
        genres: List<Int> = listOf(18)
    ) = PersonActingCredit(
        tmdbId = id, mediaType = PersonCreditMediaType.TV, title = title, originalTitle = null,
        character = character, releaseDate = date, genreIds = genres, castOrder = null,
        episodeCount = episodes, creditIds = emptyList(), posterUrl = null, backdropUrl = null,
        voteAverage = null, popularity = null
    )

    private fun credits(
        movies: List<PersonActingCredit> = emptyList(),
        series: List<PersonActingCredit> = emptyList()
    ) = PersonCredits(personId = 1, movies = movies, series = series)

    private fun watched(
        movies: Collection<Int> = emptyList(),
        episodes: Map<Int, Set<Pair<Int, Int>>> = emptyMap(),
        wholeSeries: Set<Int> = emptySet()
    ) = PersonCompletion.WatchedTitles(
        movies = movies.toSet(),
        series = (episodes.keys + wholeSeries).associateWith { id ->
            PersonCompletion.WatchedSeries(
                episodes = episodes[id].orEmpty(),
                markedWhole = id in wholeSeries
            )
        }
    )

    private fun make(
        credits: PersonCredits,
        watched: PersonCompletion.WatchedTitles = watched(),
        appearances: Map<Int, PersonEpisodeAppearances> = emptyMap()
    ): PersonCompletion? = PersonCompletion.make(credits, watched, appearances, today)

    private fun seasonEpisodes(seasons: IntRange, episodes: IntRange): Set<Pair<Int, Int>> =
        seasons.flatMap { s -> episodes.map { s to it } }.toSet()

    @Test
    fun `leaves out talk shows, reality, news, playing themselves and unreleased titles`() {
        val detail = credits(
            movies = listOf(
                movie(1, "Brooklyn"),
                movie(2, "Upcoming", date = "2027-05-01"),
                movie(3, "Announced", date = null),
                movie(4, "Concert Doc", character = "Herself (archive footage)", genres = listOf(99))
            ),
            series = listOf(
                series(10, "Arrow", episodes = 156),
                series(11, "Whose Line Is It Anyway?", episodes = 1, character = "Self", genres = listOf(10764, 35)),
                series(12, "Late Show", episodes = 2, character = "Guest", genres = listOf(10767)),
                series(13, "Evening News", episodes = 1, character = "Reporter", genres = listOf(10763)),
                series(14, "Awards Night", episodes = 1, character = "Self - Presenter", genres = emptyList())
            )
        )

        val completion = make(detail)!!

        assertEquals(listOf("Brooklyn", "Arrow"), completion.entries.map { it.credit.title })
    }

    @Test
    fun `voice roles and acting in a documentary count`() {
        assertFalse(PersonCompletion.playsThemselves("Felicity Smoak (voice)"))
        assertFalse(PersonCompletion.playsThemselves("Selfridge"))
        assertTrue(PersonCompletion.playsThemselves("Himself"))
        assertTrue(PersonCompletion.playsThemselves("Self / Host"))
        assertTrue(PersonCompletion.counts(movie(1, "Reenactment", genres = listOf(99)), today))
    }

    @Test
    fun `nothing counts for a host only`() {
        val detail = credits(
            series = listOf(
                series(12, "Late Show", episodes = 900, character = "Himself - Host", genres = listOf(10767))
            )
        )

        assertNull(make(detail))
    }

    @Test
    fun `series count in part by the person's episodes`() {
        val detail = credits(
            movies = listOf(movie(1, "Calamity Jane"), movie(2, "Brooklyn")),
            series = listOf(series(10, "Arrow", episodes = 4), series(11, "Supergirl", episodes = 1))
        )
        val watched = watched(
            movies = listOf(1),
            // 2x07 is an episode of Supergirl she isn't in.
            episodes = mapOf(10 to setOf(1 to 1), 11 to setOf(2 to 7, 3 to 8))
        )
        val appearances = mapOf(11 to PersonEpisodeAppearances(episodes = setOf(3 to 8), seasons = setOf(3)))

        val completion = make(detail, watched, appearances)!!

        assertEquals(listOf(1.0, 0.0, 0.25, 1.0), completion.entries.map { it.progress })
        assertEquals(2.25, completion.watched, 0.001)
        assertEquals(0.5625, completion.fraction, 0.001)
        // Arrow (4 episodes) is a supporting role, Supergirl (1) a guest spot:
        // 1 + 0.6 × 0.25 + 0.25 = 1.4 of 2.85 points, short of Fan's half and 3 notable points.
        assertEquals(1.4, completion.points, 0.001)
        assertEquals(2.85, completion.fanGoal, 0.001)
        assertEquals(PersonCompletion.Level.CURIOUS, completion.level)
        // Even with Brooklyn and the rest of Arrow, 2.6 notable points never make a Fan.
        assertNull(completion.titlesToNextLevel)
        assertEquals(3, completion.entries[2].remainingEpisodes)
    }

    @Test
    fun `to complete lists the biggest roles, then the shortest, first`() {
        val detail = credits(
            movies = listOf(movie(1, "Brooklyn"), movie(2, "Watched")),
            series = listOf(
                series(10, "Arrow", episodes = 156),
                series(11, "Blood Rush", episodes = 1),
                series(12, "Vixen", episodes = 12)
            )
        )

        val completion = make(detail, watched(movies = listOf(2)))!!

        // Leads (Brooklyn, Vixen, Arrow) before Blood Rush's guest spot, the shortest first.
        assertEquals(
            listOf("Brooklyn", "Vixen", "Arrow", "Blood Rush"),
            completion.toComplete.map { it.credit.title }
        )
    }

    @Test
    fun `a short career is completed but never makes a Superfan`() {
        val detail = credits(movies = (1..4).map { movie(it, "Movie $it") })
        fun completion(vararg ids: Int) = make(detail, watched(movies = ids.toList()))!!

        assertEquals(PersonCompletion.Level.NONE, completion().level)
        assertEquals(PersonCompletion.Level.CURIOUS, completion(1).level)
        // Half the goal, but Fan needs 3 points of lead and supporting roles.
        assertEquals(PersonCompletion.Level.CURIOUS, completion(1, 2).level)
        assertEquals(PersonCompletion.Level.FAN, completion(1, 2, 3).level)
        val all = completion(1, 2, 3, 4)
        assertEquals(PersonCompletion.Level.FAN, all.level)
        assertTrue(all.isComplete)
        assertFalse(completion(1, 2, 3).isComplete)

        assertEquals(1, completion().titlesToNextLevel)
        assertFalse(completion().hasProgress)
        assertEquals(1, completion(1, 2).titlesToNextLevel)
        // Superfan is out of reach.
        assertNull(completion(1, 2, 3).titlesToNextLevel)
        assertEquals(1, completion(1, 2, 3).titlesLeft)
    }

    @Test
    fun `a long career makes a Superfan without watching it all`() {
        val detail = credits(movies = (1..60).map { movie(it, "Movie $it", order = 0) })

        // 60 points of work ask for 15 × √4 = 30: 23 leads are past 75% of it.
        val most = make(detail, watched(movies = (1..23).toList()))!!
        assertEquals(30.0, most.fanGoal, 0.001)
        assertEquals(PersonCompletion.Level.SUPERFAN, most.level)
        assertEquals(23.0 / 60.0, most.fraction, 0.001)
        assertNull(most.titlesToNextLevel)
        assertFalse(most.isComplete)

        val fifteen = make(detail, watched(movies = (1..15).toList()))!!
        assertEquals(PersonCompletion.Level.FAN, fifteen.level)
        assertEquals(8, fifteen.titlesToNextLevel) // 22.5 points for 75%
    }

    @Test
    fun `the fan goal grows slower than the career`() {
        assertEquals(9.0, PersonCompletion.fanGoal(9.0), 0.0)
        assertEquals(15.0, PersonCompletion.fanGoal(15.0), 0.0)
        assertEquals(22.9, PersonCompletion.fanGoal(35.0), 0.05)
        assertEquals(34.6, PersonCompletion.fanGoal(80.0), 0.05)
    }

    @Test
    fun `roles weigh by cast order and episodes`() {
        val role = PersonCompletion.Role
        assertEquals(PersonCompletion.Role.LEAD, role.movie(0))
        assertEquals(PersonCompletion.Role.LEAD, role.movie(2))
        assertEquals(PersonCompletion.Role.SUPPORTING, role.movie(3))
        assertEquals(PersonCompletion.Role.SUPPORTING, role.movie(8))
        assertEquals(PersonCompletion.Role.MINOR, role.movie(9))
        assertEquals(PersonCompletion.Role.LEAD, role.movie(null))
        assertEquals(PersonCompletion.Role.LEAD, role.series(156))
        assertEquals(PersonCompletion.Role.LEAD, role.series(8))
        assertEquals(PersonCompletion.Role.SUPPORTING, role.series(5))
        assertEquals(PersonCompletion.Role.MINOR, role.series(2))
    }

    @Test
    fun `cameos alone don't make a Fan`() {
        // Four leads and twenty cameos (20th in the cast); the user watched every cameo.
        val leads = (1..4).map { movie(it, "Lead $it", order = 0) }
        val cameos = (5..24).map { movie(it, "Cameo $it", order = 20) }

        val completion = make(credits(movies = leads + cameos), watched(movies = (5..24).toList()))!!

        // 5 of 9 points: over half the goal, but none of it from a real part.
        assertEquals(5.0, completion.points, 0.001)
        assertEquals(9.0, completion.fanGoal, 0.001)
        assertEquals(PersonCompletion.Level.CURIOUS, completion.level)
        assertEquals(3, completion.titlesToNextLevel)
        assertEquals(
            listOf("Lead 1", "Lead 2", "Lead 3", "Lead 4"),
            completion.toComplete.map { it.credit.title }
        )
    }

    @Test
    fun `a series marked watched as a whole is complete`() {
        val detail = credits(series = listOf(series(10, "Arrow", episodes = 156)))

        val completion = make(detail, watched(wholeSeries = setOf(10)))!!

        assertTrue(completion.isComplete)
        assertEquals(PersonCompletion.Level.CURIOUS, completion.level) // one lead isn't enough for Fan
        assertNull(completion.titlesToNextLevel)
    }

    @Test
    fun `a series marked watched leaves to complete even when TMDB's credits don't add up`() {
        // Vixen: TMDB credits 12 episodes, lists both seasons, and also credits 2x04 alone,
        // so only season 1 and 2x04 can be matched (7 of 12).
        val detail = credits(
            movies = listOf(movie(1, "Brooklyn"), movie(2, "Calamity Jane"), movie(3, "Queen of the Ring")),
            series = listOf(series(11, "Vixen", episodes = 12, character = "Felicity Smoak (voice)"))
        )
        val appearances = mapOf(11 to PersonEpisodeAppearances(episodes = setOf(2 to 4), seasons = setOf(1, 2)))
        val allEpisodes = mapOf(11 to seasonEpisodes(1..2, 1..6))

        val played = make(detail, watched(movies = listOf(2, 3), episodes = allEpisodes), appearances)!!
        assertEquals(7.0 / 12.0, played.entries[3].progress, 0.001)

        // "Mark as watched" also marks the series itself.
        val marked = make(
            detail,
            watched(movies = listOf(2, 3), episodes = allEpisodes, wholeSeries = setOf(11)),
            appearances
        )!!
        assertEquals(1.0, marked.entries[3].progress, 0.0)
        assertEquals(listOf("Brooklyn"), marked.toComplete.map { it.credit.title })
    }

    @Test
    fun `an ambiguous season counts whole only when all of it is watched`() {
        // Vixen again, played episode by episode, now knowing season 2 has 6 episodes.
        val detail = credits(
            movies = listOf(movie(1, "Brooklyn")),
            series = listOf(series(11, "Vixen", episodes = 12, character = "Felicity Smoak (voice)"))
        )
        val appearances = PersonEpisodeAppearances(
            episodes = setOf(2 to 4),
            seasons = setOf(1, 2),
            seasonSizes = mapOf(2 to 6)
        )
        assertEquals(setOf(2), appearances.ambiguousSeasons)
        val allEpisodes = seasonEpisodes(1..2, 1..6)

        val all = make(detail, watched(episodes = mapOf(11 to allEpisodes)), mapOf(11 to appearances))!!
        assertEquals(1.0, all.entries[1].progress, 0.0)

        // Season 2 without 2x06: only 2x04 of it is known to be hers.
        val most = allEpisodes - (2 to 6)
        val partial = make(detail, watched(episodes = mapOf(11 to most)), mapOf(11 to appearances))!!
        assertEquals(7.0 / 12.0, partial.entries[1].progress, 0.001)
    }

    @Test
    fun `specials don't count`() {
        // Credited in 4 episodes, one of them a special; and in one series only in a special.
        val detail = credits(
            movies = listOf(movie(1, "Brooklyn")),
            series = listOf(series(11, "Show", episodes = 4), series(12, "Reunion", episodes = 1))
        )
        val appearances = mapOf(
            11 to PersonEpisodeAppearances(episodes = setOf(1 to 1, 1 to 2, 1 to 3, 0 to 1)),
            12 to PersonEpisodeAppearances(episodes = setOf(0 to 5))
        )
        val watched = watched(episodes = mapOf(11 to setOf(1 to 1, 1 to 2, 1 to 3), 12 to setOf(0 to 5)))

        val completion = make(detail, watched, appearances)!!
        assertEquals(listOf("Brooklyn", "Show"), completion.entries.map { it.credit.title })
        assertEquals(1.0, completion.entries[1].progress, 0.0)

        // The special alone doesn't move it.
        val onlySpecial = make(detail, watched(episodes = mapOf(11 to setOf(0 to 1))), appearances)!!
        assertEquals(0.0, onlySpecial.entries[1].progress, 0.0)
        assertEquals(3, onlySpecial.entries[1].remainingEpisodes)
    }

    @Test
    fun `to complete shows once most titles are watched`() {
        val detail = credits(
            movies = listOf(movie(1, "Brooklyn"), movie(2, "Calamity Jane"), movie(3, "Queen of the Ring")),
            series = listOf(
                series(10, "Arrow", episodes = 4, character = "Felicity Smoak"),
                series(11, "Vixen", episodes = 12, character = "Felicity Smoak (voice)")
            )
        )
        // 2.25 of 5: a Curious, no list yet.
        val curious = make(detail, watched(movies = listOf(2, 3), episodes = mapOf(10 to setOf(1 to 1))))!!
        assertEquals(PersonCompletion.Level.CURIOUS, curious.level)
        assertFalse(curious.showsToComplete)

        // 3.75 of 5 titles = 75%: the list shows, though a short career is only a Fan.
        val fan = make(
            detail,
            watched(
                movies = listOf(2, 3),
                episodes = mapOf(
                    10 to setOf(1 to 1, 1 to 2, 1 to 3),
                    11 to seasonEpisodes(1..1, 1..12)
                )
            )
        )!!
        assertEquals(PersonCompletion.Level.FAN, fan.level)
        assertTrue(fan.showsToComplete)
        // Brooklyn's lead before Arrow's recurring role, Arrow partly watched.
        assertEquals(listOf("Brooklyn", "Arrow"), fan.toComplete.map { it.credit.title })
        assertEquals(listOf(0.0, 0.75), fan.toComplete.map { it.progress })
        assertEquals(0.75, fan.progressOf(10, PersonCreditMediaType.TV)!!, 0.0)
        assertEquals(1, fan.toComplete[1].remainingEpisodes)

        // Nothing left: no list.
        val done = make(
            detail,
            watched(movies = listOf(1, 2, 3), wholeSeries = setOf(10, 11))
        )!!
        assertTrue(done.isComplete)
        assertFalse(done.showsToComplete)
    }

    @Test
    fun `an unwatched series counts all of the person's episodes as left`() {
        val detail = credits(series = listOf(series(11, "Vixen", episodes = 12)))

        val entry = make(detail)!!.entries.single()

        assertEquals(12, entry.remainingEpisodes)
        assertEquals(0, entry.watchedEpisodes)
        assertNotNull(entry.role)
    }
}
