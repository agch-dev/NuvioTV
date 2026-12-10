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

    private val lead = SceneCastCandidate(tmdbId = 1, name = "Carrie-Anne Moss", character = "Trinity", portraitUrls = listOf("p1"))
    private val other = SceneCastCandidate(tmdbId = 2, name = "Hugo Weaving", character = "Agent Smith", portraitUrls = listOf("p2"))

    private val leadFace = floatArrayOf(1f, 0f, 0f)
    private val otherFace = floatArrayOf(0f, 1f, 0f)

    /** Every frame shows the lead with cosine 0.45: accepted, but too weak for a single frame. */
    private val weakLead = FaceMatcher.normalized(floatArrayOf(0.45f, 0f, 0.893f))!!

    private class FakePipeline(var faces: List<FloatArray>) : FacePipeline {
        override val modelId = "fake"
        var closed = false
        override fun embedFaces(
            frame: Bitmap,
            select: (faces: List<DetectedFace>, width: Int, height: Int) -> List<DetectedFace>,
        ): List<FloatArray> = if (closed) emptyList() else faces
        override fun embedLargestFace(portrait: Bitmap): FloatArray? = null
        override fun close() {
            closed = true
        }
    }

    private class Harness(val session: ActorRecognitionSession, val pipeline: FakePipeline) {
        var grabs = 0
        var playing = true
        var positionMs = 10_000L
        var referenceScope: CoroutineScope? = null
        val frames = mutableListOf<Bitmap>()
    }

    private fun TestScope.harness(
        faces: List<FloatArray>,
        playing: Boolean = true,
        pipelineLoads: Boolean = true,
    ): Harness {
        val pipeline = FakePipeline(faces)
        val references = MutableStateFlow(
            CastReferences(
                candidates = listOf(lead, other),
                references = listOf(CastReference(lead, "p1", leadFace), CastReference(other, "p2", otherFace)),
                isComplete = true,
            )
        )
        lateinit var harness: Harness
        val session = ActorRecognitionSession(
            scope = backgroundScope,
            loadPipeline = { if (pipelineLoads) pipeline else null },
            prepareReferences = { _, scope ->
                harness.referenceScope = scope
                references
            },
            grabFrame = {
                harness.grabs++
                mockk<Bitmap>(relaxed = true).also { harness.frames += it }
            },
            isPlaying = { harness.playing },
            positionMs = { harness.positionMs },
            workDispatcher = StandardTestDispatcher(testScheduler),
            release = { it.close() },
        )
        harness = Harness(session, pipeline).also { it.playing = playing }
        return harness
    }

    @Test
    fun `a lead seen on two samples shows with their cast details`() = runTest {
        val h = harness(listOf(weakLead))

        h.session.start()
        runCurrent()
        assertEquals(emptyList<RecognizedActor>(), h.session.recognized.value)

        h.positionMs = 11_500L
        advanceTimeBy(1_600)

        assertEquals(listOf(lead), h.session.recognized.value.map { it.person })
        h.frames.forEach { verify { it.recycle() } }
    }

    @Test
    fun `opened while paused, the one still is enough`() = runTest {
        val h = harness(listOf(weakLead), playing = false)

        h.session.start()
        advanceTimeBy(10_000)

        assertEquals(listOf(lead), h.session.recognized.value.map { it.person })
        assertEquals(1, h.grabs)
    }

    @Test
    fun `faces of people outside the cast stay unknown`() = runTest {
        val stranger = FaceMatcher.normalized(floatArrayOf(0.2f, 0.2f, 0.96f))!!
        val h = harness(listOf(stranger), playing = false)

        h.session.start()
        advanceTimeBy(10_000)

        assertEquals(emptyList<RecognizedActor>(), h.session.recognized.value)
    }

    @Test
    fun `closing stops sampling, cancels the references and frees the models`() = runTest {
        val h = harness(listOf(leadFace))
        h.session.start()
        advanceTimeBy(100)
        assertEquals(listOf(lead), h.session.recognized.value.map { it.person })

        h.session.close()
        val grabsAtClose = h.grabs
        advanceTimeBy(10_000)

        assertEquals(grabsAtClose, h.grabs)
        assertEquals(emptyList<RecognizedActor>(), h.session.recognized.value)
        assertTrue(h.pipeline.closed)
        assertFalse(h.referenceScope!!.isActive)
    }

    @Test
    fun `seeking clears the scene`() = runTest {
        val h = harness(listOf(leadFace))
        h.session.start()
        advanceTimeBy(100)
        h.pipeline.faces = emptyList()

        h.session.onSeek()
        runCurrent()

        assertEquals(emptyList<RecognizedActor>(), h.session.recognized.value)
    }

    @Test
    fun `models that fail to load leave only the TMDB cast and grab no frames`() = runTest {
        val h = harness(listOf(leadFace), pipelineLoads = false)

        h.session.start()
        advanceTimeBy(10_000)

        assertEquals(emptyList<RecognizedActor>(), h.session.recognized.value)
        assertEquals(0, h.grabs)
    }
}
