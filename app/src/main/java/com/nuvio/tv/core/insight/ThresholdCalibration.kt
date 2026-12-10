package com.nuvio.tv.core.insight

/**
 * Per-title thresholds from the cast's own portraits: how far apart one person's portraits are
 * (intra) against how close two different people's first portraits get (inter). Port of tvOS
 * `ActorRecognitionService.calibrateThresholdsIfNeeded`, computed in distance (1 - cosine) like there.
 *
 * It only ever tightens acceptance and loosens the margin relative to the defaults. tvOS skips it
 * for its SFace matcher, since portrait-to-portrait distances don't model the portrait-to-video
 * gap, and [ActorRecognitionConfig.calibrateThresholds] follows that by default.
 */
object ThresholdCalibration {

    /** Calibrated thresholds, or null when the references can't tell (too few portraits, or overlapping people). */
    fun calibrate(referencesByPerson: Map<Int, List<FloatArray>>, defaults: MatchThresholds): MatchThresholds? {
        val intra = ArrayList<Float>()
        for (embeddings in referencesByPerson.values) {
            for (i in 0 until embeddings.size - 1) {
                for (j in i + 1 until embeddings.size) intra += distance(embeddings[i], embeddings[j])
            }
        }
        if (intra.size < 2) return null
        val avgIntra = intra.average().toFloat()

        val primaries = referencesByPerson.values.mapNotNull { it.firstOrNull() }
        var minInter = Float.POSITIVE_INFINITY
        for (i in 0 until primaries.size - 1) {
            for (j in i + 1 until primaries.size) minInter = minOf(minInter, distance(primaries[i], primaries[j]))
        }
        if (minInter == Float.POSITIVE_INFINITY) minInter = avgIntra + 0.3f
        if (minInter <= avgIntra) return null

        val defaultAcceptanceDistance = 1f - defaults.acceptance
        val midpoint = (avgIntra + minInter) / 2f
        val acceptanceDistance = minOf(defaultAcceptanceDistance, maxOf(avgIntra + 0.08f, midpoint * 0.95f))
        val margin = minOf(defaults.margin, (minInter - avgIntra) * 0.25f)
        return MatchThresholds(acceptance = 1f - acceptanceDistance, margin = margin)
    }

    private fun distance(a: FloatArray, b: FloatArray): Float = maxOf(0f, 1f - FaceMatcher.cosine(a, b))
}
