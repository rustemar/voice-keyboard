package com.tyraen.voicekeyboard.feature.ime

import android.content.Context
import com.tyraen.voicekeyboard.core.logging.DiagnosticLog
import com.tyraen.voicekeyboard.feature.transcription.OnDeviceSpeech
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

/**
 * Durable, process-wide store of queued and failed recordings. The audio lives in
 * `filesDir/parked/<id>.<ext>` (NOT externalCacheDir, which the OS may evict) with a JSON sidecar
 * `<id>.json` holding the non-secret config snapshot ([ParkedRecording]).
 *
 * Concurrency model: ALL state ([items], [inFlight], [loaded]) is confined to a single dedicated
 * thread ([dispatcher]). Every public method is a `suspend` that hops onto it, so callers from the
 * IME main thread, the connectivity callback thread, and IO can interleave safely without locks.
 * Only [count] (a thread-safe StateFlow) and [isLoaded] (volatile) are read from other threads.
 */
class ParkedRecordingStore internal constructor(
    private val dir: File,
    private val dispatcher: CoroutineDispatcher
) {
    constructor(context: Context) : this(
        File(context.filesDir, DIR_NAME),
        Executors.newSingleThreadExecutor { r ->
            Thread(r, "parked-store").apply { isDaemon = true }
        }.asCoroutineDispatcher()
    )

    init { dir.mkdirs() }

    companion object {
        private const val TAG = "ParkedStore"
        private const val DIR_NAME = "parked"
        private const val CANCELLED_SUFFIX = ".json.cancelled"
        /** Safety valve so a permanently-failing endpoint can't fill storage without bound. */
        private const val MAX_ITEMS = 50
        private val seq = AtomicLong(0)
    }


    // --- confined to [dispatcher] ---
    private val items = ArrayList<ParkedRecording>()
    private val inFlight = HashSet<String>()
    private var loaded = false
    private val cancelledWork = HashSet<String>()
    // ---

    private val _count = MutableStateFlow(0)
    /** Recordings available for retry. Fresh captures in the live queue use its separate badge. */
    val count: StateFlow<Int> = _count

    private val _recordings = MutableStateFlow<List<ParkedRecording>>(emptyList())
    /** Immutable published snapshot, including claimed items, for single-item queue controls. */
    val recordings: StateFlow<List<ParkedRecording>> = _recordings

    @Volatile private var loadPublished = false
    /** Thread-safe read-only signal that the initial load has published its results. */
    val isLoaded: Boolean get() = loadPublished

    /** Scan disk and load any parked recordings. Idempotent; safe to call from app startup. */
    suspend fun ensureLoaded() = withContext(dispatcher) {
        // A restart drops the cancellation coroutine. Subsequent connectivity/manual drains
        // can finish deleting its durable tombstone even if startup cleanup still failed.
        if (loaded) items.removeAll { it.state == ParkedRecording.State.CANCELLED && deleteRecording(it) }
        loadIfNeeded()
    }

    private fun loadIfNeeded() {
        if (loaded) return
        loaded = true
        val files = dir.listFiles() ?: emptyArray()
        for (sidecar in files) {
            val cancelledFile = sidecar.name.endsWith(CANCELLED_SUFFIX)
            if (!cancelledFile && !sidecar.name.endsWith(".json")) continue
            val rec = try {
                ParkedRecording.fromJson(sidecar.readText())
            } catch (error: IOException) {
                DiagnosticLog.recordFailure(TAG, "Could not read recording details; retained for recovery", error)
                continue
            }
            if (rec == null) {
                sidecar.delete() // unparseable sidecar — drop it
                continue
            }
            if (cancelledFile || rec.state == ParkedRecording.State.CANCELLED) {
                cancelledWork.add(rec.workId)
                val cancelled = rec.copy(state = ParkedRecording.State.CANCELLED)
                if (!deleteRecording(cancelled)) items.add(cancelled)
                continue
            }
            if (!File(rec.audioPath).exists()) {
                sidecar.delete() // audio gone — nothing left to retry
                continue
            }
            // A crash could have left an item mid-attempt; reset transient ones to WAITING so the
            // retry loop picks them up again. Permanent (NEEDS_ATTENTION) ones stay as-is.
            items.add(
                if (rec.state == ParkedRecording.State.NEEDS_ATTENTION) rec
                else rec.copy(state = ParkedRecording.State.WAITING_NETWORK)
            )
        }
        items.sortWith(compareBy<ParkedRecording> { it.createdAt }.thenBy { it.id })
        // Note: orphan audio with no sidecar is intentionally left untouched — we can't reconstruct
        // its config, but deleting it is exactly the data loss we are preventing.
        publish()
        loadPublished = true
        DiagnosticLog.record(TAG, "Loaded ${items.size} parked recording(s)")
    }

    /** Number of items that can be claimed for a retry right now (WAITING and not in flight). */
    suspend fun waitingCount(): Int = withContext(dispatcher) {
        loadIfNeeded()
        items.count { it.state == ParkedRecording.State.WAITING_NETWORK && it.id !in inFlight }
    }

    /** Atomically take all retryable items and mark them in-flight so no other drain double-claims. */
    suspend fun claimWaiting(recordingIds: Set<String>? = null): List<ParkedRecording> = withContext(dispatcher) {
        loadIfNeeded()
        val claimable = items.filter {
            it.state == ParkedRecording.State.WAITING_NETWORK && it.id !in inFlight &&
                (recordingIds == null || it.id in recordingIds)
        }
        claimable.forEach { inFlight.add(it.id) }
        claimable
    }

    /** Save the audio and capture-time config together before the first attempt. */
    suspend fun park(
        item: ProcessingQueue.QueueItem,
        source: File,
        state: ParkedRecording.State,
        attemptCount: Int
    ): ParkedRecording? = withContext(dispatcher) {
        loadIfNeeded()
        if (item.workId in cancelledWork) {
            source.delete()
            return@withContext null
        }
        if (!source.exists()) {
            DiagnosticLog.record(TAG, "park: source missing ${source.name}")
            return@withContext null
        }
        val ext = source.extension.ifBlank { "ogg" }
        val id = "parked_${System.currentTimeMillis()}_${seq.getAndIncrement()}"
        val dest = File(dir, "$id.$ext")
        // Write the sidecar BEFORE moving the audio. That way we can never end up with audio that
        // has no sidecar (which loadIfNeeded can't reconstruct and would silently leak). If the
        // move then fails, the sidecar points at missing audio and is dropped on the next load.
        val rec = ParkedRecording.fromQueueItem(item, id, dest.absolutePath, state, attemptCount)
        if (!writeSidecar(rec)) throw IOException("Could not save recording details")
        // Both directories are in private internal storage. An atomic move prevents a crash
        // halfway through copying from exposing a partial audio file to the provider.
        if (!source.renameTo(dest)) {
            File(dir, sidecarName(id)).delete()
            throw IOException("Could not move the recording into the queue")
        }
        items.add(rec)
        enforceCap()
        publish()
        DiagnosticLog.record(TAG, "Stored $id state=$state")
        rec
    }

    /**
     * If native inference kills the process (e.g. low memory), don't reload the same large
     * model on every app launch. Keep the live claim and badge state unchanged. A successful
     * attempt deletes this sidecar and a handled error replaces it with the usual retry state.
     */
    internal suspend fun guardLocalAttempt(
        id: String, selection: OnDeviceSpeech.Language? = null,
        segments: List<OnDeviceSpeech.Segment> = emptyList()
    ) = withContext(dispatcher) {
        val index = items.indexOfFirst { it.id == id }
        if (index < 0) return@withContext
        val rec = items[index]
        if (rec.workId in cancelledWork || rec.state == ParkedRecording.State.CANCELLED) return@withContext
        check(rec.endpoint == OnDeviceSpeech.ENDPOINT)
        val pinned = if (selection == null) rec else {
            check(!rec.languageResolved && selection in rec.candidates)
            rec.copy(model = selection.model, language = selection.language, languageResolved = true,
                segments = segments)
        }
        if (!writeSidecar(pinned.copy(state = ParkedRecording.State.NEEDS_ATTENTION, attemptCount = rec.attemptCount + 1))) {
            throw IOException("Could not save local recognition state")
        }
        // A handled decoder failure updates the in-memory entry. Preserve the same decision there.
        items[index] = pinned
    }

    /** Commit the recipient before uploading. A crash must never send a backup's audio to the primary. */
    internal suspend fun setSpeechRoute(item: ProcessingQueue.QueueItem) = withContext(dispatcher) {
        val index = items.indexOfFirst { it.id == item.parkedId && it.workId == item.workId }
        check(index >= 0 && item.workId !in cancelledWork && items[index].state == ParkedRecording.State.QUEUED)
        val config = item.transcriptionConfig
        // Provider failover cannot reassign a recording made for local recognition.
        check(items[index].endpoint != OnDeviceSpeech.ENDPOINT && config.endpoint != OnDeviceSpeech.ENDPOINT)
        val updated = items[index].copy(
            endpointProfileId = item.endpointProfileId, backupForId = item.backupForId,
            authMode = config.authMode, privateCa = config.privateCa, endpoint = config.endpoint, model = config.model
        )
        if (!writeSidecar(updated)) throw IOException("Could not save the selected speech profile")
        items[index] = updated
    }

    /** Record the outcome of a finished attempt on an already-parked item; releases the in-flight claim. */
    suspend fun update(id: String, state: ParkedRecording.State) = withContext(dispatcher) {
        loadIfNeeded()
        val idx = items.indexOfFirst { it.id == id }
        if (idx >= 0 && items[idx].workId !in cancelledWork) {
            val updated = items[idx].copy(state = state, attemptCount = items[idx].attemptCount + 1)
            if (!writeSidecar(updated)) throw IOException("Could not save recording state")
            items[idx] = updated
        }
        inFlight.remove(id)
        enforceCap()
        publish()
    }

    /** A recording was transcribed successfully: delete its audio, then its sidecar, and drop it. */
    suspend fun markDone(id: String) = withContext(dispatcher) {
        loadIfNeeded()
        val idx = items.indexOfFirst { it.id == id }
        if (idx >= 0) {
            if (!deleteRecording(items[idx])) throw IOException("Could not release the completed recording")
            items.removeAt(idx)
        }
        inFlight.remove(id)
        publish()
        DiagnosticLog.record(TAG, "Done $id total=${items.size}")
    }

    /**
     * Cancel exactly one capture identity. Serialized with park/claim/update: a late park cannot
     * recreate a cancelled item. Persist the marker before deleting so restart cannot retry it.
     */
    suspend fun cancel(workId: String) = withContext(dispatcher) {
        loadIfNeeded()
        cancelledWork.add(workId)
        val doomed = items.filter { it.workId == workId }
        var cleanupPending = false
        for (rec in doomed) {
            val cancelled = rec.copy(state = ParkedRecording.State.CANCELLED)
            val renamed = File(dir, "${rec.id}$CANCELLED_SUFFIX")
            if (!renamed.isFile && !writeSidecar(cancelled)) {
                // Low storage can prevent a new JSON write. Renaming the original sidecar
                // fences replay without writing another copy of the recording details.
                File(dir, sidecarName(rec.id)).renameTo(renamed)
            }
            if (deleteRecording(cancelled)) {
                items.remove(rec)
            } else {
                items[items.indexOf(rec)] = cancelled
                cleanupPending = true
            }
            inFlight.remove(rec.id)
        }
        if (doomed.isNotEmpty()) publish()
        if (cleanupPending) throw IOException("Could not finish deleting the cancelled recording")
    }

    private fun deleteRecording(rec: ParkedRecording): Boolean {
        // Keep the sidecar until the audio is gone. Failed cleanup can be attempted again.
        val audio = File(rec.audioPath)
        if (audio.exists() && !audio.delete()) return false
        val sidecar = File(dir, sidecarName(rec.id))
        if (sidecar.exists() && !sidecar.delete()) return false
        if (rec.state != ParkedRecording.State.CANCELLED) return true
        val renamed = File(dir, "${rec.id}$CANCELLED_SUFFIX")
        return !renamed.exists() || renamed.delete()
    }

    /** Manual resend: give every NEEDS_ATTENTION item another chance (user likely fixed the key). */
    suspend fun promoteNeedsAttentionToWaiting() = withContext(dispatcher) {
        loadIfNeeded()
        var changed = false
        for (i in items.indices) {
            if (items[i].state == ParkedRecording.State.NEEDS_ATTENTION) {
                val updated = items[i].copy(state = ParkedRecording.State.WAITING_NETWORK)
                if (!writeSidecar(updated)) continue
                items[i] = updated
                changed = true
            }
        }
        if (changed) publish()
    }

    /**
     * User gave up on the unsent recordings: delete audio and sidecars of every parked item that
     * is not being retried at this very moment, return the count. The badge counts all states, so
     * deleting only the permanently-failed ones would leave a badge nothing could clear offline.
     */
    suspend fun discardUnsent(): Int = withContext(dispatcher) {
        loadIfNeeded()
        val doomed = items.filter { it.isAvailableForRetry && it.id !in inFlight }
        val deleted = doomed.filter(::deleteRecording)
        for (rec in deleted) {
            items.remove(rec)
        }
        if (deleted.isNotEmpty()) publish()
        DiagnosticLog.record(TAG, "Discarded ${deleted.size} unsent item(s), total=${items.size}")
        deleted.size
    }

    private fun enforceCap() {
        val failed = items.filter { it.isAvailableForRetry && it.attemptCount > 0 }
        val excess = (failed.size - MAX_ITEMS).coerceAtLeast(0)
        // A drain can claim every older recording while the newest one is still processing.
        // Defer a busy oldest entry until it succeeds or update() releases its claim. Never
        // substitute a newer recording for it, especially the one that has just failed.
        for (rec in failed.take(excess)) {
            if (rec.id in inFlight) continue
            if (!deleteRecording(rec)) continue
            items.remove(rec)
            DiagnosticLog.record(TAG, "Cap exceeded — dropped oldest ${rec.id}")
        }
    }

    private fun sidecarName(id: String) = "$id.json"

    private fun writeSidecar(rec: ParkedRecording): Boolean {
        val tmp = File(dir, "${rec.id}.json.tmp")
        return try {
            tmp.writeText(rec.toJson())
            if (!tmp.renameTo(File(dir, sidecarName(rec.id)))) throw IOException("Could not commit recording details")
            true
        } catch (e: Exception) {
            DiagnosticLog.recordFailure(TAG, "writeSidecar failed for ${rec.id}", e)
            false
        } finally {
            tmp.delete()
        }
    }

    private fun publish() {
        val parked = items.filter { it.isAvailableForRetry }
        _recordings.value = parked
        _count.value = parked.size
    }

    private val ParkedRecording.isAvailableForRetry: Boolean
        get() = state == ParkedRecording.State.WAITING_NETWORK || state == ParkedRecording.State.NEEDS_ATTENTION
}
