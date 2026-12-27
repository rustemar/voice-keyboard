package com.tyraen.voicekeyboard.feature.ime

import com.tyraen.voicekeyboard.core.config.EndpointProfiles
import com.tyraen.voicekeyboard.core.config.PostProcessingPreferences
import com.tyraen.voicekeyboard.core.config.SpeechAuthMode
import com.tyraen.voicekeyboard.core.network.PrivateCa
import com.tyraen.voicekeyboard.feature.transcription.PrimaryUnavailableException
import com.tyraen.voicekeyboard.feature.transcription.SpeechToTextClient
import com.tyraen.voicekeyboard.feature.transcription.TranscriptionConfig
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.ConnectException
import java.net.SocketTimeoutException
import javax.net.ssl.SSLPeerUnverifiedException

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class ProcessingQueueFailoverTest {
    @get:Rule val temporary = TemporaryFolder()

    private val primary = queueTestProfile("first-secret", "home", "https://home.example/transcribe").copy(
        privateCa = PrivateCa("https://home.example:443", "c".repeat(64)), backupProfileId = "other"
    )
    private val backup = queueTestProfile("second-secret", "other", "https://backup.example/v1/chat/completions")
        .copy(model = "second-model", backupProfileId = primary.id)

    private fun unavailable() = Result.failure<String>(PrimaryUnavailableException(ConnectException()))

    private inner class Fixture(test: TestScope, val root: File = temporary.newFolder()) {
        val store = ParkedRecordingStore(File(root, "parked"), StandardTestDispatcher(test.testScheduler))
        var profiles = EndpointProfiles(listOf(primary, backup), primary.id)
        val requests = mutableListOf<TranscriptionConfig>()
        val routes = mutableListOf<SpeechRoute?>()
        val saved = mutableListOf<String>()
        val unreachable = mutableSetOf<String>()
        val pendingChecks = mutableSetOf<String>()
        var reply: suspend (TranscriptionConfig) -> Result<String> = { Result.success("transcript") }
        val queue = ProcessingQueue(
            object : SpeechToTextClient {
                override suspend fun transcribe(audioFile: File, config: TranscriptionConfig): Result<String> {
                    assertEquals("same recording", audioFile.readText())
                    requests += config
                    return reply(config)
                }
                override suspend fun validateCredentials(config: TranscriptionConfig, cacheDir: File) = error("unexpected")
            },
            { _, _, _ -> error("unexpected post-processing") }, store, { true }, { profiles },
            { PostProcessingPreferences() }, { saved += it.text }, test.backgroundScope, { 0L },
            canAccessEndpoint = { it !in unreachable },
            needsConnectionCheck = pendingChecks::contains
        ).apply {
            bindListener(object : ProcessingQueue.Listener {
                override fun onTextReady(text: String, addTrailingSpace: Boolean, editorSessionToken: Long) = false
                override fun onQueueCountChanged(count: Int) {}
                override fun onProcessingPhaseChanged(phase: ProcessingQueue.ProcessingPhase) {}
                override fun onFailedCountChanged(count: Int) {}
                override fun onError(message: String) {}
                override fun onSpeechRouteChanged(route: SpeechRoute?) { routes += route }
            })
        }

        fun item() = ProcessingQueue.QueueItem(
            audioFile = File.createTempFile("audio", ".wav", root).apply { writeText("same recording") },
            transcriptionConfig = TranscriptionConfig(primary.apiKey, primary.endpoint, primary.model,
                "en", "prompt", "hint", 1234L, privateCa = primary.privateCa),
            addTrailingSpace = false, singleWordStripPunctuation = false, vocabulary = "hint",
            ppPreferences = null, ppFix = false, ppShorten = false, ppEmoji = false, ppRhyme = false,
            ppTranslate = false, ppTerminal = false, endpointProfileId = primary.id, backupProfile = backup
        )
    }

    @Test fun `one refused primary switches immediately and the next recording starts on the primary`() = runTest {
        val f = Fixture(this)
        f.reply = { if (f.requests.size == 1) unavailable() else Result.success("done") }
        val send = AutoSendPolicy.Request()
        f.queue.enqueue(f.item().copy(autoSendRequest = send))
        f.queue.enqueue(f.item())
        runCurrent()

        assertEquals(listOf(primary.endpoint, backup.endpoint, primary.endpoint), f.requests.map { it.endpoint })
        val second = f.requests[1]
        assertEquals(backup.apiKey, second.apiKey)
        assertNull(second.privateCa)
        assertEquals(backup.model, second.model)
        assertEquals("prompt", second.prompt)
        assertEquals("hint", second.vocabulary)
        assertEquals(1234L, second.recordingDurationMs)
        assertFalse(send.isPending)
        assertEquals(listOf("done", "done"), f.saved)
        assertEquals(listOf(SpeechRoute(false), SpeechRoute(true), SpeechRoute(true, true),
            SpeechRoute(false), SpeechRoute(false, true)), f.routes)
        assertTrue(File(f.root, "parked").listFiles()!!.isEmpty())
    }

    @Test fun `a reachable keyless backup uses its own private CA and no bearer key`() = runTest {
        val f = Fixture(this)
        val ca = PrivateCa("https://backup.example:443", "a".repeat(64))
        val keyless = backup.copy(authMode = SpeechAuthMode.NONE, privateCa = ca)
        f.profiles = EndpointProfiles(listOf(primary, keyless), primary.id)
        f.unreachable += primary.endpoint
        f.queue.enqueue(f.item().copy(backupProfile = keyless))
        runCurrent()
        val config = f.requests.single()
        assertEquals(backup.endpoint, config.endpoint)
        assertEquals("", config.apiKey)
        assertEquals(ca, config.privateCa)
        assertEquals(listOf("transcript"), f.saved)
    }

    @Test fun `a timeout or HTTP failure cannot switch even when a later retry cannot connect`() = runTest {
        for (error in listOf(SocketTimeoutException(), SSLPeerUnverifiedException("bad host"),
            Exception("API error 401"), Exception("API error 429"), Exception("API error 503"))) {
            val f = Fixture(this)
            f.reply = { if (f.requests.size == 1) Result.failure(error) else unavailable() }
            f.queue.enqueue(f.item())
            advanceTimeBy(1100)
            assertTrue(f.requests.first().allowFailover)
            assertTrue(f.requests.drop(1).none { it.allowFailover })
            assertTrue(f.requests.all { it.endpoint == primary.endpoint })
            assertEquals(primary.id, f.store.recordings.value.single().endpointProfileId)
        }
    }

    @Test fun `no opt in at capture leaves the normal path unchanged even if a backup is configured later`() = runTest {
        val f = Fixture(this)
        f.reply = { Result.failure(ConnectException()) }
        f.queue.enqueue(f.item().copy(backupProfile = null))
        advanceTimeBy(1100)
        assertEquals(2, f.requests.size)
        assertTrue(f.requests.none { it.allowFailover })
        assertTrue(f.routes.all { it == null })
        f.reply = { Result.success("ok") }
        f.queue.retryFailed()
        runCurrent()
        assertEquals(primary.endpoint, f.requests.last().endpoint)
        assertEquals(listOf("ok"), f.saved)
    }

    @Test fun `revocation or editing a recipient while connecting cannot redirect audio`() = runTest {
        for (edited in listOf(
            listOf(primary.copy(backupProfileId = null), backup), listOf(primary),
            listOf(primary.copy(endpoint = "https://other.example"), backup),
            listOf(primary, backup.copy(endpoint = "https://other.example")),
            listOf(primary, backup.copy(authMode = SpeechAuthMode.NONE)),
            listOf(primary, backup.copy(privateCa = PrivateCa("https://backup.example:443", "a".repeat(64))))
        )) {
            val f = Fixture(this)
            f.reply = {
                f.profiles = EndpointProfiles(edited, primary.id)
                unavailable()
            }
            f.queue.enqueue(f.item())
            runCurrent()
            assertEquals(primary.endpoint, f.requests.single().endpoint)
            assertEquals(primary.id, f.store.recordings.value.single().endpointProfileId)
        }
    }

    @Test fun `a pending backup key saved while connecting cannot receive a fresh recording`() = runTest {
        val f = Fixture(this)
        f.reply = {
            f.profiles = EndpointProfiles(listOf(primary, backup.copy(apiKey = "unchecked")), backup.id)
            f.pendingChecks += backup.id
            unavailable()
        }
        f.queue.enqueue(f.item())
        runCurrent()
        assertEquals(primary.endpoint, f.requests.single().endpoint)
        assertEquals(primary.id, f.store.recordings.value.single().endpointProfileId)
        assertFalse(f.routes.any { it?.isBackup == true })
    }

    @Test fun `a save during backoff pauses the next upload until verification succeeds`() = runTest {
        val f = Fixture(this)
        f.reply = { Result.failure(SocketTimeoutException()) }
        f.queue.enqueue(f.item())
        runCurrent()
        f.pendingChecks += primary.id
        advanceTimeBy(1100)
        assertEquals(primary.endpoint, f.requests.single().endpoint)
        assertEquals(ParkedRecording.State.WAITING_NETWORK, f.store.recordings.value.single().state)
        f.pendingChecks.clear()
        f.reply = { Result.success("verified") }
        f.queue.onNetworkAvailable()
        runCurrent()
        assertEquals(listOf(primary.endpoint, primary.endpoint), f.requests.map { it.endpoint })
        assertEquals(listOf("verified"), f.saved)
    }

    @Test fun `two refused servers leave one primary recording without a chain or a second backup charge`() = runTest {
        val f = Fixture(this)
        f.reply = { unavailable() }
        f.queue.enqueue(f.item())
        runCurrent()
        assertEquals(listOf(primary.endpoint, backup.endpoint), f.requests.map { it.endpoint })
        val record = f.store.recordings.value.single()
        assertEquals(primary.endpoint, record.endpoint)
        assertNull(record.backupForId)
        val restart = Fixture(this, f.root)
        restart.queue.bootstrap()
        runCurrent()
        assertEquals(primary.endpoint, restart.requests.single().endpoint)
        assertFalse(restart.requests.single().allowFailover)
        assertEquals(1, restart.saved.size)
    }

    @Test fun `a missing network leaves the dictation at its primary without contacting either server`() = runTest {
        val f = Fixture(this)
        f.unreachable += listOf(primary.endpoint, backup.endpoint)
        f.queue.enqueue(f.item())
        runCurrent()
        assertTrue(f.requests.isEmpty())
        assertEquals(primary.id, f.store.recordings.value.single().endpointProfileId)
        f.unreachable.clear()
        f.queue.onNetworkAvailable()
        runCurrent()
        assertEquals(primary.endpoint, f.requests.single().endpoint)
        assertEquals(listOf("transcript"), f.saved)
    }

    @Test fun `a late connection failure after cancellation cannot start a backup`() = runTest {
        val f = Fixture(this)
        f.reply = {
            assertTrue(f.queue.cancelLatest())
            unavailable()
        }
        f.queue.enqueue(f.item())
        runCurrent()
        assertEquals(primary.endpoint, f.requests.single().endpoint)
        assertTrue(File(f.root, "parked").listFiles()!!.isEmpty())
        assertFalse(f.routes.any { it?.isBackup == true })
        assertTrue(f.saved.isEmpty())
    }

    @Test fun `a crash during backup upload resumes only that backup with a fresh key`() = runTest {
        val f = Fixture(this)
        val gate = CompletableDeferred<Result<String>>()
        f.reply = { if (it.endpoint == primary.endpoint) unavailable() else gate.await() }
        f.queue.enqueue(f.item())
        runCurrent()
        val sidecar = File(f.root, "parked").listFiles()!!.single { it.extension == "json" }.readText()
        assertFalse(sidecar.contains("secret"))
        val record = checkNotNull(ParkedRecording.fromJson(sidecar))
        assertEquals(backup.endpoint, record.endpoint)
        assertEquals(primary.id, record.backupForId)
        val restart = Fixture(this, f.root)
        restart.profiles = EndpointProfiles(listOf(primary, backup.copy(apiKey = "rotated")), backup.id)
        restart.pendingChecks += backup.id
        restart.queue.bootstrap()
        runCurrent()
        restart.queue.retryFailed()
        runCurrent()
        assertTrue(restart.requests.isEmpty())
        assertEquals(backup.id, restart.store.recordings.value.single().endpointProfileId)
        restart.pendingChecks.clear()
        restart.queue.onNetworkAvailable()
        runCurrent()
        val resumed = restart.requests.single()
        assertEquals(backup.endpoint, resumed.endpoint)
        assertEquals("rotated", resumed.apiKey)
        assertFalse(resumed.allowFailover)
        assertEquals(listOf(SpeechRoute(true), SpeechRoute(true, true)), restart.routes)
        assertEquals(listOf("transcript"), restart.saved)
    }

    @Test fun `disabling backup before a retry holds the audio without a new upload`() = runTest {
        val f = Fixture(this)
        f.reply = { if (it.endpoint == primary.endpoint) unavailable() else Result.failure(SocketTimeoutException()) }
        f.queue.enqueue(f.item())
        runCurrent()
        assertEquals(backup.id, f.store.recordings.value.single().endpointProfileId)
        f.profiles = EndpointProfiles(listOf(primary.copy(backupProfileId = null), backup), primary.id)
        f.queue.retryFailed()
        runCurrent()
        assertEquals(2, f.requests.size)
        assertEquals(ParkedRecording.State.NEEDS_ATTENTION, f.store.recordings.value.single().state)
    }

    @Test fun `cancelling during backup never requeues the recording`() = runTest {
        val f = Fixture(this)
        f.reply = { if (it.endpoint == primary.endpoint) unavailable() else CompletableDeferred<Result<String>>().await() }
        f.queue.enqueue(f.item())
        runCurrent()
        assertTrue(f.queue.cancelLatest())
        runCurrent()
        assertEquals(2, f.requests.size)
        assertTrue(f.saved.isEmpty())
        assertTrue(File(f.root, "parked").listFiles()!!.isEmpty())
        assertEquals(0, f.queue.pendingCount)
        assertNull(f.routes.last())
    }
}
