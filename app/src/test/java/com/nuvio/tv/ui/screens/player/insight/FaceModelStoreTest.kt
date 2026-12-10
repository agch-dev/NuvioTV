package com.nuvio.tv.ui.screens.player.insight

import com.nuvio.tv.ui.screens.player.audiosync.asr.AsrModelFiles
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class FaceModelStoreTest {
    @get:Rule val temporary = TemporaryFolder()

    private val detectorBytes = ByteArray(1_000) { (it % 7).toByte() }
    private val recognizerBytes = ByteArray(70_000) { (it % 13).toByte() }
    private val detector = model("detector.onnx", detectorBytes)
    private val recognizer = model("recognizer.onnx", recognizerBytes)
    private val served = mutableMapOf(detector.url to detectorBytes, recognizer.url to recognizerBytes)
    private val requested = ArrayList<String>()

    @Test
    fun firstUseDownloadsBothModelsAndThenTheyAreReady() = runBlocking {
        val directory = File(temporary.root, "models")
        val store = store(directory)
        assertNull(store.ready())

        val paths = assertNotNull(store.ensure())

        assertContentEquals(detectorBytes, paths.detector.readBytes())
        assertContentEquals(recognizerBytes, paths.recognizer.readBytes())
        assertEquals(paths, store.ready())
        assertEquals(listOf(detector.url, recognizer.url), requested)
    }

    @Test
    fun modelsAlreadyOnDiskAreNotDownloadedAgain() = runBlocking {
        val directory = temporary.newFolder()
        store(directory).ensure()
        requested.clear()

        assertNotNull(store(directory).ensure())
        assertEquals(emptyList(), requested)
    }

    @Test
    fun aCorruptDownloadLeavesNoModelAndReportsNotReady() = runBlocking {
        val directory = temporary.newFolder()
        served[recognizer.url] = recognizerBytes.copyOf().also { it[123] = 99 }

        assertNull(store(directory).ensure())
        assertNull(store(directory).ready())
        assertEquals(listOf(detector.asset.name), directory.list()!!.sorted())
    }

    @Test
    fun aFailedConnectionReportsNotReady() = runBlocking {
        val directory = temporary.newFolder()
        val store = FaceModelStore(
            directory = directory,
            open = { throw IOException("offline") },
            freeBytes = { Long.MAX_VALUE },
            detector = detector,
            recognizer = recognizer,
        )

        assertNull(store.ensure())
        assertNull(store.ready())
    }

    @Test
    fun withoutRoomForTheMissingModelsNothingIsDownloaded() = runBlocking {
        val directory = temporary.newFolder()
        val needed = (detectorBytes.size + recognizerBytes.size).toLong()

        assertNull(store(directory, freeBytes = needed - 1).ensure())
        assertEquals(emptyList(), requested)
        assertNull(store(directory).ready())
    }

    @Test
    fun concurrentCallersShareOneDownload() = runBlocking {
        val directory = temporary.newFolder()
        val store = store(directory)

        val results = List(3) { async { store.ensure() } }.awaitAll()

        results.forEach { assertNotNull(it) }
        assertEquals(listOf(detector.url, recognizer.url), requested)
    }

    @Test
    fun pinsYuNet2023marAndInt8SFace2021decAtTheSpikeCommit() {
        val commit = "48b10fa505aeb51fbd127fc60a5c660040e823b7"
        assertEquals(
            AsrModelFiles.Asset(
                "face_detection_yunet_2023mar.onnx", 232_589L,
                "8f2383e4dd3cfbb4553ea8718107fc0423210dc964f9f4280604804ed2552fa4",
            ),
            FaceModels.YUNET.asset,
        )
        assertEquals(
            AsrModelFiles.Asset(
                "face_recognition_sface_2021dec_int8.onnx", 9_896_933L,
                "2b0e941e6f16cc048c20aee0c8e31f569118f65d702914540f7bfdc14048d78a",
            ),
            FaceModels.SFACE.asset,
        )
        assertEquals(
            "https://github.com/opencv/opencv_zoo/raw/$commit/models/face_detection_yunet/face_detection_yunet_2023mar.onnx",
            FaceModels.YUNET.url,
        )
        assertEquals(
            "https://github.com/opencv/opencv_zoo/raw/$commit/models/face_recognition_sface/face_recognition_sface_2021dec_int8.onnx",
            FaceModels.SFACE.url,
        )
    }

    private fun store(directory: File, freeBytes: Long = Long.MAX_VALUE) = FaceModelStore(
        directory = directory,
        open = { url ->
            requested += url
            ByteArrayInputStream(served.getValue(url)) as InputStream
        },
        freeBytes = { freeBytes },
        detector = detector,
        recognizer = recognizer,
    )

    private fun model(name: String, bytes: ByteArray) = FaceModelFile(
        asset = AsrModelFiles.Asset(
            name, bytes.size.toLong(),
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) },
        ),
        url = "https://models.test/$name",
    )
}
