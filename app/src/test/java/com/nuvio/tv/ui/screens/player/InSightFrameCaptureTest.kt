package com.nuvio.tv.ui.screens.player

import androidx.media3.ui.PlayerView
import io.mockk.confirmVerified
import io.mockk.mockk
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class InSightFrameCaptureTest {

    @Test
    fun `no active player surface reports no frame`() = runTest {
        val capture = InSightFrameCapture(StandardTestDispatcher(testScheduler))

        val frame = capture.capture(source = null)

        assertEquals(InSightFrame.Unavailable(NoFrameReason.NoVideoSurface), frame)
    }

    @Test
    fun `HDR video reports no frame without reading the surface`() = runTest {
        val playerView = mockk<PlayerView>()
        val capture = InSightFrameCapture(StandardTestDispatcher(testScheduler))

        val frame = capture.capture(InSightFrameSource.Exo(playerView, isHdr = true))

        assertEquals(InSightFrame.Unavailable(NoFrameReason.HdrVideo), frame)
        confirmVerified(playerView)
    }

    @Test
    fun `HDR video on mpv reports no frame without grabbing a screenshot`() = runTest {
        val mpvView = mockk<NuvioMpvSurfaceView>()
        val capture = InSightFrameCapture(StandardTestDispatcher(testScheduler))

        val frame = capture.capture(InSightFrameSource.Mpv(mpvView, isHdr = true))

        assertEquals(InSightFrame.Unavailable(NoFrameReason.HdrVideo), frame)
        confirmVerified(mpvView)
    }
}
