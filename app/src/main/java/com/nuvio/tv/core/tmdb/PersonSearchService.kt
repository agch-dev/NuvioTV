package com.nuvio.tv.core.tmdb

import android.util.Log
import com.nuvio.tv.BuildConfig
import com.nuvio.tv.data.remote.api.TmdbApi
import com.nuvio.tv.data.remote.api.TmdbPersonSearchResponse
import com.nuvio.tv.data.remote.api.TmdbPersonSearchResult
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A person TMDB found by name; their [tmdbId] opens their Person page. */
data class PersonSearchResult(
    val tmdbId: Int,
    val name: String,
    val profileUrl: String?,
    /** Their best-known title, the line under the name. */
    val knownForTitle: String?,
    /** TMDB's department ("Acting", "Directing"...), for when no title is known. */
    val knownForDepartment: String?
)

/**
 * Finds actors, directors and writers by name with TMDB's `search/person`, for the people row
 * of the search screen. Port of NuvioTVOS `PersonSearchService`.
 */
@Singleton
class PersonSearchService(
    private val tmdbApi: TmdbApi,
    private val ioDispatcher: CoroutineDispatcher
) {
    @Inject
    constructor(tmdbApi: TmdbApi) : this(tmdbApi, Dispatchers.IO)

    /** Recent answers by language and query, so retyping or coming back asks TMDB once. */
    private val cache = object : LinkedHashMap<String, List<PersonSearchResult>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<PersonSearchResult>>?) =
            size > CACHE_SIZE
    }

    /** The people matching [query], or nobody when it is blank or TMDB can't be reached. */
    suspend fun search(query: String, language: String): List<PersonSearchResult> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return emptyList()
        val cacheKey = "$language|${trimmed.lowercase()}"
        synchronized(cache) { cache[cacheKey] }?.let { return it }

        val people = withContext(ioDispatcher) {
            try {
                val response = tmdbApi.searchPeople(trimmed, BuildConfig.TMDB_API_KEY, language)
                response.body()?.takeIf { response.isSuccessful }?.let(::people)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Person search failed for '$trimmed'", e)
                null
            }
        } ?: return emptyList()
        synchronized(cache) { cache[cacheKey] = people }
        return people
    }

    companion object {
        private const val TAG = "PersonSearchService"
        private const val CACHE_SIZE = 40
        private const val MAX_ROW_PEOPLE = 12

        /** People worth a row in a title search: those with a photo, most notable first. */
        fun rowPeople(people: List<PersonSearchResult>): List<PersonSearchResult> =
            people.filter { !it.profileUrl.isNullOrEmpty() }.take(MAX_ROW_PEOPLE)

        /**
         * TMDB orders by relevance and popularity already. Someone with no photo and no known
         * work is almost always a namesake nobody is looking for, so they go last. Adult and
         * nameless results are dropped.
         */
        fun people(payload: TmdbPersonSearchResponse): List<PersonSearchResult> {
            val results = payload.results.orEmpty().filter { it.adult != true }
            val (notable, rest) = results.partition { it.isNotable() }
            return (notable + rest).mapNotNull { item ->
                val name = item.name?.trim().orEmpty()
                if (name.isEmpty()) return@mapNotNull null
                PersonSearchResult(
                    tmdbId = item.id,
                    name = name,
                    profileUrl = item.profilePath?.let { path ->
                        "https://image.tmdb.org/t/p/w342/${path.removePrefix("/")}"
                    },
                    knownForTitle = item.knownFor.orEmpty()
                        .asSequence()
                        .mapNotNull { (it.title ?: it.name)?.trim() }
                        .firstOrNull { it.isNotEmpty() },
                    knownForDepartment = item.knownForDepartment?.takeIf { it.isNotBlank() }
                )
            }
        }

        private fun TmdbPersonSearchResult.isNotable(): Boolean =
            profilePath != null || !knownFor.isNullOrEmpty()
    }
}
