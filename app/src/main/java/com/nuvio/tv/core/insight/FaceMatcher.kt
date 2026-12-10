package com.nuvio.tv.core.insight

import kotlin.math.sqrt

/**
 * When a face counts as a cast member: its best cosine similarity reaches [acceptance], and beats
 * every other person's best by at least [margin].
 */
data class MatchThresholds(val acceptance: Float, val margin: Float) {
    companion object {
        /**
         * SFace int8 against TMDB portraits, as validated in the spike (3/3 leads, no false
         * positives). Same as tvOS's SFace defaults (distance 0.64 / 0.12, distance = 1 - cosine).
         */
        val SFACE_BASELINE = MatchThresholds(acceptance = 0.363f, margin = 0.12f)
    }
}

/** A face matched to [personId] (TMDB id) with [similarity], [margin] ahead of the next person. */
data class FaceMatch(val personId: Int, val similarity: Float, val margin: Float)

/** Cosine matching of face embeddings against the cast's references. Port of tvOS `matchFace`. */
object FaceMatcher {

    fun cosine(a: FloatArray, b: FloatArray): Float {
        if (a.size != b.size || a.isEmpty()) return 0f
        var dot = 0.0; var na = 0.0; var nb = 0.0
        for (i in a.indices) {
            dot += a[i] * b[i]; na += a[i] * a[i]; nb += b[i] * b[i]
        }
        if (na <= 0.0 || nb <= 0.0) return 0f
        return (dot / (sqrt(na) * sqrt(nb))).toFloat()
    }

    /** [v] scaled to unit length; null when it's zero or holds a non-finite value. */
    fun normalized(v: FloatArray): FloatArray? {
        var sum = 0.0
        for (x in v) {
            if (!x.isFinite()) return null
            sum += x * x
        }
        val norm = sqrt(sum)
        if (norm <= 1e-12) return null
        return FloatArray(v.size) { (v[it] / norm).toFloat() }
    }

    /**
     * The person [face] belongs to, or null when nobody clears [thresholds]. Each person scores by
     * their best-matching portrait; with a single candidate only the acceptance threshold applies.
     */
    fun match(face: FloatArray, referencesByPerson: Map<Int, List<FloatArray>>, thresholds: MatchThresholds): FaceMatch? {
        var bestId = 0
        var best = Float.NEGATIVE_INFINITY
        var second = Float.NEGATIVE_INFINITY
        for ((personId, embeddings) in referencesByPerson) {
            if (embeddings.isEmpty()) continue
            val score = embeddings.maxOf { cosine(face, it) }
            if (score > best) {
                second = best
                best = score
                bestId = personId
            } else if (score > second) {
                second = score
            }
        }
        if (best == Float.NEGATIVE_INFINITY || best < thresholds.acceptance) return null
        val margin = if (second == Float.NEGATIVE_INFINITY) best else best - second
        if (second != Float.NEGATIVE_INFINITY && margin < thresholds.margin) return null
        return FaceMatch(bestId, best, margin)
    }

    /** Highest-scoring candidate person IDs and their best cosine similarity, for diagnostics. */
    fun topCandidates(
        face: FloatArray,
        referencesByPerson: Map<Int, List<FloatArray>>,
        limit: Int = 2,
    ): List<Pair<Int, Float>> = referencesByPerson.entries
        .mapNotNull { (personId, embeddings) ->
            if (embeddings.isEmpty()) null else personId to embeddings.maxOf { cosine(face, it) }
        }
        .sortedByDescending { it.second }
        .take(limit)
}
