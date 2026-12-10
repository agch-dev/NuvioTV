package com.nuvio.tv.ui.screens.player

import com.nuvio.tv.core.insight.CastCandidate
import com.nuvio.tv.domain.model.MetaCastMember
import org.junit.Assert.assertEquals
import org.junit.Test

class InSightCastTest {

    private val tmdbCast = listOf(
        CastCandidate(17419, "Bryan Cranston", "Walter White", listOf("https://img/bc.jpg", "https://img/bc2.jpg")),
        CastCandidate(11160, "Danny Trejo", "Tortuga", emptyList())
    )

    @Test
    fun `the TMDB cast is shown with its profile portrait and characters`() {
        val cast = InSightCast.pick(
            tmdbCast = tmdbCast,
            addonCast = listOf(MetaCastMember(name = "Someone else"))
        )

        assertEquals(
            listOf(
                MetaCastMember("Bryan Cranston", "Walter White", "https://img/bc.jpg", 17419),
                MetaCastMember("Danny Trejo", "Tortuga", null, 11160),
            ),
            cast
        )
    }

    @Test
    fun `without TMDB the addon cast is shown, leaving out directors, writers and creators`() {
        val cast = InSightCast.pick(
            tmdbCast = emptyList(),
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

    @Test
    fun `episodes without TMDB cast do not fall back to series addon cast`() {
        val cast = InSightCast.pick(
            tmdbCast = emptyList(),
            addonCast = listOf(MetaCastMember(name = "Bryan Cranston", character = "Walter White")),
            allowAddonFallback = false,
        )

        assertEquals(emptyList<MetaCastMember>(), cast)
    }
}
