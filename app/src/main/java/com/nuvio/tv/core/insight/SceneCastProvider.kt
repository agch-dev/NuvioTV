package com.nuvio.tv.core.insight

import android.util.Log
import com.nuvio.tv.core.tmdb.TmdbService
import com.nuvio.tv.data.remote.api.TmdbApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import javax.inject.Inject
import javax.inject.Singleton

/** What's playing, as the player knows it: enough to find the title on TMDB. */
data class SceneContext(
    /** The player's content id: an IMDb id (`tt…`, maybe with `:season:episode`), `tmdb:…` or a bare TMDB id. */
    val contentId: String,
    /** `movie` or `series` (`tv` also works). */
    val contentType: String,
    /** Used to search TMDB when the id isn't one TMDB can resolve (Kitsu, MAL…). */
    val title: String? = null,
    val season: Int? = null,
    val episode: Int? = null,
    /** An IMDb id from the addon's meta, tried when [contentId] isn't an IMDb or TMDB id. */
    val fallbackImdbId: String? = null,
) {
    val isSeries: Boolean get() = contentType.lowercase() in SERIES_TYPES

    /** Identifies the cast this context resolves to. */
    val key: String get() = listOf(contentId, contentType.lowercase(), season, episode).joinToString(":")

    private companion object {
        val SERIES_TYPES = setOf("series", "tv", "show", "tvshow")
    }
}

/**
 * A cast member Actor Recognition can recognize: a TMDB person and the portraits to build
 * references from, the TMDB profile picture first.
 */
data class SceneCastCandidate(
    val tmdbId: Int,
    val name: String,
    val character: String?,
    val portraitUrls: List<String>,
)

/**
 * Gathers the cast of what's playing from TMDB, in billing order, with portrait URLs for
 * Actor Recognition. Mirrors tvOS `SceneCastProvider`: movie credits, or the episode's credits
 * (regulars, then guest stars), falling back to the series' `aggregate_credits` and then its
 * `credits`, each only when the previous step has no usable cast or can't be fetched; the top
 * [EXTRA_PORTRAIT_PEOPLE] people get up to [EXTRA_PORTRAITS_PER_PERSON] more portraits from
 * `person/{id}/images`. Never throws for TMDB failures: an unknown title has no cast.
 */
@Singleton
class SceneCastProvider @Inject constructor(
    private val tmdbApi: TmdbApi,
    private val tmdbService: TmdbService,
) {
    suspend fun fetchCast(context: SceneContext): List<SceneCastCandidate> {
        val tmdbId = resolveTmdbId(context) ?: return emptyList()
        val people = try {
            if (context.isSeries) seriesCast(tmdbId, context.season, context.episode) else movieCast(tmdbId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "TMDB cast failed for ${context.key}: ${e.message}")
            emptyList()
        }
        return withExtraPortraits(people.distinctBy { it.tmdbId })
    }

    private suspend fun resolveTmdbId(context: SceneContext): Int? {
        val byId = runCatchingTmdb { tmdbService.ensureTmdbId(context.contentId, context.contentType, context.fallbackImdbId) }
        byId?.toIntOrNull()?.takeIf { it > 0 }?.let { return it }
        val title = context.title?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return runCatchingTmdb {
            if (context.isSeries) {
                tmdbApi.searchTv(apiKey(), title).body()?.results?.firstOrNull()?.id
            } else {
                tmdbApi.searchMovie(apiKey(), title).body()?.results?.firstOrNull()?.id
            }
        }
    }

    private suspend fun movieCast(tmdbId: Int): List<SceneCastCandidate> =
        tmdbApi.getMovieCredits(tmdbId, apiKey()).body()?.cast.orEmpty()
            .mapNotNull { candidate(it.id, it.name ?: it.originalName, it.character, it.profilePath) }

    /**
     * Only the episode's credits (they name who is actually in it, guest stars included), as tvOS
     * does. Each fallback runs only when the step before yields no usable cast or its request
     * fails: the series' aggregate credits (anime and older series often have no episode credits
     * at all), then the series' plain `credits`.
     */
    private suspend fun seriesCast(tmdbId: Int, season: Int?, episode: Int?): List<SceneCastCandidate> {
        if (season != null && episode != null) {
            val episodeCast = runCatchingTmdb { tmdbApi.getTvEpisodeCredits(tmdbId, season, episode, apiKey()).body() }
                ?.let { it.cast.orEmpty() + it.guestStars.orEmpty() }
                .orEmpty()
                .mapNotNull { candidate(it.id, it.name ?: it.originalName, it.character, it.profilePath) }
            if (episodeCast.isNotEmpty()) return episodeCast
        }
        val aggregateCast = runCatchingTmdb { tmdbApi.getTvAggregateCredits(tmdbId, apiKey()).body() }
            ?.cast.orEmpty()
            .mapNotNull { member ->
                val character = member.roles.orEmpty().firstNotNullOfOrNull { role -> role.character?.takeIf { it.isNotBlank() } }
                candidate(member.id, member.name ?: member.originalName, character, member.profilePath)
            }
        if (aggregateCast.isNotEmpty()) return aggregateCast
        return runCatchingTmdb { tmdbApi.getTvCredits(tmdbId, apiKey()).body() }
            ?.cast.orEmpty()
            .mapNotNull { candidate(it.id, it.name ?: it.originalName, it.character, it.profilePath) }
    }

    private suspend fun withExtraPortraits(people: List<SceneCastCandidate>): List<SceneCastCandidate> = coroutineScope {
        people.mapIndexed { index, person ->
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

    private fun candidate(id: Int?, name: String?, character: String?, profilePath: String?): SceneCastCandidate? {
        val personId = id?.takeIf { it > 0 } ?: return null
        val cleanName = name?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return SceneCastCandidate(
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
        private const val TAG = "SceneCastProvider"
        /** The billed cast members that get extra portraits (tvOS: 10). */
        const val EXTRA_PORTRAIT_PEOPLE = 10
        const val EXTRA_PORTRAITS_PER_PERSON = 4

        /** w342 is what the spike validated: small to download, large enough for SFace's 112 px crop. */
        fun portraitUrl(path: String): String? {
            val clean = path.trim().removePrefix("/").takeIf { it.isNotEmpty() } ?: return null
            return "https://image.tmdb.org/t/p/w342/$clean"
        }
    }
}
