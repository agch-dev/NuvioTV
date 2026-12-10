package com.nuvio.tv.core.insight

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton

/** One portrait of a cast member, embedded. */
class CastReference(
    val person: CastCandidate,
    val portraitUrl: String,
    val embedding: FloatArray,
)

/**
 * The references ready so far for a title. [candidates] is the cast that gets references, in
 * billing order; [references] grows as portraits are embedded, everyone's profile portrait
 * before anyone's extras; [isComplete] once every portrait has been tried.
 */
data class CastReferences(
    val candidates: List<CastCandidate> = emptyList(),
    val references: List<CastReference> = emptyList(),
    val isComplete: Boolean = false,
) {
    /** Embeddings grouped by TMDB person id. */
    fun embeddingsByPerson(): Map<Int, List<FloatArray>> =
        references.groupBy({ it.person.tmdbId }, { it.embedding })
}

/**
 * Reference embeddings of the cast of what's playing, filled in the background: Actor
 * Recognition can match against what's ready and improves as more arrives. Ports tvOS
 * `CastReferenceStore` plus the reference preparation of `ActorRecognitionService`, including
 * fork commit `d10150c81`: [MAX_REFERENCE_CANDIDATES] billed people, 15 s downloads (see
 * [HttpPortraitDownloader]) and failed portraits not retried for [FAILURE_RETRY_MILLIS].
 *
 * Embeddings are kept per person across titles in [PersonEmbeddingCache], so a person already
 * embedded costs no download.
 */
@Singleton
class CastReferenceStore(
    private val castProvider: InSightCastProvider,
    private val downloader: PortraitDownloader,
    private val cache: PersonEmbeddingCache,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    @Inject
    constructor(
        castProvider: InSightCastProvider,
        httpDownloader: HttpPortraitDownloader,
        cache: PersonEmbeddingCache,
    ) : this(castProvider = castProvider, downloader = httpDownloader, cache = cache)

    /** Portrait URL -> when it last failed (no download, or no face in it). */
    private val failedPortraits = ConcurrentHashMap<String, Long>()

    /**
     * Starts filling the references for the title whose [cast] InSight loads (the same cast it
     * lists, see [InSightCastProvider.fetchCast]) in [scope] and returns their state right away.
     * [embedder] is called one portrait at a time, off the main thread; cancel [scope] before
     * freeing the models behind it.
     */
    fun prepare(
        cast: suspend () -> List<CastCandidate>,
        embedder: PortraitEmbedder,
        scope: CoroutineScope,
    ): StateFlow<CastReferences> {
        val state = MutableStateFlow(CastReferences())
        scope.launch(ioDispatcher) { fill(cast, embedder, state) }
        return state.asStateFlow()
    }

    private suspend fun fill(
        cast: suspend () -> List<CastCandidate>,
        embedder: PortraitEmbedder,
        state: MutableStateFlow<CastReferences>,
    ) {
        pruneExpiredFailures()
        val baseCandidates = cast().take(MAX_REFERENCE_CANDIDATES)
        if (baseCandidates.isEmpty()) {
            Log.d(TAG, "fill: empty cast, marking complete")
            state.value = CastReferences(emptyList(), emptyList(), isComplete = true)
            return
        }

        var currentCandidates = baseCandidates
        val billing = baseCandidates.withIndex().associate { (index, person) -> person.tmdbId to index }

        // Publish cached embeddings right away without waiting for TMDB extra portrait requests.
        val known = baseCandidates.flatMap { person ->
            cache.get(embedder.modelId, person.tmdbId).map { (url, embedding) -> Placed(CastReference(person, url, embedding), round = 0) }
        }
        val placed = known.toMutableList()
        fun publish(isComplete: Boolean) {
            val ordered = placed.sortedWith(compareBy({ it.round }, { billing[it.reference.person.tmdbId] }))
            state.value = CastReferences(currentCandidates, ordered.map { it.reference }, isComplete)
        }
        publish(isComplete = false)

        val knownUrls = known.mapTo(HashSet()) { it.reference.portraitUrl }
        val downloads = Semaphore(MAX_CONCURRENT_DOWNLOADS)
        val embedding = Mutex()
        val publishing = Mutex()
        val embeddedCount = AtomicInteger(0)
        val failedCount = AtomicInteger(0)

        suspend fun processPending(items: List<Pending>) {
            if (items.isEmpty()) return
            coroutineScope {
                items.map { item ->
                    launch {
                        val bytes = downloads.withPermit { downloader.download(item.url) }
                        val vector = bytes?.let { embedding.withLock { embedSafely(embedder, it) } }
                        if (vector == null) {
                            ensureActive() // Cancelled downloads aren't failures.
                            failedPortraits[item.url] = clock()
                            failedCount.incrementAndGet()
                            return@launch
                        }
                        failedPortraits.remove(item.url)
                        cache.put(embedder.modelId, item.person.tmdbId, item.url, vector)
                        embeddedCount.incrementAndGet()
                        publishing.withLock {
                            placed += Placed(CastReference(item.person, item.url, vector), item.round)
                            publish(isComplete = false)
                        }
                    }
                }
            }
        }

        // Fetch extra portrait URLs concurrently while downloading everyone's primary (round 0) portrait.
        coroutineScope {
            val extrasDeferred = async { castProvider.withExtraPortraits(baseCandidates) }

            val round0 = baseCandidates
                .mapNotNull { person -> person.portraitUrls.firstOrNull()?.let { url -> Pending(person, url, round = 0) } }
                .filter { it.url !in knownUrls && !recentlyFailed(it.url) }
                .sortedBy { billing[it.person.tmdbId] }
            processPending(round0)

            val expandedCandidates = extrasDeferred.await()
            currentCandidates = expandedCandidates
            val processedUrls = HashSet(knownUrls).apply {
                round0.forEach { add(it.url) }
            }
            val extraRounds = expandedCandidates
                .flatMap { person ->
                    person.portraitUrls.withIndex().drop(1).map { (round, url) -> Pending(person, url, round) }
                }
                .filter { it.url !in processedUrls && !recentlyFailed(it.url) }
                .sortedWith(compareBy({ it.round }, { billing[it.person.tmdbId] }))
            processPending(extraRounds)
        }

        publish(isComplete = true)
        Log.d(
            TAG,
            "fill complete: candidates=${currentCandidates.size} cached=${known.size} " +
                "embedded=${embeddedCount.get()} failed=${failedCount.get()} totalRefs=${placed.size}"
        )
    }

    private fun recentlyFailed(url: String): Boolean {
        val failedAt = failedPortraits[url] ?: return false
        if (clock() - failedAt < FAILURE_RETRY_MILLIS) return true
        failedPortraits.remove(url, failedAt)
        return false
    }

    private fun pruneExpiredFailures() {
        val now = clock()
        failedPortraits.forEach { (url, failedAt) ->
            if (now - failedAt >= FAILURE_RETRY_MILLIS) failedPortraits.remove(url, failedAt)
        }
    }

    private suspend fun embedSafely(embedder: PortraitEmbedder, portrait: ByteArray): FloatArray? = try {
        embedder.embed(portrait)?.takeIf { it.isNotEmpty() }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "Portrait embedding failed: ${e.message}")
        null
    }

    private class Pending(val person: CastCandidate, val url: String, val round: Int)
    private class Placed(val reference: CastReference, val round: Int)

    companion object {
        private const val TAG = "CastReferenceStore"
        /** Billed people that get references; episodes list regulars before guest stars (tvOS: 40). */
        const val MAX_REFERENCE_CANDIDATES = 40
        /** A portrait that failed isn't tried again before this (tvOS: 120 s). */
        const val FAILURE_RETRY_MILLIS = 120_000L
        private const val MAX_CONCURRENT_DOWNLOADS = 4
    }
}
