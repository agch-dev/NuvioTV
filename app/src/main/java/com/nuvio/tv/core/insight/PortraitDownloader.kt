package com.nuvio.tv.core.insight

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit
import javax.inject.Inject

/** Fetches a reference portrait. Null when it couldn't be had, for whatever reason. */
fun interface PortraitDownloader {
    suspend fun download(url: String): ByteArray?
}

/**
 * Downloads portraits with the app's client, giving each one at most [timeoutMillis] in total
 * (tvOS: 15 s, fork commit `d10150c81`) so a stalled photo never holds references up. Portraits
 * skip the HTTP cache: their embeddings are what's kept.
 */
class HttpPortraitDownloader(
    client: OkHttpClient,
    timeoutMillis: Long = DEFAULT_TIMEOUT_MILLIS,
) : PortraitDownloader {

    @Inject
    constructor(client: OkHttpClient) : this(client, DEFAULT_TIMEOUT_MILLIS)

    private val client = client.newBuilder()
        .cache(null)
        .callTimeout(timeoutMillis, TimeUnit.MILLISECONDS)
        .build()

    override suspend fun download(url: String): ByteArray? = runInterruptible(Dispatchers.IO) {
        runCatching {
            client.newCall(Request.Builder().url(url).build()).execute().use { response ->
                if (!response.isSuccessful) return@use null
                val body = response.body ?: return@use null
                if (body.contentLength() > MAX_BYTES) return@use null
                body.bytes().takeIf { it.isNotEmpty() && it.size <= MAX_BYTES }
            }
        }.getOrNull()
    }

    companion object {
        const val DEFAULT_TIMEOUT_MILLIS = 15_000L
        /** A w342 TMDB portrait is ~20–60 KB; anything far bigger isn't one. */
        private const val MAX_BYTES = 4L * 1024 * 1024
    }
}
