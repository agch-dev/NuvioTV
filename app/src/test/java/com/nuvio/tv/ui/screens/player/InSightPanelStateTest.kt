package com.nuvio.tv.ui.screens.player

import com.nuvio.tv.domain.model.MetaCastMember
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InSightPanelStateTest {

    private val cast = listOf(MetaCastMember(name = "Bryan Cranston", character = "Walter White", tmdbId = 17419))

    @Test
    fun `In this scene is hidden while nobody is recognized`() {
        val state = InSightPanelState(cast = cast)

        assertFalse(state.showsInThisScene)
    }

    @Test
    fun `In this scene shows once someone is recognized`() {
        val state = InSightPanelState(cast = cast, inThisScene = cast)

        assertTrue(state.showsInThisScene)
    }
}
