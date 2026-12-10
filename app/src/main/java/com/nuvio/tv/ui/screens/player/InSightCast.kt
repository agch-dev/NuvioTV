package com.nuvio.tv.ui.screens.player

import androidx.compose.runtime.Immutable
import com.nuvio.tv.core.insight.CastCandidate
import com.nuvio.tv.core.insight.InSightCastProvider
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
     * The TMDB cast of what's playing (the episode's for a series, see [InSightCastProvider]), the
     * same people Actor Recognition looks for; without it the addon's cast, minus the crew mixed
     * into it.
     */
    fun pick(tmdbCast: List<CastCandidate>, addonCast: List<MetaCastMember>): List<MetaCastMember> {
        return tmdbCast.takeIf { it.isNotEmpty() }?.map(::member)
            ?: addonCast.filterNot { it.character?.trim()?.lowercase() in CREW_LABELS }
    }

    /** A TMDB cast member as InSight lists them, with their profile portrait. */
    fun member(person: CastCandidate) = MetaCastMember(
        name = person.name,
        character = person.character,
        photo = person.portraitUrls.firstOrNull(),
        tmdbId = person.tmdbId,
    )
}
