package com.nuvio.tv.core.insight

import android.graphics.Bitmap
import android.os.Process
import android.util.Log
import org.opencv.android.OpenCVLoader
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import org.opencv.objdetect.FaceDetectorYN
import org.opencv.objdetect.FaceRecognizerSF

/** Face detection + embedding for Actor Recognition. Thread-safe; [close] frees the models. */
interface FacePipeline {
    /** Tells cached embeddings of different models apart (see [PersonEmbeddingCache]). */
    val modelId: String

    /**
     * Detects the faces in [frame], keeps the ones [select] picks (given the frame's width and
     * height), and returns their L2-normalized embeddings. Empty after [close].
     */
    fun embedFaces(frame: Bitmap, select: (faces: List<DetectedFace>, width: Int, height: Int) -> List<DetectedFace>): List<FloatArray>

    /** Embedding of the largest face of a portrait; null when there's none, or after [close]. */
    fun embedLargestFace(portrait: Bitmap): FloatArray?

    /** Frees the native models once the call in flight (if any) returns. Blocks; call it off the main thread. */
    fun close()
}

/**
 * YuNet 2023mar + SFace 2021dec int8 on OpenCV 4.12 DNN, as validated in the spike
 * (`docs/adr/0001-on-device-actor-recognition.md`). Alignment uses our ported [FaceAlignment].
 *
 * OpenCV's `FaceDetectorYN`/`FaceRecognizerSF` wrappers free their native side only in
 * `finalize()`, so [close] drops them and runs one collection and finalization; without that every
 * open stacks another ~25 MB set of models in native memory. That happens only when the models are
 * freed, never while sampling, and [closeInBackground] keeps it on a background-priority thread.
 */
class OpenCvFacePipeline private constructor(
    private var detector: FaceDetectorYN?,
    private var recognizer: FaceRecognizerSF?,
    private val detectLongSide: Int,
) : FacePipeline {

    override val modelId: String = MODEL_ID

    private val lock = Any()

    override fun embedFaces(
        frame: Bitmap,
        select: (faces: List<DetectedFace>, width: Int, height: Int) -> List<DetectedFace>,
    ): List<FloatArray> = synchronized(lock) {
        val detector = detector ?: return emptyList()
        val recognizer = recognizer ?: return emptyList()
        val startNs = System.nanoTime()
        val bgr = toBgr(frame)
        try {
            val detected = detect(detector, bgr)
            val faces = select(detected, bgr.cols(), bgr.rows())
            val embeddings = faces.mapNotNull { embed(recognizer, bgr, it) }
            val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
            Log.d(
                TAG,
                "embedFaces: frame=${bgr.cols()}x${bgr.rows()} detected=${detected.size} " +
                    "usable=${faces.size} embedded=${embeddings.size} ms=$elapsedMs" +
                    if (detected.isNotEmpty() && faces.isEmpty()) {
                        " rejected=" + detected.take(3).joinToString(",") {
                            "%.0fx%.0f@(%.0f,%.0f):%.2f".format(it.box[2], it.box[3], it.box[0], it.box[1], it.score)
                        }
                    } else {
                        ""
                    }
            )
            embeddings
        } finally {
            bgr.release()
        }
    }

    override fun embedLargestFace(portrait: Bitmap): FloatArray? = synchronized(lock) {
        val detector = detector ?: return null
        val recognizer = recognizer ?: return null
        val bgr = toBgr(portrait)
        try {
            val face = detect(detector, bgr).maxByOrNull { it.area } ?: return null
            embed(recognizer, bgr, face)
        } finally {
            bgr.release()
        }
    }

    override fun close() {
        synchronized(lock) {
            if (detector == null && recognizer == null) return
            detector = null
            recognizer = null
        }
        collectNative()
    }

    /** ARGB bitmap to the BGR Mat both models expect. Caller releases. */
    private fun toBgr(bitmap: Bitmap): Mat {
        val rgba = Mat()
        Utils.bitmapToMat(bitmap, rgba)
        val bgr = Mat()
        Imgproc.cvtColor(rgba, bgr, Imgproc.COLOR_RGBA2BGR)
        rgba.release()
        return bgr
    }

    /** Runs YuNet on a copy of [bgr] whose long side is at most [detectLongSide], mapped back to [bgr] pixels. */
    private fun detect(detector: FaceDetectorYN, bgr: Mat): List<DetectedFace> {
        val scale = minOf(1.0, detectLongSide.toDouble() / maxOf(bgr.cols(), bgr.rows()))
        val input = if (scale < 1.0) {
            Mat().also { Imgproc.resize(bgr, it, Size(bgr.cols() * scale, bgr.rows() * scale), 0.0, 0.0, Imgproc.INTER_AREA) }
        } else {
            bgr
        }
        val out = Mat()
        try {
            detector.setInputSize(Size(input.cols().toDouble(), input.rows().toDouble()))
            detector.detect(input, out)
            val faces = ArrayList<DetectedFace>(out.rows())
            val row = FloatArray(15)
            val inv = (1.0 / scale).toFloat()
            for (r in 0 until out.rows()) {
                out.get(r, 0, row)
                faces += DetectedFace(
                    box = FloatArray(4) { row[it] * inv },
                    landmarks = FloatArray(10) { row[4 + it] * inv },
                    score = row[14],
                )
            }
            return faces
        } finally {
            out.release()
            if (input !== bgr) input.release()
        }
    }

    private fun embed(recognizer: FaceRecognizerSF, bgr: Mat, face: DetectedFace): FloatArray? {
        val transform = FaceAlignment.toTemplate(face.landmarks) ?: return null
        val matrix = Mat(2, 3, CvType.CV_64F)
        val aligned = Mat()
        val feature = Mat()
        try {
            matrix.put(0, 0, *transform.affineRows())
            val size = FaceAlignment.TEMPLATE_SIZE.toDouble()
            Imgproc.warpAffine(bgr, aligned, matrix, Size(size, size))
            recognizer.feature(aligned, feature)
            val values = FloatArray(feature.total().toInt())
            feature.get(0, 0, values)
            return FaceMatcher.normalized(values)
        } finally {
            feature.release()
            aligned.release()
            matrix.release()
        }
    }

    companion object {
        private const val TAG = "InSightPipeline"
        const val MODEL_ID = "yunet-2023mar+sface-2021dec-int8"

        /**
         * Loads both models (~0.2–1.2 s and +25 MB on the Chromecast 4K). Null when OpenCV or a
         * model can't load (e.g. x86, whose OpenCV libs aren't packaged); InSight then shows the
         * TMDB cast only. Call it off the main thread.
         */
        fun load(models: FaceModelPaths, threads: Int = 4, detectLongSide: Int = 640): OpenCvFacePipeline? = try {
            val startNs = System.nanoTime()
            check(OpenCVLoader.initLocal()) { "OpenCV native library failed to load" }
            Core.setNumThreads(threads)
            val detector = FaceDetectorYN.create(models.detector.absolutePath, "", Size(320.0, 320.0), 0.6f, 0.3f, 5000)
            val recognizer = FaceRecognizerSF.create(models.recognizer.absolutePath, "")
            Log.d(TAG, "Face models loaded in ${(System.nanoTime() - startNs) / 1_000_000L} ms (threads=$threads)")
            OpenCvFacePipeline(detector, recognizer, detectLongSide)
        } catch (e: Throwable) {
            // UnsatisfiedLinkError on ABIs without OpenCV, CvException on a broken model.
            // A wrapper created before the failure is freed by the next ordinary collection: no
            // forced GC on the work thread while the video plays.
            Log.w(TAG, "Face models failed to load: ${e.message}")
            null
        }

        /**
         * [FacePipeline.close] on a background-priority thread of its own: it waits for a native
         * call in flight and then collects the dropped wrappers, neither of which may hold up the
         * caller (the player's main thread) or playback.
         */
        fun closeInBackground(pipeline: FacePipeline) {
            Thread({
                Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
                pipeline.close()
            }, "InSightRelease").start()
        }

        /** Once per release: the collection finds the dropped wrappers, finalization frees their native side. */
        private fun collectNative() {
            System.gc()
            System.runFinalization()
        }
    }
}
