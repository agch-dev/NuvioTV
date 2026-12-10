package com.nuvio.tv.core.insight

import android.util.Log
import com.nuvio.tv.core.tmdb.TmdbService
import com.nuvio.tv.core.tmdb.normalizeTmdbLanguage
import com.nuvio.tv.data.remote.api.TmdbApi
import com.nuvio.tv.data.remote.api.TmdbCastMember
import com.nuvio.tv.domain.model.ContentType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import javax.inject.Inject
import javax.inject.Singleton

/** What's playing, as the player knows it: enough to find the title and its cast on TMDB. */
data class PlayingTitle(
    /** The player's content id: an IMDb id (`tt…`, maybe with `:season:episode`), `tmdb:…` or a bare TMDB id. */
    val contentId: String,
    val type: ContentType,
    /** Used to search TMDB when the id isn't one TMDB can resolve (Kitsu, MAL…). */
    val title: String? = null,
    val season: Int? = null,
    val episode: Int? = null,
    /** An IMDb id from the addon's meta, tried when [contentId] isn't an IMDb or TMDB id. */
    val fallbackImdbId: String? = null,
) {
    /** `tv` is TMDB's name for a series. */
    val isSeries: Boolean get() = type == ContentType.SERIES || type == ContentType.TV

    /** A specific episode of a series, whose cast must come only from episode credits (no series spoiler fallback). */
    val isSeriesEpisode: Boolean get() = isSeries && season != null && episode != null

    /** Identifies the cast this title resolves to: a different key is a different cast. */
    val key: String get() = listOf(contentId, type, season, episode).joinToString(":")

    companion object {
        /** The title for what the player has, or null when there's nothing to look up (no id, a cloud file). */
        fun of(
            contentId: String?,
            contentType: String?,
            title: String? = null,
            season: Int? = null,
            episode: Int? = null,
            fallbackImdbId: String? = null,
        ): PlayingTitle? {
            val id = contentId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            val type = contentType?.trim()
                ?.takeIf { it.isNotEmpty() && !it.equals("cloud", ignoreCase = true) }
                ?: return null
            return PlayingTitle(id, ContentType.fromString(type), title, season, episode, fallbackImdbId)
        }
    }
}

/**
 * A cast member of what's playing: a TMDB person and their portraits, the TMDB profile picture
 * first. InSight lists them, and Actor Recognition builds its references from the portraits.
 */
data class CastCandidate(
    val tmdbId: Int,
    val name: String,
    val character: String?,
    val portraitUrls: List<String>,
)

/**
 * Gathers the cast of what's playing from TMDB, in billing order: the one cast both InSight's list
 * and Actor Recognition's references come from. Mirrors tvOS `SceneCastProvider`: the TMDB id from
 * the content id, the addon's IMDb id or a title search; then movie credits, or the episode's
 * credits (regulars, then guest stars, each by TMDB `order`), falling back to the series'
 * `aggregate_credits` and then its `credits`, each only when the previous step has no usable cast
 * or can't be fetched. [withExtraPortraits] adds more portraits for the top
 * [EXTRA_PORTRAIT_PEOPLE] people. Never throws for TMDB failures: an unknown title has no cast.
 */
@Singleton
class InSightCastProvider @Inject constructor(
    private val tmdbApi: TmdbApi,
    private val tmdbService: TmdbService,
) {
    /**
     * The cast of [title], character names in [language] (TMDB's default when null); each person
     * once, with their profile portrait only.
     */
    suspend fun fetchCast(title: PlayingTitle, language: String? = null): List<CastCandidate> {
        val tmdbId = resolveTmdbId(title)
        if (tmdbId == null) {
            Log.d(TAG, "fetchCast: could not resolve TMDB id for ${title.key}")
            return emptyList()
        }
        val lang = normalizeTmdbLanguage(language)
        val people = try {
            if (title.isSeries) seriesCast(tmdbId, title.season, title.episode, lang) else movieCast(tmdbId, lang)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "TMDB cast failed for ${title.key}: ${e.message}")
            emptyList()
        }
        val distinct = people.distinctBy { it.tmdbId }
        Log.d(
            TAG,
            "fetchCast: key=${title.key} tmdbId=$tmdbId count=${distinct.size} " +
                "withPortraits=${distinct.count { it.portraitUrls.isNotEmpty() }}"
        )
        return distinct
    }

    /** [cast] with up to [EXTRA_PORTRAITS_PER_PERSON] more portraits for each of its first [EXTRA_PORTRAIT_PEOPLE]. */
    suspend fun withExtraPortraits(cast: List<CastCandidate>): List<CastCandidate> = coroutineScope {
        cast.mapIndexed { index, person ->
            async {
                if (index >= EXTRA_PORTRAIT_PEOPLE) return@async person
                val extras = runCatchingTmdb { tmdbApi.getPersonImages(person.tmdbId, apiKey()).body() }
                    ?.profiles.orEmpty()
                    .mapNotNull { it.filePath?.let(::portraitUrl) }
                    .filter { it !in person.portraitUrls }
                    .take(EXTRA_PORTRAITS_PER_PERSON)
                person.copy(portraitUrls = person.portraitUrls + extras)
            }
        }.awaitAll()
    }

    private suspend fun resolveTmdbId(title: PlayingTitle): Int? {
        val type = if (title.isSeries) "series" else "movie"
        val byId = runCatchingTmdb { tmdbService.ensureTmdbId(title.contentId, type, title.fallbackImdbId) }
        byId?.toIntOrNull()?.takeIf { it > 0 }?.let { return it }
        val name = title.title?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return runCatchingTmdb {
            if (title.isSeries) {
                tmdbApi.searchTv(apiKey(), name).body()?.results?.firstOrNull()?.id
            } else {
                tmdbApi.searchMovie(apiKey(), name).body()?.results?.firstOrNull()?.id
            }
        }
    }

    private suspend fun movieCast(tmdbId: Int, language: String): List<CastCandidate> =
        tmdbApi.getMovieCredits(tmdbId, apiKey(), language).body()?.cast.orEmpty()
            .byBilling()
            .mapNotNull { candidate(it.id, it.name ?: it.originalName, it.character, it.profilePath) }

    /**
     * For a specific episode (`season != null && episode != null`), returns ONLY the episode's
     * TMDB credits (regulars + guest stars) and never falls back to the series cast, so an
     * uncredited episode cannot spoil actors from the rest of the series. Series without an
     * episode number fall back to aggregate credits and then series credits.
     */
    private suspend fun seriesCast(tmdbId: Int, season: Int?, episode: Int?, language: String): List<CastCandidate> {
        if (season != null && episode != null) {
            val response = runCatchingTmdb { tmdbApi.getTvEpisodeCredits(tmdbId, season, episode, apiKey(), language).body() }
            val regulars = response?.cast.orEmpty().byBilling()
            val guests = response?.guestStars.orEmpty().byBilling()
            val episodeCast = (regulars + guests)
                .mapNotNull { candidate(it.id, it.name ?: it.originalName, it.character, it.profilePath) }
            Log.d(
                TAG,
                "seriesCast: episode tmdbId=$tmdbId S${season}E${episode} " +
                    "regulars=${regulars.size} guests=${guests.size} usable=${episodeCast.size}"
            )
            return episodeCast
        }
        val aggregateCast = runCatchingTmdb { tmdbApi.getTvAggregateCredits(tmdbId, apiKey(), language).body() }
            ?.cast.orEmpty()
            .sortedBy { it.order ?: UNBILLED }
            .mapNotNull { member ->
                val character = member.roles.orEmpty().firstNotNullOfOrNull { role -> role.character?.takeIf { it.isNotBlank() } }
                candidate(member.id, member.name ?: member.originalName, character, member.profilePath)
            }
        if (aggregateCast.isNotEmpty()) return aggregateCast
        return runCatchingTmdb { tmdbApi.getTvCredits(tmdbId, apiKey(), language).body() }
            ?.cast.orEmpty()
            .byBilling()
            .mapNotNull { candidate(it.id, it.name ?: it.originalName, it.character, it.profilePath) }
    }

    /** TMDB's billing order, unbilled people last in the order given (tvOS `mapToCandidates`). */
    private fun List<TmdbCastMember>.byBilling() = sortedBy { it.order ?: UNBILLED }

    private fun candidate(id: Int?, name: String?, character: String?, profilePath: String?): CastCandidate? {
        val personId = id?.takeIf { it > 0 } ?: return null
        val cleanName = name?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return CastCandidate(
            tmdbId = personId,
            name = cleanName,
            character = character?.trim()?.takeIf { it.isNotEmpty() },
            portraitUrls = listOfNotNull(profilePath?.let(::portraitUrl)),
        )
    }

    private fun apiKey(): String = tmdbService.apiKey()

    private suspend fun <T> runCatchingTmdb(block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "TMDB request failed: ${e.message}")
        null
    }

    companion object {
        private const val TAG = "InSightCastProvider"
        /** The billed cast members that get extra portraits (tvOS: 10). */
        const val EXTRA_PORTRAIT_PEOPLE = 10
        const val EXTRA_PORTRAITS_PER_PERSON = 4
        /** Where tvOS places people TMDB gives no `order`. */
        private const val UNBILLED = 999

        /** w342 is what the spike validated: small to download, large enough for SFace's 112 px crop. */
        fun portraitUrl(path: String): String? {
            val clean = path.trim().removePrefix("/").takeIf { it.isNotEmpty() } ?: return null
            return "https://image.tmdb.org/t/p/w342/$clean"
        }
    }
}
