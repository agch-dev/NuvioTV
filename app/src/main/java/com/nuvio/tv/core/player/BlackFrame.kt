package com.nuvio.tv.core.player

/**
 * Detects frames that came back black from a protected (secure) or HDR/Dolby Vision surface,
 * where readback yields no picture. A dark but real scene still has some lit pixels.
 */
object BlackFrame {

    private const val LIT_LUMA = 24
    private const val MIN_LIT_FRACTION = 0.005f
    private const val STRIDE = 3

    fun isBlack(pixels: IntArray, width: Int, height: Int): Boolean {
        if (width <= 0 || height <= 0 || pixels.size < width * height) return true
        var sampled = 0
        var lit = 0
        var y = 0
        while (y < height) {
            var x = 0
            val row = y * width
            while (x < width) {
                sampled++
                if (luma(pixels[row + x]) > LIT_LUMA) lit++
                x += STRIDE
            }
            y += STRIDE
        }
        return lit < sampled * MIN_LIT_FRACTION
    }

    private fun luma(color: Int): Int {
        val r = (color shr 16) and 0xFF
        val g = (color shr 8) and 0xFF
        val b = color and 0xFF
        return (r * 299 + g * 587 + b * 114) / 1000
    }
}
