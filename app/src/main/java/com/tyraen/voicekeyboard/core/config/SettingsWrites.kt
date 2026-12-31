package com.tyraen.voicekeyboard.core.config

import androidx.annotation.MainThread
import com.tyraen.voicekeyboard.core.logging.DiagnosticLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The IME and the settings windows edit some of the same keys. Keep taps in admission
 * order across view recreation. DataStore still owns disk I/O. Only enqueue the write,
 * never a connection test or any read that waits for the queue.
 */
internal class SettingsWrites(private val scope: CoroutineScope) {
    companion object {
        val shared by lazy { SettingsWrites(CoroutineScope(Dispatchers.Main.immediate + SupervisorJob())) }
    }

    private val lock = Mutex()
    private var revision = 0L

    @MainThread
    fun enqueue(tag: String, write: suspend () -> Unit): Deferred<Result<Unit>> {
        revision++
        // Join the FIFO mutex synchronously, before the next tap or read can arrive.
        return scope.async(start = CoroutineStart.UNDISPATCHED) {
            lock.withLock {
                try {
                    write()
                    Result.success(Unit)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    DiagnosticLog.recordFailure(tag, "Could not save settings", error)
                    Result.failure(error)
                }
            }
        }
    }

    @MainThread
    suspend fun awaitPending() = lock.withLock { Unit }

    /** A tap during a suspended read must also win over the old snapshot. */
    @MainThread
    suspend fun <T> readLatest(read: suspend () -> T): T {
        while (true) {
            val before = revision
            awaitPending()
            if (revision != before) continue
            val result = read()
            if (revision == before) return result
        }
    }
}
