package com.nuvio.tv.core.insight

import android.graphics.Bitmap
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ActorRecognitionSessionTest {

    private val lead = CastCandidate(tmdbId = 1, name = "Carrie-Anne Moss", character = "Trinity", portraitUrls = listOf("p1"))
    private val other = CastCandidate(tmdbId = 2, name = "Hugo Weaving", character = "Agent Smith", portraitUrls = listOf("p2"))

    private val leadFace = floatArrayOf(1f, 0f, 0f)
    private val otherFace = floatArrayOf(0f, 1f, 0f)

    /** Every frame shows the lead with cosine 0.45: accepted, but too weak for a single frame. */
    private val weakLead = FaceMatcher.normalized(floatArrayOf(0.45f, 0f, 0.893f))!!

    private class FakePipeline(private val faces: () -> List<FloatArray>) : FacePipeline {
        override val modelId = "fake"
        var closed = false
        override fun embedFaces(
            frame: Bitmap,
            select: (faces: List<DetectedFace>, width: Int, height: Int) -> List<DetectedFace>,
        ): List<FloatArray> = if (closed) emptyList() else faces()
        override fun embedLargestFace(portrait: Bitmap): FloatArray? = null
        override fun close() {
            closed = true
        }
    }

    private class Harness {
        lateinit var session: ActorRecognitionSession
        var faces: List<FloatArray> = emptyList()
        val pipelines = mutableListOf<FakePipeline>()
        val pipeline get() = pipelines.last()
        var grabs = 0
        var loadAttempts = 0
        var framesReleased = 0
        var positionMs = 10_000L
        var referenceScope: CoroutineScope? = null
        val frames = mutableListOf<Bitmap>()
    }

    private fun TestScope.harness(
        faces: List<FloatArray>,
        pipelineLoads: Boolean = true,
    ): Harness {
        val h = Harness().also { it.faces = faces }
        val references = MutableStateFlow(
            CastReferences(
                candidates = listOf(lead, other),
                references = listOf(CastReference(lead, "p1", leadFace), CastReference(other, "p2", otherFace)),
                isComplete = true,
            )
        )
        h.session = ActorRecognitionSession(
            scope = backgroundScope,
            loadPipeline = { h.loadAttempts++; if (pipelineLoads) FakePipeline { h.faces }.also { h.pipelines += it } else null },
            prepareReferences = { _, scope ->
                h.referenceScope = scope
                references
            },
            grabFrame = {
                h.grabs++
                mockk<Bitmap>(relaxed = true).also { h.frames += it }
            },
            releaseFrames = { h.framesReleased++ },
            positionMs = { h.positionMs },
            workDispatcher = StandardTestDispatcher(testScheduler),
            release = { it.close() },
        )
        return h
    }

    @Test
    fun `a lead seen on two samples shows with their cast details`() = runTest {
        val h = harness(listOf(weakLead))

        h.session.start(isPlaying = true)
        runCurrent()
        assertEquals(emptyList<RecognizedActor>(), h.session.recognized.value)

        h.positionMs = 11_500L
        advanceTimeBy(1_600)

        assertEquals(listOf(lead), h.session.recognized.value.map { it.person })
        h.frames.forEach { verify { it.recycle() } }
    }

    @Test
    fun `opened while paused, the one still is enough`() = runTest {
        val h = harness(listOf(weakLead))

        h.session.start(isPlaying = false)
        advanceTimeBy(10_000)

        assertEquals(listOf(lead), h.session.recognized.value.map { it.person })
        assertEquals(1, h.grabs)
    }

    @Test
    fun `faces of people outside the cast stay unknown`() = runTest {
        val stranger = FaceMatcher.normalized(floatArrayOf(0.2f, 0.2f, 0.96f))!!
        val h = harness(listOf(stranger))

        h.session.start(isPlaying = false)
        advanceTimeBy(10_000)

        assertEquals(emptyList<RecognizedActor>(), h.session.recognized.value)
    }

    @Test
    fun `closing stops sampling, releases the frame source, cancels the references and frees the models`() = runTest {
        val h = harness(listOf(leadFace))
        h.session.start(isPlaying = true)
        advanceTimeBy(100)
        assertEquals(listOf(lead), h.session.recognized.value.map { it.person })

        h.session.close()
        val grabsAtClose = h.grabs
        advanceTimeBy(10_000)

        assertEquals(grabsAtClose, h.grabs)
        assertEquals(1, h.framesReleased)
        assertEquals(emptyList<RecognizedActor>(), h.session.recognized.value)
        assertTrue(h.pipeline.closed)
        assertFalse(h.referenceScope!!.isActive)
    }

    @Test
    fun `seeking clears the scene, and the new scene is sampled once the seek has settled`() = runTest {
        val h = harness(listOf(leadFace))
        h.session.start(isPlaying = true)
        advanceTimeBy(100)
        val grabsBeforeSeek = h.grabs

        h.session.onSeek()
        advanceTimeBy(InSightSampler.SEEK_SETTLE_MILLIS - 200)
        assertEquals(emptyList<RecognizedActor>(), h.session.recognized.value)
        assertEquals(grabsBeforeSeek, h.grabs)

        advanceTimeBy(300)
        assertEquals(listOf(lead), h.session.recognized.value.map { it.person })
    }

    @Test
    fun `a minute paused frees the models, and resuming loads them again`() = runTest {
        val h = harness(listOf(leadFace))
        h.session.start(isPlaying = false)
        advanceTimeBy(InSightSampler.IDLE_MILLIS + 1_000)

        assertEquals(1, h.pipelines.size)
        assertTrue(h.pipeline.closed)
        assertFalse(h.referenceScope!!.isActive)
        assertEquals(listOf(lead), h.session.recognized.value.map { it.person })

        h.session.onPlaybackResumed()
        advanceTimeBy(100)

        assertEquals(2, h.pipelines.size)
        assertFalse(h.pipeline.closed)
        assertEquals(2, h.grabs)
        assertEquals(listOf(lead), h.session.recognized.value.map { it.person })
    }

    @Test
    fun `models that fail to load leave only the TMDB cast and grab no frames`() = runTest {
        val h = harness(listOf(leadFace), pipelineLoads = false)

        h.session.start(isPlaying = true)
        advanceTimeBy(10_000)

        assertEquals(emptyList<RecognizedActor>(), h.session.recognized.value)
        assertEquals(0, h.grabs)
        assertEquals(1, h.loadAttempts)
        assertEquals(RecognitionSessionStatus.Unavailable, h.session.status.value)
    }

    @Test
    fun `paused still rematches when the actor's reference arrives after the initial sample`() = runTest {
        val refsFlow = MutableStateFlow(
            CastReferences(
                candidates = listOf(lead, other),
                references = listOf(CastReference(other, "p2", otherFace)),
                isComplete = false,
            )
        )
        var grabs = 0
        val session = ActorRecognitionSession(
            scope = backgroundScope,
            loadPipeline = { FakePipeline { listOf(weakLead) } },
            prepareReferences = { _, _ -> refsFlow },
            grabFrame = { grabs++; mockk<Bitmap>(relaxed = true) },
            releaseFrames = {},
            positionMs = { 10_000L },
            workDispatcher = StandardTestDispatcher(testScheduler),
            release = { it.close() },
        )

        session.start(isPlaying = false)
        advanceTimeBy(1_000)
        assertEquals(1, grabs)
        assertEquals(emptyList<RecognizedActor>(), session.recognized.value)
        assertEquals(RecognitionSessionStatus.Loading, session.status.value)

        // Lead's portrait finishes embedding later: paused embeddings rematch without grabbing again.
        refsFlow.value = CastReferences(
            candidates = listOf(lead, other),
            references = listOf(CastReference(other, "p2", otherFace), CastReference(lead, "p1", leadFace)),
            isComplete = true,
        )
        runCurrent()

        assertEquals(1, grabs)
        assertEquals(listOf(lead), session.recognized.value.map { it.person })
        assertEquals(RecognitionSessionStatus.Ready, session.status.value)
    }

    @Test
    fun `empty episode cast settles immediately as ready without grabbing frames`() = runTest {
        val refsFlow = MutableStateFlow(CastReferences(candidates = emptyList(), references = emptyList(), isComplete = true))
        var grabs = 0
        val session = ActorRecognitionSession(
            scope = backgroundScope,
            loadPipeline = { FakePipeline { listOf(leadFace) } },
            prepareReferences = { _, _ -> refsFlow },
            grabFrame = { grabs++; mockk<Bitmap>(relaxed = true) },
            releaseFrames = {},
            positionMs = { 10_000L },
            workDispatcher = StandardTestDispatcher(testScheduler),
            release = { it.close() },
        )

        session.start(isPlaying = false)
        runCurrent()

        assertEquals(0, grabs)
        assertEquals(RecognitionSessionStatus.Ready, session.status.value)
        assertEquals(emptyList<RecognizedActor>(), session.recognized.value)
    }
}
