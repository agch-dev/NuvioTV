package com.nuvio.tv.core.tmdb

/** TMDB's two kinds of title a person can act in. */
enum class PersonCreditMediaType(val tmdbValue: String) {
    MOVIE("movie"),
    TV("tv");

    /** The id the app uses for the title's TMDB meta ("tmdb:<id>"). */
    fun contentId(tmdbId: Int): String = "tmdb:$tmdbId"
}

/**
 * One movie or series a person acts in, with what sets the size of their role: the cast order
 * of a movie, the episodes of a series. Several roles in one title are merged into one credit.
 */
data class PersonActingCredit(
    val tmdbId: Int,
    val mediaType: PersonCreditMediaType,
    /** In the requested language. */
    val title: String,
    val originalTitle: String?,
    /** As TMDB writes it: "Felicity Smoak", "Self", "Himself - Guest", "Ann (voice)". */
    val character: String?,
    /** "YYYY-MM-DD" (first air date for a series); null when TMDB has none (unreleased). */
    val releaseDate: String?,
    val genreIds: List<Int>,
    /** Place in a movie's cast, 0 top billed; the best of several roles. Null for a series. */
    val castOrder: Int?,
    /** Episodes of a series credited across the person's roles, specials included. Null for a movie. */
    val episodeCount: Int?,
    /** Keys for TMDB's `credit/{id}`, one per role; see [TmdbPersonAppearancesService.appearances]. */
    val creditIds: List<String>,
    val posterUrl: String?,
    val backdropUrl: String?,
    val voteAverage: Double?,
    val popularity: Double?
) {
    val contentId: String get() = mediaType.contentId(tmdbId)
    val releaseYear: String? get() = releaseDate?.take(4)?.takeIf { it.length == 4 }
}

/** A person's acting credits, newest first (undated last), movies and series apart. */
data class PersonCredits(
    val personId: Int,
    val movies: List<PersonActingCredit>,
    val series: List<PersonActingCredit>
) {
    val all: List<PersonActingCredit> get() = movies + series
}

/**
 * Where a person appears in one series, from TMDB's `credit/{id}` for each of their roles: the
 * episodes they are credited in (a guest or recurring role) and the seasons they are credited for
 * as a whole (a regular, for whom TMDB lists no episodes). Episodes are `season to episode`.
 */
data class PersonEpisodeAppearances(
    val episodes: Set<Pair<Int, Int>> = emptySet(),
    val seasons: Set<Int> = emptySet(),
    /**
     * Episodes per season, only for [ambiguousSeasons] (specials never): lets a caller count such
     * a season whole when every one of its episodes is watched.
     */
    val seasonSizes: Map<Int, Int> = emptyMap()
) {
    /**
     * Seasons listed as a regular's that also have single credited episodes: TMDB doesn't say
     * whether the person is in all of the season or only those episodes (Vixen season 2).
     */
    val ambiguousSeasons: Set<Int>
        get() = seasons.intersect(episodes.mapTo(HashSet()) { it.first }).filterTo(HashSet()) { it > 0 }

    /** Credited episodes that are specials (season 0). */
    val specialsCount: Int get() = episodes.count { it.first == 0 }

    /** The person is only in specials: nothing of the series itself. */
    val onlySpecials: Boolean
        get() = episodes.isNotEmpty() && specialsCount == episodes.size && seasons.none { it > 0 }

    /** Seasons credited as a regular's with no single episode credited in them (specials left out). */
    val regularSeasons: Set<Int>
        get() = (seasons - episodes.mapTo(HashSet()) { it.first }).filterTo(HashSet()) { it > 0 }

    val isEmpty: Boolean get() = episodes.isEmpty() && seasons.isEmpty()
}

/** A title in the user's watch history, as the TMDB id resolver needs it. */
data class WatchedTitleRef(
    /** The id the history keys it by: "tmdb:123", "tt0123456", ... */
    val contentId: String,
    val mediaType: PersonCreditMediaType,
    val title: String?
)
