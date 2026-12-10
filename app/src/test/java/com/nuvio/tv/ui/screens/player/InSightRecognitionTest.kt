package com.nuvio.tv.ui.screens.player

import com.nuvio.tv.core.insight.CastCandidate
import com.nuvio.tv.core.insight.FaceModelPaths
import com.nuvio.tv.core.insight.RecognitionSession
import com.nuvio.tv.core.insight.RecognitionSessionStatus
import com.nuvio.tv.core.insight.RecognizedActor
import com.nuvio.tv.domain.model.MetaCastMember
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class InSightRecognitionTest {

    private val models = FaceModelPaths(File("yunet.onnx"), File("sface.onnx"))

    private class FakeSession : RecognitionSession {
        val events = mutableListOf<String>()
        override val recognized = MutableStateFlow<List<RecognizedActor>>(emptyList())
        override val status = MutableStateFlow(RecognitionSessionStatus.Loading)
        override fun start(isPlaying: Boolean) { events += "start($isPlaying)" }
        override fun onPlaybackPaused() { events += "paused" }
        override fun onPlaybackResumed() { events += "resumed" }
        override fun onSeek() { events += "seek" }
        override fun close() { events += "close" }
    }

    private class Harness {
        var enabled = true
        var modelsReady: FaceModelPaths? = null
        var models: FaceModelPaths? = null
        var ensureCalls = 0
        val sessions = mutableListOf<FakeSession>()
        var openFails = false
        val isPlaying = MutableStateFlow(true)
        var inThisScene: List<MetaCastMember> = emptyList()
        val statuses = mutableListOf<InSightRecognitionStatus>()
        var clock = 0L
        var ensureGate: CompletableDeferred<Unit>? = null
    }

    private fun TestScope.recognition(h: Harness) = InSightRecognition(
        scope = backgroundScope,
        isEnabled = { h.enabled },
        ensureModels = { h.ensureCalls++; h.ensureGate?.await(); h.models },
        openSession = {
            if (h.openFails) error("OpenCV missing")
            FakeSession().also { h.sessions += it }
        },
        isPlaying = h.isPlaying,
        publish = { h.inThisScene = it },
        now = { h.clock },
        modelsReady = { h.modelsReady },
        publishStatus = { h.statuses += it },
    )

    private fun actor(id: Int, name: String) = RecognizedActor(
        CastCandidate(id, name, "role $id", listOf("https://img/$id-a.jpg", "https://img/$id-b.jpg"))
    )

    @Test
    fun `setting off downloads no model and opens no session`() = runTest {
        val h = Harness().apply { enabled = false; models = this@InSightRecognitionTest.models }
        val recognition = recognition(h)

        recognition.open()
        runCurrent()

        assertEquals(0, h.ensureCalls)
        assertTrue(h.sessions.isEmpty())
    }

    @Test
    fun `setting on starts a session and lists who it recognizes as cast members`() = runTest {
        val h = Harness().apply { models = this@InSightRecognitionTest.models }
        val recognition = recognition(h)

        recognition.open()
        runCurrent()
        h.sessions.single().recognized.value = listOf(actor(6384, "Keanu Reeves"), actor(530, "Carrie-Anne Moss"))
        runCurrent()

        assertEquals(1, h.ensureCalls)
        assertEquals(listOf("start(true)"), h.sessions.single().events)
        assertEquals(
            listOf(
                MetaCastMember("Keanu Reeves", "role 6384", "https://img/6384-a.jpg", 6384),
                MetaCastMember("Carrie-Anne Moss", "role 530", "https://img/530-a.jpg", 530),
            ),
            h.inThisScene,
        )
    }

    @Test
    fun `opening while paused starts the session paused`() = runTest {
        val h = Harness().apply {
            models = this@InSightRecognitionTest.models
            isPlaying.value = false
        }
        val recognition = recognition(h)

        recognition.open()
        runCurrent()

        assertEquals(listOf("start(false)"), h.sessions.single().events)
    }

    @Test
    fun `closing stops the session and empties the scene`() = runTest {
        val h = Harness().apply { models = this@InSightRecognitionTest.models }
        val recognition = recognition(h)
        recognition.open()
        runCurrent()
        h.sessions.single().recognized.value = listOf(actor(1, "Lead"))
        runCurrent()

        recognition.close()
        runCurrent()

        assertEquals(listOf("start(true)", "close"), h.sessions.single().events)
        assertEquals(emptyList<MetaCastMember>(), h.inThisScene)
    }

    @Test
    fun `closing during the model download opens no session, and reopening starts a new one`() = runTest {
        val h = Harness().apply { models = this@InSightRecognitionTest.models; ensureGate = CompletableDeferred() }
        val recognition = recognition(h)
        recognition.open()
        runCurrent()

        recognition.close()
        h.ensureGate!!.complete(Unit)
        runCurrent()
        assertTrue(h.sessions.isEmpty())

        recognition.open()
        runCurrent()
        assertEquals(listOf("start(true)"), h.sessions.single().events)
    }

    @Test
    fun `closing twice or without opening is harmless`() = runTest {
        val h = Harness().apply { models = this@InSightRecognitionTest.models }
        val recognition = recognition(h)
        recognition.close()
        recognition.open()
        runCurrent()
        recognition.close()
        recognition.close()

        assertEquals(listOf("start(true)", "close"), h.sessions.single().events)
    }

    @Test
    fun `forwards pause, resume and seek to the open session`() = runTest {
        val h = Harness().apply { models = this@InSightRecognitionTest.models }
        val recognition = recognition(h)
        recognition.open()
        runCurrent()

        h.isPlaying.value = false
        runCurrent()
        recognition.onSeek()
        h.isPlaying.value = true
        runCurrent()

        assertEquals(listOf("start(true)", "paused", "seek", "resumed"), h.sessions.single().events)
    }

    @Test
    fun `seek and playback changes without an open session do nothing`() = runTest {
        val h = Harness().apply { models = this@InSightRecognitionTest.models }
        val recognition = recognition(h)
        recognition.open()
        runCurrent()
        recognition.close()

        recognition.onSeek()
        h.isPlaying.value = false
        runCurrent()

        assertEquals(listOf("start(true)", "close"), h.sessions.single().events)
    }

    @Test
    fun `a session that fails to open leaves the TMDB cast alone`() = runTest {
        val h = Harness().apply { models = this@InSightRecognitionTest.models; openFails = true }
        val recognition = recognition(h)

        recognition.open()
        runCurrent()

        assertEquals(emptyList<MetaCastMember>(), h.inThisScene)
        recognition.close()
        h.openFails = false
        recognition.open()
        runCurrent()
        assertEquals(listOf("start(true)"), h.sessions.single().events)
    }

    @Test
    fun `models that failed to download are not retried on every opening`() = runTest {
        val h = Harness().apply { models = null }
        val recognition = recognition(h)
        recognition.open()
        runCurrent()
        recognition.close()

        h.clock = InSightRecognition.MODEL_RETRY_BACKOFF_MS - 1
        recognition.open()
        runCurrent()
        recognition.close()
        assertEquals(1, h.ensureCalls)

        h.clock = InSightRecognition.MODEL_RETRY_BACKOFF_MS
        h.models = this@InSightRecognitionTest.models
        recognition.open()
        runCurrent()
        assertEquals(2, h.ensureCalls)
        assertEquals(listOf("start(true)"), h.sessions.single().events)
    }

    @Test
    fun `turning the setting off between openings stops recognition`() = runTest {
        val h = Harness().apply { models = this@InSightRecognitionTest.models }
        val recognition = recognition(h)
        recognition.open()
        runCurrent()
        recognition.close()

        h.enabled = false
        recognition.open()
        runCurrent()

        assertEquals(1, h.sessions.size)
        assertEquals(1, h.ensureCalls)
    }

    @Test
    fun `reports downloading models then recognizing then ready`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val h = Harness().apply {
            models = this@InSightRecognitionTest.models
            ensureGate = gate
        }
        val recognition = recognition(h)

        recognition.open()
        runCurrent()
        assertEquals(InSightRecognitionStatus.DownloadingModels, h.statuses.last())

        gate.complete(Unit)
        runCurrent()
        assertEquals(InSightRecognitionStatus.Recognizing, h.statuses.last())

        h.sessions.single().status.value = RecognitionSessionStatus.Ready
        runCurrent()
        assertEquals(InSightRecognitionStatus.Ready, h.statuses.last())
    }

    @Test
    fun `skips downloading status when models are already on disk`() = runTest {
        val h = Harness().apply {
            modelsReady = this@InSightRecognitionTest.models
            models = this@InSightRecognitionTest.models
        }
        val recognition = recognition(h)

        recognition.open()
        runCurrent()

        assertEquals(0, h.ensureCalls)
        assertTrue(InSightRecognitionStatus.DownloadingModels !in h.statuses)
        assertEquals(InSightRecognitionStatus.Recognizing, h.statuses.last())
    }

    @Test
    fun `closing resets status to pending rather than disabled so the cast never flashes on exit`() = runTest {
        val h = Harness().apply {
            modelsReady = this@InSightRecognitionTest.models
            models = this@InSightRecognitionTest.models
        }
        val recognition = recognition(h)
        recognition.open()
        runCurrent()

        recognition.close()
        runCurrent()

        assertEquals(InSightRecognitionStatus.Pending, h.statuses.last())
    }
}
