package com.nuvio.tv.core.insight

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FaceAlignmentTest {

    private val targets = FaceAlignment.SFACE_TARGETS

    @Test
    fun `sface reference landmarks match the 112px template`() {
        assertEquals(10, targets.size)
        assertEquals(38.2946f, targets[0], 1e-4f)
        assertEquals(51.6963f, targets[1], 1e-4f)
        assertEquals(92.2041f, targets[9], 1e-4f)
    }

    @Test
    fun `face twice the template size, offset in the frame, maps onto the template`() {
        // Landmarks of a face at 2x scale, shifted by (100, 50) in the captured frame.
        val source = FloatArray(10) { i -> targets[i] * 2f + if (i % 2 == 0) 100f else 50f }

        val t = FaceAlignment.toTemplate(source)!!

        assertEquals(0.5f, t.a, 1e-4f)
        assertEquals(0f, t.b, 1e-4f)
        assertEquals(-50f, t.tx, 1e-3f)
        assertEquals(-25f, t.ty, 1e-3f)
    }

    @Test
    fun `face rotated a quarter turn is rotated back onto the template`() {
        // Rotate the template 90 degrees: (x, y) -> (-y, x).
        val source = FloatArray(10) { i -> if (i % 2 == 0) -targets[i + 1] else targets[i - 1] }

        val t = FaceAlignment.toTemplate(source)!!

        for (p in 0 until 5) {
            val (x, y) = t.map(source[2 * p], source[2 * p + 1])
            assertEquals(targets[2 * p], x, 1e-3f)
            assertEquals(targets[2 * p + 1], y, 1e-3f)
        }
    }

    @Test
    fun `the affine rows for warpAffine are the forward map`() {
        val t = FaceAlignment.SimilarityTransform(a = 0.5f, b = 0.25f, tx = 3f, ty = -4f)

        // x' = a*x - b*y + tx ; y' = b*x + a*y + ty
        assertArrayEquals(doubleArrayOf(0.5, -0.25, 3.0, 0.25, 0.5, -4.0), t.affineRows(), 1e-9)
    }

    @Test
    fun `collapsed landmarks cannot be aligned`() {
        assertNull(FaceAlignment.toTemplate(FloatArray(10) { 7f }))
    }

    @Test
    fun `non-finite or missing landmarks cannot be aligned`() {
        val withNaN = targets.copyOf().also { it[3] = Float.NaN }

        assertNull(FaceAlignment.toTemplate(withNaN))
        assertNull(FaceAlignment.toTemplate(FloatArray(8)))
    }
}
