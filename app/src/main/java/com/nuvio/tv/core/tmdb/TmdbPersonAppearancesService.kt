package com.nuvio.tv.core.tmdb

import android.util.Log
import com.nuvio.tv.BuildConfig
import com.nuvio.tv.data.remote.api.TmdbApi
import com.nuvio.tv.data.remote.api.TmdbPersonCreditCast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

private const val TAG = "TmdbPersonAppearances"
private const val MAX_CONCURRENT_SERIES = 4

/**
 * What a person acts in, for the Person page's history rail, episode lists and Completion: their
 * credits with role info, which episodes of a series each role covers (read lazily, one series at
 * a time), how long the seasons are, and TMDB ids for watched titles known only by IMDb id.
 * Everything TMDB answers is kept in memory, so revisiting a Person page costs no request.
 */
@Singleton
class TmdbPersonAppearancesService(
    private val tmdbApi: TmdbApi,
    private val tmdbService: TmdbService,
    private val apiKey: String,
    private val ioDispatcher: CoroutineDispatcher
) {
    @Inject
    constructor(tmdbApi: TmdbApi, tmdbService: TmdbService) :
        this(tmdbApi, tmdbService, BuildConfig.TMDB_API_KEY, Dispatchers.IO)

    private val creditsCache = ConcurrentHashMap<String, PersonCredits>()
    private val roleCache = ConcurrentHashMap<String, PersonEpisodeAppearances>()
    private val seasonSizesCache = ConcurrentHashMap<Int, Map<Int, Int>>()
    private val concurrency = Semaphore(MAX_CONCURRENT_SERIES)

    /** The person's acting credits; null when TMDB can't be read. */
    suspend fun credits(personId: Int, language: String = "en"): PersonCredits? =
        withContext(ioDispatcher) {
            val normalizedLanguage = normalizeTmdbLanguage(language)
            val cacheKey = "$personId:$normalizedLanguage"
            creditsCache[cacheKey]?.let { return@withContext it }
            val body = request("combined credits of $personId") {
                tmdbApi.getPersonCombinedCredits(personId, apiKey, normalizedLanguage)
            } ?: return@withContext null
            val result = buildPersonCredits(personId, body.cast.orEmpty())
            creditsCache[cacheKey] = result
            result
        }

    /**
     * Which episodes and seasons of a series the person is in, across their roles in it (one
     * `credit/{id}` per role), with the sizes of the [PersonEpisodeAppearances.ambiguousSeasons].
     * Null for a movie, or when none of the roles could be read or they list nothing.
     */
    suspend fun appearances(credit: PersonActingCredit): PersonEpisodeAppearances? =
        withContext(ioDispatcher) {
            if (credit.mediaType != PersonCreditMediaType.TV || credit.creditIds.isEmpty()) {
                return@withContext null
            }
            val roles = coroutineScope {
                credit.creditIds.map { id -> async { roleAppearances(id) } }.awaitAll()
            }.filterNotNull()
            if (roles.isEmpty()) return@withContext null
            val merged = PersonEpisodeAppearances(
                episodes = roles.flatMapTo(LinkedHashSet()) { it.episodes },
                seasons = roles.flatMapTo(LinkedHashSet()) { it.seasons }
            )
            if (merged.isEmpty) return@withContext null
            val ambiguous = merged.ambiguousSeasons
            if (ambiguous.isEmpty()) return@withContext merged
            val sizes = seasonSizes(credit.tmdbId).orEmpty().filterKeys { it in ambiguous }
            merged.copy(seasonSizes = sizes)
        }

    /** [appearances] of several series at once, by series TMDB id; those TMDB says nothing of are left out. */
    suspend fun appearances(credits: Collection<PersonActingCredit>): Map<Int, PersonEpisodeAppearances> =
        coroutineScope {
            credits.filter { it.mediaType == PersonCreditMediaType.TV }
                .distinctBy { it.tmdbId }
                .map { credit ->
                    async { concurrency.withPermit { credit.tmdbId to appearances(credit) } }
                }
                .awaitAll()
                .mapNotNull { (id, found) -> found?.let { id to it } }
                .toMap()
        }

    /** Episodes per season of a series, from `tv/{id}`; specials (season 0) and empty seasons left out. */
    suspend fun seasonSizes(tvId: Int): Map<Int, Int>? = withContext(ioDispatcher) {
        seasonSizesCache[tvId]?.let { return@withContext it }
        val body = request("seasons of tv $tvId") {
            tmdbApi.getTvDetails(tvId, apiKey)
        } ?: return@withContext null
        val sizes = body.seasons.orEmpty()
            .mapNotNull { season ->
                val number = season.seasonNumber ?: return@mapNotNull null
                val count = season.episodeCount ?: return@mapNotNull null
                if (number <= 0 || count <= 0) null else number to count
            }
            .toMap()
        seasonSizesCache[tvId] = sizes
        sizes
    }

    /**
     * TMDB ids for watched titles, by their [WatchedTitleRef.contentId], so they match the
     * person's credits (which are TMDB's). A title marked from an add-on's page is often known
     * only by IMDb id ("tt…"): its TMDB id comes from [idSiblings] (the history's id map,
     * `WatchProgressRepository.getShowIdSiblings()`) when it has one, otherwise from TMDB's
     * `find` (cached in [TmdbService]), asked only for titles named like one of the person's
     * credits of the same type, so opening a person costs a request or two, not one per title in
     * the history. Titles that can't be resolved are left out.
     */
    suspend fun resolveTmdbIds(
        watched: Collection<WatchedTitleRef>,
        credits: PersonCredits,
        idSiblings: Map<String, Set<String>> = emptyMap()
    ): Map<String, Int> = coroutineScope {
        val resolved = LinkedHashMap<String, Int>()
        val toAsk = LinkedHashMap<String, Pair<String, WatchedTitleRef>>()
        val creditNames = credits.all.flatMapTo(HashSet()) { credit ->
            listOfNotNull(credit.title, credit.originalTitle).map { "${credit.mediaType}:${normalizedTitle(it)}" }
        }
        for (ref in watched) {
            tmdbIdOf(ref.contentId)?.let { resolved[ref.contentId] = it; continue }
            val imdb = imdbIdOf(ref.contentId) ?: continue
            val sibling = (idSiblings[imdb].orEmpty() + idSiblings[ref.contentId].orEmpty())
                .firstNotNullOfOrNull(::tmdbIdOf)
            if (sibling != null) {
                resolved[ref.contentId] = sibling
                continue
            }
            val name = ref.title?.let(::normalizedTitle)?.takeIf { it.isNotEmpty() } ?: continue
            if ("${ref.mediaType}:$name" in creditNames) toAsk[ref.contentId] = imdb to ref
        }
        toAsk.map { (contentId, pair) ->
            async {
                val (imdb, ref) = pair
                contentId to concurrency.withPermit { tmdbService.imdbToTmdb(imdb, ref.mediaType.tmdbValue) }
            }
        }.awaitAll().forEach { (contentId, tmdbId) -> if (tmdbId != null) resolved[contentId] = tmdbId }
        resolved
    }

    private suspend fun roleAppearances(creditId: String): PersonEpisodeAppearances? {
        roleCache[creditId]?.let { return it }
        val media = request("credit $creditId") {
            tmdbApi.getCreditDetails(creditId, apiKey)
        }?.media ?: return null
        val found = PersonEpisodeAppearances(
            episodes = media.episodes.orEmpty().mapNotNullTo(LinkedHashSet()) { episode ->
                val season = episode.seasonNumber ?: return@mapNotNullTo null
                val number = episode.episodeNumber ?: return@mapNotNullTo null
                season to number
            },
            seasons = media.seasons.orEmpty().mapNotNullTo(LinkedHashSet()) { it.seasonNumber }
        )
        roleCache[creditId] = found
        return found
    }

    private suspend fun <T> request(what: String, call: suspend () -> retrofit2.Response<T>): T? =
        try {
            val response = call()
            if (response.isSuccessful) response.body() else null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Failed to read $what: ${e.message}")
            null
        }
}

/** Newest first, undated last, ties by popularity; several roles in one title become one credit. */
internal fun buildPersonCredits(personId: Int, cast: List<TmdbPersonCreditCast>): PersonCredits {
    val sorted = cast.sortedWith(
        compareBy<TmdbPersonCreditCast> { it.creditDate() == null }
            .thenByDescending { it.creditDate() }
            .thenByDescending { it.popularity ?: 0.0 }
    )
    val movies = LinkedHashMap<Int, PersonActingCredit>()
    val series = LinkedHashMap<Int, PersonActingCredit>()
    for (item in sorted) {
        val mediaType = when (item.mediaType) {
            "tv" -> PersonCreditMediaType.TV
            "movie" -> PersonCreditMediaType.MOVIE
            else -> continue
        }
        val credit = item.toActingCredit(mediaType) ?: continue
        val target = if (mediaType == PersonCreditMediaType.TV) series else movies
        target[item.id] = target[item.id]?.addingRole(credit) ?: credit
    }
    return PersonCredits(personId, movies.values.toList(), series.values.toList())
}

private fun TmdbPersonCreditCast.creditDate(): String? {
    val raw = if (mediaType == "tv") firstAirDate else releaseDate ?: firstAirDate
    return raw?.takeIf { it.isNotBlank() }
}

private fun TmdbPersonCreditCast.toActingCredit(mediaType: PersonCreditMediaType): PersonActingCredit? {
    val isTv = mediaType == PersonCreditMediaType.TV
    val title = (if (isTv) name ?: title else title ?: name)?.trim()?.takeIf { it.isNotBlank() }
        ?: return null
    return PersonActingCredit(
        tmdbId = id,
        mediaType = mediaType,
        title = title,
        originalTitle = (if (isTv) originalName ?: originalTitle else originalTitle ?: originalName)
            ?.trim()?.takeIf { it.isNotBlank() },
        character = character?.trim()?.takeIf { it.isNotBlank() },
        releaseDate = creditDate(),
        genreIds = genreIds.orEmpty(),
        castOrder = if (isTv) null else order,
        episodeCount = if (isTv) episodeCount else null,
        creditIds = listOfNotNull(creditId?.takeIf { it.isNotBlank() }),
        posterUrl = tmdbImageUrl(posterPath, "w500"),
        backdropUrl = tmdbImageUrl(backdropPath, "w1280"),
        voteAverage = voteAverage,
        popularity = popularity
    )
}

/** Another role of the person in the same title: its episodes and credit count too. */
private fun PersonActingCredit.addingRole(other: PersonActingCredit): PersonActingCredit = copy(
    character = character ?: other.character,
    releaseDate = releaseDate ?: other.releaseDate,
    genreIds = genreIds.ifEmpty { other.genreIds },
    castOrder = listOfNotNull(castOrder, other.castOrder).minOrNull(),
    episodeCount = if (episodeCount == null && other.episodeCount == null) null
    else (episodeCount ?: 0) + (other.episodeCount ?: 0),
    creditIds = (creditIds + other.creditIds).distinct(),
    posterUrl = posterUrl ?: other.posterUrl,
    backdropUrl = backdropUrl ?: other.backdropUrl
)

private fun tmdbImageUrl(path: String?, size: String): String? {
    val clean = path?.trim()?.takeIf { it.isNotBlank() } ?: return null
    return "https://image.tmdb.org/t/p/$size$clean"
}

/** The TMDB id in "tmdb:123" (or "tmdb:123:1:2"); null for any other id. */
internal fun tmdbIdOf(contentId: String): Int? {
    if (!contentId.startsWith("tmdb:")) return null
    return contentId.removePrefix("tmdb:").substringBefore(':').toIntOrNull()?.takeIf { it > 0 }
}

/** The IMDb id in "tt0123456" (or "tt0123456:1:2"), lowercased; null for any other id. */
internal fun imdbIdOf(contentId: String): String? {
    val raw = contentId.trim().substringBefore(':').lowercase(Locale.US)
    return raw.takeIf { it.startsWith("tt") && it.length > 2 }
}

/** "S.W.A.T." and "SWAT", "Grey's Anatomy" and "Greys Anatomy", "Pokémon" and "Pokemon" compare equal. */
internal fun normalizedTitle(title: String): String =
    Normalizer.normalize(title, Normalizer.Form.NFD)
        .filter { it.isLetterOrDigit() }
        .lowercase(Locale.US)
