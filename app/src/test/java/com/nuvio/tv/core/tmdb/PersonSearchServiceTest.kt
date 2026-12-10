package com.nuvio.tv.core.tmdb

import com.nuvio.tv.data.remote.api.TmdbApi
import com.nuvio.tv.data.remote.api.TmdbPersonSearchResponse
import com.nuvio.tv.data.remote.api.TmdbPersonSearchResult
import com.squareup.moshi.Moshi
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import retrofit2.Response
import org.junit.Assert.assertNull
import org.junit.Test

/** Port of NuvioTVOS `PersonSearchServiceTests.swift`. */
class PersonSearchServiceTest {

    private val adapter = Moshi.Builder().build().adapter(TmdbPersonSearchResponse::class.java)

    private fun decode(json: String): TmdbPersonSearchResponse = adapter.fromJson(json)!!

    @Test
    fun `maps results to people with their known-for title`() {
        val payload = decode(
            """
            {"results": [
              {"id": 1253360, "name": "Pedro Pascal", "adult": false,
               "profile_path": "/abc.jpg", "known_for_department": "Acting",
               "known_for": [{"name": "The Last of Us"}, {"title": "Gladiator II"}]}
            ]}
            """
        )

        val people = PersonSearchService.people(payload)

        assertEquals(1, people.size)
        assertEquals("Pedro Pascal", people[0].name)
        assertEquals(1253360, people[0].tmdbId)
        assertEquals("The Last of Us", people[0].knownForTitle)
        assertEquals("https://image.tmdb.org/t/p/w342/abc.jpg", people[0].profileUrl)
    }

    @Test
    fun `namesakes without photo or work go last, adult and nameless results are dropped`() {
        val payload = decode(
            """
            {"results": [
              {"id": 1, "name": "Nobody Known", "known_for": []},
              {"id": 2, "name": "Adult Result", "adult": true, "profile_path": "/x.jpg"},
              {"id": 3, "name": "  ", "profile_path": "/y.jpg"},
              {"id": 4, "name": "Famous Director", "known_for_department": "Directing",
               "known_for": [{"title": "  "}]}
            ]}
            """
        )

        val people = PersonSearchService.people(payload)

        assertEquals(listOf(4, 1), people.map { it.tmdbId })
        assertNull(people[1].profileUrl)
        // No usable title: the department is left to describe them.
        assertNull(people[0].knownForTitle)
        assertEquals("Directing", people[0].knownForDepartment)
    }

    @Test
    fun `search asks TMDB once per query and language, trimmed and case-insensitive`() = runTest {
        val api = mockk<TmdbApi>()
        coEvery { api.searchPeople(any(), any(), any(), any()) } returns Response.success(
            TmdbPersonSearchResponse(
                results = listOf(TmdbPersonSearchResult(id = 7, name = "Pedro Pascal", profilePath = "/p.jpg"))
            )
        )
        val service = PersonSearchService(api, Dispatchers.Unconfined)

        val first = service.search("  Pedro ", "es-ES")
        val second = service.search("pedro", "es-ES")

        assertEquals(listOf(7), first.map { it.tmdbId })
        assertEquals(first, second)
        coVerify(exactly = 1) { api.searchPeople("Pedro", any(), "es-ES", false) }
    }

    @Test
    fun `a blank query or a failed request finds nobody`() = runTest {
        val api = mockk<TmdbApi>()
        coEvery { api.searchPeople(any(), any(), any(), any()) } returns
            Response.error(500, "".toResponseBody(null))
        val service = PersonSearchService(api, Dispatchers.Unconfined)

        assertTrue(service.search("   ", "en").isEmpty())
        assertTrue(service.search("pedro", "en").isEmpty())
        coVerify(exactly = 1) { api.searchPeople(any(), any(), any(), any()) }
    }
}
