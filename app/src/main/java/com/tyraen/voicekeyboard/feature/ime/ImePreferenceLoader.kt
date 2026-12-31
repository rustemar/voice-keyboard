package com.tyraen.voicekeyboard.feature.ime

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** One per input view. All requests and callbacks run on Main. */
internal class ImePreferenceLoader(private val read: suspend () -> Unit) {
    private val mutex = Mutex()
    private var pending = 0

    val isLoading: Boolean get() = pending > 0

    /** A disk failure belongs to the newest request. A cancelled view must stay silent. */
    suspend fun loadForPanel(onFailure: (Exception) -> Unit): Boolean = try {
        load()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        if (!isLoading) onFailure(error)
        false
    }

    /**
     * The show request owns auto-start and must finish after the initial view load.
     * Count waiters too, so no tap can use a stale server between successive reads.
     * Only the last request may act on the resulting settings.
     */
    suspend fun load(): Boolean {
        pending++
        try {
            mutex.withLock { read() }
        } finally {
            pending--
        }
        return !isLoading
    }
}
