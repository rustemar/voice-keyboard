package com.tyraen.voicekeyboard.feature.ime

import android.app.Activity
import com.tyraen.voicekeyboard.core.config.EndpointProfile
import com.tyraen.voicekeyboard.core.config.SpeechAuthMode
import com.tyraen.voicekeyboard.core.config.EndpointProfiles
import com.tyraen.voicekeyboard.core.config.PostProcessingPreferences
import com.tyraen.voicekeyboard.core.network.EndpointConnectivityPolicy
import com.tyraen.voicekeyboard.core.network.PrivateCa
import com.tyraen.voicekeyboard.feature.audio.PcmCaptureFile
import com.tyraen.voicekeyboard.feature.transcription.OnDeviceSpeech
import com.tyraen.voicekeyboard.feature.transcription.OnDeviceSpeech.Language
import com.tyraen.voicekeyboard.feature.transcription.OnDeviceSpeech.Segment
import com.tyraen.voicekeyboard.feature.transcription.PrimaryUnavailableException
import com.tyraen.voicekeyboard.feature.transcription.SpeechToTextClient
import com.tyraen.voicekeyboard.feature.transcription.TranscriptionConfig
import com.tyraen.voicekeyboard.feature.vocabulary.TextDictionary
import com.tyraen.voicekeyboard.feature.vocabulary.TextReplacementRules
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
import java.net.InetAddress

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class ProcessingQueueConnectivityTest {
    @get:Rule val temporary = TemporaryFolder()

    private inner class Fixture(
        val test: TestScope, val dir: File = temporary.newFolder(), onDevice: Boolean = false, combined: Boolean = false
    ) {
        val store = ParkedRecordingStore(File(dir, "parked"), StandardTestDispatcher(test.testScheduler))
        var internet = false
        var link = true
        var resolve: suspend (String) -> List<InetAddress> = { emptyList() }
        val policy = EndpointConnectivityPolicy({ internet }, { link }) { resolve(it) }
        val requested = ArrayList<Pair<String, String>>()
        val configs = ArrayList<TranscriptionConfig>()
        val saved = ArrayList<String>()
        val endpointChecks = ArrayList<String>()
        val pendingChecks = mutableSetOf<String>()
        var speechError: Throwable? = null
        var profilesUnavailable = false
        var processing = PostProcessingPreferences()
        val localRequests = mutableListOf<String>()
        var reply: suspend () -> Result<String> = { Result.success("edited") }
        var selected = OnDeviceSpeech.Route("small", "ru")
        var detect: suspend (List<Language>) -> Language = { error("Unexpected language detection") }
        var segmenter: suspend (List<Language>) -> List<Segment> = { emptyList() }
        var decodedText: String? = null
        var profiles = EndpointProfiles(listOf(
            queueTestProfile("cloud-key", "cloud", "https://api.groq.com/openai/v1"),
            queueTestProfile("local-key", "local", "http://192.168.1.5:8000/v1"),
            queueTestProfile("phone-key", "phone", "http://127.0.0.1:8000/v1")
        ), "cloud")
        private open inner class RecordingClient : SpeechToTextClient {
            override suspend fun transcribe(audioFile: File, config: TranscriptionConfig): Result<String> {
                assertEquals(config.endpoint == OnDeviceSpeech.ENDPOINT, this is OnDeviceSpeech)
                val text = decodedText ?: audioFile.readText()
                requested += text to config.endpoint
                configs += config
                speechError?.let { return Result.failure(it) }
                return Result.success(text)
            }
            override suspend fun validateCredentials(config: TranscriptionConfig, cacheDir: File) = Result.success("OK")
        }

        private inner class DeviceClient : RecordingClient(), OnDeviceSpeech {
            override val settingsActivity get() = Activity::class.java
            override var localEnabled = true
            override val localModelTitle get() = selected.model
            override fun selectedRoute() = selected
            override suspend fun detectLanguage(audio: File, candidates: List<Language>) = detect(candidates)
            override suspend fun detectSegments(audio: File, candidates: List<Language>) = segmenter(candidates)
        }

        val device: OnDeviceSpeech? = if (onDevice || combined) DeviceClient() else null
        val queue = ProcessingQueue(
            RecordingClient(),
            { _, _, _ -> throw AssertionError("Unexpected text provider request") },
            store, { assertFalse(onDevice); internet }, {
                assertFalse(onDevice)
                if (profilesUnavailable) throw java.io.IOException("Profile storage unavailable")
                profiles
            },
            { assertFalse(onDevice); processing },
            { saved += it.text }, test.backgroundScope, { 0L },
            canAccessEndpoint = { endpointChecks += it; policy.canAccessEndpoint(it) },
            onDeviceSpeech = device,
            needsConnectionCheck = { assertFalse(onDevice); it in pendingChecks },
            editLocalText = { text, grant ->
                assertTrue(processing.permitsLocalRequest(grant))
                localRequests += text
                reply()
            }
        )

        fun item(name: String, endpoint: String) = ProcessingQueue.QueueItem(
            audioFile = File(dir, "$name.ogg").apply { writeText(name) },
            transcriptionConfig = TranscriptionConfig("synthetic-key", endpoint, "test-model", "ru", ""),
            addTrailingSpace = false, singleWordStripPunctuation = false, vocabulary = "",
            ppPreferences = null, ppFix = false, ppShorten = false, ppEmoji = false,
            ppRhyme = false, ppTranslate = false, ppTerminal = false,
            workId = name,
            endpointProfileId = profiles.profiles.firstOrNull { it.endpoint == endpoint }?.id ?: "missing"
        )

        fun deviceItem(name: String = "word") = item(name, OnDeviceSpeech.ENDPOINT).copy(
            transcriptionConfig = TranscriptionConfig("", OnDeviceSpeech.ENDPOINT, selected.model, selected.language, "",
                candidates = selected.candidates)
        )
    }

    private val grant = PostProcessingPreferences(apiKey = "test-key", endpoint = "http://127.0.0.1:8000/v1",
        provider = "openai", promptFix = "format", contextEnabled = true, localConsent = "first grant")

    @Test fun localEditingReceivesOnlyFinalReplacedTextAndDoesNotNeedSpeechServer() = runTest {
        val f = Fixture(this, combined = true)
        f.processing = grant
        val item = f.deviceItem("word").copy(localEditing = grant, vocabulary = "hints",
            postProcessingVocabulary = "private", backupProfile = f.profiles.active,
            replacementRules = TextDictionary.encodeRules(listOf(TextReplacementRules.Rule("word", "fixed"))))
        f.queue.enqueue(item)
        runCurrent()
        assertEquals(listOf("fixed"), f.localRequests)
        assertEquals(listOf(grant.resolvedEndpoint()), f.endpointChecks)
        assertEquals(listOf("word" to OnDeviceSpeech.ENDPOINT), f.requested)
        assertEquals(listOf("edited"), f.saved)
        assertTrue(f.store.recordings.value.isEmpty())
    }

    @Test fun consentCannotBeAddedLaterOrReusedForReplaysAndNeverGoesToDisk() = runTest {
        val f = Fixture(this, combined = true)
        f.processing = grant
        f.queue.enqueue(f.deviceItem("plain"))
        f.queue.enqueue(f.deviceItem("replay").copy(isReplay = true, localEditing = grant))
        f.queue.enqueue(f.deviceItem("revoked").copy(localEditing = grant.copy(localConsent = "old")))
        runCurrent()
        assertEquals(listOf("plain", "replay", "revoked"), f.saved)
        assertTrue(f.endpointChecks.isEmpty())
        val item = f.deviceItem("restored").copy(localEditing = grant)
        val record = checkNotNull(f.store.park(item, item.audioFile, ParkedRecording.State.QUEUED, 0))
        val stored = record.toJson()
        for (marker in listOf("first grant", "format", "test-key", "127.0.0.1")) assertFalse(marker in stored)
        val restarted = Fixture(this, f.dir, combined = true)
        restarted.processing = grant
        restarted.queue.bootstrap()
        runCurrent()
        assertEquals(listOf("restored"), restarted.saved)
        assertTrue(restarted.localRequests.isEmpty())
        assertTrue(restarted.endpointChecks.isEmpty())
    }

    @Test fun shortLocalTextSurvivesFailedOrRevokedEditingOnceWithoutAutomaticSend() = runTest {
        for (reason in listOf("timeout", "error", "blank", "reasoning", "revoked", "offline",
            "invisible", "controls", "truncated", "orphan", "success")) {
            val f = Fixture(this, combined = true)
            val original = if (reason == "offline") grant.copy(endpoint = "https://api.openai.com/v1") else grant
            f.processing = original
            val policy = AutoSendPolicy()
            val send = policy.prepare(true)!!
            val inserted = mutableListOf<String>()
            var dispatched = false
            val listener = object : ProcessingQueue.Listener by EmptyResultListener() {
                override fun onTextReady(text: String, addTrailingSpace: Boolean, editorSessionToken: Long,
                    autoSendRequest: AutoSendPolicy.Request?): Boolean {
                    assertEquals(56L, editorSessionToken)
                    inserted += text
                    dispatched = policy.dispatchOnce(autoSendRequest) { true }
                    return true
                }
            }
            f.queue.bindListener(listener)
            f.reply = {
                when (reason) {
                    "timeout" -> { kotlinx.coroutines.delay(60_000); Result.success("late") }
                    "error" -> Result.failure(java.net.SocketTimeoutException())
                    "blank" -> Result.success(" ")
                    "invisible" -> Result.success("<think>private</think>\u200B\uFEFF")
                    "controls" -> Result.success("a\u0000")
                    "success" -> Result.success("می\u200Cروم")
                    "reasoning" -> Result.success("<think>private</think>")
                    "truncated" -> Result.success("<think>private")
                    "orphan" -> Result.success("private</ANALYSIS> edited")
                    "revoked" -> { f.processing = grant.copy(localConsent = "new"); Result.success("late") }
                    else -> throw AssertionError(reason)
                }
            }
            val item = f.deviceItem("yes").copy(localEditing = original, autoSendRequest = send, editorSessionToken = 56L,
                replacementRules = TextDictionary.encodeRules(listOf(TextReplacementRules.Rule("yes", "ok"))))
            f.queue.enqueue(item)
            runCurrent()
            advanceTimeBy(65_000)
            runCurrent()
            assertEquals(reason, listOf(if (reason == "success") "می\u200Cروم" else "ok"), inserted)
            assertEquals(reason, reason == "success", dispatched)
            assertTrue(reason, f.saved.isEmpty())
            assertFalse(reason, send.isPending)
            assertTrue(reason, f.store.recordings.value.isEmpty())
            assertEquals(reason, if (reason == "offline") 0 else 1, f.localRequests.size)
        }
    }

    @Test fun cancellationDuringEditingDiscardsTheRecordingWithoutInsertingTheFallback() = runTest {
        val f = Fixture(this, combined = true)
        f.processing = grant
        f.reply = { kotlinx.coroutines.awaitCancellation() }
        val item = f.deviceItem().copy(localEditing = grant)
        f.queue.enqueue(item)
        runCurrent()
        assertEquals(listOf("word"), f.localRequests)
        assertTrue(f.queue.cancelLatest())
        runCurrent()
        advanceTimeBy(60_000)
        runCurrent()
        assertTrue(f.saved.isEmpty())
        assertTrue(f.store.recordings.value.isEmpty())
        assertFalse(item.audioFile.exists())
    }

    @Test fun `trial waits for handover and fresh local speech but not background retries or server work`() = runTest {
        val f = Fixture(this, combined = true)
        val queue = f.queue
        assertFalse(queue.hasPendingLocalDictation)
        val remote = queue.reserveDictation(local = false) {}
        queue.updateReservation(remote) {}
        assertFalse(queue.hasPendingLocalDictation)
        queue.releaseReservation(remote)
        val capture = queue.reserveDictation(local = true) {}
        assertTrue(queue.hasPendingLocalDictation)
        queue.updateReservation(capture) {}
        assertTrue(queue.hasPendingLocalDictation)
        queue.enqueue(f.deviceItem().copy(workId = capture.workId))
        assertTrue(queue.hasPendingLocalDictation)
        runCurrent()
        assertFalse(queue.hasPendingLocalDictation)
        queue.enqueue(f.deviceItem("retry").copy(isReplay = true))
        queue.enqueue(f.item("server", f.profiles.active.endpoint))
        assertFalse(queue.hasPendingLocalDictation)
        queue.enqueue(f.deviceItem("queued"))
        assertTrue(queue.hasPendingLocalDictation)
        assertTrue(queue.cancelLatest())
        assertFalse(queue.hasPendingLocalDictation)
        runCurrent()
    }

    private class EarlyResult : OnDeviceSpeech.Early {
        var choice: Language? = null
        override suspend fun selectedLanguage() = choice
        override var recoveredFromPreview = false
        val calls = mutableListOf<Pair<File, TranscriptionConfig>>()
        val result = CompletableDeferred<Result<String>>()
        var cancelled = false
        override val decodedSamples = 16000
        override fun progress(file: File, samples: Long) = Unit
        override fun stop() = Unit
        override fun cancel() { cancelled = true }
        override suspend fun transcribe(file: File, config: TranscriptionConfig): Result<String> {
            calls += file to config
            return result.await()
        }
    }

    private class EmptyResultListener : ProcessingQueue.Listener {
        val editors = mutableListOf<Long>()
        var count = 0
        override fun onQueueCountChanged(count: Int) { this.count = count }
        override fun onEmptyLocalDictation(editorSessionToken: Long) { editors += editorSessionToken }
        override fun onTextReady(text: String, addTrailingSpace: Boolean, editorSessionToken: Long): Boolean =
            throw AssertionError("Unexpected insertion")
        override fun onFailedCountChanged(count: Int) {}
        override fun onProcessingPhaseChanged(phase: ProcessingQueue.ProcessingPhase) {}
        override fun onError(message: String) { throw AssertionError(message) }
    }

    @Test fun `blank local dictation reports its original editor once without delivery or retry`() = runTest {
        val f = Fixture(this, combined = true)
        val listener = EmptyResultListener()
        f.queue.bindListener(listener)
        val send = AutoSendPolicy.Request()
        val item = f.deviceItem().copy(editorSessionToken = 41L, autoSendRequest = send)
        item.audioFile.writeText("  ")
        f.queue.enqueue(item)
        runCurrent()
        assertEquals(listOf(41L), listener.editors)
        assertEquals(0, listener.count)
        assertFalse(send.isPending)
        assertTrue(f.saved.isEmpty())
        assertTrue(f.store.recordings.value.isEmpty())
        assertFalse(item.audioFile.exists())

        f.queue.bindListener(listener)
        f.internet = true
        for (other in listOf(
            f.deviceItem("restored").copy(isReplay = true, editorSessionToken = 42L),
            f.deviceItem("no-editor"),
            f.item("server", f.profiles.active.endpoint).copy(editorSessionToken = 43L)
        )) {
            other.audioFile.writeText(" ")
            f.queue.enqueue(other)
            runCurrent()
        }
        assertEquals(4, f.requested.size)
        assertEquals(listOf(41L), listener.editors)
        assertTrue(f.saved.isEmpty())
    }

    @Test fun `a cancel or newer recording suppresses late empty dictation feedback`() = runTest {
        val f = Fixture(this, onDevice = true)
        val listener = EmptyResultListener()
        f.queue.bindListener(listener)
        for (cancelOriginal in listOf(true, false)) {
            val early = EarlyResult()
            val item = f.deviceItem("early-$cancelOriginal").copy(editorSessionToken = 1L, earlyRecognition = early)
            f.queue.enqueue(item)
            runCurrent()
            assertEquals(1, early.calls.size)
            if (!cancelOriginal) f.queue.reserveDictation(local = true) {}
            assertTrue(f.queue.cancelLatest())
            early.result.complete(Result.success(""))
            runCurrent()
            assertTrue(listener.editors.isEmpty())
            assertEquals(0, listener.count)
        }
    }

    private fun gigaAm(test: TestScope) = Fixture(test, onDevice = true).apply {
        selected = OnDeviceSpeech.Route("gigaam-v4", "ru")
        internet = true
    }

    @Test fun `early recognition finalizes guarded audio once through local corrections only`() = runTest {
        val f = gigaAm(this)
        val early = EarlyResult()
        val item = f.deviceItem().copy(
            earlyRecognition = early,
            ppPreferences = PostProcessingPreferences(enabled = true, apiKey = "synthetic-pp-key"),
            ppFix = true,
            replacementRules = TextDictionary.encodeRules(listOf(TextReplacementRules.Rule("final", "corrected")))
        )
        f.queue.enqueue(item)
        runCurrent()

        // Read the durable guard as a fresh process would, while finalization is suspended.
        val disk = Fixture(this, f.dir, onDevice = true).store
        disk.ensureLoaded()
        val parked = disk.recordings.value.single()
        assertEquals(ParkedRecording.State.NEEDS_ATTENTION, parked.state)
        assertEquals(listOf(File(parked.audioPath) to item.transcriptionConfig), early.calls)
        assertTrue(f.saved.isEmpty())

        early.result.complete(Result.success("final"))
        runCurrent()
        assertEquals(1, early.calls.size)
        assertEquals(listOf("corrected"), f.saved)
        assertTrue(f.requested.isEmpty())
        assertTrue(f.endpointChecks.isEmpty())
        assertFalse(File(parked.audioPath).exists())
    }

    @Test fun previewPinsTheSecondPackAndFileRecoveryCannotSend() = runTest {
        val f = Fixture(this, combined = true)
        val first = Language("pack1", "en")
        val second = Language("pack2", "ar")
        f.selected = OnDeviceSpeech.Route(first.model, first.language, listOf(first, second))
        val early = EarlyResult().apply {
            choice = second
            recoveredFromPreview = true
            result.complete(Result.success("recovered"))
        }
        val delivered = mutableListOf<String>()
        val policy = AutoSendPolicy()
        var sent = false
        val listener = object : ProcessingQueue.Listener by EmptyResultListener() {
            override fun onTextReady(text: String, addTrailingSpace: Boolean, editorSessionToken: Long,
                autoSendRequest: AutoSendPolicy.Request?): Boolean {
                delivered += text
                sent = policy.dispatchOnce(autoSendRequest) { true }
                return true
            }
        }
        f.queue.bindListener(listener)
        f.queue.enqueue(f.deviceItem().copy(earlyRecognition = early, editorSessionToken = 41L,
            autoSendRequest = policy.prepare(true)))
        runCurrent()
        val config = early.calls.single().second
        assertEquals(second.model, config.model)
        assertEquals(second.language, config.language)
        assertTrue(config.languageResolved)
        assertFalse(sent)
        assertEquals(listOf("recovered"), delivered)
        assertTrue(f.requested.isEmpty())
    }

    @Test fun `failed early recognition retries from full audio without reusing the handle`() = runTest {
        val f = gigaAm(this)
        val early = EarlyResult()
        val item = f.deviceItem().copy(earlyRecognition = early)
        early.result.complete(Result.failure(java.io.IOException("timeout")))
        f.queue.enqueue(item)
        runCurrent()
        assertTrue(early.cancelled)
        assertEquals(ParkedRecording.State.NEEDS_ATTENTION, f.store.recordings.value.single().state)
        assertTrue(f.saved.isEmpty())

        f.queue.retryFailed()
        runCurrent()
        assertEquals(1, early.calls.size)
        assertEquals(listOf(item.transcriptionConfig), f.configs)
        assertEquals(listOf("word"), f.saved)
        assertTrue(f.endpointChecks.isEmpty())
    }

    @Test fun `cancel releases both waiting and active early recognition and drops late results`() = runTest {
        val f = gigaAm(this)
        val active = EarlyResult()
        val waiting = EarlyResult()
        f.queue.enqueue(f.deviceItem("first").copy(earlyRecognition = active))
        f.queue.enqueue(f.deviceItem("second").copy(earlyRecognition = waiting))
        runCurrent()
        assertEquals(1, active.calls.size)
        assertTrue(f.queue.cancelLatest())
        runCurrent()
        assertTrue(waiting.cancelled)
        assertTrue(waiting.calls.isEmpty())
        assertFalse(active.cancelled)

        assertTrue(f.queue.cancelLatest())
        active.result.complete(Result.success("late"))
        runCurrent()
        assertTrue(active.cancelled)
        assertTrue(f.saved.isEmpty())
        assertTrue(f.requested.isEmpty())
        assertTrue(f.endpointChecks.isEmpty())
        assertTrue(File(f.dir, "parked").listFiles().orEmpty().isEmpty())
    }

    @Test fun `on-device recognition skips network checks and cloud text processing but keeps local corrections`() = runTest {
        val f = Fixture(this, onDevice = true)
        f.internet = true
        val item = f.deviceItem().copy(
            ppPreferences = PostProcessingPreferences(enabled = true, apiKey = "synthetic-pp-key", contextEnabled = true),
            ppFix = true, contextToken = 1L,
            replacementRules = TextDictionary.encodeRules(listOf(TextReplacementRules.Rule("word", "corrected")))
        )
        f.queue.enqueue(item)
        runCurrent()

        assertEquals(listOf(item.transcriptionConfig), f.configs)
        assertEquals(listOf("corrected"), f.saved)
        assertTrue(f.endpointChecks.isEmpty())
        assertTrue(f.store.recordings.value.isEmpty())
    }

    @Test fun `offline restart uses the saved device model and language after a selection change`() = runTest {
        val original = Fixture(this, onDevice = true)
        val item = original.deviceItem()
        val parked = checkNotNull(original.store.park(item, item.audioFile, ParkedRecording.State.QUEUED, 0))

        val restarted = Fixture(this, original.dir, onDevice = true)
        restarted.selected = OnDeviceSpeech.Route("base", "en")
        restarted.link = false
        restarted.queue.bootstrap()
        runCurrent()

        assertEquals(listOf(item.transcriptionConfig), restarted.configs)
        assertEquals(listOf("word"), restarted.saved)
        assertTrue(restarted.endpointChecks.isEmpty())
        assertTrue(restarted.store.recordings.value.isEmpty())
        assertFalse(File(parked.audioPath).exists())
    }

    private val english = Language("tinyasr-en-es-it-pt", "en")
    private val spanish = Language(english.model, "es")
    private val arabic = Language("tinyasr-ar", "ar")
    private val mixed = listOf(Segment(4000, arabic), Segment(12000, english), Segment(16000, arabic))

    private fun Fixture.mixedItem(): ProcessingQueue.QueueItem {
        selected = OnDeviceSpeech.Route(english.model, english.language, listOf(english, arabic))
        segmenter = { mixed }
        decodedText = "مرحبا hello"
        val item = deviceItem()
        item.audioFile.writeBytes(PcmCaptureFile.header(32000L, 16000) + ByteArray(32000))
        return item
    }

    @Test fun mixedRecordingWaitsForTheDraftAndEditsTheEntireFinalTranscriptOnce() = runTest {
        val f = Fixture(this, combined = true)
        f.processing = grant
        val draft = EarlyResult()
        val closed = CompletableDeferred<Language>()
        val live = object : OnDeviceSpeech.Early by draft {
            override suspend fun selectedLanguage() = closed.await()
        }
        val item = f.mixedItem().copy(earlyRecognition = live, localEditing = grant,
            replacementRules = TextDictionary.encodeRules(listOf(TextReplacementRules.Rule("hello", "hi"))))
        var decisions = 0
        f.segmenter = {
            assertEquals(listOf(english, arabic), it)
            decisions++
            mixed
        }
        f.queue.enqueue(item)
        runCurrent()
        assertEquals(0, decisions)
        closed.complete(english)
        runCurrent()
        assertEquals(1, decisions)
        val config = draft.calls.single().second
        assertTrue(config.languageResolved)
        assertEquals(arabic, Language(config.model, config.language))
        assertEquals(mixed, config.segments)
        // A crash before the decoder returns must leave this exact decision on disk.
        val disk = Fixture(this, f.dir, onDevice = true).store
        disk.ensureLoaded()
        val saved = disk.recordings.value.single()
        assertEquals(ParkedRecording.State.NEEDS_ATTENTION, saved.state)
        assertEquals(mixed, saved.segments)
        assertTrue(f.localRequests.isEmpty())
        draft.result.complete(Result.success("مرحبا hello"))
        runCurrent()
        assertEquals(listOf("مرحبا hi"), f.localRequests)
        assertEquals(listOf("edited"), f.saved)
        assertTrue(f.store.recordings.value.isEmpty())
    }

    @Test fun mixedRetryKeepsEveryBoundaryAndPackWithoutDetectionOrRemoteEditing() = runTest {
        val f = Fixture(this, combined = true)
        f.processing = grant
        f.speechError = IllegalStateException("pack removed")
        f.queue.enqueue(f.mixedItem().copy(localEditing = grant))
        runCurrent()
        val parked = f.store.recordings.value.single()
        assertEquals(mixed, parked.segments)
        assertEquals(1, parked.attemptCount)
        assertTrue(f.saved.isEmpty())
        val retry = Fixture(this, f.dir, onDevice = true)
        retry.segmenter = { throw AssertionError("A pinned recording must not be detected again") }
        retry.decodedText = f.decodedText
        retry.queue.bootstrap()
        runCurrent()
        assertTrue(retry.configs.isEmpty())
        retry.queue.retryFailed()
        runCurrent()
        assertEquals(f.configs.single(), retry.configs.single())
        assertEquals(listOf("مرحبا hello"), retry.saved)
        assertTrue(retry.endpointChecks.isEmpty())
        assertFalse(File(parked.audioPath).exists())
    }

    @Test fun invalidDetectionCannotDecodePartialAudioOrBlockTheNextItem() = runTest {
        val f = Fixture(this, onDevice = true)
        val first = f.mixedItem()
        f.segmenter = { mixed.dropLast(1) }
        f.queue.enqueue(first)
        f.selected = OnDeviceSpeech.Route(english.model, english.language)
        f.queue.enqueue(f.deviceItem("next"))
        runCurrent()
        val retained = f.store.recordings.value.single()
        assertEquals(ParkedRecording.State.NEEDS_ATTENTION, retained.state)
        assertFalse(retained.languageResolved)
        assertTrue(retained.segments.isEmpty())
        assertTrue(File(retained.audioPath).exists())
        assertTrue(f.configs.single().candidates.isEmpty())
    }

    @Test fun replayRechecksThePinnedEndAgainstTheFinalPcmLength() = runTest {
        val f = Fixture(this, onDevice = true)
        f.speechError = IllegalStateException("pack removed")
        f.queue.enqueue(f.mixedItem())
        runCurrent()
        val saved = f.store.recordings.value.single()
        File(saved.audioPath).writeBytes(PcmCaptureFile.header(32002L, 16000) + ByteArray(32002))
        val retry = Fixture(this, f.dir, onDevice = true)
        retry.queue.retryFailed()
        runCurrent()
        assertTrue(retry.configs.isEmpty())
        assertTrue(retry.saved.isEmpty())
        val retained = retry.store.recordings.value.single()
        assertEquals(ParkedRecording.State.NEEDS_ATTENTION, retained.state)
        assertEquals(mixed, retained.segments)
        assertEquals(2, retained.attemptCount)
    }

    @Test fun cancellationDuringSegmentDetectionLeavesNoTranscriptOrRetry() = runTest {
        val f = Fixture(this, onDevice = true)
        val item = f.mixedItem()
        val decision = CompletableDeferred<List<Segment>>()
        f.segmenter = { decision.await() }
        f.queue.enqueue(item)
        runCurrent()
        assertTrue(f.queue.cancelLatest())
        decision.complete(mixed)
        runCurrent()
        assertTrue(f.configs.isEmpty())
        assertTrue(f.saved.isEmpty())
        assertTrue(File(f.dir, "parked").listFiles().orEmpty().isEmpty())
    }

    @Test fun `one pack uses the language chosen for this turn without changing the next one`() = runTest {
        val f = Fixture(this, onDevice = true)
        val choices = listOf(english, spanish)
        f.selected = OnDeviceSpeech.Route(english.model, "en", choices)
        val decisions = ArrayDeque(listOf(spanish, english))
        f.detect = { assertEquals(choices, it); decisions.removeFirst() }
        f.queue.enqueue(f.deviceItem("hola"))
        f.queue.enqueue(f.deviceItem("hello"))
        runCurrent()
        assertEquals(listOf("es", "en"), f.configs.map { it.language })
        assertTrue(f.configs.all { it.model == english.model && it.languageResolved })
        assertEquals(listOf("hola", "hello"), f.saved)
        assertTrue(f.endpointChecks.isEmpty())
    }

    @Test fun `restart preserves the list then a failed decode pins the second pack or the fallback`() = runTest {
        for (decision in listOf(arabic, english)) {
            val original = Fixture(this, onDevice = true)
            val choices = listOf(english, arabic)
            original.selected = OnDeviceSpeech.Route(english.model, "en", choices)
            val item = original.deviceItem()
            original.store.park(item, item.audioFile, ParkedRecording.State.QUEUED, 0)
            val restarted = Fixture(this, original.dir, onDevice = true)
            restarted.detect = { assertEquals(choices, it); decision }
            restarted.speechError = IllegalStateException("pack removed")
            restarted.queue.bootstrap()
            runCurrent()
            val saved = restarted.store.recordings.value.single()
            assertEquals(ParkedRecording.State.NEEDS_ATTENTION, saved.state)
            assertEquals(decision, Language(saved.model, saved.language))
            assertEquals(choices, saved.candidates)
            assertTrue(saved.languageResolved)
            assertEquals(1, saved.attemptCount)
            val retry = Fixture(this, original.dir, onDevice = true)
            retry.queue.bootstrap()
            runCurrent()
            assertTrue(retry.configs.isEmpty())
            retry.queue.retryFailed()
            runCurrent()
            assertEquals(restarted.configs.single(), retry.configs.single())
            assertEquals(listOf("word"), retry.saved)
            assertTrue(retry.endpointChecks.isEmpty())
        }
    }

    @Test fun `cancellation during detection neither decodes nor leaves audio for retry`() = runTest {
        val f = Fixture(this, onDevice = true)
        val decision = CompletableDeferred<Language>()
        f.selected = OnDeviceSpeech.Route(english.model, "en", listOf(english, arabic))
        f.detect = { decision.await() }
        f.queue.enqueue(f.deviceItem())
        runCurrent()
        assertTrue(f.queue.cancelLatest())
        decision.complete(arabic)
        runCurrent()
        f.queue.retryFailed()
        runCurrent()
        assertTrue(f.configs.isEmpty())
        assertTrue(f.saved.isEmpty())
        assertTrue(File(f.dir, "parked").listFiles().orEmpty().isEmpty())
    }

    @Test fun `crash guard remains armed when the language is saved before decoding`() = runTest {
        val f = Fixture(this, onDevice = true)
        f.selected = OnDeviceSpeech.Route(english.model, "en", listOf(english, arabic))
        val item = f.deviceItem()
        val parked = checkNotNull(f.store.park(item, item.audioFile, ParkedRecording.State.QUEUED, 0))
        f.store.guardLocalAttempt(parked.id)
        f.store.guardLocalAttempt(parked.id, arabic)
        assertEquals(0, f.store.count.value)
        val disk = Fixture(this, f.dir, onDevice = true)
        disk.queue.bootstrap()
        runCurrent()
        assertEquals(ParkedRecording.State.NEEDS_ATTENTION, disk.store.recordings.value.single().state)
        assertTrue(disk.configs.isEmpty())
        disk.queue.retryFailed()
        runCurrent()
        assertEquals("ar", disk.configs.single().language)
        assertEquals(arabic.model, disk.configs.single().model)
    }

    @Test fun `process death during local inference does not repeatedly load a model on launch`() = runTest {
        val original = Fixture(this, onDevice = true)
        val item = original.deviceItem()
        val parked = checkNotNull(original.store.park(item, item.audioFile, ParkedRecording.State.QUEUED, 0))
        original.store.guardLocalAttempt(parked.id)
        // The live queue still owns the item. The badge exposes retryable work only.
        assertTrue(original.store.recordings.value.isEmpty())
        assertEquals(0, original.store.count.value)

        val restarted = Fixture(this, original.dir, onDevice = true)
        restarted.queue.bootstrap()
        runCurrent()
        assertTrue(restarted.requested.isEmpty())
        assertEquals(ParkedRecording.State.NEEDS_ATTENTION, restarted.store.recordings.value.single().state)
        restarted.queue.retryFailed()
        runCurrent()
        assertEquals(listOf(item.transcriptionConfig), restarted.configs)
        assertEquals(listOf("word"), restarted.saved)
    }

    @Test fun `device model failure waits for manual retry without sending audio when connectivity returns`() = runTest {
        val f = Fixture(this, onDevice = true)
        val item = f.deviceItem()
        // This would be a transient error for a remote endpoint.
        f.speechError = java.io.IOException("Model load timeout")
        f.queue.enqueue(item)
        runCurrent()
        val parked = f.store.recordings.value.single()
        assertEquals(ParkedRecording.State.NEEDS_ATTENTION, parked.state)
        assertTrue(File(parked.audioPath).isFile)

        f.internet = true
        f.speechError = null
        f.queue.onNetworkAvailable()
        advanceTimeBy(10_000)
        runCurrent()
        assertEquals(listOf(item.transcriptionConfig), f.configs)
        assertTrue(f.saved.isEmpty())

        f.queue.retryFailed()
        runCurrent()
        assertEquals(listOf(item.transcriptionConfig, item.transcriptionConfig), f.configs)
        assertEquals(listOf("word"), f.saved)
        assertTrue(f.endpointChecks.isEmpty())
        assertFalse(File(parked.audioPath).exists())
    }

    @Test fun `missing device module never sends local audio or runs a stale early handle`() = runTest {
        val remote = Fixture(this)
        remote.internet = true
        // Supply credentials to ensure it is the endpoint, not a missing key, that blocks upload.
        val early = EarlyResult()
        remote.queue.enqueue(remote.item("device-recording", OnDeviceSpeech.ENDPOINT).copy(earlyRecognition = early))
        runCurrent()
        assertTrue(early.calls.isEmpty())
        assertTrue(early.cancelled)
        val restarted = Fixture(this, remote.dir)
        restarted.internet = true
        restarted.queue.retryFailed()
        runCurrent()
        for (f in listOf(remote, restarted)) {
            assertTrue(f.configs.isEmpty())
            assertTrue(f.endpointChecks.isEmpty())
            assertTrue(f.saved.isEmpty())
            val parked = f.store.recordings.value.single()
            assertEquals(ParkedRecording.State.NEEDS_ATTENTION, parked.state)
            assertTrue(File(parked.audioPath).isFile)
        }
    }

    @Test fun `device failure with stale backup and post processing only retries the pinned local route`() = runTest {
        val f = Fixture(this, onDevice = true)
        val item = f.deviceItem().copy(
            endpointProfileId = "cloud", backupProfile = f.profiles.profiles.last(),
            ppPreferences = PostProcessingPreferences(enabled = true, apiKey = "pp-key"), ppFix = true
        )
        f.queue.enqueue(item)
        checkNotNull(f.device).localEnabled = false
        f.speechError = PrimaryUnavailableException(java.net.ConnectException())
        runCurrent()
        assertFalse(f.configs.single().allowFailover)
        assertEquals(ParkedRecording.State.NEEDS_ATTENTION, f.store.recordings.value.single().state)
        f.internet = true
        f.speechError = null
        f.queue.onNetworkAvailable()
        runCurrent()
        assertEquals(1, f.configs.size)
        f.queue.retryFailed()
        runCurrent()
        assertEquals(listOf(item.transcriptionConfig, item.transcriptionConfig), f.configs)
        assertEquals(listOf("word"), f.saved)
        assertTrue(f.endpointChecks.isEmpty())
    }

    @Test fun `mixed recovery uses each original route in order regardless of current mode`() = runTest {
        val original = Fixture(this, combined = true)
        val first = original.item("cloud", original.profiles.active.endpoint)
        val second = original.deviceItem("device").copy(
            ppPreferences = PostProcessingPreferences(enabled = true, apiKey = "pp-key"), ppFix = true
        )
        for (item in listOf(first, second)) {
            original.store.park(item, item.audioFile, ParkedRecording.State.QUEUED, 0)
        }

        val f = Fixture(this, original.dir, combined = true)
        f.selected = OnDeviceSpeech.Route("tinyasr", "en")
        f.internet = true
        f.queue.bootstrap()
        runCurrent()
        assertEquals(listOf("cloud", "device"), f.saved)
        assertEquals(first.transcriptionConfig.copy(apiKey = "cloud-key"), f.configs.first())
        assertEquals(second.transcriptionConfig, f.configs.last())
        assertTrue(f.endpointChecks.all { it == first.transcriptionConfig.endpoint })
        assertTrue(f.store.recordings.value.isEmpty())
    }

    @Test fun `pending primary key holds only its recordings until the original profile passes`() = runTest {
        val f = Fixture(this, combined = true)
        val original = f.profiles.active
        val other = f.profiles.profiles.last()
        val cloud = f.item("cloud", original.endpoint)
        val device = f.deviceItem("device").copy(endpointProfileId = original.id)
        val phone = f.item("phone", other.endpoint)
        for (item in listOf(cloud, device, phone)) {
            f.store.park(item, item.audioFile, ParkedRecording.State.WAITING_NETWORK, 1)
        }
        f.profiles = EndpointProfiles(listOf(original.copy(apiKey = "rotated"), other), other.id)
        f.pendingChecks += original.id
        f.internet = true
        f.queue.bootstrap()
        runCurrent()
        f.queue.retryFailed()
        runCurrent()
        assertEquals(setOf("phone", "device"), f.saved.toSet())
        assertFalse(original.endpoint in f.endpointChecks)
        assertEquals("cloud", f.store.recordings.value.single().workId)

        f.pendingChecks.clear()
        f.queue.onNetworkAvailable()
        runCurrent()
        assertEquals("cloud" to original.endpoint, f.requested.last())
        assertEquals("rotated", f.configs.last().apiKey)
        assertTrue(f.store.recordings.value.isEmpty())
    }

    @Test fun `device work recovers with a provider selected even when server settings cannot load`() = runTest {
        val f = Fixture(this, combined = true)
        val cloud = f.item("cloud", f.profiles.active.endpoint)
        val device = f.deviceItem("device")
        for (item in listOf(cloud, device)) {
            f.store.park(item, item.audioFile, ParkedRecording.State.WAITING_NETWORK, 1)
        }
        checkNotNull(f.device).localEnabled = false
        f.profilesUnavailable = true
        f.queue.bootstrap()
        runCurrent()
        assertEquals(listOf(device.transcriptionConfig), f.configs)
        assertEquals("cloud", f.store.recordings.value.single().workId)
        assertTrue(f.endpointChecks.isEmpty())

        f.profilesUnavailable = false
        f.internet = true
        checkNotNull(f.device).localEnabled = true
        f.queue.onNetworkAvailable()
        runCurrent()
        assertEquals(listOf("device", "cloud"), f.saved)
        assertTrue(f.endpointChecks.all { it == cloud.transcriptionConfig.endpoint })
    }

    @Test fun `server failover stays available after switching new recordings to the device`() = runTest {
        val f = Fixture(this, combined = true)
        val backup = f.profiles.profiles.last()
        val primary = f.profiles.active.copy(backupProfileId = backup.id)
        f.profiles = EndpointProfiles(listOf(primary, backup), primary.id)
        f.link = false
        val item = f.item("provider", primary.endpoint).copy(backupProfile = backup)
        f.queue.enqueue(item)
        f.queue.enqueue(f.deviceItem("device"))
        runCurrent()
        assertEquals(listOf("provider" to backup.endpoint, "device" to OnDeviceSpeech.ENDPOINT), f.requested)
        assertEquals(backup.apiKey, f.configs.first().apiKey)
        assertTrue(f.configs.first().allowFailover)
        assertFalse(f.configs.last().allowFailover)
        assertEquals(listOf("provider", "device"), f.saved)
    }

    @Test fun `a local sidecar cannot be rewritten as a provider route`() = runTest {
        val f = Fixture(this, combined = true)
        val item = f.deviceItem()
        val parked = checkNotNull(f.store.park(item, item.audioFile, ParkedRecording.State.QUEUED, 0))
        val wrong = item.copy(parkedId = parked.id,
            transcriptionConfig = item.transcriptionConfig.copy(endpoint = f.profiles.active.endpoint))
        val error = runCatching { f.store.setSpeechRoute(wrong) }.exceptionOrNull()
        assertTrue(error is IllegalStateException)
        val recovered = Fixture(this, f.dir, combined = true)
        recovered.store.ensureLoaded()
        assertEquals(OnDeviceSpeech.ENDPOINT, recovered.store.recordings.value.single().endpoint)
    }

    @Test fun `keyless recordings recover with the original profile while auth changes park`() = runTest {
        val original = Fixture(this)
        val route = "http://127.0.0.1:8000/v1"
        val none = queueTestProfile("", "none", route).copy(authMode = SpeechAuthMode.NONE)
        val bearer = queueTestProfile("bearer-key", "bearer", route)
        val changed = none.copy(id = "changed")
        original.profiles = EndpointProfiles(listOf(none, bearer, changed), none.id)
        for (profile in original.profiles.profiles) {
            val item = original.item(profile.id, route)
            val snapshot = item.copy(endpointProfileId = profile.id, transcriptionConfig =
                item.transcriptionConfig.copy(apiKey = profile.apiKey, authMode = profile.authMode))
            original.store.park(snapshot, snapshot.audioFile, ParkedRecording.State.WAITING_NETWORK, 1)
        }

        val restarted = Fixture(this, original.dir)
        restarted.profiles = EndpointProfiles(listOf(none, bearer,
            changed.copy(authMode = SpeechAuthMode.API_KEY, apiKey = "new-key")), bearer.id)
        restarted.queue.bootstrap()
        runCurrent()

        assertEquals(setOf("none", "bearer"), restarted.saved.toSet())
        assertEquals(setOf(SpeechAuthMode.NONE to "", SpeechAuthMode.API_KEY to "bearer-key"),
            restarted.configs.map { it.authMode to it.apiKey }.toSet())
        val pending = restarted.store.recordings.value.single()
        assertEquals("changed", pending.endpointProfileId)
        assertEquals(ParkedRecording.State.NEEDS_ATTENTION, pending.state)
        assertTrue(File(pending.audioPath).isFile)
    }

    @Test fun `fresh LAN dictation transcribes without validated internet`() = runTest {
        val f = Fixture(this)
        val item = f.item("local", "http://192.168.1.5:8000/v1")
        f.queue.enqueue(item); runCurrent()
        assertEquals(listOf("local" to item.transcriptionConfig.endpoint), f.requested)
        assertEquals(listOf("local"), f.saved)
        assertEquals(0, f.store.waitingCount())
        assertFalse(item.audioFile.exists())
    }

    @Test fun `LAN dictation keeps local corrections when its public text provider is unavailable`() = runTest {
        val f = Fixture(this)
        val item = f.item("word", "http://192.168.1.5:8000/v1").copy(
            ppPreferences = PostProcessingPreferences(
                enabled = true,
                provider = PostProcessingPreferences.PROVIDER_OPENAI,
                apiKey = "synthetic-pp-key",
                endpoint = "https://api.openai.com/v1/chat/completions"
            ),
            ppFix = true,
            replacementRules = TextDictionary.encodeRules(listOf(TextReplacementRules.Rule("word", "corrected")))
        )

        f.queue.enqueue(item); runCurrent()

        assertFalse(f.internet)
        assertEquals(listOf("word" to item.transcriptionConfig.endpoint), f.requested)
        assertEquals(listOf("corrected"), f.saved)
        assertTrue(f.store.recordings.value.isEmpty())
        assertEquals(0, f.store.waitingCount())
        assertFalse(item.audioFile.exists())
    }

    @Test fun `cloud dictation stays durable on an unvalidated Wi-Fi link`() = runTest {
        val f = Fixture(this)
        f.queue.enqueue(f.item("cloud", "https://api.groq.com/openai/v1")); runCurrent()
        assertTrue(f.requested.isEmpty())
        assertTrue(f.saved.isEmpty())
        assertEquals(1, f.store.waitingCount())
        assertTrue(File(f.store.recordings.value.single().audioPath).exists())
    }

    @Test fun `mixed parked providers retry only eligible original endpoints`() = runTest {
        val f = Fixture(this)
        f.link = false
        val cloud = f.item("cloud", "https://api.groq.com/openai/v1")
        val local = f.item("local", "http://192.168.1.5:8000/v1")
        f.queue.enqueue(cloud); f.queue.enqueue(local); runCurrent()
        assertEquals(2, f.store.waitingCount())
        f.link = true
        f.queue.onNetworkAvailable(); runCurrent()
        assertEquals(listOf("local" to local.transcriptionConfig.endpoint), f.requested)
        assertEquals(listOf("local"), f.saved)
        assertEquals(1, f.store.waitingCount())
        assertEquals(cloud.transcriptionConfig.endpoint, f.store.recordings.value.single().endpoint)
        f.queue.retryFailed(); runCurrent()
        assertEquals(1, f.requested.size)
        assertEquals(1, f.store.waitingCount())
        f.internet = true
        f.queue.onNetworkAvailable(); runCurrent()
        assertEquals(listOf("local" to local.transcriptionConfig.endpoint, "cloud" to cloud.transcriptionConfig.endpoint), f.requested)
        assertEquals(listOf("local", "cloud"), f.saved)
        assertTrue(f.store.recordings.value.isEmpty())
    }

    @Test fun `retry timer can restore a LAN recording without an internet callback`() = runTest {
        val f = Fixture(this)
        f.link = false
        f.queue.enqueue(f.item("local", "http://192.168.1.5:8000/v1")); runCurrent()
        assertEquals(1, f.store.waitingCount())
        f.link = true
        advanceTimeBy(5_000); runCurrent()
        assertEquals(listOf("local"), f.saved)
        assertTrue(f.store.recordings.value.isEmpty())
        assertFalse(f.internet)
    }

    @Test fun `a network callback during retry storage cannot strand claimed recordings`() = runTest {
        val f = Fixture(this)
        val endpoint = f.profiles.active.endpoint
        f.queue.enqueue(f.item("missing", endpoint).copy(endpointProfileId = "removed"))
        f.queue.enqueue(f.item("ready", endpoint))
        runCurrent()
        assertEquals(2, f.store.waitingCount())

        // The timer claims both records. Interrupt the sidecar update for the removed profile
        // just as a connectivity callback resets the timer. The other recording is usable.
        val missing = f.store.recordings.value.single { it.workId == "missing" }
        val blocked = File(f.dir, "parked/${missing.id}.json.tmp")
        assertTrue(blocked.mkdir())
        val obstruction = File(blocked, "occupied").apply { writeText("busy") }
        f.internet = true
        advanceTimeBy(5_000)
        runCurrent()
        assertEquals(0, f.store.waitingCount())
        assertEquals(listOf("ready"), f.saved)
        f.queue.onNetworkAvailable()
        runCurrent()
        assertTrue(obstruction.delete())
        assertTrue(blocked.delete())
        advanceTimeBy(2_000)
        runCurrent()
        assertEquals(listOf("ready"), f.saved)
        assertEquals(listOf("ready" to endpoint), f.requested)
        assertEquals(ParkedRecording.State.NEEDS_ATTENTION, f.store.recordings.value.single().state)
        assertEquals(1, f.store.discardUnsent())
    }

    @Test fun `bootstrap retries loopback even with no network to emit onAvailable`() = runTest {
        val f = Fixture(this)
        f.link = false
        val item = f.item("phone-server", "http://127.0.0.1:8000/v1")
        f.store.park(item, item.audioFile, ParkedRecording.State.WAITING_NETWORK, 1)
        f.queue.bootstrap(); runCurrent()
        assertEquals(listOf("phone-server"), f.saved)
        assertTrue(f.store.recordings.value.isEmpty())
        assertFalse(f.internet)
    }

    @Test fun `restart uses each recording's account at a shared endpoint and its capture-time model`() = runTest {
        val f = Fixture(this)
        val shared = "https://speech.example.org/v1/audio/transcriptions"
        val first = queueTestProfile("new-personal-key", "personal", shared)
        val second = queueTestProfile("work-key", "work", shared)
        for (profile in listOf(first, second)) {
            val item = f.item(profile.id, shared).copy(endpointProfileId = profile.id)
            f.store.park(item, item.audioFile, ParkedRecording.State.QUEUED, 0)
        }
        val restarted = Fixture(this, f.dir)
        restarted.internet = true
        restarted.profiles = EndpointProfiles(listOf(first, second), second.id)
        restarted.queue.bootstrap()
        runCurrent()
        assertEquals(listOf("personal", "work"), restarted.saved)
        assertEquals(listOf(first.apiKey, second.apiKey), restarted.configs.map { it.apiKey })
        assertTrue(restarted.configs.all { it.endpoint == shared && it.model == "test-model" })
        assertTrue(restarted.store.recordings.value.isEmpty())
    }

    @Test fun `missing profile changed destination or blank key parks for attention even when offline`() = runTest {
        val f = Fixture(this)
        val shared = "https://speech.example.org/v1/audio/transcriptions?project=one"
        val changed = queueTestProfile("updated-key", "changed", shared.replace("one", "two"))
        val blank = queueTestProfile("", "blank", shared)
        val other = queueTestProfile("different-account", "other", shared)
        f.profiles = EndpointProfiles(listOf(changed, blank, other), other.id)
        for (id in listOf("deleted", "changed", "blank")) {
            val item = f.item(id, shared).copy(endpointProfileId = id)
            f.store.park(item, item.audioFile, ParkedRecording.State.WAITING_NETWORK, 1)
        }
        f.queue.bootstrap()
        runCurrent()
        assertTrue(f.requested.isEmpty())
        assertEquals(3, f.store.recordings.value.size)
        for (recording in f.store.recordings.value) {
            assertEquals(ParkedRecording.State.NEEDS_ATTENTION, recording.state)
            assertTrue(File(recording.audioPath).isFile)
        }

        f.internet = true
        f.profiles = EndpointProfiles(listOf(changed.copy(endpoint = shared), blank, other), blank.id)
        f.queue.retryFailed()
        runCurrent()
        assertEquals(listOf("changed"), f.saved)
        assertEquals(changed.apiKey, f.configs.single().apiKey)
        assertEquals(setOf("deleted", "blank"), f.store.recordings.value.map { it.workId }.toSet())
    }

    @Test fun `cancelling during endpoint resolution cannot later send or deliver the recording`() = runTest {
        val f = Fixture(this)
        val resolved = CompletableDeferred<Unit>()
        f.resolve = { resolved.await(); listOf(InetAddress.getByAddress(byteArrayOf(192.toByte(), 168.toByte(), 1, 5))) }
        val item = f.item("cancelled", "http://speech.example.org:8000/v1")
        f.queue.enqueue(item); runCurrent()
        assertTrue(f.queue.cancelLatest()); runCurrent()
        resolved.complete(Unit); runCurrent()
        assertTrue(f.requested.isEmpty())
        assertTrue(f.saved.isEmpty())
        assertTrue(f.store.recordings.value.isEmpty())
        assertFalse(item.audioFile.exists())
    }

    @Test fun `retries preserve private CA identity and refuse changed trust even on the same host`() = runTest {
        val f = Fixture(this)
        val route = "https://127.0.0.1:8000/v1"
        val choice = PrivateCa("https://127.0.0.1:8000", "a".repeat(64))
        val keep = queueTestProfile("key", "keep", route).copy(privateCa = choice)
        val changed = keep.copy(id = "changed")
        val removed = keep.copy(id = "removed")
        val system = keep.copy(id = "system", privateCa = null)
        for (profile in listOf(keep, changed, removed, system)) {
            val item = f.item(profile.id, route)
            val snapshot = item.copy(endpointProfileId = profile.id,
                transcriptionConfig = item.transcriptionConfig.copy(privateCa = profile.privateCa))
            f.store.park(snapshot, item.audioFile, ParkedRecording.State.WAITING_NETWORK, 1)
        }
        val restarted = Fixture(this, f.dir)
        restarted.profiles = EndpointProfiles(listOf(keep,
            changed.copy(privateCa = choice.copy(sha256 = "b".repeat(64))),
            removed.copy(privateCa = null), system.copy(privateCa = choice)), changed.id)
        restarted.queue.bootstrap()
        runCurrent()
        assertEquals(listOf("keep"), restarted.saved)
        assertEquals(choice, restarted.configs.single().privateCa)
        val pending = restarted.store.recordings.value
        assertEquals(setOf("removed", "changed", "system"), pending.map { it.endpointProfileId }.toSet())
        assertTrue(pending.all { it.state == ParkedRecording.State.NEEDS_ATTENTION && File(it.audioPath).isFile })
    }

    @Test fun `private uploads recheck the original profile and key even when another profile is active`() = runTest {
        val route = "https://home.test/v1"
        val choice = PrivateCa("https://home.test:443", "c".repeat(64))
        val profile = queueTestProfile("key", "local", route).copy(privateCa = choice)
        val active = profile.copy(id = "another")
        val config = TranscriptionConfig("key", "https://HOME.TEST:443/v1", "model", "", "", privateCa = choice)
        suspend fun permits(vararg entries: EndpointProfile) =
            config.trustStillCurrent(profile.id) { EndpointProfiles(entries.toList() + active, active.id) }
        assertTrue(permits(profile))
        assertFalse(permits())
        assertFalse(permits(profile.copy(apiKey = "")))
        assertFalse(permits(profile.copy(endpoint = "$route/other")))
        assertFalse(permits(profile.copy(authMode = SpeechAuthMode.NONE)))
        assertFalse(permits(profile.copy(privateCa = null)))
    }

    @Test fun `a queued system trust capture cannot bypass a newly selected CA`() = runTest {
        val f = Fixture(this)
        val route = "https://localhost:8000/v1"
        val profile = queueTestProfile("key", "local", route).copy(
            privateCa = PrivateCa("https://localhost:8000", "a".repeat(64)))
        f.profiles = EndpointProfiles(listOf(profile), profile.id)
        f.queue.enqueue(f.item("changed", route))
        runCurrent()
        assertTrue(f.requested.isEmpty())
        assertEquals(ParkedRecording.State.NEEDS_ATTENTION, f.store.recordings.value.single().state)
    }

    @Test fun `a queued capture cannot reuse a private CA after its profile revokes trust`() = runTest {
        val f = Fixture(this)
        val route = "https://localhost:8000/v1"
        val profile = queueTestProfile("key", "local", route)
        f.profiles = EndpointProfiles(listOf(profile), profile.id)
        val item = f.item("revoked", route)
        f.queue.enqueue(item.copy(transcriptionConfig = item.transcriptionConfig.copy(
            privateCa = PrivateCa("https://localhost:8000", "a".repeat(64))
        )))
        runCurrent()
        assertTrue(f.requested.isEmpty())
        assertEquals(ParkedRecording.State.NEEDS_ATTENTION, f.store.recordings.value.single().state)
    }
}
