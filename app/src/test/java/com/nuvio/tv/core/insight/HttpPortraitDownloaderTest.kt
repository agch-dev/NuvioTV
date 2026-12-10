package com.nuvio.tv.core.insight

import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.OkHttpClient
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit

class HttpPortraitDownloaderTest {

    private val server = MockWebServer()

    @Before
    fun setUp() = server.start()

    @After
    fun tearDown() = server.shutdown()

    @Test
    fun `downloads the portrait's bytes`() = runTest {
        server.enqueue(MockResponse().setBody(Buffer().write(byteArrayOf(1, 2, 3))))

        val bytes = HttpPortraitDownloader(OkHttpClient()).download(server.url("/p.jpg").toString())

        assertArrayEquals(byteArrayOf(1, 2, 3), bytes)
    }

    @Test
    fun `a missing portrait is no portrait`() = runTest {
        server.enqueue(MockResponse().setResponseCode(404).setBody("not an image"))

        assertNull(HttpPortraitDownloader(OkHttpClient()).download(server.url("/p.jpg").toString()))
    }

    @Test
    fun `a download that takes longer than the timeout is given up`() = runTest {
        server.enqueue(MockResponse().setBody("slow").setHeadersDelay(2, TimeUnit.SECONDS))

        val downloader = HttpPortraitDownloader(OkHttpClient(), timeoutMillis = 200)

        assertNull(downloader.download(server.url("/p.jpg").toString()))
    }
}
