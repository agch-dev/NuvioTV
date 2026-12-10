package com.nuvio.tv.core.player

import kotlin.math.roundToInt

data class FrameSize(val width: Int, val height: Int)

/** Sizes a captured video frame so its long side is at most a bound, keeping the aspect ratio. */
object FrameDownscale {

    /** Returns null for a zero-size surface. Never upscales. */
    fun fit(width: Int, height: Int, maxLongSide: Int): FrameSize? {
        if (width <= 0 || height <= 0 || maxLongSide <= 0) return null
        val longSide = maxOf(width, height)
        if (longSide <= maxLongSide) return FrameSize(width, height)
        val scale = maxLongSide.toDouble() / longSide
        return FrameSize(
            width = (width * scale).roundToInt().coerceAtLeast(1),
            height = (height * scale).roundToInt().coerceAtLeast(1),
        )
    }
}
