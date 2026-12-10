package com.nuvio.tv.core.tmdb

import com.nuvio.tv.data.remote.api.TmdbApi
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Fixtures are TMDB responses recorded for Emily Bett Rickards (person 1224027): Felicity Smoak
 * in Arrow (recurring in season 1, a regular in 2–8), The Flash (guest episodes) and Vixen (a
 * regular's seasons 1–2 plus episode 2x04 credited alone).
 */
class TmdbPersonAppearancesServiceTest {

    private lateinit var server: MockWebServer
    private val requests = CopyOnWriteArrayList<String>()
    private val overrides = mutableMapOf<String, String>()

    @Before
    fun setUp() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.requestUrl?.encodedPath.orEmpty()
                requests += path
                val body = overrides[path] ?: FIXTURES[path]?.let(::fixture)
                return if (body == null) {
                    MockResponse().setResponseCode(404).setBody("{}")
                } else {
                    MockResponse().setBody(body)
                }
            }
        }
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun service(): TmdbPersonAppearancesService {
        val api = Retrofit.Builder()
            .baseUrl(server.url("/3/"))
            .addConverterFactory(
                MoshiConverterFactory.create(Moshi.Builder().add(KotlinJsonAdapterFactory()).build())
            )
            .build()
            .create(TmdbApi::class.java)
        return TmdbPersonAppearancesService(api, TmdbService(api))
    }

    private fun fixture(name: String): String =
        requireNotNull(javaClass.classLoader?.getResource("tmdb/person-appearances/$name")) {
            "Missing fixture $name"
        }.readText()

    private fun requestsTo(path: String) = requests.count { it == path }

    // ── credits ──

    @Test
    fun `credits splits acting roles into movies and series with role info`() = runTest {
        val credits = service().credits(PERSON_ID)

        assertNotNull(credits)
        credits!!
        assertEquals(PERSON_ID, credits.personId)
        assertEquals(15, credits.movies.size)
        assertEquals(7, credits.series.size)

        val arrow = credits.series.single { it.tmdbId == ARROW }
        assertEquals(PersonCreditMediaType.TV, arrow.mediaType)
        assertEquals("Arrow", arrow.title)
        assertEquals("Felicity Smoak", arrow.character)
        assertEquals(156, arrow.episodeCount)
        assertEquals(listOf("5256ce3b19c2956ff6082a5d"), arrow.creditIds)
        assertEquals("2012-10-10", arrow.releaseDate)
        assertEquals(listOf(80, 18, 10759), arrow.genreIds)
        assertNull(arrow.castOrder)

        val brooklyn = credits.movies.single { it.tmdbId == 167073 }
        assertEquals(PersonCreditMediaType.MOVIE, brooklyn.mediaType)
        assertEquals("Brooklyn", brooklyn.title)
        assertEquals("Patty McGuire", brooklyn.character)
        assertEquals(22, brooklyn.castOrder)
        assertNull(brooklyn.episodeCount)
        assertEquals("2015-10-20", brooklyn.releaseDate)
    }

    @Test
    fun `credits keeps talk show and self appearances for callers to filter`() = runTest {
        val credits = service().credits(PERSON_ID)!!

        val whoseLine = credits.series.single { it.tmdbId == 64978 }
        assertEquals("Self", whoseLine.character)
        assertEquals(listOf(10764, 35), whoseLine.genreIds)
    }

    @Test
    fun `credits lists newest first with undated credits last`() = runTest {
        val credits = service().credits(PERSON_ID)!!

        assertEquals(1144932, credits.movies.first().tmdbId) // Queen of the Ring, 2025-03-07
        assertEquals(105768, credits.movies.last().tmdbId) // Flicka: Country Pride, 2012-05-01
        assertEquals(
            listOf(62643, 62688, 62125, 60735, 72895, 64978, 1412),
            credits.series.map { it.tmdbId }
        )
    }

    @Test
    fun `credits are cached per person`() = runTest {
        val service = service()

        service.credits(PERSON_ID)
        service.credits(PERSON_ID)

        assertEquals(1, requestsTo("/3/person/$PERSON_ID/combined_credits"))
    }

    @Test
    fun `credits merges several roles in the same series`() = runTest {
        overrides["/3/person/7/combined_credits"] = """
            {"id": 7, "cast": [
              {"id": 100, "media_type": "tv", "name": "Show", "character": "Young Ann", "episode_count": 2,
               "credit_id": "a", "first_air_date": "2010-01-01", "genre_ids": [18]},
              {"id": 100, "media_type": "tv", "name": "Show", "character": "Ann", "episode_count": 5,
               "credit_id": "b", "first_air_date": "2010-01-01", "genre_ids": [18]},
              {"id": 200, "media_type": "movie", "title": "Film", "character": "Bea", "order": 4,
               "credit_id": "c", "release_date": "2011-01-01"},
              {"id": 200, "media_type": "movie", "title": "Film", "character": "Bea (voice)", "order": 1,
               "credit_id": "d", "release_date": "2011-01-01"}
            ], "crew": []}
        """.trimIndent()

        val credits = service().credits(7)!!

        val show = credits.series.single()
        assertEquals(7, show.episodeCount)
        assertEquals(listOf("a", "b"), show.creditIds)
        assertEquals("Young Ann", show.character)
        val film = credits.movies.single()
        assertEquals(1, film.castOrder)
        assertEquals(listOf("c", "d"), film.creditIds)
    }

    @Test
    fun `credits is null when TMDB fails`() = runTest {
        assertNull(service().credits(404))
    }

    // ── appearances ──

    private suspend fun seriesCredit(service: TmdbPersonAppearancesService, tmdbId: Int) =
        service.credits(PERSON_ID)!!.series.single { it.tmdbId == tmdbId }

    @Test
    fun `appearances lists a regular's seasons and the episodes credited alone`() = runTest {
        val service = service()

        val vixen = service.appearances(seriesCredit(service, VIXEN))

        assertNotNull(vixen)
        vixen!!
        assertEquals(setOf(2 to 4), vixen.episodes)
        assertEquals(setOf(1, 2), vixen.seasons)
        assertEquals(setOf(1), vixen.regularSeasons)
        assertEquals(setOf(2), vixen.ambiguousSeasons)
        assertEquals(mapOf(2 to 6), vixen.seasonSizes)
    }

    @Test
    fun `appearances sizes only ambiguous seasons and never specials`() = runTest {
        val service = service()

        val arrow = service.appearances(seriesCredit(service, ARROW))!!

        assertEquals(19, arrow.episodes.size)
        assertTrue(arrow.episodes.contains(8 to 10))
        assertEquals(setOf(1, 8), arrow.ambiguousSeasons)
        assertEquals(setOf(2, 3, 4, 5, 6, 7), arrow.regularSeasons)
        assertEquals(mapOf(1 to 23, 8 to 10), arrow.seasonSizes)
        assertFalse(arrow.onlySpecials)
        assertEquals(0, arrow.specialsCount)
    }

    @Test
    fun `appearances are cached so a revisit asks TMDB nothing`() = runTest {
        val service = service()
        val credit = seriesCredit(service, VIXEN)

        service.appearances(credit)
        service.appearances(credit)

        assertEquals(1, requestsTo("/3/credit/55db59de925141721d006997"))
        assertEquals(1, requestsTo("/3/tv/$VIXEN"))
    }

    @Test
    fun `appearances is null for a movie or a series TMDB can't say anything of`() = runTest {
        val service = service()
        val credits = service.credits(PERSON_ID)!!

        assertNull(service.appearances(credits.movies.first()))
        // Supergirl's credit isn't recorded: TMDB answers 404.
        assertNull(service.appearances(credits.series.single { it.tmdbId == 62688 }))
    }

    @Test
    fun `appearances merges the person's roles in one series`() = runTest {
        overrides["/3/credit/role-a"] = """
            {"id": "role-a", "media": {"id": 100, "episodes": [{"season_number": 1, "episode_number": 2}], "seasons": [{"season_number": 1}]}}
        """.trimIndent()
        overrides["/3/credit/role-b"] = """
            {"id": "role-b", "media": {"id": 100, "episodes": [{"season_number": 0, "episode_number": 1}], "seasons": [{"season_number": 3}]}}
        """.trimIndent()
        overrides["/3/tv/100"] = """{"id": 100, "seasons": [{"season_number": 0, "episode_count": 4}, {"season_number": 1, "episode_count": 10}, {"season_number": 3, "episode_count": 8}]}"""
        val service = service()
        val show = seriesCredit(service, VIXEN).copy(tmdbId = 100, creditIds = listOf("role-a", "missing", "role-b"))

        val merged = service.appearances(show)!!

        assertEquals(setOf(1 to 2, 0 to 1), merged.episodes)
        assertEquals(setOf(1, 3), merged.seasons)
        assertEquals(1, merged.specialsCount)
        assertEquals(mapOf(1 to 10), merged.seasonSizes)
    }

    @Test
    fun `appearances for several series come back by series id`() = runTest {
        val service = service()
        val credits = service.credits(PERSON_ID)!!

        val bySeries = service.appearances(credits.series.filter { it.tmdbId in setOf(ARROW, VIXEN, FLASH, 62688) })

        assertEquals(setOf(ARROW, VIXEN, FLASH), bySeries.keys)
        assertEquals(8, bySeries.getValue(FLASH).episodes.size)
    }

    // ── season sizes ──

    @Test
    fun `seasonSizes counts episodes per season leaving specials out`() = runTest {
        val sizes = service().seasonSizes(ARROW)

        assertEquals(
            mapOf(1 to 23, 2 to 23, 3 to 23, 4 to 23, 5 to 23, 6 to 23, 7 to 22, 8 to 10),
            sizes
        )
    }

    // ── TMDB ids of watched titles ──

    private fun series(contentId: String, title: String?) =
        WatchedTitleRef(contentId, PersonCreditMediaType.TV, title)

    @Test
    fun `resolveTmdbIds reads tmdb ids straight from the content id`() = runTest {
        val service = service()
        val credits = service.credits(PERSON_ID)!!

        val ids = service.resolveTmdbIds(listOf(series("tmdb:1412", "Arrow")), credits)

        assertEquals(mapOf("tmdb:1412" to ARROW), ids)
        assertEquals(0, requests.count { it.startsWith("/3/find/") })
    }

    @Test
    fun `resolveTmdbIds takes an IMDb id's TMDB sibling from the history's id map`() = runTest {
        val service = service()
        val credits = service.credits(PERSON_ID)!!

        val ids = service.resolveTmdbIds(
            listOf(series("tt2193021", "Arrow")),
            credits,
            idSiblings = mapOf("tt2193021" to setOf("trakt:1390", "tmdb:1412"))
        )

        assertEquals(mapOf("tt2193021" to ARROW), ids)
        assertEquals(0, requests.count { it.startsWith("/3/find/") })
    }

    @Test
    fun `resolveTmdbIds asks TMDB only for IMDb titles named like one of the person's credits`() = runTest {
        val service = service()
        val credits = service.credits(PERSON_ID)!!

        val ids = service.resolveTmdbIds(
            listOf(
                series("tt2193021", "ARROW"),
                series("tt0903747", "Breaking Bad"),
                WatchedTitleRef("tt0111161", PersonCreditMediaType.MOVIE, "Arrow")
            ),
            credits
        )

        assertEquals(mapOf("tt2193021" to ARROW), ids)
        assertEquals(listOf("/3/find/tt2193021"), requests.filter { it.startsWith("/3/find/") })
    }

    companion object {
        const val PERSON_ID = 1224027
        const val ARROW = 1412
        const val VIXEN = 62125
        const val FLASH = 60735

        val FIXTURES = mapOf(
            "/3/person/1224027/combined_credits" to "person_1224027_combined_credits.json",
            "/3/credit/5256ce3b19c2956ff6082a5d" to "credit_arrow.json",
            "/3/credit/55db59de925141721d006997" to "credit_vixen.json",
            "/3/credit/54875f3ec3a368298300025a" to "credit_flash.json",
            "/3/tv/1412" to "tv_1412_arrow.json",
            "/3/tv/62125" to "tv_62125_vixen.json",
            "/3/tv/60735" to "tv_60735_flash.json",
            "/3/find/tt2193021" to "find_tt2193021_arrow.json"
        )
    }
}
