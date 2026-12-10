package com.nuvio.tv.ui.screens.cast

import android.util.Log
import com.nuvio.tv.core.tmdb.PersonCompletion
import com.nuvio.tv.core.tmdb.PersonCreditMediaType
import com.nuvio.tv.core.tmdb.PersonCredits
import com.nuvio.tv.core.tmdb.TmdbPersonAppearancesService
import com.nuvio.tv.core.tmdb.WatchedTitleRef
import com.nuvio.tv.data.local.WatchedSeriesStateHolder
import com.nuvio.tv.domain.model.WatchedItem
import com.nuvio.tv.domain.repository.WatchProgressRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import javax.inject.Inject

private const val TAG = "PersonCompletionLoader"

/** A watch-state burst (a sync, a series marked whole) settles before the page is recounted. */
internal const val WATCHED_CHANGE_DEBOUNCE_MS = 250L

/**
 * The person's [PersonCompletion], recounted each time the watch history changes or [refreshTrigger]
 * bumps, so a title marked watched from the Person page (or a Details page opened from it) updates
 * live. Matches the history to the person's TMDB credits through [TmdbPersonAppearancesService]
 * (titles known by IMDb id included).
 */
class PersonCompletionLoader @Inject constructor(
    private val appearancesService: TmdbPersonAppearancesService,
    private val watchProgressRepository: WatchProgressRepository,
    private val watchedSeriesStateHolder: WatchedSeriesStateHolder
) {
    /** Emits null when nothing of the person's counts or TMDB can't be read. */
    @OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
    fun observe(
        personId: Int,
        language: String,
        refreshTrigger: Flow<Int> = flowOf(0)
    ): Flow<PersonCompletion?> =
        flow { emit(appearancesService.credits(personId, language)) }
            .flatMapLatest { credits ->
                if (credits == null) return@flatMapLatest refreshTrigger.map { null }
                combine(
                    watchProgressRepository.observeWatchedMovieIds(),
                    watchProgressRepository.watchedItems,
                    watchedSeriesStateHolder.fullyWatchedSeriesIds,
                    refreshTrigger
                ) { movieIds, items, wholeSeries, _ -> Triple(movieIds, items, wholeSeries) }
                    .debounce(WATCHED_CHANGE_DEBOUNCE_MS)
                    .mapLatest { (movieIds, items, wholeSeries) ->
                        load(credits, movieIds, items, wholeSeries)
                    }
            }

    internal suspend fun load(
        credits: PersonCredits,
        movieIds: Set<String>,
        items: List<WatchedItem>,
        wholeSeries: Set<String>
    ): PersonCompletion? {
        val episodes = try {
            watchProgressRepository.getWatchedShowEpisodes()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Watched episodes unavailable: ${e.message}")
            emptyMap()
        }
        val titles = items.groupBy { it.contentId }.mapValues { (_, rows) -> rows.first().title }
        val itemSeries = items.filter { it.isSeries() }
        // A series row with no episode: the series itself is marked watched.
        val markedSeries = itemSeries.filter { it.season == null || it.episode == null }
            .mapTo(HashSet()) { it.contentId } + wholeSeries
        // observeWatchedMovieIds already merges provider/local state and optimistic add/remove.
        val movieRefs = movieIds.map { WatchedTitleRef(it, PersonCreditMediaType.MOVIE, titles[it]) }
        val seriesIds = episodes.keys + markedSeries + itemSeries.map { it.contentId }
        val seriesRefs = seriesIds.map { WatchedTitleRef(it, PersonCreditMediaType.TV, titles[it]) }

        val siblings = runCatching { watchProgressRepository.getShowIdSiblings() }.getOrDefault(emptyMap())
        val tmdbIds = appearancesService.resolveTmdbIds(movieRefs + seriesRefs, credits, siblings)

        val watchedMovies = movieRefs.mapNotNullTo(HashSet()) { tmdbIds[it.contentId] }
        val watchedSeries = HashMap<Int, PersonCompletion.WatchedSeries>()
        for (id in seriesIds) {
            val tmdbId = tmdbIds[id] ?: continue
            val known = watchedSeries[tmdbId] ?: PersonCompletion.WatchedSeries()
            watchedSeries[tmdbId] = known.copy(
                episodes = known.episodes + episodes[id].orEmpty() +
                    itemSeries.filter { it.contentId == id && it.season != null && it.episode != null }
                        .map { it.season!! to it.episode!! },
                markedWhole = known.markedWhole || id in markedSeries
            )
        }
        val watched = PersonCompletion.WatchedTitles(movies = watchedMovies, series = watchedSeries)

        // Which episodes the person is in, for the series watched episode by episode (cached).
        val watchedByEpisode = credits.series.filter { watchedSeries[it.tmdbId]?.episodes?.isNotEmpty() == true }
        val appearances = if (watchedByEpisode.isEmpty()) emptyMap() else appearancesService.appearances(watchedByEpisode)

        return PersonCompletion.make(credits, watched, appearances)
    }

    private fun WatchedItem.isSeries(): Boolean =
        contentType.equals("series", ignoreCase = true) || contentType.equals("tv", ignoreCase = true)
}
