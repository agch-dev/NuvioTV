package com.nuvio.tv.core.tmdb

import com.nuvio.tv.domain.model.WatchedItem

/** What the user watched of one title. */
data class WatchedTitle(
    val lastWatchedAt: Long,
    /** Watched episodes, `season to episode`; empty for a movie or a series marked watched whole. */
    val episodes: Set<Pair<Int, Int>>
)

/** A title of the person's that the user watched, for the "From your history" rail. */
data class PersonHistoryEntry(
    val credit: PersonActingCredit,
    val lastWatchedAt: Long,
    /**
     * Watched episodes the person is in. Null for a movie, and for a series the history has no
     * episodes of (marked watched as a whole), which stays in the rail without a count.
     */
    val watchedEpisodes: Int?
)

/**
 * "From your history": the person's movies and series the user has watched, most recently watched
 * first. Port of the tvOS fork's `PersonWatchHistoryRail`.
 */
object PersonWatchHistory {

    /**
     * The person's watched titles, most recently watched first; empty when nothing matches.
     *
     * Credits are matched by TMDB id and type. A title the history knows only by IMDb id needs its
     * TMDB id in [tmdbIds] (by content id, from [TmdbPersonAppearancesService.resolveTmdbIds]).
     * [appearances] (by series TMDB id) say which episodes the person is in; without them a
     * series' count is capped at the episodes TMDB credits them in.
     */
    fun entries(
        credits: PersonCredits,
        watched: List<WatchedItem>,
        tmdbIds: Map<String, Int> = emptyMap(),
        appearances: Map<Int, PersonEpisodeAppearances> = emptyMap()
    ): List<PersonHistoryEntry> {
        val index = index(watched, tmdbIds)
        if (index.isEmpty()) return emptyList()
        return credits.all.mapNotNull { credit ->
            val title = index[key(credit.mediaType, credit.tmdbId)] ?: return@mapNotNull null
            if (credit.mediaType != PersonCreditMediaType.TV) {
                return@mapNotNull PersonHistoryEntry(credit, title.lastWatchedAt, null)
            }
            val episodes = watchedEpisodes(title.episodes, credit, appearances[credit.tmdbId])
            // The user watched the series, but none of the episodes this person is in.
            if (episodes == 0) null else PersonHistoryEntry(credit, title.lastWatchedAt, episodes)
        }.sortedByDescending { it.lastWatchedAt }
    }

    /**
     * The person's series the user watched episodes of: the ones worth asking TMDB which
     * episodes the person is in ([TmdbPersonAppearancesService.appearances]).
     */
    fun watchedSeries(
        credits: PersonCredits,
        watched: List<WatchedItem>,
        tmdbIds: Map<String, Int> = emptyMap()
    ): List<PersonActingCredit> {
        val index = index(watched, tmdbIds)
        return credits.series.filter { credit ->
            index[key(credit.mediaType, credit.tmdbId)]?.episodes?.isNotEmpty() == true
        }
    }

    /** The watched titles as the TMDB id resolver needs them, one per content id. */
    fun titleRefs(watched: List<WatchedItem>): List<WatchedTitleRef> =
        watched.mapNotNull { item ->
            val mediaType = mediaTypeOf(item) ?: return@mapNotNull null
            WatchedTitleRef(item.contentId, mediaType, item.title.takeIf { it.isNotBlank() })
        }.distinctBy { it.contentId to it.mediaType }

    /**
     * How many of the watched [episodes] the person is in. Null when none are known (a series
     * marked watched whole).
     */
    fun watchedEpisodes(
        episodes: Set<Pair<Int, Int>>,
        credit: PersonActingCredit,
        appearances: PersonEpisodeAppearances?,
        includingSpecials: Boolean = true
    ): Int? {
        if (episodes.isEmpty()) return null
        // Without specials (the completion): neither watched nor credited ones count.
        val keys = if (includingSpecials) episodes else episodes.filterTo(HashSet()) { it.first != 0 }
        val specials = if (includingSpecials) 0 else appearances?.specialsCount ?: 0
        val credited = credit.episodeCount?.let { it - specials }?.takeIf { it > 0 }
        if (appearances == null || appearances.isEmpty) {
            // Not known which episodes: never claim more than TMDB credits them in.
            return minOf(keys.size, credited ?: keys.size)
        }
        // TMDB lists the episodes of a guest or recurring role and the seasons of a regular one
        // (with no episodes); one person can have both, like Felicity Smoak in Arrow: recurring
        // in season 1, a regular in 2–7. Specials count only by episode. A season listed both
        // ways counts only its credited episodes, unless all of it is watched: then it's whole.
        val watchedWhole = appearances.ambiguousSeasons.filter { season ->
            val size = appearances.seasonSizes[season] ?: 0
            size > 0 && (1..size).all { (season to it) in keys }
        }
        val regularSeasons = appearances.regularSeasons + watchedWhole
        val inPerson = keys.count { it in appearances.episodes || it.first in regularSeasons }
        return minOf(inPerson, credited ?: inPerson)
    }

    /** The watched titles by [key], with a TMDB id from the content id or [tmdbIds]. */
    fun index(watched: List<WatchedItem>, tmdbIds: Map<String, Int> = emptyMap()): Map<String, WatchedTitle> {
        val result = HashMap<String, WatchedTitle>()
        for (item in watched) {
            val mediaType = mediaTypeOf(item) ?: continue
            val tmdbId = tmdbIdOf(item.contentId) ?: tmdbIds[item.contentId] ?: continue
            val key = key(mediaType, tmdbId)
            val title = result[key] ?: WatchedTitle(Long.MIN_VALUE, emptySet())
            val season = item.season
            val episode = item.episode
            result[key] = WatchedTitle(
                lastWatchedAt = maxOf(title.lastWatchedAt, item.watchedAt),
                episodes = if (mediaType == PersonCreditMediaType.TV && season != null && episode != null) {
                    title.episodes + (season to episode)
                } else {
                    title.episodes
                }
            )
        }
        return result
    }

    fun key(mediaType: PersonCreditMediaType, tmdbId: Int): String = "${mediaType.tmdbValue}:$tmdbId"

    private fun mediaTypeOf(item: WatchedItem): PersonCreditMediaType? =
        when (item.contentType.trim().lowercase()) {
            "movie" -> PersonCreditMediaType.MOVIE
            "series", "tv", "show" -> PersonCreditMediaType.TV
            else -> if (item.season != null && item.episode != null) PersonCreditMediaType.TV else null
        }
}
