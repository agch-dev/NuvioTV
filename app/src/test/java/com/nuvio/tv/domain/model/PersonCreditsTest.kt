package com.nuvio.tv.domain.model

import org.junit.Assert.assertEquals
import org.junit.Test

class PersonCreditsTest {

    private fun credit(name: String, type: ContentType, released: String?) = MetaPreview(
        id = "tmdb:$name",
        type = type,
        name = name,
        poster = null,
        posterShape = PosterShape.POSTER,
        background = null,
        logo = null,
        description = null,
        releaseInfo = released?.take(4),
        imdbRating = null,
        genres = emptyList(),
        released = released
    )

    @Test
    fun `merged movies and series interleave newest first by full date with undated last`() {
        val movies = listOf(
            credit("Movie Nov 2020", ContentType.MOVIE, "2020-11-20"),
            credit("Movie Feb 2020", ContentType.MOVIE, "2020-02-01"),
            credit("Movie Undated", ContentType.MOVIE, null)
        )
        val series = listOf(
            credit("Series Jun 2020", ContentType.SERIES, "2020-06-15"),
            credit("Series 2010", ContentType.SERIES, "2010-03-03")
        )

        val all = (movies + series).newestFirst()

        assertEquals(
            listOf("Movie Nov 2020", "Series Jun 2020", "Movie Feb 2020", "Series 2010", "Movie Undated"),
            all.map { it.name }
        )
    }
}
