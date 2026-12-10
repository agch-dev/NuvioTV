package com.nuvio.tv.core.insight

/**
 * Who is in the current scene, from the faces matched sample after sample, so the list doesn't
 * flicker between 1.5 s samples. Port of the tracking in tvOS `ActorRecognitionService`:
 *
 * - A match shows once it's seen on [REQUIRED_FRAME_AGREEMENT] different frames, on a paused still,
 *   or right away when it's strong (cosine at least [SINGLE_FRAME_SIMILARITY]).
 * - A confirmed person stays for [SCENE_RETENTION_SECONDS] after their last sighting, so the other
 *   half of a conversation and cutaways without faces keep the scene's cast.
 * - Seeking back more than [SHOT_CUT_SECONDS] starts over.
 *
 * Times are playback positions in seconds. Not thread-safe: one sample at a time.
 */
class ActorTracker {

    private class Tracked(var lastSeen: Double, var observations: Int, var confirmed: Boolean)

    private val tracked = LinkedHashMap<Int, Tracked>()
    private var lastSourceTime = 0.0

    /** Records the faces matched at [sourceTime] and returns who is in the scene, on-screen people first. */
    fun observe(sourceTime: Double, isPaused: Boolean, matches: List<FaceMatch>): List<Int> {
        if (lastSourceTime > 0 && sourceTime < lastSourceTime && lastSourceTime - sourceTime > SHOT_CUT_SECONDS) {
            reset()
        }
        lastSourceTime = sourceTime

        val onScreen = LinkedHashSet<Int>()
        for (match in matches) {
            val entry = tracked.getOrPut(match.personId) { Tracked(sourceTime, observations = 0, confirmed = false) }
            val isNewFrame = entry.observations == 0 || entry.lastSeen != sourceTime
            if (isNewFrame && entry.observations < REQUIRED_FRAME_AGREEMENT) entry.observations++
            entry.lastSeen = sourceTime
            if (entry.observations >= REQUIRED_FRAME_AGREEMENT || isPaused || match.similarity >= SINGLE_FRAME_SIMILARITY) {
                entry.confirmed = true
            }
            if (entry.confirmed) onScreen += match.personId
        }

        tracked.entries.removeAll { sourceTime - it.value.lastSeen > SCENE_RETENTION_SECONDS + FORGET_AFTER_RETENTION_SECONDS }
        return onScreen.toList() + current(sourceTime).filterNot { it in onScreen }
    }

    /** Confirmed people seen within the retention window, most recently seen first. */
    fun current(sourceTime: Double): List<Int> =
        tracked.entries
            .filter { it.value.confirmed && sourceTime - it.value.lastSeen <= SCENE_RETENTION_SECONDS }
            .sortedByDescending { it.value.lastSeen }
            .map { it.key }

    fun reset() {
        tracked.clear()
        lastSourceTime = 0.0
    }

    companion object {
        const val REQUIRED_FRAME_AGREEMENT = 2
        /** tvOS confirms a bundled-pipeline match on one frame at distance <= 0.48. */
        const val SINGLE_FRAME_SIMILARITY = 0.52f
        const val SCENE_RETENTION_SECONDS = 25.0
        const val SHOT_CUT_SECONDS = 2.5
        private const val FORGET_AFTER_RETENTION_SECONDS = 10.0
    }
}
