package com.nuvio.tv.core.tmdb

import java.time.LocalDate
import kotlin.math.min
import kotlin.math.sqrt

/**
 * How much of a person's acting work the user has watched, for the progress on their Person page.
 * Port of the tvOS fork's `PersonCompletion`.
 *
 * Two things are measured apart:
 * - **Completion**: every released movie or series the person acts in counts as one title, and
 *   watching all of them earns the Completionist badge. A series counts in part: the share of the
 *   person's episodes the user watched, so a guest spot is done with one episode and a lead role
 *   takes the whole run.
 * - **Fan level** (Curious, Fan, Superfan): how much of the work that matters the user watched.
 *   Each title weighs by the person's role in it (a lead 1, a supporting role 0.6, a cameo 0.25).
 *   The goal grows with the career, but only as its square root past [FAN_GOAL_BASE] points, so a
 *   long career asks for more than a short one and can still be mastered; and Fan and Superfan
 *   also need a minimum of points from lead and supporting roles (about three and eight leads), so
 *   watching the few titles of a short career doesn't make a Superfan.
 *
 * Talk shows, reality and news, and appearances as themselves (interviews, award shows), are left
 * out. Specials (season 0) are left out too.
 */
data class PersonCompletion(
    /** The counted titles, in the order of the person's credits (movies, then series). */
    val entries: List<Entry>
) {
    enum class Level(
        /** The share of the fan goal from which the level is reached. */
        val threshold: Double,
        /** The points from lead and supporting roles the level also needs. */
        val minimumNotablePoints: Double
    ) {
        NONE(0.0, 0.0),
        CURIOUS(0.25, 0.0),
        FAN(0.5, 3.0),
        SUPERFAN(0.75, 8.0);

        val next: Level? get() = Level.entries.getOrNull(ordinal + 1)

        companion object {
            /** The levels shown on the progress bar, in order. */
            val milestones: List<Level> = listOf(CURIOUS, FAN, SUPERFAN)
        }
    }

    /** How big the person's part in a title is, which sets how much it weighs toward the fan level. */
    enum class Role(val weight: Double) {
        MINOR(0.25),
        SUPPORTING(0.6),
        LEAD(1.0);

        /** Lead and supporting roles; cameos and guest spots aren't. */
        val isNotable: Boolean get() = this != MINOR

        companion object {
            /**
             * A movie by the person's place in the cast: the top three lead, down to the ninth
             * support. Unknown counts as a lead.
             */
            fun movie(castOrder: Int?): Role = when {
                castOrder == null -> LEAD
                castOrder < 3 -> LEAD
                castOrder < 9 -> SUPPORTING
                else -> MINOR
            }

            /**
             * A series by how many episodes the person is in (TMDB has no cast order for them): a
             * season of a regular (8+) leads, a recurring role (3–7) supports, a guest spot is minor.
             */
            fun series(episodes: Int): Role = when {
                episodes >= 8 -> LEAD
                episodes >= 3 -> SUPPORTING
                else -> MINOR
            }
        }
    }

    data class Entry(
        val credit: PersonActingCredit,
        /** 0..1: a movie is watched or not; a series is the share of the person's episodes. */
        val progress: Double,
        /** For a series: the person's episodes the user hasn't watched. Null for a movie. */
        val remainingEpisodes: Int?,
        /** For a series: the person's episodes watched. Null for a movie or a series marked whole. */
        val watchedEpisodes: Int?,
        val role: Role = Role.LEAD
    ) {
        val isComplete: Boolean get() = progress >= 1
        val points: Double get() = role.weight * progress
    }

    /** What the user watched, by TMDB id. */
    data class WatchedTitles(
        val movies: Set<Int> = emptySet(),
        val series: Map<Int, WatchedSeries> = emptyMap()
    )

    data class WatchedSeries(
        /** `season to episode`, as [PersonEpisodeAppearances.episodes]. */
        val episodes: Set<Pair<Int, Int>> = emptySet(),
        /** The series is marked watched as a whole. */
        val markedWhole: Boolean = false
    )

    // Completion

    val total: Int get() = entries.size
    val watched: Double get() = entries.sumOf { it.progress }

    /** The share of titles watched, for the ring. */
    val fraction: Double get() = if (total == 0) 0.0 else min(watched / total, 1.0)
    val hasProgress: Boolean get() = watched > 0

    /** Everything watched: the Completionist badge. */
    val isComplete: Boolean get() = entries.isNotEmpty() && entries.all { it.isComplete }
    val titlesLeft: Int get() = entries.count { !it.isComplete }

    // Fan level

    val points: Double get() = entries.sumOf { it.points }
    val notablePoints: Double get() = entries.filter { it.role.isNotable }.sumOf { it.points }
    val fanGoal: Double get() = fanGoal(entries.sumOf { it.role.weight })

    /** The share of the fan goal reached, for the levels bar. */
    val fanFraction: Double get() = if (fanGoal == 0.0) 0.0 else min(points / fanGoal, 1.0)

    val level: Level get() = level(points, notablePoints, fanGoal)

    /**
     * The fewest more titles that reach the next level, the biggest roles first; null at the top,
     * or when the person's work can't get there (a short career is never a Superfan).
     */
    val titlesToNextLevel: Int?
        get() {
            val next = level.next ?: return null
            var reached = this.points
            var notable = notablePoints
            val goal = fanGoal
            toComplete.forEachIndexed { index, entry ->
                val gain = entry.role.weight * (1 - entry.progress)
                reached += gain
                if (entry.role.isNotable) notable += gain
                if (level(reached, notable, goal) >= next) return index + 1
            }
            return null
        }

    // What is left

    /**
     * What is left, the biggest roles first, then the shortest: an unwatched movie weighs as two
     * episodes, and a series as the person's episodes still to watch. Ties keep the credits' order.
     */
    val toComplete: List<Entry>
        get() = entries
            .filter { !it.isComplete }
            .sortedWith(
                compareByDescending<Entry> { it.role }.thenBy { it.remainingEpisodes ?: 2 }
            )

    /**
     * The "To complete" list shows only from Superfan on, or once three quarters of the titles are
     * watched (a short career never makes a Superfan), and while something is left.
     */
    val showsToComplete: Boolean
        get() = (level >= Level.SUPERFAN || fraction >= 0.75) && !isComplete

    /** The progress of a counted title, for the marks on its cards. */
    fun progressOf(tmdbId: Int, mediaType: PersonCreditMediaType): Double? =
        entries.firstOrNull { it.credit.tmdbId == tmdbId && it.credit.mediaType == mediaType }?.progress

    companion object {
        /**
         * Up to this many points the fan goal is the whole career; past it the goal grows as the
         * square root: 35 points of work ask for 23, 80 for 35.
         */
        const val FAN_GOAL_BASE: Double = 15.0

        fun fanGoal(totalWeight: Double): Double =
            if (totalWeight <= FAN_GOAL_BASE) totalWeight
            else FAN_GOAL_BASE * sqrt(totalWeight / FAN_GOAL_BASE)

        private fun level(points: Double, notablePoints: Double, goal: Double): Level {
            if (goal <= 0) return Level.NONE
            val share = points / goal + 1e-9
            return Level.entries.lastOrNull {
                share >= it.threshold && notablePoints + 1e-9 >= it.minimumNotablePoints
            } ?: Level.NONE
        }

        private val EXCLUDED_GENRE_IDS = setOf(
            10767, // Talk
            10764, // Reality
            10763 // News
        )

        private val SELF_NAMES = setOf("self", "himself", "herself", "themselves", "themself", "yourself")

        /**
         * Whether a credit counts: a released movie or series that is not a talk show, reality or
         * news, where the person plays a character rather than themselves.
         */
        fun counts(credit: PersonActingCredit, today: LocalDate): Boolean {
            val date = credit.releaseDate?.takeIf { it.isNotBlank() } ?: return false
            if (date > today.toString()) return false
            if (credit.genreIds.any { it in EXCLUDED_GENRE_IDS }) return false
            return !playsThemselves(credit.character)
        }

        /** "Self", "Himself - Guest", "Herself (archive footage)", "Self / Host". */
        fun playsThemselves(character: String?): Boolean {
            if (character == null) return false
            val first = character.lowercase()
                .split('-', '–', '—', '(', '/', ',')
                .first()
                .trim()
            return first in SELF_NAMES
        }

        /**
         * Null when nothing of the person's counts (a director, a talk show host). [appearances]
         * (by series TMDB id) say which episodes the person is in.
         */
        fun make(
            credits: PersonCredits,
            watched: WatchedTitles,
            appearances: Map<Int, PersonEpisodeAppearances> = emptyMap(),
            today: LocalDate = LocalDate.now()
        ): PersonCompletion? {
            val entries = credits.all
                .filter { counts(it, today) }
                .mapNotNull { credit ->
                    when (credit.mediaType) {
                        PersonCreditMediaType.MOVIE -> Entry(
                            credit = credit,
                            progress = if (credit.tmdbId in watched.movies) 1.0 else 0.0,
                            remainingEpisodes = null,
                            watchedEpisodes = null,
                            role = Role.movie(credit.castOrder)
                        )
                        PersonCreditMediaType.TV -> seriesEntry(
                            credit,
                            watched.series[credit.tmdbId],
                            appearances[credit.tmdbId]
                        )
                    }
                }
            return if (entries.isEmpty()) null else PersonCompletion(entries)
        }

        private fun seriesEntry(
            credit: PersonActingCredit,
            watched: WatchedSeries?,
            appearances: PersonEpisodeAppearances?
        ): Entry? {
            // A person only in specials has nothing to complete.
            if (appearances?.onlySpecials == true) return null
            val specials = appearances?.specialsCount ?: 0
            // TMDB's episode count covers every role; the credited episodes when it has none.
            val personEpisodes = maxOf(
                (credit.episodeCount ?: 0) - specials,
                (appearances?.episodes?.size ?: 0) - specials,
                1
            )
            val role = Role.series(personEpisodes)
            val whole = Entry(credit, 1.0, remainingEpisodes = 0, watchedEpisodes = null, role = role)
            if (watched == null) {
                return Entry(credit, 0.0, personEpisodes, 0, role)
            }
            // Marked watched as a whole: done, whatever TMDB says of the person's episodes.
            if (watched.markedWhole) return whole
            val seen = watchedEpisodes(watched.episodes, credit, appearances) ?: return whole
            val capped = min(seen, personEpisodes)
            return Entry(
                credit = credit,
                progress = capped.toDouble() / personEpisodes,
                remainingEpisodes = personEpisodes - capped,
                watchedEpisodes = capped,
                role = role
            )
        }

        /**
         * How many of the watched episodes the person is in, specials left out (neither watched nor
         * credited ones count). Null when nothing is watched of the series by episode.
         */
        internal fun watchedEpisodes(
            watchedEpisodes: Set<Pair<Int, Int>>,
            credit: PersonActingCredit,
            appearances: PersonEpisodeAppearances?
        ): Int? {
            if (watchedEpisodes.isEmpty()) return null
            val keys = watchedEpisodes.filterTo(HashSet()) { it.first != 0 }
            val specials = appearances?.specialsCount ?: 0
            val credited = credit.episodeCount?.let { it - specials }?.takeIf { it > 0 }
            if (appearances == null || appearances.isEmpty) {
                // Not known which episodes: never claim more than TMDB credits them in.
                return min(keys.size, credited ?: keys.size)
            }
            // TMDB lists the episodes of a guest or recurring role, and the seasons of a regular
            // one (with no episodes); one person can have both. A season listed both ways (Vixen
            // season 2: a regular's, plus 2x04 credited alone) counts only its credited episodes,
            // unless all of it is watched: then it's whole.
            val creditedSeasons = appearances.episodes.mapTo(HashSet()) { it.first }
            val watchedWhole = appearances.ambiguousSeasons.filter { season ->
                val size = appearances.seasonSizes[season] ?: 0
                size > 0 && (1..size).all { (season to it) in keys }
            }
            val regularSeasons = (appearances.seasons - creditedSeasons + watchedWhole)
                .filterTo(HashSet()) { it > 0 }
            val inPerson = keys.count { it in appearances.episodes || it.first in regularSeasons }
            return min(inPerson, credited ?: inPerson)
        }
    }
}
