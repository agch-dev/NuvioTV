package com.nuvio.tv.core.insight

import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class CastReferenceStoreTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val dispatcher = StandardTestDispatcher()
    private var now = 0L
    private val castProvider = mockk<InSightCastProvider>()
    private val downloads = mutableListOf<String>()
    private val gates = mutableMapOf<String, CompletableDeferred<Unit>>()
    private val unavailable = mutableSetOf<String>()

    private val downloader = PortraitDownloader { url ->
        downloads += url
        gates[url]?.await()
        if (url in unavailable) null else url.encodeToByteArray()
    }

    /** "Embeds" a portrait as its URL's length; portraits whose URL contains "noface" have no face. */
    private val embedder = object : PortraitEmbedder {
        override val modelId = "test-model"
        override suspend fun embed(portrait: ByteArray): FloatArray? {
            val url = portrait.decodeToString()
            return if ("noface" in url) null else floatArrayOf(url.length.toFloat())
        }
    }

    private fun store() = CastReferenceStore(
        castProvider,
        downloader,
        PersonEmbeddingCache(folder.root),
        clock = { now },
        ioDispatcher = dispatcher,
    )

    init {
        coEvery { castProvider.withExtraPortraits(any()) } answers { firstArg() }
    }

    /** The cast of a title, as InSight's cast load hands it over. */
    private fun castOf(vararg people: CastCandidate): suspend () -> List<CastCandidate> = { people.toList() }

    private fun person(id: Int, vararg portraits: String) =
        CastCandidate(id, "Person $id", null, portraits.map { "https://img/$it" })

    private fun CastReferences.portraits() = references.map { it.portraitUrl.removePrefix("https://img/") }

    @Test
    fun `references fill in the background, everyone's profile portrait first`() = runTest(dispatcher) {
        val matrix = castOf(person(1, "neo.jpg", "neo2.jpg"), person(2, "trinity.jpg"))
        gates["https://img/neo2.jpg"] = CompletableDeferred()

        val state = store().prepare(matrix, embedder, backgroundScope)
        assertEquals(emptyList<CastReference>(), state.value.references)

        runCurrent()
        assertEquals(listOf("neo.jpg", "trinity.jpg"), state.value.portraits())
        assertFalse(state.value.isComplete)

        gates.getValue("https://img/neo2.jpg").complete(Unit)
        runCurrent()
        assertEquals(listOf("neo.jpg", "trinity.jpg", "neo2.jpg"), state.value.portraits())
        assertEquals(listOf(1, 2), state.value.candidates.map { it.tmdbId })
        assertTrue(state.value.isComplete)
        assertEquals(listOf(1, 2, 1), state.value.references.map { it.person.tmdbId })
    }

    @Test
    fun `people embedded for another title are not downloaded again`() = runTest(dispatcher) {
        val matrix = castOf(person(1, "neo.jpg"))
        val johnWick = castOf(person(1, "neo.jpg"), person(3, "wick-villain.jpg"))

        val first = store().prepare(matrix, embedder, backgroundScope)
        runCurrent()
        val second = store().prepare(johnWick, embedder, backgroundScope)
        runCurrent()

        assertTrue(first.value.isComplete)
        assertEquals(listOf("https://img/neo.jpg", "https://img/wick-villain.jpg"), downloads)
        assertEquals(setOf("neo.jpg", "wick-villain.jpg"), second.value.portraits().toSet())
    }

    @Test
    fun `a portrait that failed is not tried again for 120 seconds`() = runTest(dispatcher) {
        val blacklist = castOf(person(1, "missing.jpg", "noface.jpg", "spader.jpg"))
        unavailable += "https://img/missing.jpg"
        val store = store()

        assertEquals(listOf("spader.jpg"), prepared(store, blacklist).portraits())
        now += 119_000
        assertEquals(listOf("spader.jpg"), prepared(store, blacklist).portraits())
        assertEquals(3, downloads.size)

        now += 2_000
        unavailable.clear()
        assertEquals(setOf("missing.jpg", "spader.jpg"), prepared(store, blacklist).portraits().toSet())
        assertEquals(5, downloads.size)
    }

    @Test
    fun `only the first 40 billed people get references`() = runTest(dispatcher) {
        val series = castOf(*(1..45).map { person(it, "p$it.jpg") }.toTypedArray())

        val references = prepared(store(), series)

        assertEquals((1..40).toList(), references.candidates.map { it.tmdbId })
        assertEquals((1..40).toList(), references.references.map { it.person.tmdbId })
        assertEquals(40, downloads.size)
    }

    @Test
    fun `extra portraits of the cast become references too`() = runTest(dispatcher) {
        coEvery { castProvider.withExtraPortraits(any()) } answers {
            firstArg<List<CastCandidate>>().map { it.copy(portraitUrls = it.portraitUrls + "https://img/extra${it.tmdbId}.jpg") }
        }

        assertEquals(listOf("neo.jpg", "extra1.jpg"), prepared(store(), castOf(person(1, "neo.jpg"))).portraits())
    }

    @Test
    fun `a title with no cast is complete with no references`() = runTest(dispatcher) {
        val unknown = castOf()

        val references = prepared(store(), unknown)

        assertTrue(references.isComplete)
        assertEquals(emptyList<CastReference>(), references.references)
    }

    @Test
    fun `cached embeddings are published immediately without waiting for extra portrait lookups`() = runTest(dispatcher) {
        val cache = PersonEmbeddingCache(folder.root)
        cache.put(embedder.modelId, 1, "https://img/neo.jpg", floatArrayOf(1f))
        val extrasGate = CompletableDeferred<Unit>()
        coEvery { castProvider.withExtraPortraits(any()) } coAnswers {
            extrasGate.await()
            firstArg()
        }
        val store = CastReferenceStore(
            castProvider,
            downloader,
            cache,
            clock = { now },
            ioDispatcher = dispatcher,
        )

        val state = store.prepare(castOf(person(1, "neo.jpg")), embedder, backgroundScope)
        runCurrent()

        assertEquals(listOf("neo.jpg"), state.value.portraits())
        assertFalse(state.value.isComplete)

        extrasGate.complete(Unit)
        runCurrent()
        assertTrue(state.value.isComplete)
    }

    private fun TestScope.prepared(store: CastReferenceStore, cast: suspend () -> List<CastCandidate>): CastReferences {
        val state = store.prepare(cast, embedder, backgroundScope)
        runCurrent()
        return state.value
    }
}
