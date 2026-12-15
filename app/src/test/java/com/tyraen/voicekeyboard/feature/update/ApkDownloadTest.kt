package com.tyraen.voicekeyboard.feature.update

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import okio.ByteString.Companion.toByteString
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.ArrayDeque
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class ApkDownloadTest {
    @get:Rule val cache = TemporaryFolder()
    private val incoming get() = File(cache.root, "update-incoming")
    private val ready get() = File(cache.root, "updates")
    private val payload = ByteArray(100_003) { (it % 251).toByte() }
    private val asset = assetFor(payload)
    private val requests = mutableListOf<Request>()
    private val cdn = "https://release-assets.githubusercontent.com/asset?token=short-lived"

    private fun assetFor(bytes: ByteArray, version: String = "1.2.3") =
        UpdateAsset(version, bytes.size.toLong(), bytes.toByteString().sha256().hex())

    private fun reply(code: Int = 200, bytes: ByteArray = payload, length: Long = bytes.size.toLong()) =
        Response.Builder().protocol(Protocol.HTTP_1_1).code(code).message("fixture")
            .body(Buffer().write(bytes).asResponseBody(contentLength = length))

    private fun redirect(target: String) = reply(302, byteArrayOf()).header("Location", target)

    private fun remaining(start: Int) = reply(206, payload.copyOfRange(start, payload.size))
        .header("Content-Range", "bytes $start-${payload.lastIndex}/${payload.size}")

    // Intercept before DNS. An empty script also verifies that a cache hit performs no HTTP.
    private fun downloader(vararg responses: Response.Builder): ApkDownload {
        val script = ArrayDeque(responses.toList())
        val client = OkHttpClient.Builder().followRedirects(false).addInterceptor { chain ->
            val request = chain.request()
            requests += request
            val next = script.pollFirst() ?: throw AssertionError("Unexpected request to ${request.url.host}")
            next.request(request).build()
        }.build()
        return ApkDownload(client)
    }

    private suspend fun ApkDownload.fetch(
        target: UpdateAsset = asset,
        verify: (File) -> Boolean = { true },
        progress: (Int) -> Unit = {}
    ): File = download(cache.root, target, verify, progress)

    private suspend fun interrupted(prefix: ByteArray = payload.copyOf(321)): File {
        try {
            downloader(reply(bytes = prefix, length = -1)).fetch(verify = { error("Incomplete APK") })
            fail("A short body must interrupt the download")
        } catch (error: IOException) {
            assertFalse(error is InvalidUpdate)
        }
        assertTrue(ready.listFiles()!!.isEmpty())
        val part = incoming.listFiles()!!.single()
        assertArrayEquals(prefix, part.readBytes())
        return part
    }

    private suspend fun rejected(block: suspend () -> Unit) {
        try {
            block()
            fail("Expected InvalidUpdate")
        } catch (_: InvalidUpdate) {
            assertTrue(incoming.listFiles()!!.isEmpty())
            assertTrue(ready.listFiles()!!.isEmpty())
        }
    }

    @Test fun `cancel midstream then resume through a fresh redirect after process restart`() = runBlocking {
        val job = launch {
            val owner = coroutineContext.job
            downloader(reply()).fetch(verify = { error("Cancelled download reached the verifier") }) {
                if (it > 0) owner.cancel()
            }
        }
        job.join()
        assertTrue(job.isCancelled)
        assertTrue(ready.listFiles()!!.isEmpty())
        val part = incoming.listFiles()!!.single()
        val offset = part.length().toInt()
        assertTrue(offset in 1 until payload.size)
        assertArrayEquals(payload.copyOf(offset), part.readBytes())

        val progress = mutableListOf<Int>()
        var verified = false
        val apk = downloader(redirect(cdn), remaining(offset)).fetch(verify = {
            assertEquals(part, it)
            assertTrue(ready.listFiles()!!.isEmpty())
            assertArrayEquals(payload, it.readBytes())
            verified = true
            true
        }) {
            if (it == 100) assertTrue(verified)
            progress += it
        }
        assertEquals(listOf(asset.url, asset.url, cdn), requests.map { it.url.toString() })
        assertNull(requests.first().header("Range"))
        for (request in requests.drop(1)) {
            assertEquals("bytes=$offset-", request.header("Range"))
            assertEquals("identity", request.header("Accept-Encoding"))
        }
        assertEquals(offset * 100 / payload.size, progress.first())
        assertEquals(100, progress.last())
        assertTrue(progress.zipWithNext().all { (a, b) -> a < b })
        assertFalse(part.exists())
        assertEquals(ready, apk.parentFile)
        assertArrayEquals(payload, apk.readBytes())
    }

    @Test fun `a 416 or mismatched 206 gets one clean request without a range`() = runBlocking {
        for (stale in listOf(reply(416), remaining(322), reply(206))) {
            interrupted()
            val apk = downloader(stale, reply()).fetch()
            assertEquals(listOf("bytes=321-", null), requests.takeLast(2).map { it.header("Range") })
            assertArrayEquals(payload, apk.readBytes())
            assertTrue(apk.delete())
        }
    }

    @Test fun `an ignored range truncates the previous prefix before consuming a 200`() = runBlocking {
        interrupted()
        val apk = downloader(reply()).fetch()
        assertEquals("bytes=321-", requests.last().header("Range"))
        assertArrayEquals(payload, apk.readBytes())
    }

    @Test fun `corrupt prefix retries once and a second hash mismatch fails closed`() = runBlocking {
        interrupted(ByteArray(321))
        rejected {
            downloader(remaining(321), reply(bytes = ByteArray(payload.size)))
                .fetch(verify = { error("Digest mismatch reached the verifier") })
        }
        assertEquals(listOf(null, "bytes=321-", null), requests.map { it.header("Range") })
    }

    @Test fun `wrong lengths content encodings and unsolicited ranges never reach package verification`() = runBlocking {
        for (bad in listOf(
            reply(length = asset.size - 1), reply(length = asset.size + 1),
            reply(bytes = payload + 0.toByte(), length = -1),
            reply().header("Content-Encoding", "gzip"),
            reply().header("Content-Range", "bytes 0-${payload.lastIndex}/${payload.size}"),
            remaining(0), reply(416)
        )) {
            rejected { downloader(bad).fetch(verify = { error("Invalid response reached the verifier") }) }
        }
    }

    @Test fun `a rejected package is deleted without announcing completion`() = runBlocking {
        val progress = mutableListOf<Int>()
        rejected { downloader(reply()).fetch(verify = { false }) { progress += it } }
        assertTrue(progress.isNotEmpty())
        assertFalse(100 in progress)
    }

    @Test fun `cancel during verification requires another trust check before publishing the file`() = runBlocking {
        val job = launch {
            val owner = coroutineContext.job
            downloader(reply()).fetch(verify = {
                owner.cancel()
                true
            }) { assertTrue(it < 100) }
        }
        job.join()
        assertTrue(job.isCancelled)
        assertTrue(ready.listFiles()!!.isEmpty())
        val complete = incoming.listFiles()!!.single()
        assertArrayEquals(payload, complete.readBytes())
        rejected { downloader().fetch(verify = { false }) }
        assertEquals(1, requests.size)
    }

    @Test fun `an oversized local partial is discarded before a new request`() = runBlocking {
        val part = interrupted()
        part.writeBytes(payload + 0.toByte())
        val apk = downloader(reply()).fetch()
        assertNull(requests.last().header("Range"))
        assertArrayEquals(payload, apk.readBytes())
    }

    @Test fun `a verified cache hit skips HTTP but rechecks package trust each time`() = runBlocking {
        val apk = downloader(reply()).fetch()
        val progress = mutableListOf<Int>()
        val cached = downloader().fetch(verify = { it == apk }) { progress += it }
        assertEquals(apk, cached)
        assertEquals(listOf(100), progress)
        rejected { downloader().fetch(verify = { false }) }
        assertEquals(1, requests.size)
    }

    @Test fun `same length cache damage requires fresh bytes and new verification`() = runBlocking {
        val apk = downloader(reply()).fetch()
        apk.writeBytes(ByteArray(payload.size))
        val replacement = downloader(reply()).fetch(verify = { it.readBytes().contentEquals(payload) })
        assertEquals(2, requests.size)
        assertNull(requests.last().header("Range"))
        assertArrayEquals(payload, replacement.readBytes())
    }

    @Test fun `changed digest or version cannot reuse a stale prefix or ready file`() = runBlocking {
        val part = interrupted()
        val changed = payload.clone().apply { this[0] = 42 }
        val apk = downloader(reply(bytes = changed)).fetch(assetFor(changed))
        assertFalse(part.exists())
        val newer = downloader(reply(bytes = changed)).fetch(assetFor(changed, "1.2.4"))
        assertFalse(apk.exists())
        assertArrayEquals(changed, newer.readBytes())
        assertEquals(3, requests.size)
        assertTrue(requests.all { it.header("Range") == null })
    }

    @Test fun `reject a disallowed redirect before contacting its host even after a valid hop`() = runBlocking {
        for (target in listOf(
            "http://release-assets.githubusercontent.com/file",
            "https://release-assets.githubusercontent.com.example.org/file",
            "https://objects.githubusercontent.com:8443/file",
            "https://user@objects.githubusercontent.com/file",
            "https://github-releases.githubusercontent.com/file#fragment",
            "https://github.com/other/project/releases"
        )) {
            val before = requests.size
            rejected { downloader(redirect(cdn), redirect(target)).fetch() }
            assertEquals(before + 2, requests.size)
        }
    }

    @Test fun `missing redirect location and redirect loops are rejected`() = runBlocking {
        rejected { downloader(reply(302)).fetch() }
        rejected { downloader(*Array(4) { redirect(cdn) }).fetch() }
        assertEquals(5, requests.size)
    }

    @Test fun `cancelling while awaiting headers closes the stalled HTTP call`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            server.start()
            val call = AtomicReference<Call>()
            val http = OkHttpClient.Builder().followRedirects(false).addInterceptor { chain ->
                call.set(chain.call())
                chain.proceed(chain.request().newBuilder().url(server.url("/stall")).build())
            }.build()
            val job = launch(Dispatchers.IO) {
                ApkDownload(http).fetch(verify = { error("Stalled request reached the verifier") })
            }
            try {
                assertNotNull(server.takeRequest(5, TimeUnit.SECONDS))
                withTimeout(2_000) { job.cancelAndJoin() }
                assertTrue(call.get().isCanceled())
                assertTrue(ready.listFiles()!!.isEmpty())
            } finally {
                job.cancelAndJoin()
                http.connectionPool.evictAll()
                http.dispatcher.executorService.shutdown()
            }
        }
    }
}
