package com.nuvio.tv.ui.screens.player

import androidx.media3.ui.PlayerView
import io.mockk.confirmVerified
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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

    @Test
    fun `releasing waits out an mpv screenshot in flight, and nothing touches the player after it`() {
        val entered = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val mpvView = mockk<NuvioMpvSurfaceView>()
        every { mpvView.grabVideoFrame(any()) } answers {
            entered.countDown()
            finish.await(5, TimeUnit.SECONDS)
            null // The vo can't be read back: capture would fall back to PixelCopy on the view.
        }
        val capture = InSightFrameCapture(Dispatchers.IO)
        val source = InSightFrameSource.Mpv(mpvView, isHdr = false)

        val inFlight = CompletableFuture.supplyAsync { runBlocking { capture.capture(source) } }
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        val released = CompletableFuture.runAsync { capture.release() }
        Thread.sleep(200)
        assertFalse("release returned while mpv was still grabbing", released.isDone)

        finish.countDown()
        released.get(5, TimeUnit.SECONDS)

        assertEquals(InSightFrame.Unavailable(NoFrameReason.CopyFailed), inFlight.get(5, TimeUnit.SECONDS))
        assertEquals(InSightFrame.Unavailable(NoFrameReason.NoVideoSurface), runBlocking { capture.capture(source) })
        verify(exactly = 1) { mpvView.grabVideoFrame(any()) }
        // Neither the in-flight grab's PixelCopy fallback nor a later capture reached the view.
        confirmVerified(mpvView)
    }
}
