package com.tyraen.voicekeyboard.feature.transcription

import com.tyraen.voicekeyboard.core.network.awaitResponse
import com.tyraen.voicekeyboard.core.network.newSpeechCall
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import okhttp3.Call
import okhttp3.Connection
import okhttp3.Dns
import okhttp3.EventListener
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import okio.BufferedSink
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NoRouteToHostException
import java.net.Proxy
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.ExecutionException
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** The call has finished without reaching TLS or acquiring a connection for the recording. */
class PrimaryUnavailableException(cause: Throwable) : IOException("Speech server unreachable before upload", cause)

private const val CONNECT_BUDGET_MS = 3_000L

internal suspend fun <T> OkHttpClient.awaitTranscription(
    request: Request,
    config: TranscriptionConfig,
    read: (Response) -> T
): T {
    if (!config.allowFailover) return newSpeechCall(request, config.privateCa).awaitResponse(read)

    val attempt = ConnectionAttempt()
    // OkHttp can retry a buffered POST after a disconnect on a reused socket. Allow retries
    // across IP addresses until sending begins, then keep the recording with this provider.
    val body = checkNotNull(request.body)
    val recording = request.newBuilder().post(object : RequestBody() {
        override fun isOneShot() = true
        override fun contentType() = body.contentType()
        override fun contentLength() = body.contentLength()
        override fun writeTo(sink: BufferedSink) = body.writeTo(sink)
    }).build()
    val call = newBuilder()
        .dns(BoundedDns(dns))
        .eventListener(attempt)
        .connectTimeout(minOf(connectTimeoutMillis.takeIf { it > 0 }?.toLong() ?: CONNECT_BUDGET_MS,
            CONNECT_BUDGET_MS), TimeUnit.MILLISECONDS)
        .build().newSpeechCall(recording, config.privateCa)

    try {
        return coroutineScope {
            // Count DNS and all IP addresses together. Never race a still-running call against
            // another provider. Only the terminal OkHttp callback can release the recording.
            val deadline = launch {
                attempt.started.await()
                delay(CONNECT_BUDGET_MS)
                attempt.expire(call)
            }
            try {
                call.awaitResponse(read)
            } finally {
                deadline.cancel()
            }
        }
    } catch (e: IOException) {
        currentCoroutineContext().ensureActive()
        if (attempt.unavailable(call, e)) throw PrimaryUnavailableException(e)
        throw e
    }
}

/** Per call, including all of OkHttp's internal route attempts. A veto is permanent. */
private class ConnectionAttempt : EventListener() {
    val started = CompletableDeferred<Unit>()
    private var eligible = true
    private var resolving = false
    private var connecting = false
    private var expired = false
    private var failedToConnect = false

    @Synchronized override fun proxySelectEnd(call: Call, url: HttpUrl, proxies: List<Proxy>) {
        // A proxy lookup, CONNECT or authentication failure tells us little about the provider.
        if (proxies.any { it.type() != Proxy.Type.DIRECT }) eligible = false
    }

    @Synchronized override fun dnsStart(call: Call, domainName: String) {
        resolving = true
        started.complete(Unit)
    }

    @Synchronized override fun dnsEnd(call: Call, domainName: String, inetAddressList: List<InetAddress>) {
        resolving = false
    }

    @Synchronized override fun connectStart(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy) {
        if (proxy.type() != Proxy.Type.DIRECT) eligible = false
        connecting = true
        started.complete(Unit)
    }

    @Synchronized override fun connectFailed(
        call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy, protocol: Protocol?, ioe: IOException
    ) {
        failedToConnect = ioe.isConnectFailure()
        if (!expired && !failedToConnect) eligible = false
    }

    @Synchronized override fun secureConnectStart(call: Call) { eligible = false }
    @Synchronized override fun connectionAcquired(call: Call, connection: Connection) { eligible = false }

    // Serialized with the transitions above so a timeout can never cancel an upload or TLS.
    @Synchronized fun expire(call: Call) {
        if (eligible && (resolving || connecting) && !call.isCanceled()) {
            expired = true
            call.cancel()
        }
    }

    @Synchronized fun unavailable(call: Call, error: IOException): Boolean =
        eligible && (expired || (!call.isCanceled() &&
            ((resolving && error is UnknownHostException) ||
                (connecting && failedToConnect && error.isConnectFailure()))))

    private fun IOException.isConnectFailure(): Boolean =
        this is ConnectException || this is NoRouteToHostException || this is SocketTimeoutException
}

// A platform lookup can ignore interruption and outlive Call.cancel(). Bound the worker count
// and wait only for addresses. A late resolver result cannot start or resume an HTTP request.
private data class BoundedDns(val delegate: Dns) : Dns {
    override fun lookup(hostname: String): List<InetAddress> {
        val lookup = try {
            workers.submit<List<InetAddress>> { delegate.lookup(hostname) }
        } catch (e: RejectedExecutionException) {
            throw InterruptedIOException("Speech resolver busy").apply { initCause(e) }
        }
        return try {
            lookup.get(CONNECT_BUDGET_MS, TimeUnit.MILLISECONDS)
        } catch (e: TimeoutException) {
            throw UnknownHostException("Speech DNS timed out").apply { initCause(e) }
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw InterruptedIOException("Speech lookup interrupted").apply { initCause(e) }
        } catch (e: ExecutionException) {
            throw (e.cause as? IOException ?: IOException("Speech lookup failed", e.cause))
        } finally {
            lookup.cancel(true)
        }
    }

    companion object {
        private val workers = ThreadPoolExecutor(
            0, 2, 15, TimeUnit.SECONDS, SynchronousQueue(),
            { task -> Thread(task, "speech-dns").apply { isDaemon = true } }
        )
    }
}
