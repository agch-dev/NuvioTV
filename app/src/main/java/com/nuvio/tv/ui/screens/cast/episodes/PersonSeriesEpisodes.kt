package com.nuvio.tv.ui.screens.cast.episodes

import com.nuvio.tv.core.tmdb.PersonEpisodeAppearances
import com.nuvio.tv.domain.model.Video
import com.nuvio.tv.ui.screens.detail.seasonTabOrder

/**
 * The episodes of one series a person appears in, by season, for the "Episodes with…" page
 * opened from a series card on the Person page (like IMDb's episode credits).
 */
data class PersonSeriesEpisodes(val seasons: List<Season>) {

    data class Season(
        val number: Int,
        /**
         * TMDB credits the person for the whole season (a regular) rather than for episodes,
         * so every episode of it is listed.
         */
        val isRegular: Boolean,
        val episodes: List<Video>
    )

    val episodeCount: Int get() = seasons.sumOf { it.episodes.size }

    companion object {
        /** The seasons whose listings are needed: those of the credited episodes, and a regular's. */
        fun seasonsToFetch(appearances: PersonEpisodeAppearances): List<Int> =
            (appearances.episodes.map { it.first } + appearances.seasons).distinct().sorted()

        /**
         * Keeps the episodes of [videos] (the series' listings) TMDB credits the person in. In a
         * season where it credits no episode but lists the season (a regular), every episode is
         * kept; specials only when credited by episode. A credited episode missing from the
         * listings still shows, by its number, under [contentId] ("<contentId>:<season>:<episode>").
         * Seasons as the series page orders them: specials last.
         */
        fun make(
            contentId: String,
            appearances: PersonEpisodeAppearances,
            videos: List<Video>
        ): PersonSeriesEpisodes {
            val regularSeasons = appearances.regularSeasons
            val bySeason = mutableMapOf<Int, MutableList<Video>>()
            val seen = HashSet<Pair<Int, Int>>()
            for (video in videos) {
                val season = video.season ?: continue
                val episode = video.episode ?: continue
                val key = season to episode
                val credited = key in appearances.episodes
                if (!credited && season !in regularSeasons) continue
                if (!seen.add(key)) continue
                bySeason.getOrPut(season) { mutableListOf() } += video
            }
            for ((season, episode) in appearances.episodes) {
                if (!seen.add(season to episode)) continue
                bySeason.getOrPut(season) { mutableListOf() } += Video(
                    id = "$contentId:$season:$episode",
                    title = "Episode $episode",
                    released = null,
                    thumbnail = null,
                    season = season,
                    episode = episode,
                    overview = null
                )
            }
            return PersonSeriesEpisodes(
                seasonTabOrder(bySeason.keys.toList()).map { number ->
                    Season(
                        number = number,
                        isRegular = number in regularSeasons,
                        episodes = bySeason.getValue(number).sortedBy { it.episode }
                    )
                }
            )
        }
    }
}
