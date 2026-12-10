package com.nuvio.tv.ui.screens.player

import androidx.compose.runtime.Immutable
import com.nuvio.tv.core.insight.CastCandidate
import com.nuvio.tv.core.insight.InSightCastProvider
import com.nuvio.tv.domain.model.MetaCastMember

/** Lifecycle of Actor Recognition while the InSight panel is open. */
enum class InSightRecognitionStatus {
    /** Panel is opening or checking settings; never auto-shows the full cast. */
    Pending,
    /** Actor Recognition is disabled in settings; show cast directly. */
    Disabled,
    /** Downloading YuNet/SFace models on first use. */
    DownloadingModels,
    /** Loading models, preparing references, or analyzing the current frame. */
    Recognizing,
    /** Recognition completed at least one pass (or there is no cast/frame to analyze). */
    Ready,
    /** Models couldn't be downloaded/loaded or recognition failed. */
    Unavailable,
}

/**
 * What the InSight panel shows: the people Actor Recognition found in the current scene, and
 * optionally the cast of what's playing when the user asks to reveal it (or when recognition is
 * turned off).
 */
@Immutable
data class InSightPanelState(
    val cast: List<MetaCastMember> = emptyList(),
    val inThisScene: List<MetaCastMember> = emptyList(),
    val isLoadingCast: Boolean = false,
    val isEpisode: Boolean = false,
    val recognitionStatus: InSightRecognitionStatus = InSightRecognitionStatus.Pending,
    val showFullCast: Boolean = false,
) {
    val showsInThisScene: Boolean get() = inThisScene.isNotEmpty()
    val isLoadingRecognition: Boolean
        get() = recognitionStatus == InSightRecognitionStatus.Pending ||
            recognitionStatus == InSightRecognitionStatus.DownloadingModels ||
            recognitionStatus == InSightRecognitionStatus.Recognizing
}

/** Which cast InSight shows for what's playing. */
internal object InSightCast {

    /** The labels TMDB enrichment gives crew it mixes into a title's cast list. */
    private val CREW_LABELS = setOf("director", "writer", "creator")

    /**
     * The TMDB cast of what's playing (the episode's for a series, see [InSightCastProvider]), the
     * same people Actor Recognition looks for; for non-episodic titles, falls back to the addon's
     * cast minus crew when [allowAddonFallback] is true. Series episodes pass `allowAddonFallback =
     * false` so the series cast is never shown as a fallback.
     */
    fun pick(
        tmdbCast: List<CastCandidate>,
        addonCast: List<MetaCastMember>,
        allowAddonFallback: Boolean = true,
    ): List<MetaCastMember> {
        if (tmdbCast.isNotEmpty()) return tmdbCast.map(::member)
        if (!allowAddonFallback) return emptyList()
        return addonCast.filterNot { it.character?.trim()?.lowercase() in CREW_LABELS }
    }

    /** A TMDB cast member as InSight lists them, with their profile portrait. */
    fun member(person: CastCandidate) = MetaCastMember(
        name = person.name,
        character = person.character,
        photo = person.portraitUrls.firstOrNull(),
        tmdbId = person.tmdbId,
    )
}
