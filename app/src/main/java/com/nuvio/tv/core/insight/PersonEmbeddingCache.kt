package com.nuvio.tv.core.insight

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Face embeddings of TMDB people's portraits, kept on disk so an actor seen in one title isn't
 * embedded again for the next. One small file per person (a portrait is ~512 bytes at SFace's 128
 * dimensions), bounded to [maxPeople] people, least recently used dropped first, and
 * [maxPortraitsPerPerson] portraits each, oldest dropped first: under ~1.5 MB with the defaults.
 *
 * Entries belong to the model that computed them ([modelId]); another model's entries read as
 * missing and are overwritten. Blocking file IO: call off the main thread.
 */
@Singleton
class PersonEmbeddingCache(
    private val directory: File,
    private val maxPeople: Int = DEFAULT_MAX_PEOPLE,
    private val maxPortraitsPerPerson: Int = DEFAULT_MAX_PORTRAITS_PER_PERSON,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    @Inject
    constructor(@ApplicationContext context: Context) : this(File(context.filesDir, "insight/person_embeddings"))

    /** personId -> last use, in the clock's time. Loaded from the files' modification times. */
    private var lastUsed: MutableMap<Int, Long>? = null

    /** The person's embeddings for [modelId], by portrait key (the portrait's TMDB path or URL). */
    @Synchronized
    fun get(modelId: String, personId: Int): Map<String, FloatArray> {
        val entries = read(personId)?.takeIf { it.first == modelId }?.second ?: return emptyMap()
        touch(personId)
        return entries
    }

    @Synchronized
    fun put(modelId: String, personId: Int, portraitKey: String, embedding: FloatArray) {
        val current = read(personId)?.takeIf { it.first == modelId }?.second.orEmpty()
        val updated = LinkedHashMap(current)
        updated.remove(portraitKey)
        updated[portraitKey] = embedding
        while (updated.size > maxPortraitsPerPerson) updated.remove(updated.keys.first())
        write(personId, modelId, updated)
        touch(personId)
        evictBeyondBound()
    }

    private fun index(): MutableMap<Int, Long> = lastUsed ?: HashMap<Int, Long>().also { map ->
        directory.listFiles()?.forEach { file ->
            val id = file.name.removeSuffix(SUFFIX).takeIf { file.name.endsWith(SUFFIX) }?.toIntOrNull()
            if (id != null) map[id] = file.lastModified()
        }
        lastUsed = map
    }

    private fun touch(personId: Int) {
        val now = clock()
        index()[personId] = now
        fileOf(personId).setLastModified(now)
    }

    private fun evictBeyondBound() {
        val index = index()
        while (index.size > maxPeople) {
            val oldest = index.minByOrNull { it.value }?.key ?: return
            fileOf(oldest).delete()
            index.remove(oldest)
        }
    }

    private fun fileOf(personId: Int) = File(directory, "$personId$SUFFIX")

    private fun read(personId: Int): Pair<String, Map<String, FloatArray>>? {
        val file = fileOf(personId)
        if (!file.isFile) return null
        return runCatching {
            DataInputStream(file.inputStream().buffered()).use { input ->
                check(input.readInt() == MAGIC)
                val modelId = input.readUTF()
                val count = input.readInt()
                check(count in 0..MAX_ENTRIES_ON_DISK)
                val entries = LinkedHashMap<String, FloatArray>(count)
                repeat(count) {
                    val key = input.readUTF()
                    val size = input.readInt()
                    check(size in 1..MAX_DIMENSIONS)
                    entries[key] = FloatArray(size) { input.readFloat() }
                }
                modelId to entries
            }
        }.getOrNull()
    }

    private fun write(personId: Int, modelId: String, entries: Map<String, FloatArray>) {
        directory.mkdirs()
        val target = fileOf(personId)
        val partial = File(directory, "$personId$SUFFIX.partial")
        runCatching {
            DataOutputStream(partial.outputStream().buffered()).use { output ->
                output.writeInt(MAGIC)
                output.writeUTF(modelId)
                output.writeInt(entries.size)
                for ((key, embedding) in entries) {
                    output.writeUTF(key)
                    output.writeInt(embedding.size)
                    embedding.forEach(output::writeFloat)
                }
            }
            if (!partial.renameTo(target)) {
                target.delete()
                check(partial.renameTo(target))
            }
        }.onFailure { partial.delete() }
    }

    companion object {
        const val DEFAULT_MAX_PEOPLE = 500
        /** A TMDB profile plus 4 extra portraits, with room for one that changed. */
        const val DEFAULT_MAX_PORTRAITS_PER_PERSON = 6
        private const val SUFFIX = ".emb"
        private const val MAGIC = 0x4E564531 // "NVE1"
        private const val MAX_ENTRIES_ON_DISK = 64
        private const val MAX_DIMENSIONS = 4096
    }
}
