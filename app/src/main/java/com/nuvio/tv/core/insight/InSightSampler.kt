package com.nuvio.tv.core.insight

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * When Actor Recognition looks at a frame while InSight is open: right away, then every
 * [cadenceMillis] while playing; one still when paused; nothing once [stop] is called. Port of the
 * sampling in tvOS `SceneCoordinator`, including fork commit `d10150c81`:
 *
 * - One pass at a time. While playing, a tick that finds a pass running is skipped; a paused still
 *   requested meanwhile runs once the pass ends.
 * - A pass that runs past [passTimeoutMillis] is cancelled and its slot freed, even if it doesn't
 *   return (a native call can't be interrupted), so one stall never freezes the panel. A paused
 *   still that times out is retried up to [MAX_PAUSED_TIMEOUT_RETRIES] times.
 * - After a seek nothing is sampled until the player has had [seekSettleMillis] to show the new
 *   position, so the first sample isn't of the old scene.
 * - [onIdle] once nothing has been sampled for [idleMillis] (paused with the panel open), so the
 *   models can be freed until the next pass.
 *
 * Whether the player is playing comes only from [start], [onPaused] and [onResumed]. Call it from
 * one thread (the player's main scope); [pass] moves its work off it.
 */
class InSightSampler(
    private val scope: CoroutineScope,
    private val cadenceMillis: Long = CADENCE_MILLIS,
    private val passTimeoutMillis: Long = PASS_TIMEOUT_MILLIS,
    private val seekSettleMillis: Long = SEEK_SETTLE_MILLIS,
    private val idleMillis: Long = IDLE_MILLIS,
    private val onIdle: () -> Unit = {},
    private val pass: suspend (isPaused: Boolean) -> Unit,
) {
    private var isOpen = false
    private var isPlaying = false
    private var ticker: Job? = null
    private var settling: Job? = null
    private var activePass: Job? = null
    private var watchdog: Job? = null
    private var idleTimer: Job? = null
    private var pendingStill = false
    private var consecutiveTimeouts = 0

    /** InSight opened while the player is [isPlaying] or paused. */
    fun start(isPlaying: Boolean) {
        if (isOpen) return
        isOpen = true
        this.isPlaying = isPlaying
        consecutiveTimeouts = 0
        startSampling()
    }

    /** InSight closed: cancels the pass in flight and stops sampling. Safe to call more than once. */
    fun stop() {
        isOpen = false
        ticker?.cancel()
        ticker = null
        settling?.cancel()
        settling = null
        idleTimer?.cancel()
        idleTimer = null
        pendingStill = false
        cancelPass()
    }

    fun onPaused() {
        isPlaying = false
        ticker?.cancel()
        ticker = null
        consecutiveTimeouts = 0
        if (isOpen && settling == null) requestPass(isPaused = true)
    }

    fun onResumed() {
        isPlaying = true
        pendingStill = false
        consecutiveTimeouts = 0
        if (isOpen && ticker == null && settling == null) startSampling()
    }

    /**
     * Something new is worth a look (e.g. the first cast references arrived): while paused and
     * idle, takes another still. A pass in flight, or the next tick while playing, covers it otherwise.
     */
    fun sampleNow() {
        if (isOpen && !isPlaying && activePass == null && settling == null) runPass(isPaused = true)
    }

    /** The position jumped: what's in flight belongs to another scene, and the next one needs time to show. */
    fun onSeek() {
        if (!isOpen) return
        ticker?.cancel()
        ticker = null
        pendingStill = false
        consecutiveTimeouts = 0
        cancelPass()
        settling?.cancel()
        settling = scope.launch {
            delay(seekSettleMillis)
            settling = null
            startSampling()
        }
    }

    private fun startSampling() {
        ticker?.cancel()
        ticker = null
        val playing = isPlaying
        requestPass(isPaused = !playing)
        // A paused open or seek takes one still, never a polling loop.
        if (!playing) return
        ticker = scope.launch {
            while (isActive) {
                delay(cadenceMillis)
                if (isOpen && isPlaying && activePass == null) runPass(isPaused = false)
            }
        }
    }

    private fun requestPass(isPaused: Boolean) {
        if (activePass != null) {
            if (isPaused) pendingStill = true
            return
        }
        runPass(isPaused)
    }

    private fun runPass(isPaused: Boolean) {
        idleTimer?.cancel()
        idleTimer = null
        val job = scope.launch {
            try {
                pass(isPaused)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Best-effort: a failed pass is a skipped sample, never a crash in the player.
                Log.w(TAG, "InSight sample failed: ${e.message}")
            }
        }
        activePass = job
        watchdog = scope.launch {
            delay(passTimeoutMillis)
            if (activePass === job) {
                Log.d(TAG, "sample pass timed out after ${passTimeoutMillis}ms (isPaused=$isPaused)")
                job.cancel()
                finishPass(job, timedOut = true)
            }
        }
        job.invokeOnCompletion {
            // Back on the sampler's scope so all state changes stay on one thread.
            scope.launch { finishPass(job, timedOut = false) }
        }
    }

    private fun finishPass(job: Job, timedOut: Boolean) {
        if (activePass !== job) return
        activePass = null
        watchdog?.cancel()
        watchdog = null
        if (timedOut) {
            consecutiveTimeouts++
            if (isOpen && !isPlaying && consecutiveTimeouts <= MAX_PAUSED_TIMEOUT_RETRIES) pendingStill = true
        } else {
            consecutiveTimeouts = 0
        }
        if (pendingStill) {
            pendingStill = false
            if (isOpen && !isPlaying) {
                runPass(isPaused = true)
                return
            }
        }
        if (isOpen) startIdleTimer()
    }

    private fun startIdleTimer() {
        idleTimer?.cancel()
        idleTimer = scope.launch {
            delay(idleMillis)
            idleTimer = null
            if (isOpen && activePass == null) {
                Log.d(TAG, "sampler idle for ${idleMillis}ms, unloading models")
                onIdle()
            }
        }
    }

    private fun cancelPass() {
        val job = activePass ?: return
        activePass = null
        watchdog?.cancel()
        watchdog = null
        job.cancel()
    }

    companion object {
        private const val TAG = "InSightSampler"
        const val CADENCE_MILLIS = 1_500L
        /** tvOS bounds a capture + recognition pass to 5 s. */
        const val PASS_TIMEOUT_MILLIS = 5_000L
        const val MAX_PAUSED_TIMEOUT_RETRIES = 3
        /** Time for a seek to land and its first frame to show; seeks within it start it over. */
        const val SEEK_SETTLE_MILLIS = 1_000L
        /** Without a sample for this long (paused with the panel open), the models are freed. */
        const val IDLE_MILLIS = 60_000L
    }
}
