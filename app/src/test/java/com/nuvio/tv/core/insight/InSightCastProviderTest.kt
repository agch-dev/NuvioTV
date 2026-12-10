package com.nuvio.tv.core.insight

import com.nuvio.tv.core.tmdb.TmdbService
import com.nuvio.tv.data.remote.api.TmdbAggregateCastMember
import com.nuvio.tv.data.remote.api.TmdbAggregateCreditsResponse
import com.nuvio.tv.data.remote.api.TmdbAggregateRole
import com.nuvio.tv.data.remote.api.TmdbApi
import com.nuvio.tv.data.remote.api.TmdbEpisodeCreditsResponse
import com.nuvio.tv.data.remote.api.TmdbMovieSearchResponse
import com.nuvio.tv.data.remote.api.TmdbMovieSearchResult
import com.nuvio.tv.data.remote.api.TmdbTvSearchResponse
import com.nuvio.tv.data.remote.api.TmdbTvSearchResult
import com.nuvio.tv.data.remote.api.TmdbCastMember
import com.nuvio.tv.data.remote.api.TmdbCreditsResponse
import com.nuvio.tv.data.remote.api.TmdbFindResponse
import com.nuvio.tv.data.remote.api.TmdbFindResult
import com.nuvio.tv.data.remote.api.TmdbImage
import com.nuvio.tv.data.remote.api.TmdbPersonImagesResponse
import com.nuvio.tv.domain.model.ContentType
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import retrofit2.Response

class InSightCastProviderTest {

    private val api = mockk<TmdbApi>()
    private val provider = InSightCastProvider(api, TmdbService(api))

    @Test
    fun `movie cast comes from the movie credits of the title found by its IMDb id`() = runTest {
        coEvery { api.findByExternalId("tt0133093", any(), any()) } returns Response.success(
            TmdbFindResponse(movieResults = listOf(TmdbFindResult(id = 603)))
        )
        coEvery { api.getMovieCredits(603, any(), any()) } returns Response.success(
            TmdbCreditsResponse(
                cast = listOf(
                    TmdbCastMember(id = 6384, name = "Keanu Reeves", character = "Neo", profilePath = "/keanu.jpg"),
                    TmdbCastMember(id = 530, name = "Carrie-Anne Moss", character = "Trinity", profilePath = null)
                )
            )
        )
        coEvery { api.getPersonImages(any(), any()) } returns Response.success(TmdbPersonImagesResponse())

        val cast = provider.fetchCast(PlayingTitle(contentId = "tt0133093", type = ContentType.MOVIE, title = "The Matrix"))

        assertEquals(
            listOf(
                CastCandidate(6384, "Keanu Reeves", "Neo", listOf("https://image.tmdb.org/t/p/w342/keanu.jpg")),
                CastCandidate(530, "Carrie-Anne Moss", "Trinity", emptyList())
            ),
            cast
        )
    }

    @Test
    fun `the top 10 billed people get up to 4 extra portraits each`() = runTest {
        coEvery { api.getMovieCredits(603, any(), any()) } returns Response.success(
            TmdbCreditsResponse(
                cast = (1..11).map { TmdbCastMember(id = it, name = "Actor $it", profilePath = "/p$it.jpg") }
            )
        )
        coEvery { api.getPersonImages(any(), any()) } answers {
            val id = firstArg<Int>()
            Response.success(
                TmdbPersonImagesResponse(
                    profiles = listOf("/p$id.jpg", "/a$id.jpg", "/b$id.jpg", "/c$id.jpg", "/d$id.jpg", "/e$id.jpg")
                        .map { TmdbImage(filePath = it) }
                )
            )
        }

        val cast = provider.withExtraPortraits(
            provider.fetchCast(PlayingTitle(contentId = "tmdb:603", type = ContentType.MOVIE, title = "The Matrix"))
        )

        assertEquals(
            listOf("/p1.jpg", "/a1.jpg", "/b1.jpg", "/c1.jpg", "/d1.jpg").map { "https://image.tmdb.org/t/p/w342$it" },
            cast.first().portraitUrls
        )
        assertEquals(5, cast[9].portraitUrls.size)
        assertEquals(listOf("https://image.tmdb.org/t/p/w342/p11.jpg"), cast[10].portraitUrls)
    }

    @Test
    fun `series cast is only the episode's regulars and guest stars when TMDB credits the episode`() = runTest {
        coEvery { api.findByExternalId("tt2741602", any(), any()) } returns Response.success(
            TmdbFindResponse(tvResults = listOf(TmdbFindResult(id = 46952)))
        )
        coEvery { api.getTvEpisodeCredits(46952, 2, 5, any(), any()) } returns Response.success(
            TmdbEpisodeCreditsResponse(
                cast = listOf(TmdbCastMember(id = 1, name = "James Spader", character = "Red", profilePath = "/spader.jpg")),
                guestStars = listOf(TmdbCastMember(id = 9, name = "Guest", character = "Villain", profilePath = "/guest.jpg"))
            )
        )
        coEvery { api.getPersonImages(any(), any()) } returns Response.success(TmdbPersonImagesResponse())

        val cast = provider.fetchCast(
            PlayingTitle(contentId = "tt2741602:2:5", type = ContentType.SERIES, title = "The Blacklist", season = 2, episode = 5)
        )

        assertEquals(
            listOf(
                CastCandidate(1, "James Spader", "Red", listOf("https://image.tmdb.org/t/p/w342/spader.jpg")),
                CastCandidate(9, "Guest", "Villain", listOf("https://image.tmdb.org/t/p/w342/guest.jpg"))
            ),
            cast
        )
        coVerify(exactly = 0) { api.getTvAggregateCredits(any(), any(), any()) }
    }

    @Test
    fun `series cast falls back to the aggregate credits when the episode has none or they fail`() = runTest {
        coEvery { api.getTvEpisodeCredits(46952, 2, 5, any(), any()) } returns Response.success(
            TmdbEpisodeCreditsResponse(cast = emptyList(), guestStars = listOf(TmdbCastMember(id = null, name = "No id")))
        )
        coEvery { api.getTvEpisodeCredits(46952, 2, 6, any(), any()) } throws RuntimeException("TMDB down")
        coEvery { api.getTvAggregateCredits(46952, any(), any()) } returns Response.success(
            TmdbAggregateCreditsResponse(
                cast = listOf(
                    TmdbAggregateCastMember(id = 2, name = "Ryan Eggold", roles = listOf(TmdbAggregateRole(character = "Tom")), profilePath = "/eggold.jpg")
                )
            )
        )
        coEvery { api.getPersonImages(any(), any()) } returns Response.success(TmdbPersonImagesResponse())

        val expected = listOf(CastCandidate(2, "Ryan Eggold", "Tom", listOf("https://image.tmdb.org/t/p/w342/eggold.jpg")))
        assertEquals(expected, provider.fetchCast(PlayingTitle("tmdb:46952", ContentType.SERIES, season = 2, episode = 5)))
        assertEquals(expected, provider.fetchCast(PlayingTitle("tmdb:46952", ContentType.SERIES, season = 2, episode = 6)))
    }

    @Test
    fun `series cast falls back to the series credits when the aggregate credits are empty or fail`() = runTest {
        coEvery { api.getTvEpisodeCredits(46952, 2, 5, any(), any()) } returns Response.success(TmdbEpisodeCreditsResponse())
        coEvery { api.getTvAggregateCredits(46952, any(), any()) } returns Response.success(
            TmdbAggregateCreditsResponse(cast = listOf(TmdbAggregateCastMember(id = 0, name = "Bad id")))
        )
        coEvery { api.getTvAggregateCredits(1399, any(), any()) } throws RuntimeException("TMDB down")
        coEvery { api.getTvCredits(any(), any(), any()) } returns Response.success(
            TmdbCreditsResponse(
                cast = listOf(
                    TmdbCastMember(id = 3, name = "Megan Boone", character = "Liz", profilePath = "/boone.jpg"),
                    TmdbCastMember(id = 4, name = " ")
                )
            )
        )
        coEvery { api.getPersonImages(any(), any()) } returns Response.success(TmdbPersonImagesResponse())

        val expected = listOf(CastCandidate(3, "Megan Boone", "Liz", listOf("https://image.tmdb.org/t/p/w342/boone.jpg")))
        assertEquals(expected, provider.fetchCast(PlayingTitle("tmdb:46952", ContentType.SERIES, season = 2, episode = 5)))
        assertEquals(expected, provider.fetchCast(PlayingTitle("tmdb:1399", ContentType.SERIES)))
    }

    @Test
    fun `a title TMDB can't resolve by id is searched by its name`() = runTest {
        coEvery { api.searchTv(any(), "Frieren") } returns Response.success(
            TmdbTvSearchResponse(results = listOf(TmdbTvSearchResult(id = 209867)))
        )
        coEvery { api.searchMovie(any(), "Perfect Blue") } returns Response.success(
            TmdbMovieSearchResponse(results = listOf(TmdbMovieSearchResult(id = 10494)))
        )
        coEvery { api.getTvAggregateCredits(209867, any(), any()) } returns Response.success(
            TmdbAggregateCreditsResponse(cast = listOf(TmdbAggregateCastMember(id = 5, name = "Atsumi Tanezaki")))
        )
        coEvery { api.getMovieCredits(10494, any(), any()) } returns Response.success(
            TmdbCreditsResponse(cast = listOf(TmdbCastMember(id = 6, name = "Junko Iwao")))
        )
        coEvery { api.getPersonImages(any(), any()) } returns Response.success(TmdbPersonImagesResponse())

        val series = provider.fetchCast(PlayingTitle(contentId = "kitsu:46474", type = ContentType.SERIES, title = " Frieren "))
        val movie = provider.fetchCast(PlayingTitle(contentId = "mal:437", type = ContentType.MOVIE, title = "Perfect Blue"))

        assertEquals(listOf("Atsumi Tanezaki"), series.map { it.name })
        assertEquals(listOf("Junko Iwao"), movie.map { it.name })
    }

    @Test
    fun `cast and guest stars are each in billing order, regulars first`() = runTest {
        coEvery { api.getTvEpisodeCredits(46952, 2, 5, any(), any()) } returns Response.success(
            TmdbEpisodeCreditsResponse(
                cast = listOf(
                    TmdbCastMember(id = 3, name = "Third", order = 2),
                    TmdbCastMember(id = 9, name = "Unordered"),
                    TmdbCastMember(id = 1, name = "Lead", order = 0),
                ),
                guestStars = listOf(
                    TmdbCastMember(id = 7, name = "Late guest", order = 5),
                    TmdbCastMember(id = 6, name = "Early guest", order = 1),
                ),
            )
        )

        val cast = provider.fetchCast(PlayingTitle("tmdb:46952", ContentType.SERIES, season = 2, episode = 5))

        assertEquals(listOf("Lead", "Third", "Unordered", "Early guest", "Late guest"), cast.map { it.name })
    }

    @Test
    fun `credits are asked in the given language`() = runTest {
        coEvery { api.getMovieCredits(603, any(), "pt-BR") } returns Response.success(
            TmdbCreditsResponse(cast = listOf(TmdbCastMember(id = 6384, name = "Keanu Reeves", character = "Neo")))
        )

        val cast = provider.fetchCast(PlayingTitle("tmdb:603", ContentType.MOVIE), language = "pt_br")

        assertEquals(listOf("Neo"), cast.map { it.character })
    }

    @Test
    fun `there is no title to look up without an id, or for cloud files`() {
        assertEquals(null, PlayingTitle.of(contentId = " ", contentType = "movie"))
        assertEquals(null, PlayingTitle.of(contentId = "tt1", contentType = null))
        assertEquals(null, PlayingTitle.of(contentId = "cloud:abc", contentType = "cloud"))
        assertEquals(true, PlayingTitle.of(contentId = "tt1", contentType = "tv")?.isSeries)
        assertEquals(true, PlayingTitle.of(contentId = "tt1", contentType = "Series")?.isSeries)
        assertEquals(false, PlayingTitle.of(contentId = "tt1", contentType = "movie")?.isSeries)
    }

    @Test
    fun `an unknown title has no cast`() = runTest {
        coEvery { api.searchMovie(any(), any()) } returns Response.success(TmdbMovieSearchResponse(results = emptyList()))

        assertEquals(emptyList<CastCandidate>(), provider.fetchCast(PlayingTitle("mal:1", ContentType.MOVIE, title = "Nothing")))
        assertEquals(emptyList<CastCandidate>(), provider.fetchCast(PlayingTitle("mal:1", ContentType.MOVIE, title = null)))
    }
}
