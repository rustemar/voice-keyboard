package com.tyraen.voicekeyboard.feature.ime

import com.tyraen.voicekeyboard.core.config.EndpointProfile
import com.tyraen.voicekeyboard.core.config.SpeechAuthMode
import com.tyraen.voicekeyboard.core.config.EndpointProfiles
import com.tyraen.voicekeyboard.core.config.PostProcessingPreferences
import com.tyraen.voicekeyboard.feature.transcription.OnDeviceSpeech
import com.tyraen.voicekeyboard.feature.transcription.OnDeviceSpeech.Language
import com.tyraen.voicekeyboard.feature.transcription.OnDeviceSpeech.Segment
import com.tyraen.voicekeyboard.feature.transcription.TranscriptionConfig
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class ParkedRecordingTest {
    @get:Rule val temporary = TemporaryFolder()

    private fun sampleItem(withPp: Boolean): ProcessingQueue.QueueItem {
        val pp = if (withPp) PostProcessingPreferences(
            enabled = true,
            provider = PostProcessingPreferences.PROVIDER_CLAUDE,
            apiKey = "SECRET_PP_KEY",
            endpoint = "https://api.anthropic.com/v1/messages",
            model = "claude-sonnet-4-6",
            temperature = 0.4f,
            promptFix = "fix prompt",
            promptShorten = "shorten prompt",
            promptEmoji = "emoji prompt",
            promptSuffix = "suffix",
            translateLang = "de",
            translateModel = "claude-opus",
            terminalVisible = true
        ) else null
        return ProcessingQueue.QueueItem(
            audioFile = File("/cache/recording_3.ogg"),
            transcriptionConfig = TranscriptionConfig(
                apiKey = "SECRET_WHISPER_KEY",
                endpoint = "https://api.groq.com/openai/v1/audio/transcriptions",
                model = "whisper-large-v3",
                language = "ru",
                prompt = "контекст, словарь",
                vocabulary = "Рамиль\nкогорта",
                recordingDurationMs = 147252L
            ),
            addTrailingSpace = true,
            singleWordStripPunctuation = true,
            vocabulary = "Рамиль\nкогорта",
            ppPreferences = pp,
            ppFix = withPp,
            ppShorten = false,
            ppEmoji = withPp,
            ppRhyme = false,
            ppTranslate = withPp,
            ppTerminal = false
        )
    }

    @Test fun `json round-trip preserves all non-secret fields`() {
        val original = ParkedRecording.fromQueueItem(
            sampleItem(withPp = true),
            id = "parked_123_0",
            audioPath = "/files/parked/parked_123_0.ogg",
            state = ParkedRecording.State.WAITING_NETWORK,
            attemptCount = 2
        )
        val restored = ParkedRecording.fromJson(original.toJson())
        assertEquals(original, restored)
    }

    @Test fun `a damaged optional language list keeps the exact local recording and pair`() {
        val en = Language("tinyasr", "en")
        val ar = Language("tinyasr-ar", "ar")
        val item = ParkedRecording.fromQueueItem(sampleItem(false), "id", "/files/voice.wav",
            ParkedRecording.State.NEEDS_ATTENTION, 1)
        for (pair in listOf(en, ar)) {
            val saved = item.copy(endpoint = OnDeviceSpeech.ENDPOINT, model = pair.model, language = pair.language)
            val json = JSONObject(saved.copy(candidates = listOf(en, ar), languageResolved = pair == ar).toJson())
            json.getJSONArray("candidates").getJSONObject(1).remove("model")
            assertEquals(saved, ParkedRecording.fromJson(json.toString()))
        }
    }

    @Test fun mixedSidecarAcceptsOnlyContiguousRunsOfTheRecordedChoices() {
        val en = Language("tinyasr", "en")
        val ar = Language("tinyasr-ar", "ar")
        val config = TranscriptionConfig("", OnDeviceSpeech.ENDPOINT, ar.model, ar.language, "",
            candidates = listOf(en, ar), languageResolved = true)
        val item = sampleItem(false).copy(transcriptionConfig = config)
        val base = ParkedRecording.fromQueueItem(item, "id", "/files/voice.wav",
            ParkedRecording.State.NEEDS_ATTENTION, 1)
        val runs = List(OnDeviceSpeech.MAX_SEGMENTS) { Segment(it + 1, if (it % 2 == 0) ar else en) }
        val full = base.copy(segments = runs)
        val restored = checkNotNull(ParkedRecording.fromJson(full.toJson()))
        assertEquals(full, restored)
        assertEquals(runs, restored.toQueueItem("", "").transcriptionConfig.segments)
        assertFalse(JSONObject(base.toJson()).has("segments"))
        for (invalid in listOf(
            runs + Segment(65, ar),
            listOf(Segment(1, en), Segment(2, ar)),
            listOf(Segment(0, ar), Segment(2, en)),
            listOf(Segment(2, ar), Segment(2, en)),
            listOf(Segment(2, ar), Segment(1, en)),
            listOf(Segment(1, ar), Segment(2, ar)),
            listOf(Segment(1, ar), Segment(2, Language("tinyasr-en-fa", "en")))
        )) {
            assertEquals(base, ParkedRecording.fromJson(base.copy(segments = invalid).toJson()))
        }
        val json = JSONObject(full.toJson())
        json.getJSONArray("segments").getJSONObject(1).put("endSample", "2")
        assertEquals(base, ParkedRecording.fromJson(json.toString()))
        json.put("languageResolved", false)
        assertTrue(ParkedRecording.fromJson(json.toString())!!.segments.isEmpty())
    }

    @Test fun `a retry after restart uses the original quiet recording evidence`() = runTest {
        val directory = temporary.newFolder()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = ParkedRecordingStore(directory, dispatcher)
        val item = sampleItem(withPp = false)
        val audio = temporary.newFile("quiet.wav")
        val quiet = item.copy(
            audioFile = audio,
            transcriptionConfig = item.transcriptionConfig.copy(quietRecording = true)
        )
        store.park(quiet, audio, ParkedRecording.State.WAITING_NETWORK, 1)

        val restarted = ParkedRecordingStore(directory, dispatcher)
        val retry = restarted.claimWaiting().single().toQueueItem("KEY", "")
        assertTrue(retry.transcriptionConfig.quietRecording)
    }

    @Test fun `missing or malformed quiet recording evidence keeps the retry unclassified`() {
        val record = ParkedRecording.fromQueueItem(sampleItem(false), "record", "/files/record.ogg",
            ParkedRecording.State.WAITING_NETWORK, 1)
        val json = org.json.JSONObject(record.toJson())
        json.remove("quietRecording")
        fun retryIsQuiet() = ParkedRecording.fromJson(json.toString())!!
            .toQueueItem("KEY", "").transcriptionConfig.quietRecording
        assertFalse(retryIsQuiet())
        for (invalid in listOf("true", 1, org.json.JSONObject.NULL)) {
            json.put("quietRecording", invalid)
            assertFalse(retryIsQuiet())
        }
    }

    @Test fun `secrets are never written to disk`() {
        val json = ParkedRecording.fromQueueItem(
            sampleItem(withPp = true),
            id = "parked_1_0",
            audioPath = "/files/parked/parked_1_0.ogg",
            state = ParkedRecording.State.WAITING_NETWORK,
            attemptCount = 0
        ).toJson()
        assertFalse("Whisper key leaked", json.contains("SECRET_WHISPER_KEY"))
        assertFalse("Post-processing key leaked", json.contains("SECRET_PP_KEY"))
    }

    @Test fun `toQueueItem re-injects keys read from preferences`() {
        val rec = ParkedRecording.fromQueueItem(
            sampleItem(withPp = true),
            id = "parked_1_0",
            audioPath = "/files/parked/parked_1_0.ogg",
            state = ParkedRecording.State.WAITING_NETWORK,
            attemptCount = 0
        )
        val rebuilt = rec.toQueueItem(apiKey = "NEW_WHISPER", ppApiKey = "NEW_PP")
        assertEquals("NEW_WHISPER", rebuilt.transcriptionConfig.apiKey)
        assertEquals("NEW_PP", rebuilt.ppPreferences?.apiKey)
        // Non-secret snapshot survives unchanged.
        assertEquals("whisper-large-v3", rebuilt.transcriptionConfig.model)
        assertEquals(147252L, rebuilt.transcriptionConfig.recordingDurationMs)
        assertEquals("de", rebuilt.ppPreferences?.translateLang)
        assertTrue(rebuilt.ppEmoji)
        assertTrue(rebuilt.ppTranslate)
        assertFalse(rebuilt.ppShorten)
        assertEquals("parked_1_0", rebuilt.parkedId)
    }

    @Test fun `recording without post-processing round-trips with null pp`() {
        val rec = ParkedRecording.fromQueueItem(
            sampleItem(withPp = false),
            id = "parked_2_0",
            audioPath = "/files/parked/parked_2_0.ogg",
            state = ParkedRecording.State.NEEDS_ATTENTION,
            attemptCount = 5
        )
        val restored = ParkedRecording.fromJson(rec.toJson())!!
        assertNull(restored.pp)
        assertEquals(ParkedRecording.State.NEEDS_ATTENTION, restored.state)
        assertEquals(5, restored.attemptCount)
        val rebuilt = restored.toQueueItem(apiKey = "K", ppApiKey = "")
        assertNull(rebuilt.ppPreferences)
    }

    @Test fun `legacy sidecar uses only the migrated profile at its full original URL`() {
        val record = ParkedRecording.fromQueueItem(sampleItem(false), "record", "/files/record.ogg",
            ParkedRecording.State.WAITING_NETWORK, 1)
        val json = org.json.JSONObject(record.toJson()).apply {
            remove("endpointProfileId")
            remove("authMode")
        }
        val legacy = ParkedRecording.fromJson(json.toString())!!
        val original = queueTestProfile("rotated", endpoint = record.endpoint)
        val other = queueTestProfile("another-account", "other", record.endpoint)
        val profiles = EndpointProfiles(listOf(original, other), other.id)
        assertEquals(EndpointProfile.DEFAULT_ID, legacy.endpointProfileId)
        assertEquals(SpeechAuthMode.API_KEY, legacy.authMode)
        assertNull(legacy.speechKeyFrom(profiles.withProfile(original.copy(authMode = SpeechAuthMode.NONE))))
        assertEquals(original.apiKey, legacy.speechKeyFrom(profiles))
        assertNull(legacy.speechKeyFrom(profiles.copy(profiles = listOf(other))))
        val moved = original.copy(endpoint = record.endpoint.replace("openai/v1", "proxy/v1"))
        assertNull(legacy.speechKeyFrom(profiles.copy(profiles = listOf(moved, other))))
    }

    @Test fun `retry accepts a rotated text key only for the same provider and resolved URL`() {
        val item = sampleItem(withPp = true)
        val record = ParkedRecording.fromQueueItem(item, "record", "/files/record.ogg",
            ParkedRecording.State.WAITING_NETWORK, 1)
        val live = item.ppPreferences!!.copy(apiKey = "rotated")
        assertEquals("", record.postProcessingKeyFrom(live.copy(enabled = false)))
        assertEquals("rotated", record.postProcessingKeyFrom(live.copy(endpoint = "")))
        assertEquals("rotated", record.postProcessingKeyFrom(live.copy(endpoint = "api.anthropic.com/v1")))
        assertEquals("", record.postProcessingKeyFrom(live.copy(provider = PostProcessingPreferences.PROVIDER_OPENAI)))
        assertEquals("", record.postProcessingKeyFrom(live.copy(endpoint = live.endpoint + "/other")))
        assertEquals("", record.postProcessingKeyFrom(live.copy(endpoint = live.endpoint + "?tenant=other")))
        assertEquals("", record.copy(pp = null).postProcessingKeyFrom(live))
        val malformed = live.copy(endpoint = "https://[malformed")
        val invalidRecord = record.copy(pp = record.pp!!.copy(endpoint = malformed.endpoint))
        assertEquals("", invalidRecord.postProcessingKeyFrom(malformed))
    }

    @Test fun `unknown or missing retry state keeps audio for manual review after restart`() = runTest {
        val dir = temporary.newFolder()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val first = ParkedRecordingStore(dir, dispatcher)
        for ((index, state) in listOf("UNKNOWN", "", null, JSONObject.NULL, 1).withIndex()) {
            val audio = temporary.newFile("recording-$index.ogg").apply { writeText("Audio $index") }
            val item = sampleItem(false).copy(audioFile = audio)
            val rec = first.park(item, audio, ParkedRecording.State.NEEDS_ATTENTION, 1)!!
            val json = JSONObject(rec.toJson())
            if (state == null) json.remove("state") else json.put("state", state)
            File(dir, "${rec.id}.json").writeText(json.toString())
        }
        val restored = ParkedRecordingStore(dir, dispatcher)
        restored.ensureLoaded()
        assertEquals(5, restored.count.value)
        assertTrue(restored.claimWaiting().isEmpty())
        for (rec in restored.recordings.value) {
            assertEquals(ParkedRecording.State.NEEDS_ATTENTION, rec.state)
            assertTrue(File(rec.audioPath).isFile)
        }
        restored.promoteNeedsAttentionToWaiting()
        assertEquals(5, restored.claimWaiting().size)
    }

    @Test fun `malformed json returns null instead of throwing`() {
        assertNull(ParkedRecording.fromJson("not json"))
        assertNull(ParkedRecording.fromJson("{}"))
    }

    @Test fun `parked recordings cannot persist or reuse the live context session`() {
        val original = sampleItem(withPp = true).let {
            it.copy(ppPreferences = it.ppPreferences!!.copy(contextEnabled = true), contextToken = 123L)
        }
        val json = ParkedRecording.fromQueueItem(
            original, "context_case", "/files/parked/context.ogg",
            ParkedRecording.State.WAITING_NETWORK, 0
        ).toJson()
        assertFalse(json.contains("contextToken"))
        assertFalse(json.contains("contextEnabled"))
        val restored = ParkedRecording.fromJson(json)!!.toQueueItem("STT", "PP")
        assertNull(restored.contextToken)
        assertFalse(restored.ppPreferences!!.contextEnabled)
    }
    @Test fun `capture identity and creation order survive parking and restored retries`() {
        val item = sampleItem(withPp = false).copy(workId = "capture-original", createdAt = 123456L)
        val rec = ParkedRecording.fromQueueItem(item, "parked_999999_0", "/files/c.ogg", ParkedRecording.State.WAITING_NETWORK, 5)
        val restored = ParkedRecording.fromJson(rec.toJson())!!.toQueueItem("NEW", "")
        assertEquals("capture-original", restored.workId)
        assertEquals(123456L, restored.createdAt)
    }

    @Test fun `legacy sidecars preserve parked timestamp instead of becoming newly created work`() {
        val rec = ParkedRecording.fromQueueItem(sampleItem(false), "parked_987654_0", "/files/c.ogg", ParkedRecording.State.WAITING_NETWORK, 0)
        val legacy = org.json.JSONObject(rec.toJson()).apply { remove("workId"); remove("createdAt") }
        val restored = ParkedRecording.fromJson(legacy.toString())!!
        assertEquals("parked_987654_0", restored.workId)
        assertEquals(987654L, restored.createdAt)
        assertEquals(987654L, restored.toQueueItem("KEY", "").createdAt)
    }

    @Test fun `a failed state write retains the old metadata and claim until a successful retry`() = runTest {
        val directory = temporary.newFolder()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = ParkedRecordingStore(directory, dispatcher)
        val item = sampleItem(false).copy(audioFile = temporary.newFile("speech.ogg").apply { writeText("audio") })
        val record = store.park(item, item.audioFile, ParkedRecording.State.WAITING_NETWORK, 1)!!
        assertEquals(listOf(record), store.claimWaiting())
        val tempFile = File(directory, "${record.id}.json.tmp")
        tempFile.mkdir()
        File(tempFile, "obstruction").createNewFile()
        assertTrue(runCatching { store.update(record.id, ParkedRecording.State.NEEDS_ATTENTION) }
            .exceptionOrNull() is IOException)
        assertEquals(listOf(record), store.recordings.value)
        assertTrue(store.claimWaiting().isEmpty())
        val sidecar = File(directory, "${record.id}.json")
        assertEquals(record, ParkedRecording.fromJson(sidecar.readText()))

        assertTrue(tempFile.deleteRecursively())
        store.update(record.id, ParkedRecording.State.NEEDS_ATTENTION)
        val restored = ParkedRecordingStore(directory, dispatcher)
        restored.ensureLoaded()
        assertEquals(ParkedRecording.State.NEEDS_ATTENTION, restored.recordings.value.single().state)
        assertEquals(2, restored.recordings.value.single().attemptCount)
        assertTrue(restored.claimWaiting().isEmpty())
    }

    @Test fun `failed audio cleanup retains the sidecar and other recordings continue independently`() = runTest {
        val directory = temporary.newFolder()
        val store = ParkedRecordingStore(directory, StandardTestDispatcher(testScheduler))
        suspend fun record(name: String): ParkedRecording {
            val item = sampleItem(false).copy(audioFile = temporary.newFile(name).apply { writeText(name) })
            return store.park(item, item.audioFile, ParkedRecording.State.WAITING_NETWORK, 1)!!
        }
        val first = record("first.ogg")
        val second = record("second.ogg")
        val audio = File(first.audioPath)
        val sidecar = File(directory, "${first.id}.json")
        assertTrue(audio.delete())
        assertTrue(audio.mkdir())
        val obstruction = File(audio, "obstruction").apply { createNewFile() }
        assertEquals(listOf(first, second), store.claimWaiting())
        assertTrue(runCatching { store.markDone(first.id) }.exceptionOrNull() is IOException)
        assertTrue(sidecar.exists())
        assertEquals(listOf(first, second), store.recordings.value)
        assertTrue(store.claimWaiting().isEmpty())
        store.markDone(second.id)
        assertEquals(listOf(first), store.recordings.value)
        assertTrue(obstruction.delete())
        store.markDone(first.id)
        assertTrue(store.recordings.value.isEmpty())
        assertFalse(sidecar.exists())
        assertFalse(audio.exists())
    }

    @Test fun `cancel retries failed writes and deletion without replaying audio after restart`() = runTest {
        val directory = temporary.newFolder()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = ParkedRecordingStore(directory, dispatcher)
        val item = sampleItem(false).copy(audioFile = temporary.newFile("cancel.ogg"))
        val rec = store.park(item, item.audioFile, ParkedRecording.State.WAITING_NETWORK, 1)!!
        val audio = File(rec.audioPath)
        val sidecar = File(directory, "${rec.id}.json")
        val tempFile = File(directory, "${rec.id}.json.tmp")
        val marker = File(directory, "${rec.id}.json.cancelled")
        assertTrue(audio.delete())
        for (blocked in listOf(audio, tempFile, marker)) {
            assertTrue(blocked.mkdir())
            File(blocked, "obstruction").createNewFile()
        }

        assertTrue(runCatching { store.cancel(rec.workId) }.exceptionOrNull() is IOException)
        assertTrue(sidecar.exists())
        assertEquals(0, store.count.value)
        assertTrue(store.claimWaiting().isEmpty())
        store.update(rec.id, ParkedRecording.State.WAITING_NETWORK)
        assertTrue(store.recordings.value.isEmpty())

        // The metadata rename becomes possible while JSON writes and audio deletion still fail.
        assertTrue(marker.deleteRecursively())
        assertTrue(runCatching { store.cancel(rec.workId) }.exceptionOrNull() is IOException)
        assertFalse(sidecar.exists())
        assertTrue(marker.isFile)
        val restarted = ParkedRecordingStore(directory, dispatcher)
        restarted.ensureLoaded()
        assertTrue(restarted.recordings.value.isEmpty())
        assertTrue(restarted.claimWaiting().isEmpty())
        assertTrue(tempFile.deleteRecursively())
        assertTrue(File(audio, "obstruction").delete())
        restarted.ensureLoaded()
        assertFalse(marker.exists())
        assertFalse(audio.exists())
    }

}
