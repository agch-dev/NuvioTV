package com.nuvio.tv.core.insight

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

class FaceMatcherTest {

    /** A unit vector in the plane at [degrees]; the cosine between two of them is cos(angle between). */
    private fun at(degrees: Double) = Math.toRadians(degrees).let { floatArrayOf(cos(it).toFloat(), sin(it).toFloat(), 0f) }

    private val thresholds = MatchThresholds(acceptance = 0.363f, margin = 0.12f)

    @Test
    fun `cosine of identical and orthogonal vectors`() {
        assertEquals(1f, FaceMatcher.cosine(floatArrayOf(1f, 2f, 3f), floatArrayOf(1f, 2f, 3f)), 1e-6f)
        assertEquals(0f, FaceMatcher.cosine(floatArrayOf(1f, 0f), floatArrayOf(0f, 1f)), 1e-6f)
        assertEquals(0f, FaceMatcher.cosine(floatArrayOf(0f, 0f), floatArrayOf(0f, 1f)), 1e-6f)
    }

    @Test
    fun `normalizing gives a unit vector and rejects zero or non-finite ones`() {
        val n = FaceMatcher.normalized(floatArrayOf(3f, 4f))!!
        assertEquals(0.6f, n[0], 1e-6f)
        assertEquals(0.8f, n[1], 1e-6f)
        assertNull(FaceMatcher.normalized(floatArrayOf(0f, 0f)))
        assertNull(FaceMatcher.normalized(floatArrayOf(Float.NaN, 1f)))
    }

    @Test
    fun `a person scores by their best portrait`() {
        // Person 1: one portrait at 80 degrees (cos 0.17) and one at 10 degrees (cos 0.98).
        // Person 2: one portrait at 60 degrees (cos 0.5).
        val match = FaceMatcher.match(
            face = at(0.0),
            referencesByPerson = mapOf(1 to listOf(at(80.0), at(10.0)), 2 to listOf(at(60.0))),
            thresholds = thresholds,
        )

        assertNotNull(match)
        assertEquals(1, match!!.personId)
        assertEquals(0.985f, match.similarity, 1e-3f)
        assertEquals(0.985f - 0.5f, match.margin, 1e-3f)
    }

    @Test
    fun `two people too close to tell apart is no match`() {
        // cos 0.77 vs 0.71: margin 0.06 < 0.12.
        val match = FaceMatcher.match(
            face = at(0.0),
            referencesByPerson = mapOf(1 to listOf(at(40.0)), 2 to listOf(at(45.0))),
            thresholds = thresholds,
        )

        assertNull(match)
    }

    @Test
    fun `best person below the acceptance threshold is no match`() {
        // cos(70 degrees) = 0.342 < 0.363, even though nobody else is close.
        val match = FaceMatcher.match(
            face = at(0.0),
            referencesByPerson = mapOf(1 to listOf(at(70.0)), 2 to listOf(at(180.0))),
            thresholds = thresholds,
        )

        assertNull(match)
    }

    @Test
    fun `the spike's weakest true lead passes the baseline thresholds`() {
        // Hugo Weaving in The Matrix: cos 0.37 against his portrait, runner-up 0.18 below.
        val match = FaceMatcher.match(
            face = at(0.0),
            referencesByPerson = mapOf(1 to listOf(at(68.0)), 2 to listOf(at(79.5))),
            thresholds = thresholds,
        )

        assertEquals(1, match?.personId)
    }

    @Test
    fun `a lone candidate needs only the acceptance threshold`() {
        val match = FaceMatcher.match(
            face = at(0.0),
            referencesByPerson = mapOf(7 to listOf(at(60.0))),
            thresholds = thresholds,
        )

        assertEquals(7, match?.personId)
    }

    @Test
    fun `no references is no match`() {
        assertNull(FaceMatcher.match(at(0.0), emptyMap(), thresholds))
        assertNull(FaceMatcher.match(at(0.0), mapOf(1 to emptyList()), thresholds))
    }
}
