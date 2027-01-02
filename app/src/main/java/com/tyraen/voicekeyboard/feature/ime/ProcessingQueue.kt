package com.tyraen.voicekeyboard.feature.ime

import android.os.SystemClock
import com.tyraen.voicekeyboard.core.config.EndpointProfile
import com.tyraen.voicekeyboard.core.config.EndpointProfiles
import com.tyraen.voicekeyboard.core.config.PostProcessingPreferences
import com.tyraen.voicekeyboard.core.config.PreferenceStore
import com.tyraen.voicekeyboard.core.config.SpeechAuthMode
import com.tyraen.voicekeyboard.core.logging.DiagnosticLog
import com.tyraen.voicekeyboard.core.network.ConnectivityMonitor
import com.tyraen.voicekeyboard.feature.audio.PcmUploadSource
import com.tyraen.voicekeyboard.feature.postprocessing.PromptParts
import com.tyraen.voicekeyboard.feature.postprocessing.PostProcessingArtifactStripper
import com.tyraen.voicekeyboard.feature.postprocessing.PostProcessingClient
import com.tyraen.voicekeyboard.feature.postprocessing.PostProcessingPrompts
import com.tyraen.voicekeyboard.feature.postprocessing.RecentDictationContext
import com.tyraen.voicekeyboard.feature.transcription.SpeechToTextClient
import com.tyraen.voicekeyboard.feature.transcription.OnDeviceSpeech
import com.tyraen.voicekeyboard.feature.transcription.PrimaryUnavailableException
import com.tyraen.voicekeyboard.feature.transcription.TranscriptionConfig
import com.tyraen.voicekeyboard.feature.vocabulary.TextDictionary
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

data class SpeechRoute(val isBackup: Boolean, val completed: Boolean = false)

/**
 * Process-wide engine that turns recordings into inserted text: transcribe → post-process →
 * deliver. There is ONE instance for the whole app (held by `ServiceLocator`); it outlives the IME
 * input view, so recreating the keyboard panel can no longer orphan in-flight work or parked
 * recordings (the bug behind the lost dictation).
 *
 * Offline resilience:
 * - Before each attempt it checks availability for that provider ([ConnectivityMonitor]). Public
 *   APIs require validated internet; loopback and private-network servers do not.
 * - Fresh recordings enter [ParkedRecordingStore] before transcription. After process death or
 *   transient failure they are retried
 *   indefinitely with capped exponential backoff, driven both by a timer and by a
 *   network-available callback. It never gives up and never deletes a parked recording on teardown.
 * - Permanent failures (bad/missing key, 4xx other than 408 and a rate-limit 429) are parked as
 *   NEEDS_ATTENTION and surfaced via the resend button rather than looped on forever.
 *
 * Threading: this object's own state (queue, listener, retry loop) lives on [scope] (Main). The
 * connectivity callback only ever calls [onNetworkAvailable], which hops onto Main. The durable
 * store is independently thread-confined.
 */
class ProcessingQueue internal constructor(
    private val speechClient: SpeechToTextClient,
    private val processText: suspend (PromptParts, PostProcessingPreferences, String?) -> Result<String>,
    private val store: ParkedRecordingStore,
    private val isOnline: () -> Boolean,
    private val loadEndpointProfiles: suspend () -> EndpointProfiles,
    private val loadPostProcessing: suspend () -> PostProcessingPreferences,
    private val savedTranscriptDelivery: suspend (PendingTranscript) -> Unit,
    private val scope: CoroutineScope,
    elapsedRealtime: () -> Long,
    private val isTranscriptCompleted: suspend (String) -> Boolean = { false },
    private val acknowledgeTranscriptCleanup: suspend (String) -> Unit = {},
    private val canAccessEndpoint: suspend (String) -> Boolean = { isOnline() },
    private val preparationDispatcher: CoroutineDispatcher = Dispatchers.Unconfined,
    private val checkpointEditorDelivery: suspend (PendingTranscript) -> Unit = {},
    private val discardEditorCheckpoint: suspend (String) -> Unit = {},
    private val onDeviceSpeech: OnDeviceSpeech? = null,
    private val needsConnectionCheck: (String) -> Boolean = { false },
    private val editLocalText: suspend (String, PostProcessingPreferences) -> Result<String> =
        { _, _ -> error("Local text editing is unavailable") }
) {
    constructor(
        speechClient: SpeechToTextClient,
        postProcessingClient: PostProcessingClient,
        store: ParkedRecordingStore,
        connectivity: ConnectivityMonitor,
        preferenceStore: PreferenceStore,
        pendingTranscriptStore: PendingTranscriptStore,
        onDeviceSpeech: OnDeviceSpeech? = null,
        needsConnectionCheck: (String) -> Boolean = { false }
    ) : this(
        speechClient,
        { prompt, prefs, model -> postProcessingClient.process(prompt, prefs, model) },
        store,
        connectivity::isOnline,
        preferenceStore::loadEndpointProfiles,
        preferenceStore::loadPostProcessing,
        { pendingTranscriptStore.save(it) },
        CoroutineScope(Dispatchers.Main + SupervisorJob()),
        SystemClock::elapsedRealtime,
        pendingTranscriptStore::isCompleted,
        pendingTranscriptStore::acknowledgeAudioCleanup,
        connectivity::canAccessEndpoint,
        Dispatchers.Default,
        pendingTranscriptStore::checkpointEditorDelivery,
        pendingTranscriptStore::discardEditorCheckpoint,
        onDeviceSpeech,
        needsConnectionCheck,
        postProcessingClient::processLocal
    )

    enum class ProcessingPhase { TRANSCRIBING, POST_PROCESSING }

    /** The input view may accept a result only in its original editor session. Results that
     * cannot be inserted are saved privately for the user to insert or copy later. */
    interface Listener {
        /** Return true only after the original editor accepted the text. This call cannot suspend. */
        fun onTextReady(text: String, addTrailingSpace: Boolean, editorSessionToken: Long): Boolean
        fun onTextReady(
            text: String, addTrailingSpace: Boolean, editorSessionToken: Long,
            autoSendRequest: AutoSendPolicy.Request?
        ): Boolean = onTextReady(text, addTrailingSpace, editorSessionToken)
        fun onQueueCountChanged(count: Int)
        fun onProcessingPhaseChanged(phase: ProcessingPhase)
        fun onSpeechRouteChanged(route: SpeechRoute?) {}
        fun onEmptyLocalDictation(editorSessionToken: Long) {}
        /** The exact local recording that produced no text, for hosts that own that capture. */
        fun onLocalDictationEmpty(workId: String) {}
        /** A recording was parked for attention/retry; lets a host end its own external session. */
        fun onDictationFailed(workId: String) {}
        fun onFailedCountChanged(count: Int)
        fun onError(message: String)
        fun onCancellableWorkChanged(available: Boolean) {}
        fun dictationTarget(editorSessionToken: Long): DictationTarget = DictationTarget.EDITOR
        /** Commit exactly this text in the original terminal. No spacing or send action. */
        fun onTerminalTextReady(text: String, editorSessionToken: Long): Boolean = false
        fun onPositionLost() {}
        fun onCommandSaved(id: String, editorSessionToken: Long) {}
        /** A failed/unfinished chunk must not be sent later as part of a newer composed draft. */
        fun onAutoSendInvalidated() {}
    }

    companion object {
        private const val TAG = "ProcessingQueue"
        private val creationOrder = AtomicLong(0)
        private fun nextCreatedAt(): Long = creationOrder.updateAndGet {
            maxOf(System.currentTimeMillis(), it + 1)
        }
        // A couple of quick in-line attempts absorb a momentary blip without the parking round-trip.
        private const val IMMEDIATE_ATTEMPTS = 2
        private const val IMMEDIATE_BACKOFF_MS = 1000L
        // Indefinite background retry: starts fast, backs off, capped. Reset when internet returns.
        private const val INITIAL_RETRY_BACKOFF_MS = 5_000L
        private const val MAX_RETRY_BACKOFF_MS = 5 * 60_000L
        /** Transcripts up to this length may legitimately post-process to nothing ("um, uh"). */
        private const val FILLER_MAX_CHARS = 25
        private const val LOCAL_EDIT_TIMEOUT_MS = 15_000L

        private val BILLING_429_MARKERS = listOf("insufficient_quota", "credit_balance", "spend_limit", "usage_limit")

        /**
         * Heuristic: is this failure worth retrying (network blip, rate limit, server error) or
         * permanent (bad key, bad request)? HTTP codes arrive as "API error <code>: ..." from
         * WhisperApiClient. 408 and a rate-limit 429 are 4xx but temporary, so they are checked
         * before the blanket 4xx rule: such a recording waits and resends instead of needing
         * attention. A billing 429 (no credit, a spend or usage cap) does not lift by waiting.
         * "billing" itself is not a marker: Groq's rate-limit message links to its billing page.
         */
        internal fun isTransientError(error: Throwable?): Boolean {
            when (error) {
                null -> return false
                is PrimaryUnavailableException -> return true
                // A policy refusal such as "CLEARTEXT communication ... not permitted by network
                // security policy": it mentions the network but waiting never fixes it.
                is java.net.UnknownServiceException,
                is java.security.cert.CertificateException,
                is javax.net.ssl.SSLPeerUnverifiedException -> return false
                is javax.net.ssl.SSLHandshakeException -> return error.cause !is java.security.cert.CertificateException
                is java.net.SocketTimeoutException,
                is java.net.UnknownHostException,
                is java.net.ConnectException,
                is java.net.SocketException,
                is java.io.InterruptedIOException,
                is javax.net.ssl.SSLException -> return true
            }
            val msg = error?.message?.lowercase() ?: return true // unknown I/O error → assume transient
            if (msg.contains("api error 429")) return BILLING_429_MARKERS.none { msg.contains(it) }
            if (msg.contains("api error 408")) return true
            if (Regex("api error 4\\d\\d").containsMatchIn(msg)) return false
            return listOf(
                "timeout", "timed out", "connection abort", "connection reset",
                "unreachable", "failed to connect", "broken pipe", "network", "abort"
            ).any { msg.contains(it) } || msg.contains("api error 5")
        }
    }

    data class WorkIdentity(val workId: String, val createdAt: Long)

    data class QueueItem(
        val audioFile: File,
        val transcriptionConfig: TranscriptionConfig,
        val addTrailingSpace: Boolean,
        val singleWordStripPunctuation: Boolean,
        val vocabulary: String,
        val ppPreferences: PostProcessingPreferences?,
        val ppFix: Boolean,
        val ppShorten: Boolean,
        val ppEmoji: Boolean,
        val ppRhyme: Boolean,
        val ppTranslate: Boolean,
        val ppTerminal: Boolean,
        /** Identity of the durable source once admission completes. */
        val parkedId: String? = null,
        /** RAM-only capture generation. Restored parked recordings deliberately have none. */
        val contextToken: Long? = null,
        /** Original editor session; never serialized into parked recordings. */
        val editorSessionToken: Long? = null,
        /** One-shot consent from a silence-stopped capture. Never serialized or restored. */
        val autoSendRequest: AutoSendPolicy.Request? = null,
        val workId: String = UUID.randomUUID().toString(),
        val createdAt: Long = nextCreatedAt(),
        /** Capture-time text preferences; never sent to the speech provider. */
        val postProcessingVocabulary: String = "",
        val replacementRules: String = "",
        /** Retries never inherit one-shot automatic-send consent. */
        val isReplay: Boolean = false,
        val endpointProfileId: String = EndpointProfile.DEFAULT_ID,
        /** Follows this capture through file admission only. Retries start from the full WAV. */
        val earlyRecognition: OnDeviceSpeech.Early? = null,
        /** Only a fresh capture can change providers. Never add a backup to old recordings. */
        val backupProfile: EndpointProfile? = null,
        /** A switched recording is bound to the backup on any further retries. */
        val backupForId: String? = null,
        /** A single live capture can authorize editing. No retries, sidecar or restored item. */
        val localEditing: PostProcessingPreferences? = null,
        /** RAM-only position shared by overlapping captures in the original editor. */
        val anchor: DictationAnchor? = null,
        /** A restored terminal recording requires review even without a live anchor. */
        val terminalCapture: Boolean = false
    )

    // The preference for *new* recordings must never reroute captured audio, including retries.
    private val QueueItem.isLocal get() = transcriptionConfig.endpoint == OnDeviceSpeech.ENDPOINT

    private val queue = ConcurrentLinkedQueue<QueueItem>()
    // Admission runs for every finished capture, even while the provider is busy with an older one.
    // The single consumer awaits these writes in original queue order.
    private val admissions = HashMap<String, Deferred<ParkedRecording?>>()
    private var processingJob: Job? = null
    private var isProcessing = false
    private var activeItem: QueueItem? = null
    private var activePhase: ProcessingPhase? = null
    private var activeRoute: SpeechRoute? = null
    private val cancelledWork = HashSet<String>()
    private val deliveredWork = HashSet<String>()
    /** A short, non-cancellable insertion/save transaction; a failed save is still retryable. */
    private val committingWork = HashSet<String>()
    /** Keep the original editor through same-process retries, never across process death. */
    private val editorOrigins = HashMap<String, DictationOrigin>()
    private data class Reservation(
        val identity: WorkIdentity, val onCancel: () -> Unit, val local: Boolean, val finalized: Boolean = false
    )
    private val reservations = LinkedHashMap<String, Reservation>()
    // An older result must stay quiet even if the user already cancelled the next recording.
    private var latestCaptureAt = Long.MIN_VALUE
    // Includes device sleep, so returning to the phone does not revive hours-old references.
    private val recentContext = RecentDictationContext(elapsedRealtime)

    @Volatile
    private var listener: Listener? = null
    private var failedCountCache = 0

    private var retryJob: Job? = null
    private var retryBackoffMs = INITIAL_RETRY_BACKOFF_MS

    init {
        // Mirror the durable parked count into the bound panel's resend badge. The store emits from
        // its own thread, so hop to Main before touching any UI-facing listener.
        store.count
            .onEach { count ->
                failedCountCache = count
                notifyListener("failed count") { it.onFailedCountChanged(count) }
                pushCancellableWork()
            }
            .launchIn(scope)
        store.recordings.onEach { records ->
            records.maxOfOrNull { it.createdAt }?.let { latest ->
                creationOrder.updateAndGet { maxOf(it, latest) }
            }
            val liveWork = records.mapTo(HashSet()) { it.workId }
            queue.forEach { liveWork.add(it.workId) }
            activeItem?.let { liveWork.add(it.workId) }
            editorOrigins.keys.retainAll(liveWork)
            pushCancellableWork()
        }.launchIn(scope)
    }

    val pendingCount: Int get() = queue.size + reservations.values.count { it.finalized } +
        if (activeItem?.let { it.workId !in cancelledWork && it.workId !in deliveredWork } == true) 1 else 0

    /** Include the stop-to-enqueue handover. Background retries must not hold the trial open. */
    internal val hasPendingLocalDictation: Boolean
        get() {
            fun QueueItem.pending() = isLocal && !isReplay && workId !in cancelledWork && workId !in deliveredWork
            return reservations.values.any { it.local } || activeItem?.pending() == true || queue.any { it.pending() }
        }

    internal fun isIsolatedAutoSendWork(workId: String): Boolean =
        store.isLoaded && store.count.value == 0 &&
            reservations.keys.none { it != workId } &&
            queue.none { it.workId != workId && it.workId !in cancelledWork && it.workId !in deliveredWork } &&
            (activeItem == null || activeItem?.workId == workId)

    fun setPostProcessingContextScope(packageName: String?) = recentContext.setScope(packageName)

    fun capturePostProcessingContextToken(): Long? = recentContext.captureToken()

    /** Also invalidates work already in flight; a late result must not resurrect the history. */
    fun clearPostProcessingContext() = recentContext.clear()

    /** Called once from Application.onCreate: recover persisted recordings and resume retrying. */
    fun bootstrap() {
        scope.launch {
            // Loopback works even when Android has no network and will never emit onAvailable.
            drainParked()
            if (store.waitingCount() > 0) ensureRetryLoop()
        }
    }

    /** Bind the current input view. Immediately pushes live counts so its badges are correct. */
    fun bindListener(l: Listener) {
        listener = l
        notifyListener("initial queue count", l) { it.onQueueCountChanged(pendingCount) }
        notifyListener("initial failed count", l) { it.onFailedCountChanged(failedCountCache) }
        activePhase?.let { phase ->
            notifyListener("initial processing phase", l) { it.onProcessingPhaseChanged(phase) }
        }
        activeRoute?.let { route ->
            notifyListener("initial speech profile", l) { it.onSpeechRouteChanged(route) }
        }
        notifyListener("initial cancellable work", l) { it.onCancellableWorkChanged(hasCancellableWork) }
    }

    fun unbindListener(l: Listener) {
        if (listener === l) listener = null
    }

    /** View failures must not interrupt queue ownership or prevent a processing job from starting. */
    private inline fun <T> notifyListener(
        event: String,
        target: Listener? = listener,
        action: (Listener) -> T
    ): T? {
        if (target == null || listener !== target) return null
        return try {
            action(target)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: RuntimeException) {
            // A callback may have rebound a new view before failing; retain that new listener.
            unbindListener(target)
            DiagnosticLog.recordFailure(TAG, "Listener $event failed", error)
            null
        }
    }

    /** Also reaches a newer recording or disk handover whose request is not enqueued yet. */
    fun invalidatePendingAutoSend(reason: String = "pipeline_failure") {
        DiagnosticLog.record(TAG, "Auto-send invalidated reason=$reason")
        activeItem?.autoSendRequest?.cancel()
        queue.forEach { it.autoSendRequest?.cancel() }
        notifyListener("automatic send invalidation") { it.onAutoSendInvalidated() }
    }

    /** Reserve capture order before asynchronous preferences or view handover can delay enqueue. */
    fun reserveDictation(local: Boolean = false, onCancel: () -> Unit): WorkIdentity {
        // Beginning another capture revokes older auto-send, even if that capture is cancelled.
        activeItem?.autoSendRequest?.cancel()
        queue.forEach { it.autoSendRequest?.cancel() }
        val identity = WorkIdentity(UUID.randomUUID().toString(), nextCreatedAt())
        latestCaptureAt = identity.createdAt
        reservations[identity.workId] = Reservation(identity, onCancel, local)
        pushCancellableWork()
        return identity
    }

    fun updateReservation(identity: WorkIdentity, onCancel: () -> Unit): Boolean {
        val capture = reservations[identity.workId] ?: return false
        if (identity.workId in cancelledWork) return false
        reservations[identity.workId] = capture.copy(onCancel = onCancel, finalized = true)
        pushQueueCount()
        return true
    }

    fun releaseReservation(identity: WorkIdentity) {
        reservations.remove(identity.workId)
        pushQueueCount()
    }

    fun enqueue(item: QueueItem) {
        reservations.remove(item.workId)
        if (item.workId in cancelledWork) {
            item.earlyRecognition?.cancel()
            item.audioFile.delete()
            pushCancellableWork()
            return
        }
        if (!item.isReplay) latestCaptureAt = maxOf(latestCaptureAt, item.createdAt)
        if (item.editorSessionToken != null || item.anchor != null) {
            editorOrigins[item.workId] = DictationOrigin(item.editorSessionToken, item.anchor)
        }
        if (item.parkedId == null) {
            admissions[item.workId] = scope.async {
                retryStorage("save queued audio") {
                    checkActive(item)
                    store.park(item, item.audioFile, ParkedRecording.State.QUEUED, attemptCount = 0)
                }
            }
        }
        queue.add(item)
        DiagnosticLog.record(TAG, "Enqueued item, pending=$pendingCount")
        pushQueueCount()
        if (!isProcessing) processNext()
    }

    private suspend fun <T> retryStorage(operation: String, action: suspend () -> T): T {
        var retryDelay = IMMEDIATE_BACKOFF_MS
        while (true) {
            currentCoroutineContext().ensureActive()
            try {
                return action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (retryDelay == IMMEDIATE_BACKOFF_MS) {
                    invalidatePendingAutoSend("queue_storage")
                    DiagnosticLog.recordFailure(TAG, "Waiting to $operation", error)
                    notifyListener("queue storage") { it.onError(error.message ?: "Recording storage unavailable") }
                }
                delay(retryDelay)
                retryDelay = (retryDelay * 2).coerceAtMost(MAX_RETRY_BACKOFF_MS)
            }
        }
    }

    /** A network link changed: reset backoff and check each parked provider right away. */
    fun onNetworkAvailable() {
        scope.launch {
            retryBackoffMs = INITIAL_RETRY_BACKOFF_MS
            drainParked()
            restartRetryLoop()
        }
    }

    /** User chose to delete the unsent recordings; [onDone] gets the number removed. */
    fun discardFailed(onDone: (Int) -> Unit) {
        scope.launch {
            val removed = store.discardUnsent()
            DiagnosticLog.record(TAG, "Discarded $removed failed recording(s)")
            onDone(removed)
        }
    }

    /** User tapped resend: give permanently-failed items another chance and drain now. */
    fun retryFailed() {
        scope.launch {
            store.promoteNeedsAttentionToWaiting()
            retryBackoffMs = INITIAL_RETRY_BACKOFF_MS
            DiagnosticLog.record(TAG, "Manual resend requested")
            drainParked()
            restartRetryLoop()
        }
    }

    private fun processNext() {
        if (activeRoute != null) setRoute(null)
        val item = queue.poll() ?: run {
            isProcessing = false
            activeItem = null
            activePhase = null
            processingJob = null
            pushQueueCount()
            return
        }
        isProcessing = true
        activeItem = item
        activePhase = ProcessingPhase.TRANSCRIBING
        pushQueueCount()

        // Assign before starting: a synchronous cancellation must always reach this exact job.
        val job = scope.launch(start = CoroutineStart.LAZY) {
            var ownedItem = item
            val admission = admissions[item.workId]
            if (admission != null) {
                val durable = admission.await()
                checkActive(item)
                if (durable == null) {
                    invalidatePendingAutoSend("audio_missing")
                    return@launch
                }
                ownedItem = item.copy(audioFile = File(durable.audioPath), parkedId = durable.id)
            }
            try {
                processItem(ownedItem)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                DiagnosticLog.recordFailure(TAG, "Processing failed", e)
                notifyListener("processing error") { it.onError(e.message ?: "Unknown error") }
                handleFailure(ownedItem, permanent = ownedItem.isLocal)
            }
        }
        processingJob = job
        // Completion also runs when cancel wins before the dispatched coroutine body starts.
        job.invokeOnCompletion { cause ->
            item.earlyRecognition?.cancel()
            if (cause is CancellationException) cancelledWork.add(item.workId)
            scope.launch {
                admissions.remove(item.workId)?.cancel()
                if (item.workId in cancelledWork) {
                    cleanCancelledWork(item.workId)
                    item.audioFile.delete()
                    editorOrigins.remove(item.workId)
                }
                deliveredWork.remove(item.workId)
                if (activeItem === item) processNext()
            }
        }
        job.start()
    }

    private fun setPhase(phase: ProcessingPhase) {
        activePhase = phase
        notifyListener("processing phase") { it.onProcessingPhaseChanged(phase) }
    }

    private fun setRoute(route: SpeechRoute?) {
        activeRoute = route?.takeUnless { it.completed }
        notifyListener("speech profile") { it.onSpeechRouteChanged(route) }
    }

    /** Recheck a backup at the last suspension point, including on retries and after a process restart. */
    private suspend fun QueueItem.canSendToProfile(): Boolean {
        val config = transcriptionConfig
        if (backupForId == null) return config.trustStillCurrent(endpointProfileId, loadEndpointProfiles)
        val selected = loadEndpointProfiles().backupFor(backupForId) ?: return false
        return selected.id == endpointProfileId && selected.endpoint == config.endpoint &&
            selected.authMode == config.authMode && selected.privateCa == config.privateCa &&
            (config.authMode == SpeechAuthMode.NONE || selected.apiKey == config.apiKey)
    }

    /** A backup uses its own dialect, model, key and CA. It cannot inherit the primary's trust or chain. */
    private suspend fun selectBackup(item: QueueItem): QueueItem? {
        val captured = item.backupProfile ?: return null
        val profiles = loadEndpointProfiles()
        val primary = profiles.profiles.singleOrNull { it.id == item.endpointProfileId } ?: return null
        val selected = profiles.backupFor(primary.id) ?: return null
        val config = item.transcriptionConfig
        if (primary.endpoint != config.endpoint || primary.authMode != config.authMode ||
            primary.privateCa != config.privateCa || selected.id != captured.id ||
            selected.endpoint == OnDeviceSpeech.ENDPOINT || needsConnectionCheck(selected.id) ||
            selected.endpoint != captured.endpoint || selected.authMode != captured.authMode ||
            selected.privateCa != captured.privateCa || !canAccessEndpoint(selected.endpoint)
        ) return null
        val target = item.copy(
            backupProfile = null, backupForId = primary.id, endpointProfileId = selected.id,
            transcriptionConfig = config.copy(
                endpoint = selected.endpoint, model = captured.model, authMode = selected.authMode,
                apiKey = if (selected.authMode == SpeechAuthMode.NONE) "" else selected.apiKey,
                privateCa = selected.privateCa
            )
        )
        checkActive(item)
        store.setSpeechRoute(target)
        return target
    }

    private suspend fun processItem(item: QueueItem) {
        checkActive(item)
        val maySwitch = !item.isLocal && !item.isReplay && item.backupProfile != null && item.backupForId == null
        setRoute(when {
            !item.isLocal && item.backupForId != null -> SpeechRoute(isBackup = true)
            maySwitch -> SpeechRoute(isBackup = false)
            else -> null
        })
        setPhase(ProcessingPhase.TRANSCRIBING)
        DiagnosticLog.record(TAG, "Transcribing ${item.audioFile.name}")

        if (!item.audioFile.exists()) {
            invalidatePendingAutoSend("audio_missing")
            DiagnosticLog.record(TAG, "Audio file missing, dropping ${item.audioFile.name}")
            if (item.parkedId != null) store.markDone(item.parkedId)
            editorOrigins.remove(item.workId)
            return
        }

        // The process may have died after saving a finished result but before deleting its
        // parked audio. A durable result already owns this work: do not bill/retranscribe it
        // again, or allow an old recording to insert a second copy into the current editor.
        if (isTranscriptCompleted(item.workId)) {
            checkActive(item)
            deliveredWork.add(item.workId)
            pushCancellableWork()
            complete(item)
            DiagnosticLog.record(TAG, "Finished transcript already saved — released leftover audio")
            return
        }

        if (item.isLocal) transcribeLocally(item) else transcribeOnServer(item, maySwitch)
    }

    private suspend fun transcribeLocally(item: QueueItem) {
        val client = onDeviceSpeech
        if (client == null) {
            handleFailure(item, permanent = true)
            return
        }
        retryStorage("prepare local recognition") { store.guardLocalAttempt(checkNotNull(item.parkedId)) }
        checkActive(item)
        val captured = item.transcriptionConfig.copy(apiKey = "", privateCa = null, allowFailover = false)
        val resolve = captured.candidates.isNotEmpty() && !captured.languageResolved
        val config = if (resolve) {
            // Wait for the preview to release its decoder before examining the complete WAV.
            val streamed = item.earlyRecognition?.takeUnless { item.isReplay }?.selectedLanguage()
            checkActive(item)
            val segments = if (captured.candidates.size == 2) {
                client.detectSegments(item.audioFile, captured.candidates).toList()
            } else emptyList()
            checkActive(item)
            val choice = segments.firstOrNull()?.choice
                ?: streamed?.takeIf { it in captured.candidates }
                ?: client.detectLanguage(item.audioFile, captured.candidates)
            checkActive(item)
            check(choice in captured.candidates)
            captured.copy(model = choice.model, language = choice.language, languageResolved = true, segments = segments)
        } else captured
        val choice = OnDeviceSpeech.Language(config.model, config.language)
        if (config.segments.isNotEmpty()) {
            // Invalid detection or changed audio needs attention, never a storage retry loop.
            check(config.languageResolved && OnDeviceSpeech.validSegments(config.segments, config.candidates, choice))
            val samples = withContext(preparationDispatcher) { PcmUploadSource.read(item.audioFile).sampleCount }
            check(samples <= OnDeviceSpeech.MAX_SECONDS * PcmUploadSource.SAMPLE_RATE &&
                config.segments.last().endSample.toLong() == samples)
            checkActive(item)
        }
        if (resolve) {
            retryStorage("save dictation language") {
                store.guardLocalAttempt(checkNotNull(item.parkedId), choice, config.segments)
            }
            checkActive(item)
        }
        val early = item.earlyRecognition
        val result = if (early != null && !item.isReplay) {
            early.transcribe(item.audioFile, config)
        } else {
            client.transcribe(item.audioFile, config)
        }
        checkActive(item)
        // The outer handler parks inference failures for manual retry, even for a timeout.
        finishTranscription(item, result.getOrThrow(), firstAttemptSucceeded = early?.recoveredFromPreview != true)
    }

    private suspend fun transcribeOnServer(item: QueueItem, maySwitch: Boolean) {
        // A bearer profile needs a key; an explicitly unauthenticated custom endpoint does not.
        if (!item.transcriptionConfig.speechAuthConfigured) {
            DiagnosticLog.record(TAG, "No API key — parking ${item.audioFile.name} for attention")
            handleFailure(item, permanent = true)
            return
        }

        // Internet validation describes a public API, not a loopback/NAS provider. The same
        // endpoint-specific check is used for fresh captures and restored recordings.
        val primaryReachable = canAccessEndpoint(item.transcriptionConfig.endpoint)
        if (!primaryReachable && !maySwitch) {
            DiagnosticLog.record(TAG, "Provider network unavailable — parking ${item.audioFile.name} for later")
            handleFailure(item, permanent = false)
            return
        }

        var pipelineSucceeded = true
        var rawText: String? = null
        var lastError: Throwable? = null
        var permanent = false
        var target = item
        for (attempt in 1..IMMEDIATE_ATTEMPTS) {
            val trusted = target.canSendToProfile()
            checkActive(item)
            // A save can start during the network or profile lookup, even on an immediate retry.
            val pending = needsConnectionCheck(target.endpointProfileId)
            if (!trusted || pending) {
                if (target !== item) store.setSpeechRoute(item)
                handleFailure(item, permanent = !pending)
                return
            }
            // Only the very first attempt may switch. A later connection failure cannot prove
            // that an earlier upload, even one whose response timed out, never reached the server.
            val first = maySwitch && attempt == 1
            val config = target.transcriptionConfig.copy(allowFailover = first || target !== item)
            val result = if (first && !primaryReachable) null else speechClient.transcribe(item.audioFile, config)
            checkActive(item)
            val failure = result?.exceptionOrNull()
            if (failure is CancellationException) throw failure
            if (first && (result == null || failure is PrimaryUnavailableException)) {
                pipelineSucceeded = false
                invalidatePendingAutoSend("primary_unavailable")
                target = selectBackup(item) ?: run {
                    handleFailure(item, permanent = false)
                    return
                }
                checkActive(item)
                setRoute(SpeechRoute(isBackup = true))
                continue
            }
            checkNotNull(result)
            if (result.isSuccess) {
                rawText = result.getOrNull()
                break
            }
            pipelineSucceeded = false
            invalidatePendingAutoSend("transcription_error")
            if (target !== item && failure is PrimaryUnavailableException) {
                // Neither server received the recording. Keep the primary for the normal retry loop.
                store.setSpeechRoute(item)
            }
            lastError = failure
            if (!isTransientError(lastError)) {
                permanent = true
                DiagnosticLog.recordFailure(TAG, "Transcription failed (permanent)", lastError)
                break
            }
            DiagnosticLog.recordFailure(
                TAG, "Transcription attempt $attempt/$IMMEDIATE_ATTEMPTS failed (transient)", lastError
            )
            // A rate limit rarely lifts within a second; park now and let the timed loop resend.
            if (lastError?.message?.contains("API error 429") == true) break
            if (attempt < IMMEDIATE_ATTEMPTS) delay(IMMEDIATE_BACKOFF_MS)
        }

        if (rawText == null) {
            notifyListener("transcription error") { it.onError(lastError?.message ?: "Transcription failed") }
            handleFailure(item, permanent)
            return
        }

        finishTranscription(item, rawText, pipelineSucceeded)
    }

    private suspend fun finishTranscription(item: QueueItem, rawText: String, firstAttemptSucceeded: Boolean) {
        val local = item.isLocal
        var pipelineSucceeded = firstAttemptSucceeded
        if (rawText.isBlank()) {
            invalidatePendingAutoSend("empty_transcript")
            DiagnosticLog.record(TAG, "Transcription returned empty text, discarding")
            completeEmpty(item)
            return
        }

        DiagnosticLog.record(TAG, "Transcription success: ${rawText.length} characters")

        val punctuatedText = if (item.singleWordStripPunctuation) stripSingleWordPunctuation(rawText) else rawText
        val prepared = withContext(preparationDispatcher) {
            TextDictionary.prepare(punctuatedText, item.vocabulary,
                item.postProcessingVocabulary, item.replacementRules)
        }
        checkActive(item)
        val cleanedText = prepared.text

        val hasPostProcessing = !local && item.ppPreferences != null && item.ppPreferences.apiKey.isNotBlank() &&
            (item.ppFix || item.ppShorten || item.ppEmoji || item.ppRhyme || item.ppTranslate || item.ppTerminal)
        if (hasPostProcessing) {
            setPhase(ProcessingPhase.POST_PROCESSING)
        }
        val processed = if (local) {
            val grant = item.localEditing?.takeUnless { item.isReplay || cleanedText.isBlank() }
            if (grant == null) cleanedText else editFinalLocalText(item, cleanedText, grant) ?: run {
                pipelineSucceeded = false
                invalidatePendingAutoSend("local_edit_fallback")
                cleanedText
            }
        } else maybePostProcess(cleanedText, item, prepared.vocabulary) {
            pipelineSucceeded = false
            invalidatePendingAutoSend("post_processing_fallback")
        }

        // The prompts say "output nothing" for filler-only input; honour that instead of typing a
        // lone space into the field or saving an empty result. A model that blanks a real
        // sentence must not lose it, though: anything longer than a few filler sounds falls back
        // to the transcript, like an LLM error does.
        val output = if (processed.isBlank()) {
            pipelineSucceeded = false
            invalidatePendingAutoSend("empty_post_processing")
            if (cleanedText.trim().length <= FILLER_MAX_CHARS) {
                DiagnosticLog.record(TAG, "Post-processing produced empty text, nothing inserted")
                completeEmpty(item)
                return
            }
            DiagnosticLog.record(TAG, "Post-processing produced empty text for a real sentence, using raw text")
            cleanedText
        } else processed

        // Resolve live consent before the delivery transaction. Cancellation wins before this
        // fence; once insertion/save starts it applies only to other unfinished dictations.
        val remember = !local && canUseContext(item)
        checkActive(item)
        committingWork.add(item.workId)
        pushCancellableWork()
        try {
            val inserted = deliver(item, output, pipelineSucceeded)
            deliveredWork.add(item.workId)
            activeRoute?.let { setRoute(it.copy(completed = true)) }
            if (remember) recentContext.remember(item.contextToken, output)
            // Insertion or durable save has succeeded. Finish releasing owned audio even if the
            // UI/process-wide scope is torn down while the parked store switches dispatchers.
            complete(item, inserted)
        } finally {
            committingWork.remove(item.workId)
            pushCancellableWork()
        }
    }

    /** The text service receives no vocabulary, history, audio or speech profile. */
    private suspend fun editFinalLocalText(
        item: QueueItem, text: String, grant: PostProcessingPreferences
    ): String? {
        try {
            return withTimeoutOrNull(LOCAL_EDIT_TIMEOUT_MS) {
                if (!loadPostProcessing().permitsLocalRequest(grant)) return@withTimeoutOrNull null
                checkActive(item)
                setPhase(ProcessingPhase.POST_PROCESSING)
                if (!canAccessEndpoint(grant.resolvedEndpoint())) return@withTimeoutOrNull null
                checkActive(item)
                if (!loadPostProcessing().permitsLocalRequest(grant)) return@withTimeoutOrNull null
                checkActive(item)
                val edited = editLocalText(text, grant).getOrThrow()
                checkActive(item)
                if (!loadPostProcessing().permitsLocalRequest(grant)) return@withTimeoutOrNull null
                PostProcessingArtifactStripper.localEdit(edited)?.takeIf { result ->
                    result.none { it.isISOControl() && it !in "\r\n\t" } &&
                        result.any { !it.isWhitespace() && it.category != CharCategory.FORMAT }
                }
            }
        } catch (e: Exception) {
            // A nested timeout is a provider failure. Explicit cancellation still owns the job.
            checkActive(item)
            DiagnosticLog.record(TAG, "Local editing unavailable, keeping transcript")
            return null
        }
    }

    private suspend fun completeEmpty(item: QueueItem) {
        complete(item)
        checkActive(item)
        if (item.isLocal && !item.isReplay) {
            notifyListener("local dictation empty") { it.onLocalDictationEmpty(item.workId) }
        }
        val editor = item.editorSessionToken ?: return
        if (!item.isLocal || item.isReplay || item.createdAt != latestCaptureAt || queue.isNotEmpty()) return
        notifyListener("empty local dictation") { it.onEmptyLocalDictation(editor) }
    }

    private suspend fun complete(item: QueueItem, inserted: Boolean = false) {
        item.autoSendRequest?.cancel()
        retryStorage("clean up delivered dictation") {
            withContext(NonCancellable) {
                if (item.parkedId != null) store.markDone(item.parkedId) else item.audioFile.delete()
                if (item.audioFile.exists()) throw IOException("Could not release the completed dictation audio")
                if (inserted) discardEditorCheckpoint(item.workId)
                acknowledgeTranscriptCleanup(item.workId)
            }
        }
        editorOrigins.remove(item.workId)
    }

    /** Inserting cannot suspend; an unavailable/changed editor instead gets a durable result. */
    private suspend fun deliver(item: QueueItem, text: String, pipelineSucceeded: Boolean): Boolean {
        val l = listener
        val editorToken = item.editorSessionToken
        // A command remains a command even if the user left Terminal mode during processing.
        val liveTarget = when {
            item.ppTerminal || (item.terminalCapture && item.anchor == null) -> DictationTarget.TERMINAL_REVIEW
            editorToken == null -> DictationTarget.EDITOR
            else -> notifyListener("dictation target", l) { it.dictationTarget(editorToken) }
                ?: DictationTarget.EDITOR
        }
        // A terminal capture cannot turn into ordinary text or lose review on a field change.
        val target = if (item.anchor != null && item.anchor.target != liveTarget)
            DictationTarget.TERMINAL_REVIEW else liveTarget
        val terminal = target != DictationTarget.EDITOR
        val result = PendingTranscript(item.workId, text, item.addTrailingSpace, item.createdAt, terminal)
        val directTerminal = target == DictationTarget.TERMINAL_DIRECT && !item.isReplay &&
            pipelineSucceeded && TerminalInput.canInsert(text)
        if (item.anchor?.valid != false && (!terminal || directTerminal) && l != null && editorToken != null) {
            // Preserve terminal restrictions if the editor refuses or the process dies mid-commit.
            checkpointEditorDelivery(result)
        }
        // A newer capture can begin after the error itself. Revoke its intention at delivery
        // too, so recovered/fallback, parked and terminal chunks never enter an automatic send.
        val pipelineReason = when {
            !pipelineSucceeded -> "pipeline_fallback"
            item.isReplay -> "parked_replay"
            terminal -> "terminal_mode"
            else -> null
        }
        if (pipelineReason != null) invalidatePendingAutoSend(pipelineReason)
        val isolated = isIsolatedAutoSendWork(item.workId)
        if (item.autoSendRequest?.isPending == true && !isolated) {
            DiagnosticLog.record(TAG, "Auto-send blocked reason=queue_work")
        }
        // The checkpoint suspends. Check again before touching the editor or its composition.
        val positionLost = item.anchor?.valid == false
        if (item.isReplay || terminal || !isolated || positionLost) item.autoSendRequest?.cancel()
        if (!positionLost && directTerminal && editorToken != null && notifyListener("terminal dictation", l) {
                // The checkpoint suspends. Recheck the session, mode and review preference.
                it.dictationTarget(editorToken) == DictationTarget.TERMINAL_DIRECT &&
                    it.onTerminalTextReady(text, editorToken)
            } == true) return true
        if (!positionLost && !terminal && editorToken != null && notifyListener("text delivery", l) {
                // Preserve overrides on delegated legacy listeners: Kotlin delegation of the
                // overload would otherwise bypass their three-argument delivery callback.
                if (item.autoSendRequest == null) it.onTextReady(text, item.addTrailingSpace, editorToken)
                else it.onTextReady(text, item.addTrailingSpace, editorToken, item.autoSendRequest)
            } == true) return true
        if (!terminal) invalidatePendingAutoSend("editor_unavailable")
        // A save failure must propagate: processNext parks the original audio and retries instead
        // of deleting the only copy of a dictation. No system clipboard is changed automatically.
        withContext(NonCancellable) {
            savedTranscriptDelivery(result)
        }
        if (positionLost) notifyListener("position lost", l) { it.onPositionLost() }
        if (terminal && editorToken != null) {
            notifyListener("terminal review", l) { it.onCommandSaved(item.workId, editorToken) }
        }
        DiagnosticLog.record(TAG, "Saved transcript for later insertion")
        return false
    }

    /**
     * A recording could not be transcribed. Park it durably (or update an existing parked entry),
     * and keep the indefinite retry loop alive for transient failures.
     */
    private suspend fun handleFailure(item: QueueItem, permanent: Boolean) {
        invalidatePendingAutoSend("parked")
        checkActive(item)
        val state = if (permanent) ParkedRecording.State.NEEDS_ATTENTION else ParkedRecording.State.WAITING_NETWORK
        // Once disk mutation starts, finish it even if cancelled. The completion handler then
        // serializes exact cancellation behind that mutation, including a just-created sidecar.
        retryStorage("save the retry state") {
            checkActive(item)
            withContext(NonCancellable) { store.update(checkNotNull(item.parkedId), state) }
        }
        checkActive(item)
        notifyListener("dictation failed") { it.onDictationFailed(item.workId) }
        if (!permanent) ensureRetryLoop()
    }

    /** Move every claimable parked recording into the live queue, re-reading API keys from prefs. */
    private suspend fun drainParked() {
        // Completed results need no network, even if their text was already consumed after a
        // restart. Release crash leftovers before applying the connectivity gate to real retries.
        store.ensureLoaded()
        reconcileCompletedRecordings()
        val waiting = store.recordings.value.filter { it.state == ParkedRecording.State.WAITING_NETWORK }
        if (waiting.isEmpty()) return
        val (device, providers) = waiting.partition { it.endpoint == OnDeviceSpeech.ENDPOINT }
        // Only provider recordings need account and network checks. Claim all eligible IDs in
        // their original order, including device work if server settings could not be loaded.
        val credentials = providerRetries(providers)
        val ids = device.mapTo(mutableSetOf()) { it.id }
        ids.addAll(credentials.keys)
        val claimed = store.claimWaiting(ids)
        val missingCredentials = mutableListOf<String>()
        var enqueued = 0
        for (rec in claimed) {
            if (rec.workId in cancelledWork || rec.workId in deliveredWork) continue
            val item = if (rec.endpoint == OnDeviceSpeech.ENDPOINT) {
                rec.toQueueItem("", "").copy(ppPreferences = null, backupForId = null)
            } else {
                val keys = credentials[rec.id]
                if (keys == null) {
                    missingCredentials += rec.id
                    continue
                }
                rec.toQueueItem(keys.speech, keys.postProcessing)
            }
            val editor = editorOrigins[rec.workId]
            queue.add(item.copy(editorSessionToken = editor?.session, anchor = editor?.anchor))
            enqueued++
        }
        if (enqueued > 0) {
            DiagnosticLog.record(TAG, "Re-queued $enqueued parked recording(s)")
            pushQueueCount()
            if (!isProcessing) processNext()
        }
        // A failed sidecar write must not hold valid recordings outside the live queue.
        for (id in missingCredentials) {
            retryStorage("save the retry state") { store.update(id, ParkedRecording.State.NEEDS_ATTENTION) }
        }
    }

    private data class RetryCredentials(val speech: String, val postProcessing: String)

    /** Missing credentials claim an item for attention. Unreachable recipients remain unclaimed. */
    private suspend fun providerRetries(waiting: List<ParkedRecording>): Map<String, RetryCredentials?> {
        if (waiting.isEmpty()) return emptyMap()
        val eligible: List<ParkedRecording>
        val keys: Map<String, String?>
        val postProcessing: PostProcessingPreferences
        try {
            val profiles = loadEndpointProfiles()
            // Saving a connection precedes validation. Keep its audio unclaimed until it passes.
            eligible = waiting.filterNot { needsConnectionCheck(it.endpointProfileId) }
            if (eligible.isEmpty()) return emptyMap()
            keys = eligible.associate { it.id to it.speechKeyFrom(profiles) }
            postProcessing = loadPostProcessing()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            DiagnosticLog.recordFailure(TAG, "Waiting for settings to resume recordings", error)
            return emptyMap()
        }
        val reachable = eligible.filter { keys[it.id] != null }.map { it.endpoint }.distinct()
            .filter { canAccessEndpoint(it) }.toSet()
        return eligible.filter { keys[it.id] == null || it.endpoint in reachable }.associate { rec ->
            rec.id to keys[rec.id]?.let { RetryCredentials(it, rec.postProcessingKeyFrom(postProcessing)) }
        }
    }

    private suspend fun reconcileCompletedRecordings() {
        for (rec in store.recordings.value) {
            // Live items own their source until their processing coroutine finishes. Their own
            // completion check performs the same reconciliation before any provider request.
            if (activeItem?.workId == rec.workId || queue.any { it.workId == rec.workId }) continue
            try {
                if (isTranscriptCompleted(rec.workId)) {
                    complete(rec.toQueueItem("", ""))
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                // Storage lookup/cleanup failures cannot justify deleting or retranscribing
                // source audio. Normal retry processing will retain it and report the failure.
                DiagnosticLog.recordFailure(TAG, "Could not reconcile a completed dictation", error)
            }
        }
    }

    /**
     * Keep retrying parked recordings forever (capped exponential backoff). Driven by a timer so it
     * covers the "validated but endpoint still down" case; the network-available callback resets the
     * backoff and kicks an immediate drain on top of this. Exits when nothing is left to retry and
     * is re-armed by [handleFailure] / [onNetworkAvailable].
     */
    private fun ensureRetryLoop() {
        if (retryJob?.isActive == true) return
        val timer = scope.launch(start = CoroutineStart.LAZY) {
            if (store.waitingCount() == 0) return@launch
            delay(retryBackoffMs)
            // Only the wait can be reset. After claimWaiting() a cancellation could leave
            // recordings marked in flight but neither queued nor available for another retry.
            retryJob = null
            retryBackoffMs = (retryBackoffMs * 2).coerceAtMost(MAX_RETRY_BACKOFF_MS)
            drainParked()
            ensureRetryLoop()
        }
        retryJob = timer
        timer.start()
    }

    /**
     * Cancel any pending backoff delay and start a fresh loop, so a backoff reset (network returned
     * / manual resend) takes effect immediately instead of being swallowed by an in-flight delay.
     */
    private fun restartRetryLoop() {
        retryJob?.cancel()
        retryJob = null
        ensureRetryLoop()
    }

    private fun pushQueueCount() {
        notifyListener("queue count") { it.onQueueCountChanged(pendingCount) }
        pushCancellableWork()
    }

    private fun stripSingleWordPunctuation(text: String): String {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return text
        // "Single word" = no whitespace inside the trimmed string.
        if (trimmed.any { it.isWhitespace() }) return text
        return trimmed.trimEnd('.', '!', '?', '。', '！', '？')
    }

    private suspend fun maybePostProcess(
        text: String, item: QueueItem, referenceVocabulary: String, onFallback: () -> Unit
    ): String {
        checkActive(item)
        val pp = item.ppPreferences ?: return text
        if (pp.apiKey.isBlank()) {
            if (item.ppFix || item.ppShorten || item.ppEmoji || item.ppRhyme || item.ppTranslate || item.ppTerminal) {
                onFallback()
            }
            return text
        }
        if ((item.ppFix || item.ppShorten || item.ppEmoji || item.ppRhyme || item.ppTranslate || item.ppTerminal) &&
            !canAccessEndpoint(pp.resolvedEndpoint())) {
            onFallback()
            DiagnosticLog.record(TAG, "Post-processing provider unavailable, using recognized text")
            return text
        }

        // A previous stage can take minutes. Re-read consent immediately before each
        // new request and keep any result already obtained if the user revoked access.
        suspend fun maySend(): Boolean {
            val live = loadPostProcessing()
            checkActive(item)
            if (!live.enabled || !live.contextEnabled) recentContext.clear()
            if (live.permitsRequest(pp)) return true
            onFallback()
            return false
        }
        fun context() = if (pp.contextEnabled) recentContext.snapshot(item.contextToken) else emptyList()

        checkActive(item)
        var processed = text

        // Terminal mode: convert voice to shell commands (exclusive, skips all other modes)
        if (item.ppTerminal) {
            if (!maySend()) return processed
            DiagnosticLog.record(TAG, "Terminal mode")
            val terminalPrompt = PostProcessingPrompts.buildTerminal(processed, pp)
            val result = processText(terminalPrompt, pp, null)
            checkActive(item)
            val raw = result.getOrElse { error ->
                if (error is CancellationException) throw error
                onFallback()
                DiagnosticLog.recordFailure(TAG, "Terminal processing failed, using raw text", error)
                processed
            }
            return PostProcessingArtifactStripper.strip(raw)
        }

        // First: fix/shorten/emoji
        if (PostProcessingPrompts.hasAnyMode(item.ppFix, item.ppShorten, item.ppEmoji)) {
            if (!maySend()) return processed
            DiagnosticLog.record(TAG, "Post-processing: fix=${item.ppFix}, shorten=${item.ppShorten}, emoji=${item.ppEmoji}")
            val promptParts = PostProcessingPrompts.build(item.ppFix, item.ppShorten, item.ppEmoji, processed, pp, referenceVocabulary, context())
            val result = processText(promptParts, pp, null)
            checkActive(item)
            processed = result.getOrElse { error ->
                if (error is CancellationException) throw error
                onFallback()
                DiagnosticLog.recordFailure(TAG, "Post-processing failed, using raw text", error)
                processed
            }
            processed = PostProcessingArtifactStripper.strip(processed)
        }

        // Then: rhyme
        if (item.ppRhyme) {
            if (!maySend()) return processed
            DiagnosticLog.record(TAG, "Rhyming text")
            val rhymePrompt = PostProcessingPrompts.buildRhyme(processed, referenceVocabulary, context())
            val result = processText(rhymePrompt, pp, pp.resolvedTranslateModel())
            checkActive(item)
            processed = result.getOrElse { error ->
                if (error is CancellationException) throw error
                onFallback()
                DiagnosticLog.recordFailure(TAG, "Rhyming failed, using pre-rhyme text", error)
                processed
            }
            processed = PostProcessingArtifactStripper.strip(processed)
        }

        // Then: translate
        if (item.ppTranslate) {
            if (!maySend()) return processed
            DiagnosticLog.record(TAG, "Translating to: ${pp.translateLang}")
            val translatePrompt = PostProcessingPrompts.buildTranslate(processed, pp.translateLang, referenceVocabulary, context())
            val result = processText(translatePrompt, pp, pp.resolvedTranslateModel())
            checkActive(item)
            processed = result.getOrElse { error ->
                if (error is CancellationException) throw error
                onFallback()
                DiagnosticLog.recordFailure(TAG, "Translation failed, using pre-translate text", error)
                processed
            }
            processed = PostProcessingArtifactStripper.strip(processed)
        }

        return processed
    }

    private suspend fun canUseContext(item: QueueItem): Boolean {
        if (item.ppPreferences?.contextEnabled != true || item.ppTerminal || item.contextToken == null) return false
        val live = loadPostProcessing()
        if (!live.enabled || !live.contextEnabled) recentContext.clear()
        return live.contextEnabled && live.permitsRequest(item.ppPreferences)
    }

    private suspend fun checkActive(item: QueueItem) {
        currentCoroutineContext().ensureActive()
        if (item.workId in cancelledWork) throw CancellationException("Dictation cancelled")
    }

    private suspend fun cleanCancelledWork(workId: String) {
        retryStorage("discard cancelled recording") {
            withContext(NonCancellable) {
                store.cancel(workId)
                discardEditorCheckpoint(workId)
            }
        }
    }

    private fun latestWork(): WorkIdentity? {
        val candidates = sequence {
            reservations.values.forEach { yield(it.identity) }
            queue.forEach { yield(WorkIdentity(it.workId, it.createdAt)) }
            activeItem?.let { yield(WorkIdentity(it.workId, it.createdAt)) }
            store.recordings.value.forEach { yield(WorkIdentity(it.workId, it.createdAt)) }
        }
        return candidates.filter {
            it.workId !in cancelledWork && it.workId !in deliveredWork && it.workId !in committingWork
        }
            .maxWithOrNull(compareBy<WorkIdentity> { it.createdAt }.thenBy { it.workId })
    }

    val hasCancellableWork: Boolean get() = latestWork() != null

    private fun pushCancellableWork() {
        notifyListener("cancellable work") { it.onCancellableWorkChanged(hasCancellableWork) }
    }

    /** Cancel one newest-created undelivered item, regardless of its current processing stage. */
    fun cancelLatest(): Boolean {
        val identity = latestWork() ?: return false
        return cancelIdentity(identity)
    }

    /**
     * Cancel exactly [workId] when it is still cancellable. Unlike [cancelLatest], this never
     * touches an unrelated older or newer recording. Returns false once delivery/commit started.
     */
    fun cancelWork(workId: String): Boolean {
        if (workId in cancelledWork || workId in committingWork || workId in deliveredWork) return false
        val identity = reservations[workId]?.identity
            ?: queue.firstOrNull { it.workId == workId }?.let { WorkIdentity(it.workId, it.createdAt) }
            ?: activeItem?.takeIf { it.workId == workId }?.let { WorkIdentity(it.workId, it.createdAt) }
            ?: store.recordings.value.firstOrNull { it.workId == workId }?.let { WorkIdentity(it.workId, it.createdAt) }
            ?: return false
        return cancelIdentity(identity)
    }

    /** True while [workId] is reserved, queued, active or still durably parked. */
    fun hasWork(workId: String): Boolean =
        reservations.containsKey(workId) || queue.any { it.workId == workId } ||
            activeItem?.workId == workId || store.recordings.value.any { it.workId == workId }

    private fun cancelIdentity(identity: WorkIdentity): Boolean {
        cancelledWork.add(identity.workId) // synchronous fence before callbacks or any suspension
        editorOrigins.remove(identity.workId)
        val reservation = reservations.remove(identity.workId)
        val removed = queue.filter { it.workId == identity.workId }
        removed.forEach { it.earlyRecognition?.cancel(); queue.remove(it) }
        admissions.remove(identity.workId)?.cancel()
        if (activeItem?.workId == identity.workId) processingJob?.cancel()
        try {
            reservation?.onCancel?.invoke()
        } catch (e: Exception) {
            DiagnosticLog.recordFailure(TAG, "Capture cancellation failed", e)
        }
        scope.launch {
            cleanCancelledWork(identity.workId)
            removed.forEach { it.audioFile.delete() }
        }
        pushQueueCount()
        return true
    }

    /** Legacy teardown action. Parked recordings remain durable; the cancel button uses cancelLatest. */
    fun cancelPending() {
        val fresh = queue.filter { !it.isReplay }
        fresh.forEach {
            it.earlyRecognition?.cancel()
            cancelledWork.add(it.workId)
            queue.remove(it)
            admissions.remove(it.workId)?.cancel()
            scope.launch {
                cleanCancelledWork(it.workId)
                it.audioFile.delete()
            }
            editorOrigins.remove(it.workId)
        }
        activeItem?.takeIf {
            !it.isReplay && it.workId !in committingWork && it.workId !in deliveredWork
        }?.let {
            cancelledWork.add(it.workId)
            editorOrigins.remove(it.workId)
            processingJob?.cancel()
        }
        pushQueueCount()
    }
}
