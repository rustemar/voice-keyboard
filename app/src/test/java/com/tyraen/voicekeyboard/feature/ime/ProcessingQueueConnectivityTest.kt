package com.tyraen.voicekeyboard.feature.ime

import com.tyraen.voicekeyboard.core.config.EndpointProfile
import com.tyraen.voicekeyboard.core.config.SpeechAuthMode
import com.tyraen.voicekeyboard.core.config.EndpointProfiles
import com.tyraen.voicekeyboard.core.config.PostProcessingPreferences
import com.tyraen.voicekeyboard.core.network.EndpointConnectivityPolicy
import com.tyraen.voicekeyboard.core.network.PrivateCa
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

    private inner class Fixture(val test: TestScope, val dir: File = temporary.newFolder()) {
        val store = ParkedRecordingStore(File(dir, "parked"), StandardTestDispatcher(test.testScheduler))
        var internet = false
        var link = true
        var resolve: suspend (String) -> List<InetAddress> = { emptyList() }
        val policy = EndpointConnectivityPolicy({ internet }, { link }) { resolve(it) }
        val requested = ArrayList<Pair<String, String>>()
        val configs = ArrayList<TranscriptionConfig>()
        val saved = ArrayList<String>()
        var profiles = EndpointProfiles(listOf(
            queueTestProfile("cloud-key", "cloud", "https://api.groq.com/openai/v1"),
            queueTestProfile("local-key", "local", "http://192.168.1.5:8000/v1"),
            queueTestProfile("phone-key", "phone", "http://127.0.0.1:8000/v1")
        ), "cloud")
        val queue = ProcessingQueue(
            object : SpeechToTextClient {
                override suspend fun transcribe(audioFile: File, config: TranscriptionConfig): Result<String> {
                    val text = audioFile.readText()
                    requested += text to config.endpoint
                    configs += config
                    return Result.success(text)
                }
                override suspend fun validateCredentials(config: TranscriptionConfig, cacheDir: File) = Result.success("OK")
            },
            { _, _, _ -> error("Post-processing not enabled") },
            store, { internet }, { profiles }, { PostProcessingPreferences() },
            { saved += it.text }, test.backgroundScope, { 0L },
            canAccessEndpoint = policy::canAccessEndpoint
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
