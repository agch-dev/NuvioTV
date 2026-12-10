package com.nuvio.tv.core.insight

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

class ThresholdCalibrationTest {

    private fun at(degrees: Double) = Math.toRadians(degrees).let { floatArrayOf(cos(it).toFloat(), sin(it).toFloat(), 0f) }

    private val defaults = MatchThresholds.SFACE_BASELINE

    @Test
    fun `a well separated cast tightens acceptance and keeps the default margin`() {
        // Intra distance 1 - cos(20) = 0.0603 per person; inter distance between primaries 1 - cos(90) = 1.
        // Acceptance distance = min(0.637, max(0.0603 + 0.08, 0.95 * (0.0603 + 1) / 2)) = 0.5036.
        val calibrated = ThresholdCalibration.calibrate(
            mapOf(1 to listOf(at(0.0), at(20.0)), 2 to listOf(at(90.0), at(110.0))),
            defaults,
        )!!

        assertEquals(1f - 0.503646f, calibrated.acceptance, 1e-4f)
        assertEquals(0.12f, calibrated.margin, 1e-5f)
    }

    @Test
    fun `lookalike leads lower the margin to a quarter of the gap`() {
        // Intra 1 - cos(10) = 0.01519; inter 1 - cos(40) = 0.23396.
        // Acceptance distance = max(0.0952, 0.95 * 0.124574) = 0.118345; margin = 0.25 * (0.23396 - 0.01519).
        val calibrated = ThresholdCalibration.calibrate(
            mapOf(1 to listOf(at(0.0), at(10.0)), 2 to listOf(at(40.0), at(50.0))),
            defaults,
        )!!

        assertEquals(1f - 0.118345f, calibrated.acceptance, 1e-4f)
        assertEquals(0.054691f, calibrated.margin, 1e-4f)
    }

    @Test
    fun `calibration never accepts more than the defaults`() {
        // Portraits of one person far apart: intra 1 - cos(80) = 0.826, so the midpoint lands past the default.
        val calibrated = ThresholdCalibration.calibrate(
            mapOf(1 to listOf(at(0.0), at(80.0)), 2 to listOf(at(180.0), at(260.0))),
            defaults,
        )!!

        assertEquals(defaults.acceptance, calibrated.acceptance, 1e-4f)
    }

    @Test
    fun `fewer than two same-person pairs leaves the defaults`() {
        assertNull(
            ThresholdCalibration.calibrate(
                mapOf(1 to listOf(at(0.0), at(10.0)), 2 to listOf(at(90.0)), 3 to listOf(at(180.0))),
                defaults,
            )
        )
    }

    @Test
    fun `a cast whose people are closer than their own portraits leaves the defaults`() {
        // Intra 1 - cos(70) = 0.658 > inter 1 - cos(50) = 0.357.
        assertNull(
            ThresholdCalibration.calibrate(
                mapOf(1 to listOf(at(0.0), at(70.0)), 2 to listOf(at(50.0), at(120.0))),
                defaults,
            )
        )
    }
}
