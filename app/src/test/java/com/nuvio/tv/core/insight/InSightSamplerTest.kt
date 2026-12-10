package com.nuvio.tv.core.insight

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Test

class InSightSamplerTest {

    /** Records each pass as "play"/"pause" with the virtual time it started at. */
    private class Recorder {
        val passes = mutableListOf<Pair<Long, String>>()
        var cancelled = 0
        val idleAt = mutableListOf<Long>()
    }

    private fun TestScope.sampler(
        recorder: Recorder,
        work: suspend () -> Unit = { delay(600) },
    ) = InSightSampler(
        scope = backgroundScope,
        onIdle = { recorder.idleAt += testScheduler.currentTime },
        pass = { isPaused ->
            recorder.passes += testScheduler.currentTime to if (isPaused) "pause" else "play"
            try {
                work()
            } catch (e: kotlinx.coroutines.CancellationException) {
                recorder.cancelled++
                throw e
            }
        },
    )

    @Test
    fun `samples right away and then every 1_5 s while playing`() = runTest {
        val recorder = Recorder()
        val sampler = sampler(recorder)

        sampler.start(isPlaying = true)
        advanceTimeBy(4_600)

        assertEquals(listOf(0L, 1_500L, 3_000L, 4_500L), recorder.passes.map { it.first })
        assertEquals(setOf("play"), recorder.passes.map { it.second }.toSet())
    }

    @Test
    fun `opened while paused samples one still and nothing more`() = runTest {
        val recorder = Recorder()
        val sampler = sampler(recorder)

        sampler.start(isPlaying = false)
        advanceTimeBy(10_000)

        assertEquals(listOf(0L to "pause"), recorder.passes)
    }

    @Test
    fun `pausing during a pass queues one still after it, then stops sampling`() = runTest {
        val recorder = Recorder()
        val sampler = sampler(recorder)

        sampler.start(isPlaying = true)
        advanceTimeBy(100) // The first pass runs until 600 ms.
        sampler.onPaused()
        runCurrent()
        assertEquals(1, recorder.passes.size)

        advanceTimeBy(10_000)

        assertEquals(listOf(0L to "play", 600L to "pause"), recorder.passes)
    }

    @Test
    fun `resuming starts sampling again`() = runTest {
        val recorder = Recorder()
        val sampler = sampler(recorder)
        sampler.start(isPlaying = false)
        advanceTimeBy(5_000)

        sampler.onResumed()
        advanceTimeBy(1_600)

        assertEquals(listOf(0L to "pause", 5_000L to "play", 6_500L to "play"), recorder.passes)
    }

    @Test
    fun `closing stops sampling and cancels the pass in flight`() = runTest {
        val recorder = Recorder()
        val sampler = sampler(recorder)
        sampler.start(isPlaying = true)
        advanceTimeBy(100)

        sampler.stop()
        advanceTimeBy(10_000)

        assertEquals(1, recorder.passes.size)
        assertEquals(1, recorder.cancelled)
    }

    @Test
    fun `a stalled pass while playing doesn't block later samples`() = runTest {
        // Port of tvOS testStalledPlayingCaptureDoesNotBlockLaterSamples (fork d10150c81).
        val recorder = Recorder()
        val never = CompletableDeferred<Unit>()
        var first = true
        val sampler = sampler(recorder) {
            if (first) {
                first = false
                withContext(NonCancellable) { never.await() } // Stuck in a call that ignores cancellation.
            } else {
                delay(600)
            }
        }

        sampler.start(isPlaying = true)
        advanceTimeBy(6_100)

        // 1.5, 3.0 and 4.5 s find the slot busy; the 5 s watchdog frees it for the 6.0 s tick.
        assertEquals(listOf(0L, 6_000L), recorder.passes.map { it.first })
        never.complete(Unit)
    }

    @Test
    fun `a stalled paused still is retried three times, then left alone`() = runTest {
        // Port of tvOS testStalledPausedCaptureIsReleasedByAnalysisTimeoutAndRetriedBoundedly.
        val recorder = Recorder()
        val sampler = sampler(recorder) { delay(60_000) }

        sampler.start(isPlaying = false)
        advanceTimeBy(60_000)

        assertEquals(listOf(0L, 5_000L, 10_000L, 15_000L), recorder.passes.map { it.first })
    }

    @Test
    fun `seeking drops the pass in flight and samples once the seek has settled`() = runTest {
        val recorder = Recorder()
        val sampler = sampler(recorder)
        sampler.start(isPlaying = true)
        advanceTimeBy(300) // The first pass runs until 600 ms.

        sampler.onSeek()
        advanceTimeBy(InSightSampler.SEEK_SETTLE_MILLIS - 1)
        assertEquals(listOf(0L), recorder.passes.map { it.first })

        advanceTimeBy(1_600)

        val settled = 300L + InSightSampler.SEEK_SETTLE_MILLIS
        assertEquals(listOf(0L, settled, settled + 1_500L), recorder.passes.map { it.first })
        assertEquals(1, recorder.cancelled)
    }

    @Test
    fun `seeking again before the seek settles waits for the last one`() = runTest {
        val recorder = Recorder()
        val sampler = sampler(recorder)
        sampler.start(isPlaying = false)
        advanceTimeBy(1_000)

        sampler.onSeek()
        advanceTimeBy(300)
        sampler.onSeek() // Holding the seek button seeks again and again.
        advanceTimeBy(10_000)

        assertEquals(listOf(0L to "pause", 1_300L + InSightSampler.SEEK_SETTLE_MILLIS to "pause"), recorder.passes)
    }

    @Test
    fun `a minute without sampling reports idle once, and sampling again starts the count over`() = runTest {
        val recorder = Recorder()
        val sampler = sampler(recorder)
        sampler.start(isPlaying = false) // One still, done at 600 ms.

        advanceTimeBy(600 + InSightSampler.IDLE_MILLIS + 10_000)
        assertEquals(listOf(600L + InSightSampler.IDLE_MILLIS), recorder.idleAt)

        sampler.onResumed()
        advanceTimeBy(3 * InSightSampler.IDLE_MILLIS)
        assertEquals(1, recorder.idleAt.size)
    }

    @Test
    fun `closing never reports idle`() = runTest {
        val recorder = Recorder()
        val sampler = sampler(recorder)
        sampler.start(isPlaying = false)
        advanceTimeBy(1_000)

        sampler.stop()
        advanceTimeBy(2 * InSightSampler.IDLE_MILLIS)

        assertEquals(emptyList<Long>(), recorder.idleAt)
    }

    @Test
    fun `playback events while closed do nothing`() = runTest {
        val recorder = Recorder()
        val sampler = sampler(recorder)

        sampler.onResumed()
        sampler.onPaused()
        sampler.onSeek()
        advanceTimeBy(5_000)

        assertEquals(emptyList<Pair<Long, String>>(), recorder.passes)
    }

    @Test
    fun `sampling on demand while paused takes another still`() = runTest {
        val recorder = Recorder()
        val sampler = sampler(recorder)
        sampler.start(isPlaying = false)
        advanceTimeBy(3_000)

        sampler.sampleNow() // e.g. the first cast references just arrived.
        advanceTimeBy(3_000)

        assertEquals(listOf(0L to "pause", 3_000L to "pause"), recorder.passes)
    }
}
