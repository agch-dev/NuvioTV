package com.nuvio.tv.core.insight

/** A face YuNet found in a frame, in that frame's pixels. */
class DetectedFace(
    /** x, y, width, height. */
    val box: FloatArray,
    /** Right eye, left eye, nose tip, right mouth corner, left mouth corner as x0,y0..x4,y4. */
    val landmarks: FloatArray,
    val score: Float,
) {
    val area: Float get() = box[2] * box[3]
}

/**
 * Which detected faces are worth embedding: big enough, not cut by the frame edge, and not
 * stretched. Same rules as tvOS `ActorRecognitionService.analyzeFrame`.
 */
object FaceQuality {

    private const val MIN_RELATIVE_SIZE = 0.035f
    private const val MIN_SHORT_SIDE_PX = 24f
    private const val MIN_LONG_SIDE_PX = 30f
    private const val EDGE_MARGIN = 0.005f
    private const val MIN_ASPECT = 0.55f
    private const val MAX_ASPECT = 2.2f

    fun isUsable(face: DetectedFace, frameWidth: Int, frameHeight: Int): Boolean {
        if (frameWidth <= 0 || frameHeight <= 0) return false
        val (x, y, w, h) = face.box.let { listOf(it[0], it[1], it[2], it[3]) }
        val relW = w / frameWidth
        val relH = h / frameHeight
        val largeEnough = (relW >= MIN_RELATIVE_SIZE || relH >= MIN_RELATIVE_SIZE) &&
            minOf(w, h) >= MIN_SHORT_SIDE_PX && maxOf(w, h) >= MIN_LONG_SIDE_PX
        val left = x / frameWidth
        val top = y / frameHeight
        val inside = left > EDGE_MARGIN && left + relW < 1f - EDGE_MARGIN &&
            top > EDGE_MARGIN && top + relH < 1f - EDGE_MARGIN
        val aspect = h / maxOf(1f, w)
        return largeEnough && inside && aspect in MIN_ASPECT..MAX_ASPECT
    }

    /** The [max] largest of [faces], largest first: each embedding costs ~190 ms on the Chromecast 4K. */
    fun largest(faces: List<DetectedFace>, max: Int): List<DetectedFace> =
        faces.sortedByDescending { it.area }.take(max)
}
