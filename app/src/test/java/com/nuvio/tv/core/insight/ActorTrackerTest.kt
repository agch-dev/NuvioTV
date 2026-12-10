package com.nuvio.tv.core.insight

import org.junit.Assert.assertEquals
import org.junit.Test

class ActorTrackerTest {

    /** Clears acceptance but not single-frame confirmation (tvOS distance 0.55). */
    private fun weak(id: Int) = FaceMatch(id, similarity = 0.45f, margin = 0.2f)

    /** Confirms on a single frame (tvOS distance 0.434 <= 0.48). */
    private fun strong(id: Int) = FaceMatch(id, similarity = 0.566f, margin = 0.3f)

    @Test
    fun `a weak match needs two different frames before it shows`() {
        val tracker = ActorTracker()

        assertEquals(emptyList<Int>(), tracker.observe(84.8, isPaused = false, matches = listOf(weak(1))))
        // The same source frame again (playback stalled) doesn't count twice.
        assertEquals(emptyList<Int>(), tracker.observe(84.8, isPaused = false, matches = listOf(weak(1))))
        assertEquals(listOf(1), tracker.observe(86.3, isPaused = false, matches = listOf(weak(1))))
    }

    @Test
    fun `a strong match shows on its first frame`() {
        val tracker = ActorTracker()

        assertEquals(listOf(1), tracker.observe(10.0, isPaused = false, matches = listOf(strong(1))))
    }

    @Test
    fun `the single-frame line sits at tvOS distance 0_48`() {
        val tracker = ActorTracker()

        assertEquals(listOf(1), tracker.observe(10.0, isPaused = false, matches = listOf(FaceMatch(1, 0.577f, 0.3f))))
        assertEquals(listOf(1), tracker.observe(10.0, isPaused = false, matches = listOf(FaceMatch(2, 0.51f, 0.3f))))
    }

    @Test
    fun `a paused still confirms on one frame`() {
        val tracker = ActorTracker()

        assertEquals(listOf(1), tracker.observe(10.0, isPaused = true, matches = listOf(weak(1))))
    }

    @Test
    fun `scene partners stay through cutaways and retire after 25 seconds`() {
        // Port of tvOS testSceneDialoguePartnersRetainedAcrossConversationShots.
        val tracker = ActorTracker()

        assertEquals(listOf(1), tracker.observe(10.0, isPaused = false, matches = listOf(strong(1))))
        // Cut to the other person: both are in the scene, the one on screen first.
        assertEquals(listOf(2, 1), tracker.observe(14.0, isPaused = false, matches = listOf(strong(2))))
        // A cutaway with no faces keeps the conversation, most recently seen first.
        assertEquals(listOf(2, 1), tracker.observe(18.0, isPaused = false, matches = emptyList()))
        assertEquals(listOf(1, 2), tracker.observe(22.0, isPaused = false, matches = listOf(strong(1))))
        // 26 s after the last sighting of 2, it retires; 1 was seen 18 s ago and stays.
        assertEquals(listOf(1), tracker.current(40.0))
        assertEquals(emptyList<Int>(), tracker.current(55.0))
    }

    @Test
    fun `faces matched in this frame come before partners even if seen earlier`() {
        val tracker = ActorTracker()
        tracker.observe(10.0, isPaused = false, matches = listOf(strong(1), strong(2)))

        assertEquals(listOf(2, 1), tracker.observe(11.5, isPaused = false, matches = listOf(strong(2))))
    }

    @Test
    fun `forward sampling gaps keep tracking, a seek backwards past 2_5 s resets it`() {
        val tracker = ActorTracker()
        tracker.observe(84.8, isPaused = false, matches = listOf(weak(1)))

        // Forward gap: the earlier observation still counts.
        assertEquals(listOf(1), tracker.observe(86.3, isPaused = false, matches = listOf(weak(1))))

        // Jump back to 80 s: what was tracked belongs to another scene.
        assertEquals(emptyList<Int>(), tracker.observe(80.0, isPaused = false, matches = listOf(weak(1))))
    }

    @Test
    fun `reset forgets everyone`() {
        val tracker = ActorTracker()
        tracker.observe(10.0, isPaused = false, matches = listOf(strong(1)))

        tracker.reset()

        assertEquals(emptyList<Int>(), tracker.current(10.0))
    }
}
