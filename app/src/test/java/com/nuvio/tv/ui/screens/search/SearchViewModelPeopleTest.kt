package com.nuvio.tv.ui.screens.search

import android.content.Context
import com.nuvio.tv.core.tmdb.PersonSearchResult
import com.nuvio.tv.core.tmdb.PersonSearchService
import com.nuvio.tv.data.local.LayoutPreferenceDataStore
import com.nuvio.tv.data.local.SearchHistoryDataStore
import com.nuvio.tv.data.local.TmdbSettingsDataStore
import com.nuvio.tv.data.local.WatchedSeriesStateHolder
import com.nuvio.tv.domain.model.DiscoverLocation
import com.nuvio.tv.domain.model.TmdbSettings
import com.nuvio.tv.domain.repository.AddonRepository
import com.nuvio.tv.domain.repository.WatchProgressRepository
import com.nuvio.tv.ui.components.posteroptions.PosterOptionsController
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SearchViewModelPeopleTest {

    private val mainDispatcher = StandardTestDispatcher()
    private val personSearch = mockk<PersonSearchService>()

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
        coEvery { personSearch.search(any(), any()) } returns emptyList()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `the people row shows up to twelve people with a photo for the searched name`() = runTest {
        val withPhotos = (1..14).map { person(it, photo = true) }
        coEvery { personSearch.search("pascal", "es-ES") } returns
            listOf(person(99, photo = false)) + withPhotos
        val viewModel = newViewModel(language = "es-ES")

        viewModel.onEvent(SearchEvent.QueryChanged("pascal"))
        advanceUntilIdle()

        assertEquals((1..12).toList(), viewModel.uiState.value.people.map { it.tmdbId })
    }

    @Test
    fun `shortening the search below a searchable length clears the people row`() = runTest {
        coEvery { personSearch.search("pascal", any()) } returns listOf(person(1, photo = true))
        val viewModel = newViewModel()

        viewModel.onEvent(SearchEvent.QueryChanged("pascal"))
        advanceUntilIdle()
        viewModel.onEvent(SearchEvent.QueryChanged("p"))
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.people.isEmpty())
    }

    @Test
    fun `a query too short to search asks TMDB for nobody`() = runTest {
        val viewModel = newViewModel()

        viewModel.onEvent(SearchEvent.QueryChanged("p"))
        advanceUntilIdle()

        coVerify(exactly = 0) { personSearch.search(any(), any()) }
        assertTrue(viewModel.uiState.value.people.isEmpty())
    }

    private fun person(id: Int, photo: Boolean) = PersonSearchResult(
        tmdbId = id,
        name = "Person $id",
        profileUrl = if (photo) "https://image.tmdb.org/t/p/w342/$id.jpg" else null,
        knownForTitle = null,
        knownForDepartment = "Acting"
    )

    private fun newViewModel(language: String = "en"): SearchViewModel {
        val layoutPreferences = mockk<LayoutPreferenceDataStore>()
        every { layoutPreferences.discoverLocation } returns flowOf(DiscoverLocation.OFF)
        every { layoutPreferences.posterCardWidthDp } returns flowOf(126)
        every { layoutPreferences.posterLabelsEnabled } returns flowOf(true)
        every { layoutPreferences.catalogAddonNameEnabled } returns flowOf(true)
        every { layoutPreferences.posterCardHeightDp } returns flowOf(189)
        every { layoutPreferences.posterCardCornerRadiusDp } returns flowOf(12)
        every { layoutPreferences.catalogTypeSuffixEnabled } returns flowOf(true)
        every { layoutPreferences.hideUnreleasedContent } returns flowOf(false)

        val history = mockk<SearchHistoryDataStore>(relaxed = true)
        every { history.recentSearches } returns flowOf(emptyList())

        val watchProgress = mockk<WatchProgressRepository>()
        every { watchProgress.observeWatchedMovieIds() } returns flowOf(emptySet())

        val watchedSeries = mockk<WatchedSeriesStateHolder>()
        every { watchedSeries.fullyWatchedSeriesIds } returns MutableStateFlow(emptySet())

        val addons = mockk<AddonRepository>()
        every { addons.getInstalledAddons() } returns flowOf(emptyList())

        val tmdbSettings = mockk<TmdbSettingsDataStore>()
        every { tmdbSettings.settings } returns MutableStateFlow(TmdbSettings(language = language))

        return SearchViewModel(
            addonRepository = addons,
            catalogRepository = mockk(relaxed = true),
            metaRepository = mockk(relaxed = true),
            discoverSelectionDataStore = mockk(relaxed = true),
            layoutPreferenceDataStore = layoutPreferences,
            searchHistoryDataStore = history,
            watchProgressRepository = watchProgress,
            watchedSeriesStateHolder = watchedSeries,
            posterOptions = mockk<PosterOptionsController>(relaxed = true),
            serverCatalog = mockk { every { searchAddons } returns flowOf(emptyList()) },
            personSearchService = personSearch,
            tmdbSettingsDataStore = tmdbSettings,
            context = mockk<Context>(relaxed = true)
        )
    }
}
