package com.nuvio.tv.ui.screens.cast.episodes

import android.util.Log
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nuvio.tv.core.network.NetworkResult
import com.nuvio.tv.core.tmdb.PersonEpisodeAppearances
import com.nuvio.tv.core.tmdb.TmdbMetadataService
import com.nuvio.tv.core.tmdb.TmdbPersonAppearancesService
import com.nuvio.tv.core.tmdb.TmdbService
import com.nuvio.tv.data.local.LayoutPreferenceDataStore
import com.nuvio.tv.data.local.TmdbSettingsDataStore
import com.nuvio.tv.data.local.WatchedItemsPreferences
import com.nuvio.tv.domain.model.Meta
import com.nuvio.tv.domain.model.Video
import com.nuvio.tv.domain.model.WatchProgress
import com.nuvio.tv.domain.repository.MetaRepository
import com.nuvio.tv.domain.repository.WatchProgressRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject

sealed interface PersonEpisodesUiState {
    data object Loading : PersonEpisodesUiState

    /** TMDB doesn't say which episodes the person is in, or none could be listed. */
    data object Unknown : PersonEpisodesUiState

    data class Success(
        /** The series as the series page loads it; its ids are the ones history and streams use. */
        val meta: Meta,
        val episodes: PersonSeriesEpisodes,
        /** Every episode of the series, for the season and "up to here" marks. */
        val seriesEpisodes: List<Video>
    ) : PersonEpisodesUiState
}

/**
 * The "Episodes with <person>" page: the episodes of one series a person is credited in, with
 * the series page's watched marks and playback.
 */
@HiltViewModel
class PersonEpisodesViewModel @Inject constructor(
    private val appearancesService: TmdbPersonAppearancesService,
    private val tmdbService: TmdbService,
    private val tmdbMetadataService: TmdbMetadataService,
    private val tmdbSettingsDataStore: TmdbSettingsDataStore,
    private val metaRepository: MetaRepository,
    private val watchProgressRepository: WatchProgressRepository,
    private val watchedItemsPreferences: WatchedItemsPreferences,
    layoutPreferenceDataStore: LayoutPreferenceDataStore,
    savedStateHandle: SavedStateHandle
) : ViewModel() {

    // Navigation decodes the route's arguments.
    val personId: Int = savedStateHandle.get<String>("personId")?.toIntOrNull() ?: 0
    val personName: String = savedStateHandle.get<String>("personName").orEmpty()
    val seriesId: String = savedStateHandle.get<String>("seriesId").orEmpty()
    val seriesName: String = savedStateHandle.get<String>("seriesName").orEmpty()
    private val seriesTmdbId: Int? = seriesId.removePrefix("tmdb:").substringBefore(':').toIntOrNull()

    private val _uiState = MutableStateFlow<PersonEpisodesUiState>(PersonEpisodesUiState.Loading)
    val uiState: StateFlow<PersonEpisodesUiState> = _uiState.asStateFlow()

    /** Episodes being marked, keyed as the series page's episode row keys them. */
    private val _pendingEpisodeKeys = MutableStateFlow<Set<String>>(emptySet())
    val pendingEpisodeKeys: StateFlow<Set<String>> = _pendingEpisodeKeys.asStateFlow()

    private val contentId = MutableStateFlow<String?>(null)

    @OptIn(ExperimentalCoroutinesApi::class)
    val episodeProgress: StateFlow<Map<Pair<Int, Int>, WatchProgress>> = contentId
        .flatMapLatest { id -> id?.let(watchProgressRepository::getAllEpisodeProgress) ?: flowOf(emptyMap()) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    /** Episodes marked watched, by hand or by finishing them, as on the series page. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val watchedEpisodes: StateFlow<Set<Pair<Int, Int>>> = contentId
        .flatMapLatest { id ->
            if (id == null) {
                flowOf(emptySet())
            } else {
                combine(
                    watchedItemsPreferences.getWatchedEpisodesForContent(id),
                    watchProgressRepository.getAllEpisodeProgress(id)
                ) { marked, progress -> marked + progress.filterValues { it.isCompleted() }.keys }
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet())

    val posterCardCornerRadiusDp: StateFlow<Int> = layoutPreferenceDataStore.posterCardCornerRadiusDp
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 12)

    val blurUnwatchedEpisodes: StateFlow<Boolean> = layoutPreferenceDataStore.blurUnwatchedEpisodes
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    init {
        load()
    }

    private fun load() {
        viewModelScope.launch {
            _uiState.value = try {
                loadEpisodes() ?: PersonEpisodesUiState.Unknown
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Couldn't list the episodes of $seriesId with $personId: ${e.message}")
                PersonEpisodesUiState.Unknown
            }
        }
    }

    private suspend fun loadEpisodes(): PersonEpisodesUiState.Success? {
        val tmdbId = seriesTmdbId ?: return null
        val language = tmdbSettingsDataStore.settings.first().language
        val credit = appearancesService.credits(personId, language)
            ?.series
            ?.firstOrNull { it.tmdbId == tmdbId }
            ?: return null
        val appearances = appearancesService.appearances(credit) ?: return null

        val meta = loadSeriesMeta(tmdbId)
        contentId.value = meta.id
        val addonVideos = meta.videos.filter { it.season != null && it.episode != null }
        val videos = addonVideos.ifEmpty { tmdbVideos(meta.id, tmdbId, appearances, language) }
        val episodes = PersonSeriesEpisodes.make(meta.id, appearances, videos)
        if (episodes.seasons.isEmpty()) return null
        return PersonEpisodesUiState.Success(meta, episodes, videos)
    }

    /**
     * The series from the meta addons, as its Details page loads it; a bare one keyed by IMDb id
     * (or the TMDB id) when no addon answers, so episodes still list and play.
     */
    private suspend fun loadSeriesMeta(tmdbId: Int): Meta {
        val imdbId = withTimeoutOrNull(5_000L) {
            runCatching { tmdbService.tmdbToImdb(tmdbId, "series") }.getOrNull()
        }?.takeIf { it.isNotBlank() }
        val lookupId = imdbId ?: seriesId
        val fromAddons = runCatching {
            metaRepository.getMetaFromAllAddons(type = SERIES_TYPE, id = lookupId)
                .first { it !is NetworkResult.Loading }
        }.getOrNull()
        if (fromAddons is NetworkResult.Success) return fromAddons.data
        return Meta(
            id = lookupId,
            type = com.nuvio.tv.domain.model.ContentType.SERIES,
            rawType = SERIES_TYPE,
            name = seriesName,
            poster = null,
            posterShape = com.nuvio.tv.domain.model.PosterShape.POSTER,
            background = null,
            logo = null,
            description = null,
            releaseInfo = null,
            imdbRating = null,
            genres = emptyList(),
            runtime = null,
            director = emptyList(),
            cast = emptyList(),
            videos = emptyList(),
            country = null,
            awards = null,
            language = null,
            links = emptyList()
        )
    }

    /** Episode listings from TMDB, for a series no addon lists episodes of. */
    private suspend fun tmdbVideos(
        contentId: String,
        tmdbId: Int,
        appearances: PersonEpisodeAppearances,
        language: String
    ): List<Video> {
        val seasons = PersonSeriesEpisodes.seasonsToFetch(appearances)
        if (seasons.isEmpty()) return emptyList()
        return tmdbMetadataService.fetchEpisodeEnrichment(tmdbId.toString(), seasons, language)
            .map { (key, episode) ->
                Video(
                    id = "$contentId:${key.first}:${key.second}",
                    title = episode.title ?: "Episode ${key.second}",
                    released = episode.airDate,
                    thumbnail = episode.thumbnail,
                    season = key.first,
                    episode = key.second,
                    overview = episode.overview,
                    runtime = episode.runtimeMinutes,
                    seasonPoster = episode.seasonPoster
                )
            }
    }

    private fun isWatched(video: Video): Boolean {
        val key = (video.season ?: return false) to (video.episode ?: return false)
        return key in watchedEpisodes.value || episodeProgress.value[key]?.isCompleted() == true
    }

    fun isSeasonFullyWatched(season: Int): Boolean {
        val episodes = success()?.seriesEpisodes?.filter { it.season == season } ?: return false
        return episodes.isNotEmpty() && episodes.all(::isWatched)
    }

    fun toggleEpisodeWatched(video: Video) {
        if (isWatched(video)) unmark(listOf(video)) else mark(listOf(video))
    }

    fun markSeasonWatched(season: Int) {
        mark(success()?.seriesEpisodes.orEmpty().filter { it.season == season && !isWatched(it) })
    }

    fun markSeasonUnwatched(season: Int) {
        unmark(success()?.seriesEpisodes.orEmpty().filter { it.season == season && isWatched(it) })
    }

    fun markPreviousEpisodesWatched(video: Video) {
        val season = video.season ?: return
        val episode = video.episode ?: return
        mark(
            success()?.seriesEpisodes.orEmpty().filter {
                it.season == season && (it.episode ?: Int.MAX_VALUE) < episode && !isWatched(it)
            }
        )
    }

    private fun mark(videos: List<Video>) = write(videos) { meta ->
        watchProgressRepository.markAsCompletedBatch(videos.map { completedEpisodeProgress(meta, it) })
    }

    private fun unmark(videos: List<Video>) = write(videos) { meta ->
        watchProgressRepository.removeFromHistoryBatch(
            contentId = meta.id,
            videoId = null,
            episodes = videos.map { Triple(it.season!!, it.episode!!, it.id) }
        )
    }

    private fun write(videos: List<Video>, action: suspend (Meta) -> Unit) {
        val meta = success()?.meta ?: return
        val keys = videos.filter { it.season != null && it.episode != null }.map(::pendingKey).toSet()
        if (keys.isEmpty() || keys.any { it in _pendingEpisodeKeys.value }) return
        viewModelScope.launch {
            _pendingEpisodeKeys.update { it + keys }
            try {
                action(meta)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Couldn't update the watched marks of ${meta.id}: ${e.message}")
            } finally {
                _pendingEpisodeKeys.update { it - keys }
            }
        }
    }

    private fun success(): PersonEpisodesUiState.Success? = _uiState.value as? PersonEpisodesUiState.Success

    private fun completedEpisodeProgress(meta: Meta, video: Video): WatchProgress {
        val runtimeMs = video.runtime?.toLong()?.times(60_000L) ?: 1L
        return WatchProgress(
            contentId = meta.id,
            contentType = meta.apiType,
            name = meta.name,
            poster = meta.poster,
            backdrop = video.thumbnail ?: meta.backdropUrl,
            logo = meta.logo,
            videoId = video.id,
            season = video.season,
            episode = video.episode,
            episodeTitle = video.title,
            position = runtimeMs,
            duration = runtimeMs,
            lastWatched = System.currentTimeMillis(),
            progressPercent = 100f
        )
    }

    /** Same key as the series page's episode row uses for its pending marks. */
    private fun pendingKey(video: Video): String = "${video.id}:${video.season ?: -1}:${video.episode ?: -1}"

    private companion object {
        const val TAG = "PersonEpisodesVM"
        const val SERIES_TYPE = "series"
    }
}
