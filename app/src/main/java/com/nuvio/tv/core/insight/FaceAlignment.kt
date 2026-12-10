package com.nuvio.tv.core.insight

/**
 * Least-squares similarity transform (rotation + uniform scale + translation) from YuNet's five
 * landmarks onto SFace's 112x112 template. Port of tvOS `SceneCoreMLFacePipeline.similarityTransform`;
 * the spike measured it within 0.012 cosine of OpenCV's own `alignCrop`.
 */
object FaceAlignment {

    /** Side of SFace's aligned input, in pixels. */
    const val TEMPLATE_SIZE = 112

    /** SFace template: right eye, left eye, nose tip, right mouth corner, left mouth corner (x, y pairs). */
    val SFACE_TARGETS = floatArrayOf(
        38.2946f, 51.6963f,
        73.5318f, 51.5014f,
        56.0252f, 71.7366f,
        41.5493f, 92.3655f,
        70.7299f, 92.2041f,
    )

    /** Forward map: x' = a*x - b*y + tx, y' = b*x + a*y + ty. */
    data class SimilarityTransform(val a: Float, val b: Float, val tx: Float, val ty: Float) {
        fun map(x: Float, y: Float): Pair<Float, Float> = (a * x - b * y + tx) to (b * x + a * y + ty)

        /** The 2x3 matrix row by row, as `Imgproc.warpAffine` takes it. */
        fun affineRows(): DoubleArray = doubleArrayOf(
            a.toDouble(), -b.toDouble(), tx.toDouble(),
            b.toDouble(), a.toDouble(), ty.toDouble(),
        )
    }

    /** Maps a face's five landmarks (x0,y0..x4,y4, YuNet order) onto [SFACE_TARGETS]. */
    fun toTemplate(landmarks: FloatArray): SimilarityTransform? = similarityTransform(landmarks, SFACE_TARGETS)

    /** [source] and [destination] are x0,y0..x4,y4. Null for degenerate or non-finite input. */
    fun similarityTransform(source: FloatArray, destination: FloatArray): SimilarityTransform? {
        if (source.size != 10 || destination.size != 10) return null
        if (source.any { !it.isFinite() }) return null
        var smx = 0.0; var smy = 0.0; var dmx = 0.0; var dmy = 0.0
        for (p in 0 until 5) {
            smx += source[2 * p]; smy += source[2 * p + 1]
            dmx += destination[2 * p]; dmy += destination[2 * p + 1]
        }
        smx /= 5; smy /= 5; dmx /= 5; dmy /= 5
        var numA = 0.0; var numB = 0.0; var den = 0.0
        for (p in 0 until 5) {
            val sx = source[2 * p] - smx
            val sy = source[2 * p + 1] - smy
            val dx = destination[2 * p] - dmx
            val dy = destination[2 * p + 1] - dmy
            numA += sx * dx + sy * dy
            numB += sx * dy - sy * dx
            den += sx * sx + sy * sy
        }
        if (den <= 1e-12) return null
        val a = numA / den
        val b = numB / den
        val tx = dmx - (a * smx - b * smy)
        val ty = dmy - (b * smx + a * smy)
        if (!a.isFinite() || !b.isFinite() || !tx.isFinite() || !ty.isFinite() || a * a + b * b <= 1e-12) return null
        return SimilarityTransform(a.toFloat(), b.toFloat(), tx.toFloat(), ty.toFloat())
    }
}
