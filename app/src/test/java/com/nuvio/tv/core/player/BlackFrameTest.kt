package com.nuvio.tv.core.player

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BlackFrameTest {

    private val width = 32
    private val height = 18

    @Test
    fun `all black frame from a secure or HDR surface is black`() {
        val pixels = IntArray(width * height) { 0xFF000000.toInt() }

        assertTrue(BlackFrame.isBlack(pixels, width, height))
    }

    @Test
    fun `dark but real scene is not black`() {
        // A night scene: mostly near-black with a lit face region.
        val pixels = IntArray(width * height) { i ->
            val x = i % width
            val y = i / width
            if (x in 12..19 && y in 5..12) 0xFF9A7A66.toInt() else 0xFF0A0A0A.toInt()
        }

        assertFalse(BlackFrame.isBlack(pixels, width, height))
    }

    @Test
    fun `empty or truncated pixel buffer counts as no frame`() {
        assertTrue(BlackFrame.isBlack(IntArray(0), 0, 0))
        assertTrue(BlackFrame.isBlack(IntArray(10) { 0xFFFFFFFF.toInt() }, width, height))
    }
}
