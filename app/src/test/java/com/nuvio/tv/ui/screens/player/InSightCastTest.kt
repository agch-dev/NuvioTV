package com.nuvio.tv.ui.screens.player

import com.nuvio.tv.domain.model.MetaCastMember
import org.junit.Assert.assertEquals
import org.junit.Test

class InSightCastTest {

    private val episodeCast = listOf(
        MetaCastMember(name = "Bryan Cranston", character = "Walter White", tmdbId = 17419),
        MetaCastMember(name = "Danny Trejo", character = "Tortuga", tmdbId = 11160)
    )
    private val titleCast = listOf(
        MetaCastMember(name = "Bryan Cranston", character = "Walter White", tmdbId = 17419),
        MetaCastMember(name = "Aaron Paul", character = "Jesse Pinkman", tmdbId = 84497)
    )

    @Test
    fun `a series shows the cast of the episode being played`() {
        val cast = InSightCast.pick(
            isSeries = true,
            episodeCast = episodeCast,
            titleCast = titleCast,
            addonCast = emptyList()
        )

        assertEquals(listOf("Bryan Cranston", "Danny Trejo"), cast.map { it.name })
    }

    @Test
    fun `a movie shows the movie cast`() {
        val cast = InSightCast.pick(
            isSeries = false,
            episodeCast = episodeCast,
            titleCast = titleCast,
            addonCast = emptyList()
        )

        assertEquals(listOf("Bryan Cranston", "Aaron Paul"), cast.map { it.name })
    }

    @Test
    fun `a series episode without TMDB credits falls back to the series cast`() {
        val cast = InSightCast.pick(
            isSeries = true,
            episodeCast = emptyList(),
            titleCast = titleCast,
            addonCast = emptyList()
        )

        assertEquals(listOf("Bryan Cranston", "Aaron Paul"), cast.map { it.name })
    }

    @Test
    fun `without TMDB the addon cast is shown, leaving out directors, writers and creators`() {
        val cast = InSightCast.pick(
            isSeries = false,
            episodeCast = emptyList(),
            titleCast = emptyList(),
            addonCast = listOf(
                MetaCastMember(name = "Vince Gilligan", character = "Creator", tmdbId = 66633),
                MetaCastMember(name = "Bryan Cranston", character = "Walter White"),
                MetaCastMember(name = "Rian Johnson", character = "Director"),
                MetaCastMember(name = "Anna Gunn"),
                MetaCastMember(name = "Peter Gould", character = "Writer")
            )
        )

        assertEquals(listOf("Bryan Cranston", "Anna Gunn"), cast.map { it.name })
    }
}
