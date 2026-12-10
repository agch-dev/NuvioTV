package com.nuvio.tv.ui.screens.player

import androidx.compose.runtime.Immutable
import com.nuvio.tv.domain.model.MetaCastMember

/**
 * What the InSight panel shows: the people Actor Recognition found in the current scene, and the
 * full cast of what's playing. Actor Recognition fills [inThisScene]; until it does, that section
 * stays hidden and the cast is all there is.
 */
@Immutable
data class InSightPanelState(
    val cast: List<MetaCastMember> = emptyList(),
    val inThisScene: List<MetaCastMember> = emptyList(),
    val isLoadingCast: Boolean = false
) {
    val showsInThisScene: Boolean get() = inThisScene.isNotEmpty()
}

/** Which cast InSight shows for what's playing. */
internal object InSightCast {

    /** The labels TMDB enrichment gives crew it mixes into a title's cast list. */
    private val CREW_LABELS = setOf("director", "writer", "creator")

    /**
     * A series shows the episode's cast, a movie its own. When TMDB has nothing for the episode the
     * series cast stands in, and without TMDB the addon's cast, minus the crew mixed into it.
     */
    fun pick(
        isSeries: Boolean,
        episodeCast: List<MetaCastMember>,
        titleCast: List<MetaCastMember>,
        addonCast: List<MetaCastMember>
    ): List<MetaCastMember> {
        return episodeCast.takeIf { isSeries && it.isNotEmpty() }
            ?: titleCast.takeIf { it.isNotEmpty() }
            ?: addonCast.filterNot { it.character?.trim()?.lowercase() in CREW_LABELS }
    }
}
