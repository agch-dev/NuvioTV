package com.nuvio.tv.ui.screens.cast

import android.content.Context
import android.util.Log
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nuvio.tv.R
import com.nuvio.tv.core.poster.withCustomPosterUrls
import com.nuvio.tv.core.tmdb.PersonCompletion
import com.nuvio.tv.core.tmdb.TmdbMetadataService
import com.nuvio.tv.data.local.TmdbSettingsDataStore
import com.nuvio.tv.domain.model.PersonDetail
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class CastDetailViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val tmdbMetadataService: TmdbMetadataService,
    private val tmdbSettingsDataStore: TmdbSettingsDataStore,
    private val watchProgressRepository: com.nuvio.tv.domain.repository.WatchProgressRepository,
    private val watchedSeriesStateHolder: com.nuvio.tv.data.local.WatchedSeriesStateHolder,
    private val layoutPreferenceDataStore: com.nuvio.tv.data.local.LayoutPreferenceDataStore,
    private val personAppearancesService: com.nuvio.tv.core.tmdb.TmdbPersonAppearancesService,
    private val personCompletionLoader: PersonCompletionLoader,
    val posterOptions: com.nuvio.tv.ui.components.posteroptions.PosterOptionsController,
    savedStateHandle: SavedStateHandle
) : ViewModel() {

    val personId: Int = savedStateHandle.get<String>("personId")?.toIntOrNull() ?: 0
    val personName: String = (savedStateHandle.get<String>("personName") ?: "").let { raw ->
        runCatching { java.net.URLDecoder.decode(raw, "UTF-8") }.getOrDefault(raw)
    }
    private val preferCrew: Boolean = savedStateHandle.get<Boolean>("preferCrew") ?: false

    private val _uiState = MutableStateFlow<CastDetailUiState>(CastDetailUiState.Loading)
    val uiState: StateFlow<CastDetailUiState> = _uiState.asStateFlow()

    private val _watchedMovieIds = MutableStateFlow<Set<String>>(emptySet())
    val watchedMovieIds: StateFlow<Set<String>> = _watchedMovieIds.asStateFlow()
    val watchedSeriesIds: StateFlow<Set<String>> = watchedSeriesStateHolder.fullyWatchedSeriesIds

    /** "From your history": empty (and hidden) until loaded, or when nothing matches. */
    private val _historyCards = MutableStateFlow<List<PersonHistoryCard>>(emptyList())
    val historyCards: StateFlow<List<PersonHistoryCard>> = _historyCards.asStateFlow()

    /** Completion and Fan level: null until loaded, or when nothing of the person's counts. */
    private val _completion = MutableStateFlow<PersonCompletion?>(null)
    val completion: StateFlow<PersonCompletion?> = _completion.asStateFlow()

    /** "To complete": populated only from Superfan on (or >= 75% watched) while titles remain. */
    private val _toCompleteCards = MutableStateFlow<List<PersonCompletionCard>>(emptyList())
    val toCompleteCards: StateFlow<List<PersonCompletionCard>> = _toCompleteCards.asStateFlow()

    /** Card id (`tmdb:<id>`) showing a spinner while its watched mark updates and the page recounts. */
    private val _updatingItemId = MutableStateFlow<String?>(null)
    val updatingItemId: StateFlow<String?> = _updatingItemId.asStateFlow()

    private val _posterCardCornerRadiusDp = MutableStateFlow(12)
    val posterCardCornerRadiusDp: StateFlow<Int> = _posterCardCornerRadiusDp.asStateFlow()

    private val refreshTrigger = MutableStateFlow(0)
    private var liveRefreshJob: Job? = null

    init {
        posterOptions.bind(viewModelScope)
        loadPersonDetail()
        observeWatchedStatus()
        observePosterOptionsPending()
        viewModelScope.launch {
            layoutPreferenceDataStore.posterCardCornerRadiusDp
                .collect { _posterCardCornerRadiusDp.value = it }
        }
    }

    private fun observeWatchedStatus() {
        viewModelScope.launch {
            watchProgressRepository.observeWatchedMovieIds()
                .collect { ids -> _watchedMovieIds.value = ids }
        }
    }

    private fun observePosterOptionsPending() {
        viewModelScope.launch {
            var wasWatchedPending = false
            posterOptions.state.collect { state ->
                if (state.isWatchedPending) {
                    wasWatchedPending = true
                    _updatingItemId.value = state.originalItemId ?: state.target?.id
                } else if (wasWatchedPending) {
                    wasWatchedPending = false
                    if (liveRefreshJob?.isActive == true) {
                        refreshTrigger.update { it + 1 }
                    } else {
                        _updatingItemId.value = null
                    }
                }
            }
        }
    }

    /** Called when returning to the Person page (e.g. from a Details or Person Episodes page). */
    fun onResume() {
        if (_uiState.value is CastDetailUiState.Success) {
            refreshTrigger.update { it + 1 }
        }
    }

    fun retry() {
        _uiState.value = CastDetailUiState.Loading
        loadPersonDetail()
    }

    private fun loadPersonDetail() {
        viewModelScope.launch {
            try {
                val language = tmdbSettingsDataStore.settings.first().language
                val detail = tmdbMetadataService.fetchPersonDetail(
                    personId = personId,
                    preferCrewCredits = preferCrew,
                    language = language
                )
                if (detail != null) {
                    val pattern = layoutPreferenceDataStore.customPosterUrlPattern.first()
                    val enabledScreens = layoutPreferenceDataStore.customPosterEnabledScreens.first()
                    val effectivePattern = com.nuvio.tv.core.poster.patternForScreen(pattern, com.nuvio.tv.core.poster.CustomPosterScreen.DETAILS, enabledScreens)
                    val overlaidDetail = if (effectivePattern.isNotBlank()) {
                        detail.copy(
                            movieCredits = detail.movieCredits.withCustomPosterUrls(effectivePattern),
                            tvCredits = detail.tvCredits.withCustomPosterUrls(effectivePattern)
                        )
                    } else detail
                    _uiState.value = CastDetailUiState.Success(overlaidDetail)
                    observeCompletionAndHistory(overlaidDetail, language)
                } else {
                    _uiState.value = CastDetailUiState.Error(
                        context.getString(R.string.cast_error_load_details_for, personName)
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.value = CastDetailUiState.Error(
                    e.message ?: context.getString(R.string.error_unknown)
                )
            }
        }
    }

    private fun observeCompletionAndHistory(detail: PersonDetail, language: String) {
        liveRefreshJob?.cancel()
        val pageCredits = detail.movieCredits + detail.tvCredits
        liveRefreshJob = viewModelScope.launch {
            personCompletionLoader.observe(personId, language, refreshTrigger)
                .collect { completion ->
                    _completion.value = completion
                    _toCompleteCards.value = buildToCompleteCards(completion, pageCredits)
                    try {
                        _historyCards.value = loadPersonHistoryCards(
                            personId = personId,
                            language = language,
                            pageCredits = pageCredits,
                            watchProgressRepository = watchProgressRepository,
                            appearancesService = personAppearancesService
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w("CastDetailViewModel", "History rail failed: ${e.message}")
                    }
                    if (!posterOptions.state.value.isWatchedPending) {
                        _updatingItemId.value = null
                    }
                }
        }
    }
}
