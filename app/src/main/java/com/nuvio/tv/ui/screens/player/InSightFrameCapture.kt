package com.nuvio.tv.ui.screens.player

import android.graphics.Bitmap
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.PixelCopy
import android.view.SurfaceView
import androidx.media3.ui.PlayerView
import com.nuvio.tv.core.player.BlackFrame
import com.nuvio.tv.core.player.FrameDownscale
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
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
 * Create it when InSight opens and [release] it when it closes.
 */
class InSightFrameCapture(
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    private var copyThread: HandlerThread? = null
    private var copyHandler: Handler? = null
    private var pixels = IntArray(0)

    suspend fun capture(
        source: InSightFrameSource?,
        maxLongSide: Int = DEFAULT_MAX_LONG_SIDE,
    ): InSightFrame {
        if (source == null) return InSightFrame.Unavailable(NoFrameReason.NoVideoSurface)
        if (source.isHdr) return InSightFrame.Unavailable(NoFrameReason.HdrVideo)
        return withContext(dispatcher) {
            val start = SystemClock.elapsedRealtime()
            val grab = when (source) {
                is InSightFrameSource.Exo -> grabExo(source.playerView, maxLongSide)
                is InSightFrameSource.Mpv -> grabMpv(source.view, maxLongSide)
            }
            when (grab) {
                is Grab.Failed -> InSightFrame.Unavailable(grab.reason)
                is Grab.Ok -> if (isBlack(grab.bitmap)) {
                    grab.bitmap.recycle()
                    InSightFrame.Unavailable(NoFrameReason.BlackFrame)
                } else {
                    InSightFrame.Captured(grab.bitmap, SystemClock.elapsedRealtime() - start, grab.method)
                }
            }
        }
    }

    /** Stops the copy thread and drops the pixel buffer. Safe to call more than once. */
    @Synchronized
    fun release() {
        copyThread?.quitSafely()
        copyThread = null
        copyHandler = null
        pixels = IntArray(0)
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
        val raw = view.grabVideoFrame(maxLongSide)
        if (raw != null) return Grab.Ok(downscaled(raw, maxLongSide), "mpv-screenshot-raw")
        // Direct MediaCodec output (vo=mediacodec_embed) can't be read back by screenshot-raw.
        return pixelCopy(view, maxLongSide, "mpv-pixelcopy")
    }

    private suspend fun pixelCopy(view: SurfaceView, maxLongSide: Int, method: String): Grab {
        val surface = view.holder.surface
        if (surface == null || !surface.isValid) return Grab.Failed(NoFrameReason.NoVideoSurface)
        val size = FrameDownscale.fit(view.width, view.height, maxLongSide)
            ?: return Grab.Failed(NoFrameReason.NoVideoSurface)
        val bitmap = Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888)
        val handler = copyHandler()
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
            null -> Grab.Failed(NoFrameReason.CopyFailed)
            else -> {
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

    @Synchronized
    private fun copyHandler(): Handler {
        copyHandler?.let { return it }
        val thread = HandlerThread("InSightPixelCopy").apply { start() }
        copyThread = thread
        return Handler(thread.looper).also { copyHandler = it }
    }

    companion object {
        /** Long side of the frame handed to Actor Recognition, as validated in the spike. */
        const val DEFAULT_MAX_LONG_SIDE = 1280
        private const val COPY_TIMEOUT_MS = 2_000L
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
