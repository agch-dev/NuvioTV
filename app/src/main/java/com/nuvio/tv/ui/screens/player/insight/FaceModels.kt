package com.nuvio.tv.ui.screens.player.insight

import android.content.Context
import com.nuvio.tv.ui.screens.player.audiosync.asr.AsrModelFiles
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import javax.inject.Inject
import javax.inject.Singleton
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * The Actor Recognition models (YuNet 2023mar for detection, SFace 2021dec int8 for embedding,
 * about 10 MB together), kept in app storage and downloaded the first time [ensure] is called.
 * Nothing here downloads on its own: callers ask only when InSight opens with "Recognize actors"
 * on. When [ensure] returns null, InSight shows the TMDB cast only.
 */
@Singleton
class FaceModels @Inject constructor(
    @ApplicationContext context: Context,
    okHttpClient: OkHttpClient,
) {
    // No HTTP cache: the files are kept in app storage already.
    private val client = okHttpClient.newBuilder().cache(null).build()

    private val store = FaceModelStore(
        directory = File(context.filesDir, "insight/models/$PIN"),
        open = ::open,
        freeBytes = { context.filesDir.usableSpace },
        detector = YUNET,
        recognizer = SFACE,
    )

    /** The models when they're already downloaded; only stats the files, so cheap on any thread. */
    fun ready(): FaceModelPaths? = store.ready()

    /** The models, downloading the missing ones first; null when that fails or there is no space. */
    suspend fun ensure(): FaceModelPaths? = store.ensure()

    private fun open(url: String): InputStream {
        // OkHttp follows GitHub's redirect to its LFS host (media.githubusercontent.com).
        val response = client.newCall(Request.Builder().url(url).build()).execute()
        if (!response.isSuccessful) {
            response.close()
            throw IOException("HTTP ${response.code}")
        }
        val body = response.body ?: run { response.close(); throw IOException("empty response") }
        return object : FilterInputStream(body.byteStream()) {
            override fun close() = response.close()
        }
    }

    internal companion object {
        /** OpenCV Zoo commit the files are pinned to; also names the storage directory. */
        private const val COMMIT = "48b10fa505aeb51fbd127fc60a5c660040e823b7"
        private const val PIN = "opencv-zoo-48b10fa"
        private const val ZOO = "https://github.com/opencv/opencv_zoo/raw/$COMMIT/models"

        val YUNET = FaceModelFile(
            AsrModelFiles.Asset(
                "face_detection_yunet_2023mar.onnx", 232_589L,
                "8f2383e4dd3cfbb4553ea8718107fc0423210dc964f9f4280604804ed2552fa4",
            ),
            "$ZOO/face_detection_yunet/face_detection_yunet_2023mar.onnx",
        )
        val SFACE = FaceModelFile(
            AsrModelFiles.Asset(
                "face_recognition_sface_2021dec_int8.onnx", 9_896_933L,
                "2b0e941e6f16cc048c20aee0c8e31f569118f65d702914540f7bfdc14048d78a",
            ),
            "$ZOO/face_recognition_sface/face_recognition_sface_2021dec_int8.onnx",
        )
    }
}
