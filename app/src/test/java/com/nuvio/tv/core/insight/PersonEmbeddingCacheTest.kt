package com.nuvio.tv.core.insight

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PersonEmbeddingCacheTest {

    @get:Rule
    val folder = TemporaryFolder()

    private var now = 1_000_000L
    private fun cache(maxPeople: Int = 10, maxPortraitsPerPerson: Int = 5) =
        PersonEmbeddingCache(folder.root, maxPeople, maxPortraitsPerPerson, clock = { now })

    @Test
    fun `a person's embeddings are kept across titles and app restarts, for the same model`() {
        cache().put(MODEL, 6384, "/keanu.jpg", floatArrayOf(0.1f, 0.2f))
        cache().put(MODEL, 6384, "/keanu2.jpg", floatArrayOf(0.3f, 0.4f))

        val stored = cache().get(MODEL, 6384)

        assertEquals(setOf("/keanu.jpg", "/keanu2.jpg"), stored.keys)
        assertArrayEquals(floatArrayOf(0.3f, 0.4f), stored.getValue("/keanu2.jpg"), 0f)
        assertEquals(emptyMap<String, FloatArray>(), cache().get("another-model", 6384))
        assertEquals(emptyMap<String, FloatArray>(), cache().get(MODEL, 530))
    }

    @Test
    fun `the least recently used people are dropped past the size bound`() {
        val cache = cache(maxPeople = 2)
        cache.put(MODEL, 1, "/a.jpg", floatArrayOf(1f)); now += 1_000
        cache.put(MODEL, 2, "/b.jpg", floatArrayOf(2f)); now += 1_000
        cache.get(MODEL, 1); now += 1_000
        cache.put(MODEL, 3, "/c.jpg", floatArrayOf(3f))

        val reopened = cache(maxPeople = 2)
        assertEquals(setOf("/a.jpg"), reopened.get(MODEL, 1).keys)
        assertEquals(emptySet<String>(), reopened.get(MODEL, 2).keys)
        assertEquals(setOf("/c.jpg"), reopened.get(MODEL, 3).keys)
    }

    @Test
    fun `a person keeps only their latest portraits`() {
        val cache = cache(maxPortraitsPerPerson = 2)
        cache.put(MODEL, 1, "/a.jpg", floatArrayOf(1f))
        cache.put(MODEL, 1, "/b.jpg", floatArrayOf(2f))
        cache.put(MODEL, 1, "/c.jpg", floatArrayOf(3f))

        assertEquals(setOf("/b.jpg", "/c.jpg"), cache.get(MODEL, 1).keys)
    }

    @Test
    fun `an unreadable entry is treated as missing`() {
        folder.newFile("7.emb").writeText("garbage")

        assertEquals(emptyMap<String, FloatArray>(), cache().get(MODEL, 7))
    }

    private companion object {
        const val MODEL = "sface-2021dec-int8"
    }
}
