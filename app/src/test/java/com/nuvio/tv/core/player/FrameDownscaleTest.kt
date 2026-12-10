package com.nuvio.tv.core.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FrameDownscaleTest {

    @Test
    fun `1080p landscape fits 1280 on the long side`() {
        assertEquals(FrameSize(1280, 720), FrameDownscale.fit(1920, 1080, 1280))
    }

    @Test
    fun `4K scope frame keeps its aspect ratio`() {
        assertEquals(FrameSize(1280, 533), FrameDownscale.fit(3840, 1600, 1280))
    }

    @Test
    fun `portrait frame is bounded by its height`() {
        assertEquals(FrameSize(720, 1280), FrameDownscale.fit(1080, 1920, 1280))
    }

    @Test
    fun `frame already within the bound is never upscaled`() {
        assertEquals(FrameSize(960, 540), FrameDownscale.fit(960, 540, 1280))
    }

    @Test
    fun `zero-size surface has no frame`() {
        assertNull(FrameDownscale.fit(0, 1080, 1280))
        assertNull(FrameDownscale.fit(1920, 0, 1280))
    }
}
