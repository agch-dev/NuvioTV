package com.nuvio.tv.ui.screens.player

import android.graphics.Bitmap
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.view.PixelCopy
import android.view.SurfaceView
import androidx.media3.ui.PlayerView
import com.nuvio.tv.core.player.BlackFrame
import com.nuvio.tv.core.player.FrameDownscale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/** The player surface InSight reads a frame from. Build it with [inSightFrameSource]. */
sealed interface InSightFrameSource {
    /** HDR/Dolby Vision video: readback is black or washed out, so it is never attempted. */
    val isHdr: Boolean

    class Exo(val playerView: PlayerView, override val isHdr: Boolean) : InSightFrameSource
    class Mpv(val view: NuvioMpvSurfaceView, override val isHdr: Boolean) : InSightFrameSource
}

sealed interface InSightFrame {
    /** A real picture, long side at most the requested bound. The caller owns and must recycle [bitmap]. */
    class Captured(val bitmap: Bitmap, val captureMillis: Long, val method: String) : InSightFrame

    /** No usable picture: Actor Recognition skips this sample and InSight keeps the TMDB cast. */
    data class Unavailable(val reason: NoFrameReason) : InSightFrame
}

enum class NoFrameReason {
    /** No player view, the view isn't laid out, or its surface type can't be copied. */
    NoVideoSurface,
    HdrVideo,
    /** The copy failed or timed out (secure surfaces typically land here). */
    CopyFailed,
    /** The copy succeeded but holds no picture (secure, HDR or DV surface, or a fade to black). */
    BlackFrame,
}

/**
 * Grabs one downscaled frame from the active player for Actor Recognition.
 *
 * ExoPlayer: `PixelCopy` on the `SurfaceView` (validated on the Chromecast 4K, 35–275 ms at 1280 px).
 * mpv: `screenshot-raw video`, falling back to `PixelCopy` on the mpv `SurfaceView` when the vo
 * can't be read back. All work runs on [dispatcher], never on the main thread.
 *
 * Create it when InSight opens and [release] it when it closes: release waits only for an mpv
 * screenshot in flight (a native call into the player, which must not outlive mpv's
 * `releasePlayer()`), and after it nothing reads from the player again.
 */
class InSightFrameCapture(
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    private var copyThread: HandlerThread? = null
    private var copyHandler: Handler? = null
    private var pixels = IntArray(0)
    @Volatile private var released = false
    /** Held while mpv's native screenshot runs, so [release] can wait it out. */
    private val mpvGrab = Semaphore(1)

    suspend fun capture(
        source: InSightFrameSource?,
        maxLongSide: Int = DEFAULT_MAX_LONG_SIDE,
    ): InSightFrame {
        if (source == null || released) {
            Log.d(TAG, "capture: unavailable NoVideoSurface (sourceNull=${source == null} released=$released)")
            return InSightFrame.Unavailable(NoFrameReason.NoVideoSurface)
        }
        if (source.isHdr) {
            Log.d(TAG, "capture: unavailable HdrVideo")
            return InSightFrame.Unavailable(NoFrameReason.HdrVideo)
        }
        var frame: InSightFrame? = null
        try {
            return withContext(dispatcher) {
                val start = SystemClock.elapsedRealtime()
                val grab = when (source) {
                    is InSightFrameSource.Exo -> grabExo(source.playerView, maxLongSide)
                    is InSightFrameSource.Mpv -> grabMpv(source.view, maxLongSide)
                }
                when (grab) {
                    is Grab.Failed -> {
                        Log.d(TAG, "capture: failed reason=${grab.reason} ms=${SystemClock.elapsedRealtime() - start}")
                        InSightFrame.Unavailable(grab.reason)
                    }
                    is Grab.Ok -> if (isBlack(grab.bitmap)) {
                        val w = grab.bitmap.width
                        val h = grab.bitmap.height
                        grab.bitmap.recycle()
                        Log.d(
                            TAG,
                            "capture: unavailable BlackFrame method=${grab.method} size=${w}x$h " +
                                "ms=${SystemClock.elapsedRealtime() - start}"
                        )
                        InSightFrame.Unavailable(NoFrameReason.BlackFrame)
                    } else {
                        val ms = SystemClock.elapsedRealtime() - start
                        Log.d(
                            TAG,
                            "capture: ok method=${grab.method} size=${grab.bitmap.width}x${grab.bitmap.height} ms=$ms"
                        )
                        InSightFrame.Captured(grab.bitmap, ms, grab.method)
                    }
                }.also { frame = it }
            }
        } catch (e: CancellationException) {
            // Cancelled as the frame was handed back: withContext drops it, so it's recycled here.
            (frame as? InSightFrame.Captured)?.bitmap?.recycle()
            throw e
        }
    }

    /**
     * Stops reading from the player: waits for an mpv screenshot in flight (at most
     * [MPV_GRAB_DRAIN_MS]), then stops the copy thread and drops the pixel buffer. Called on the
     * main thread; ExoPlayer captures never make it wait. Safe to call more than once.
     */
    fun release() {
        released = true
        if (mpvGrab.tryAcquire(MPV_GRAB_DRAIN_MS, TimeUnit.MILLISECONDS)) {
            mpvGrab.release()
        } else {
            Log.w(TAG, "mpv screenshot still running after $MPV_GRAB_DRAIN_MS ms at release")
        }
        synchronized(this) {
            copyThread?.quitSafely()
            copyThread = null
            copyHandler = null
            pixels = IntArray(0)
        }
    }

    private sealed interface Grab {
        class Ok(val bitmap: Bitmap, val method: String) : Grab
        class Failed(val reason: NoFrameReason) : Grab
    }

    private suspend fun grabExo(playerView: PlayerView, maxLongSide: Int): Grab {
        // The main player uses the default SurfaceView. A TextureView could only be read on the
        // main thread, which InSight must not block, so it reports no frame.
        val surfaceView = playerView.videoSurfaceView as? SurfaceView
            ?: return Grab.Failed(NoFrameReason.NoVideoSurface)
        return pixelCopy(surfaceView, maxLongSide, "exo-pixelcopy")
    }

    private suspend fun grabMpv(view: NuvioMpvSurfaceView, maxLongSide: Int): Grab {
        val raw = mpvScreenshot(view, maxLongSide)
        if (raw != null) return Grab.Ok(downscaled(raw, maxLongSide), "mpv-screenshot-raw")
        // Direct MediaCodec output (vo=mediacodec_embed) can't be read back by screenshot-raw.
        return pixelCopy(view, maxLongSide, "mpv-pixelcopy")
    }

    /** mpv's `screenshot-raw`, never once [release] has started. */
    private fun mpvScreenshot(view: NuvioMpvSurfaceView, maxLongSide: Int): Bitmap? {
        if (released || !mpvGrab.tryAcquire()) return null
        try {
            return if (released) null else view.grabVideoFrame(maxLongSide)
        } finally {
            mpvGrab.release()
        }
    }

    private suspend fun pixelCopy(view: SurfaceView, maxLongSide: Int, method: String): Grab {
        // Released while this capture was on its way here: no new copy thread, no surface read.
        val handler = copyHandler() ?: return Grab.Failed(NoFrameReason.CopyFailed)
        val surface = view.holder.surface
        if (surface == null || !surface.isValid) return Grab.Failed(NoFrameReason.NoVideoSurface)
        val size = FrameDownscale.fit(view.width, view.height, maxLongSide)
            ?: return Grab.Failed(NoFrameReason.NoVideoSurface)
        val bitmap = Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888)
        val result = withTimeoutOrNull(COPY_TIMEOUT_MS) {
            suspendCancellableCoroutine { continuation ->
                runCatching {
                    PixelCopy.request(view, bitmap, { code -> continuation.resume(code) }, handler)
                }.onFailure { continuation.resume(PixelCopy.ERROR_UNKNOWN) }
            }
        }
        return when (result) {
            PixelCopy.SUCCESS -> Grab.Ok(bitmap, method)
            // On timeout the copy may still write into the bitmap later, so leave it to the GC.
            null -> {
                Log.d(TAG, "pixelCopy($method): timed out after ${COPY_TIMEOUT_MS}ms")
                Grab.Failed(NoFrameReason.CopyFailed)
            }
            else -> {
                Log.d(TAG, "pixelCopy($method): failed with PixelCopy code=$result")
                bitmap.recycle()
                Grab.Failed(NoFrameReason.CopyFailed)
            }
        }
    }

    private fun downscaled(bitmap: Bitmap, maxLongSide: Int): Bitmap {
        val size = FrameDownscale.fit(bitmap.width, bitmap.height, maxLongSide) ?: return bitmap
        if (size.width == bitmap.width && size.height == bitmap.height) return bitmap
        val scaled = Bitmap.createScaledBitmap(bitmap, size.width, size.height, true)
        if (scaled !== bitmap) bitmap.recycle()
        return scaled
    }

    @Synchronized
    private fun isBlack(bitmap: Bitmap): Boolean {
        val count = bitmap.width * bitmap.height
        if (pixels.size < count) pixels = IntArray(count)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        return BlackFrame.isBlack(pixels, bitmap.width, bitmap.height)
    }

    /** The copy thread's handler, started on first use; null once [release] has run. */
    @Synchronized
    private fun copyHandler(): Handler? {
        if (released) return null
        copyHandler?.let { return it }
        val thread = HandlerThread("InSightPixelCopy").apply { start() }
        copyThread = thread
        return Handler(thread.looper).also { copyHandler = it }
    }

    companion object {
        /** Long side of the frame handed to Actor Recognition, as validated in the spike. */
        const val DEFAULT_MAX_LONG_SIDE = 1280
        private const val COPY_TIMEOUT_MS = 2_000L
        /** mpv's screenshot is a single frame read; release doesn't wait longer than this for it. */
        private const val MPV_GRAB_DRAIN_MS = 1_000L
        private const val TAG = "InSightFrameCapture"
    }
}

/**
 * The active player's surface for [InSightFrameCapture], or null when there is none yet.
 * Reads only view references and UI state, so it is cheap on any thread.
 */
internal fun PlayerRuntimeController.inSightFrameSource(): InSightFrameSource? {
    val isHdr = _uiState.value.isHdrVideo
    return if (isUsingMpvEngine()) {
        mpvView?.let { InSightFrameSource.Mpv(it, isHdr) }
    } else {
        exoPlayerView?.let { InSightFrameSource.Exo(it, isHdr) }
    }
}
