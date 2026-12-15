package com.tyraen.voicekeyboard.feature.update

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okio.ByteString.Companion.toByteString
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import kotlin.coroutines.CoroutineContext

internal class InvalidUpdate : IOException()

/**
 * The caller runs this on IO. Hold the lock through cancellation and stream closure so an
 * immediate retry never appends to the same file while the first writer is winding down.
 */
internal class ApkDownload(private val http: OkHttpClient) {
    private val lock = Mutex()

    init {
        require(!http.followRedirects)
    }

    suspend fun download(
        cacheDir: File,
        asset: UpdateAsset,
        verifyPackage: (File) -> Boolean,
        onProgress: (Int) -> Unit
    ): File = lock.withLock {
        val name = "VoiceKeyboard-${asset.version}-${asset.sha256}.apk"
        // Only verified files are ever placed under the FileProvider path.
        val incoming = File(cacheDir, "update-incoming")
        val ready = File(cacheDir, "updates")
        for (dir in listOf(incoming, ready)) {
            if (!dir.isDirectory && !dir.mkdirs()) throw IOException("Update cache unavailable")
            dir.listFiles()?.filter { it.name != name }?.forEach { it.delete() }
        }
        val part = File(incoming, name)
        val apk = File(ready, name)

        fun trusted(file: File): Boolean {
            if (file.length() != asset.size || file.sha256() != asset.sha256) return false
            if (!verifyPackage(file)) {
                file.delete()
                throw InvalidUpdate()
            }
            return true
        }

        if (apk.isFile) {
            if (trusted(apk)) {
                currentCoroutineContext().ensureActive()
                onProgress(100)
                return@withLock apk
            }
            apk.delete()
        }

        if (part.length() > asset.size) part.delete()
        try {
            // A corrupted prefix or a stale byte range gets one clean attempt, never a loop.
            var offset = part.length()
            while (true) {
                currentCoroutineContext().ensureActive()
                val result = if (offset == asset.size) Transfer.RESUMED else transfer(asset, part, offset, onProgress)
                currentCoroutineContext().ensureActive()
                if (result != Transfer.RESTART && trusted(part)) break
                if (offset == 0L || result == Transfer.FULL) throw InvalidUpdate()
                part.delete()
                offset = 0L
            }
        } catch (rejected: InvalidUpdate) {
            part.delete()
            throw rejected
        }
        currentCoroutineContext().ensureActive()
        if (!part.renameTo(apk)) throw IOException("Could not finalize APK")
        onProgress(100)
        apk
    }

    private fun File.sha256(): String {
        val digest = MessageDigest.getInstance("SHA-256")
        inputStream().use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().toByteString().hex()
    }

    private sealed interface Reply
    private class Redirect(val url: HttpUrl) : Reply
    private enum class Transfer : Reply { FULL, RESUMED, RESTART }

    private suspend fun transfer(
        asset: UpdateAsset, part: File, offset: Long, onProgress: (Int) -> Unit
    ): Transfer {
        var url = asset.url.toHttpUrl()
        // Check each destination before a connection is opened, including on a resumed request.
        repeat(4) {
            val context = currentCoroutineContext()
            context.ensureActive()
            val request = Request.Builder().url(url).header("Accept-Encoding", "identity")
                .apply { if (offset > 0) header("Range", "bytes=$offset-") }.build()
            val reply = read(request) { response ->
                if (response.isRedirect) {
                    val location = response.header("Location") ?: throw InvalidUpdate()
                    val next = url.resolve(location) ?: throw InvalidUpdate()
                    if (!next.isAssetHost()) throw InvalidUpdate()
                    Redirect(next)
                } else {
                    receive(response, asset, part, offset, context, onProgress)
                }
            }
            when (reply) {
                is Redirect -> url = reply.url
                is Transfer -> return reply
            }
        }
        throw InvalidUpdate()
    }

    private fun receive(
        response: Response, asset: UpdateAsset, part: File, offset: Long,
        context: CoroutineContext, onProgress: (Int) -> Unit
    ): Transfer {
        val start = when (response.code) {
            200 -> 0L // Server ignored Range. Truncate before writing the full response.
            206 -> {
                if (offset == 0L || response.headers("Content-Range") !=
                    listOf("bytes $offset-${asset.size - 1}/${asset.size}")) return Transfer.RESTART
                offset
            }
            416 -> return Transfer.RESTART
            else -> throw IOException("GitHub download failed (${response.code})")
        }
        val body = response.body ?: throw InvalidUpdate()
        if (response.header("Content-Encoding", "identity") != "identity" ||
            (response.code == 200 && response.header("Content-Range") != null) ||
            (body.contentLength() != -1L && body.contentLength() != asset.size - start)
        ) throw InvalidUpdate()

        context.ensureActive()
        var total = start
        var reported = -1
        FileOutputStream(part, start > 0).use { output ->
            val buffer = ByteArray(32 * 1024)
            val input = body.byteStream()
            while (true) {
                context.ensureActive()
                val percent = (total * 100 / asset.size).toInt().coerceAtMost(99)
                if (percent != reported) {
                    reported = percent
                    onProgress(percent)
                }
                val count = input.read(buffer)
                if (count < 0) break
                if (total + count > asset.size) throw InvalidUpdate()
                output.write(buffer, 0, count)
                total += count
            }
        }
        if (total != asset.size) throw IOException("Incomplete APK")
        return if (start > 0) Transfer.RESUMED else Transfer.FULL
    }

    private fun HttpUrl.isAssetHost() = isHttps && port == 443 &&
        username.isEmpty() && password.isEmpty() && fragment == null &&
        host in setOf("release-assets.githubusercontent.com", "objects.githubusercontent.com",
            "github-releases.githubusercontent.com")

    // Keep ownership of the mutex on this IO worker until use() has closed both streams.
    // The cancellation handler runs even if the worker is blocked in connect or read.
    private suspend fun read(request: Request, block: (Response) -> Reply): Reply =
        suspendCancellableCoroutine { continuation ->
            val call = http.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            continuation.resumeWith(runCatching { call.execute().use(block) })
        }
}
