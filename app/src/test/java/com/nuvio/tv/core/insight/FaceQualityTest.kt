package com.nuvio.tv.core.insight

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FaceQualityTest {

    private val width = 1280
    private val height = 720

    private fun face(x: Float, y: Float, w: Float, h: Float) =
        DetectedFace(box = floatArrayOf(x, y, w, h), landmarks = FloatArray(10), score = 0.9f)

    @Test
    fun `a square face in a 16 by 9 frame has a pixel aspect of 1`() {
        // Port of tvOS testPixelAspectRatioIn16By9Frame: aspect is judged in pixels, not normalized units.
        assertTrue(FaceQuality.isUsable(face(500f, 300f, 100f, 100f), width, height))
    }

    @Test
    fun `tiny faces are skipped`() {
        // 30x30 px is 2.3% of the width and 4.2% of the height: large enough relatively, and 24 px minimum met.
        assertTrue(FaceQuality.isUsable(face(500f, 300f, 30f, 30f), width, height))
        // 20 px wide is under the 24 px minimum.
        assertFalse(FaceQuality.isUsable(face(500f, 300f, 20f, 30f), width, height))
    }

    @Test
    fun `faces cut by the frame edge are skipped`() {
        assertFalse(FaceQuality.isUsable(face(0f, 300f, 100f, 100f), width, height))
        assertFalse(FaceQuality.isUsable(face(1200f, 300f, 80f, 100f), width, height))
        assertFalse(FaceQuality.isUsable(face(500f, 650f, 100f, 70f), width, height))
    }

    @Test
    fun `stretched boxes are skipped`() {
        assertFalse(FaceQuality.isUsable(face(500f, 300f, 200f, 100f), width, height)) // aspect 0.5
        assertFalse(FaceQuality.isUsable(face(500f, 100f, 100f, 230f), width, height)) // aspect 2.3
    }

    @Test
    fun `only the largest faces of a crowded frame are embedded`() {
        val faces = listOf(
            face(10f, 10f, 40f, 40f),
            face(100f, 10f, 90f, 90f),
            face(300f, 10f, 60f, 60f),
        )

        val picked = FaceQuality.largest(faces, max = 2)

        assertEquals(listOf(90f, 60f), picked.map { it.box[2] })
    }
}
