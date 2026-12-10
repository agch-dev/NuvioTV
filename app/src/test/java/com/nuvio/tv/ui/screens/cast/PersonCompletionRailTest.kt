package com.nuvio.tv.ui.screens.cast

import com.nuvio.tv.core.tmdb.PersonActingCredit
import com.nuvio.tv.core.tmdb.PersonCompletion
import com.nuvio.tv.core.tmdb.PersonCreditMediaType
import com.nuvio.tv.core.tmdb.PersonCredits
import com.nuvio.tv.domain.model.ContentType
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.domain.model.PosterShape
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class PersonCompletionRailTest {

    private val today = LocalDate.of(2025, 12, 6)

    private fun movie(id: Int, title: String) = PersonActingCredit(
        tmdbId = id,
        mediaType = PersonCreditMediaType.MOVIE,
        title = title,
        originalTitle = null,
        character = "Role $id",
        releaseDate = "2020-01-01",
        genreIds = listOf(18),
        castOrder = 0,
        episodeCount = null,
        creditIds = emptyList(),
        posterUrl = "https://tmdb.example/$id.jpg",
        backdropUrl = null,
        voteAverage = null,
        popularity = null
    )

    @Test
    fun `hides to complete rail before superfan or three quarters watched`() {
        val credits = PersonCredits(1, movies = (1..4).map { movie(it, "Movie $it") }, series = emptyList())
        val completion = PersonCompletion.make(
            credits,
            PersonCompletion.WatchedTitles(movies = setOf(1, 2)),
            today = today
        )!!

        assertTrue(buildToCompleteCards(completion, emptyList()).isEmpty())
    }

    @Test
    fun `builds to complete cards reusing custom posters from page credits`() {
        val credits = PersonCredits(1, movies = (1..4).map { movie(it, "Movie $it") }, series = emptyList())
        val completion = PersonCompletion.make(
            credits,
            PersonCompletion.WatchedTitles(movies = setOf(1, 2, 3)),
            today = today
        )!!
        val customCard = MetaPreview(
            id = "tmdb:4",
            type = ContentType.MOVIE,
            name = "Movie 4",
            poster = "https://custom.poster/4.jpg",
            posterShape = PosterShape.POSTER,
            background = null,
            logo = null,
            description = null,
            releaseInfo = "2020",
            imdbRating = null,
            genres = emptyList()
        )

        val cards = buildToCompleteCards(completion, listOf(customCard))

        assertEquals(1, cards.size)
        assertEquals("tmdb:4", cards.single().item.id)
        assertEquals("https://custom.poster/4.jpg", cards.single().item.poster)
    }

    @Test
    fun `hides to complete rail when everything is watched`() {
        val credits = PersonCredits(1, movies = (1..4).map { movie(it, "Movie $it") }, series = emptyList())
        val completion = PersonCompletion.make(
            credits,
            PersonCompletion.WatchedTitles(movies = setOf(1, 2, 3, 4)),
            today = today
        )!!

        assertTrue(buildToCompleteCards(completion, emptyList()).isEmpty())
    }
}
