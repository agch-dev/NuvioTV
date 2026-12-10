package com.nuvio.tv.core.insight

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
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
        val candidates = castProvider.withExtraPortraits(cast().take(MAX_REFERENCE_CANDIDATES))
        val billing = candidates.withIndex().associate { (index, person) -> person.tmdbId to index }

        // What's already known about these people, from this or earlier titles.
        val known = candidates.flatMap { person ->
            cache.get(embedder.modelId, person.tmdbId).map { (url, embedding) -> Placed(CastReference(person, url, embedding), round = 0) }
        }
        val placed = known.toMutableList()
        fun publish(isComplete: Boolean) {
            val ordered = placed.sortedWith(compareBy({ it.round }, { billing[it.reference.person.tmdbId] }))
            state.value = CastReferences(candidates, ordered.map { it.reference }, isComplete)
        }
        publish(isComplete = false)

        // Missing portraits, by rounds: everyone's first portrait, then everyone's second...
        val knownUrls = known.mapTo(HashSet()) { it.reference.portraitUrl }
        val pending = candidates
            .flatMap { person -> person.portraitUrls.withIndex().map { (round, url) -> Pending(person, url, round) } }
            .filter { it.url !in knownUrls && !recentlyFailed(it.url) }
            .sortedWith(compareBy({ it.round }, { billing[it.person.tmdbId] }))

        val downloads = Semaphore(MAX_CONCURRENT_DOWNLOADS)
        val embedding = Mutex()
        val publishing = Mutex()
        coroutineScope {
            pending.map { item ->
                launch {
                    val bytes = downloads.withPermit { downloader.download(item.url) }
                    val vector = bytes?.let { embedding.withLock { embedSafely(embedder, it) } }
                    if (vector == null) {
                        ensureActive() // Cancelled downloads aren't failures.
                        failedPortraits[item.url] = clock()
                        return@launch
                    }
                    failedPortraits.remove(item.url)
                    cache.put(embedder.modelId, item.person.tmdbId, item.url, vector)
                    publishing.withLock {
                        placed += Placed(CastReference(item.person, item.url, vector), item.round)
                        publish(isComplete = false)
                    }
                }
            }
        }
        publish(isComplete = true)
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
