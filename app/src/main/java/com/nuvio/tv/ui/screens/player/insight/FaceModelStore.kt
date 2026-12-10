package com.nuvio.tv.ui.screens.player.insight

import android.util.Log
import com.nuvio.tv.ui.screens.player.audiosync.asr.AsrModelFiles
import java.io.File
import java.io.InputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** A model file pinned by size and SHA-256, and where to download it. */
internal data class FaceModelFile(val asset: AsrModelFiles.Asset, val url: String)

/** The verified model files, ready to hand to OpenCV. */
data class FaceModelPaths(val detector: File, val recognizer: File)

/**
 * The face detection and embedding models in [directory], downloaded on demand.
 *
 * Follows [AsrModelFiles]: every download is written to a `.part` file and hashed before it takes
 * its final name, so a file with the final name is always a verified one, and [ready] only stats.
 */
internal class FaceModelStore(
    private val directory: File,
    private val open: (url: String) -> InputStream,
    private val freeBytes: () -> Long,
    private val detector: FaceModelFile,
    private val recognizer: FaceModelFile,
) {
    private val models get() = listOf(detector, recognizer)
    private val lock = Mutex()

    /** The models when both are on disk, without hashing or touching the network; null otherwise. */
    fun ready(): FaceModelPaths? {
        if (!AsrModelFiles.isComplete(directory, models.map { it.asset })) return null
        return FaceModelPaths(File(directory, detector.asset.name), File(directory, recognizer.asset.name))
    }

    /**
     * The models, downloading whichever is missing first. Null when they can't be had now (no
     * network, no space, bad file); nothing partial is left behind and the next call tries again.
     * Concurrent callers share one download.
     */
    suspend fun ensure(): FaceModelPaths? = ready() ?: lock.withLock {
        ready() ?: runInterruptible(Dispatchers.IO) { download() }
    }

    private fun download(): FaceModelPaths? {
        val missing = models.filter { model ->
            File(directory, model.asset.name).let { !it.isFile || it.length() != model.asset.size }
        }
        val needed = missing.sumOf { it.asset.size }
        val free = freeBytes()
        if (free < needed) {
            Log.w(TAG, "not enough space for face models: need $needed bytes, $free free")
            return null
        }
        for (model in missing) {
            try {
                open(model.url).use { AsrModelFiles.saveVerified(it, directory, model.asset) }
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                Log.w(TAG, "face model download failed for ${model.url}: ${failure.message}")
                return null
            }
        }
        return ready()
    }

    private companion object {
        const val TAG = "InSightModels"
    }
}
