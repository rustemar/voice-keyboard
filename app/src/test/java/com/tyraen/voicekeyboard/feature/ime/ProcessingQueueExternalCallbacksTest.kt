package com.tyraen.voicekeyboard.feature.ime

import android.app.Activity
import com.tyraen.voicekeyboard.core.config.PostProcessingPreferences
import com.tyraen.voicekeyboard.feature.transcription.OnDeviceSpeech
import com.tyraen.voicekeyboard.feature.transcription.SpeechToTextClient
import com.tyraen.voicekeyboard.feature.transcription.TranscriptionConfig
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class ProcessingQueueExternalCallbacksTest {
    @get:Rule val temporary = TemporaryFolder()

    private class LocalDevice(
        var transcribe: suspend (String) -> Result<String> = { Result.success(it) }
    ) : OnDeviceSpeech {
        override val settingsActivity: Class<out Activity> get() = Activity::class.java
        override var localEnabled = true
        override val localModelTitle: String? = "tinyasr"
        override fun selectedRoute() = OnDeviceSpeech.Route("tinyasr", "en")
        override suspend fun transcribe(audioFile: File, config: TranscriptionConfig): Result<String> =
            transcribe(audioFile.readText())
        override suspend fun validateCredentials(config: TranscriptionConfig, cacheDir: File) =
            Result.success("OK")
    }

    private inner class Fixture(val test: TestScope) {
        val dir = temporary.newFolder()
        val device = LocalDevice()
        val store = ParkedRecordingStore(File(dir, "parked"), StandardTestDispatcher(test.testScheduler))
        val delivered = ArrayList<String>()
        val localEmpty = ArrayList<String>()
        val failed = ArrayList<String>()
        val queue = ProcessingQueue(
            object : SpeechToTextClient {
                override suspend fun transcribe(audioFile: File, config: TranscriptionConfig): Result<String> =
                    error("Server transcription is not expected")
                override suspend fun validateCredentials(config: TranscriptionConfig, cacheDir: File) =
                    Result.success("OK")
            },
            { _, _, _ -> error("Post-processing is not expected") },
            store, { true }, { queueTestProfiles("synthetic-key") }, { PostProcessingPreferences() },
            { delivered += it.text }, test.backgroundScope, { 0L },
            onDeviceSpeech = device
        )
        val listener = object : ProcessingQueue.Listener {
            override fun onTextReady(text: String, addTrailingSpace: Boolean, editorSessionToken: Long): Boolean {
                delivered += text
                return true
            }
            override fun onQueueCountChanged(count: Int) {}
            override fun onProcessingPhaseChanged(phase: ProcessingQueue.ProcessingPhase) {}
            override fun onLocalDictationEmpty(workId: String) { localEmpty += workId }
            override fun onDictationFailed(workId: String) { failed += workId }
            override fun onFailedCountChanged(count: Int) {}
            override fun onError(message: String) {}
        }

        init { queue.bindListener(listener) }

        fun item(name: String, order: Long) = ProcessingQueue.QueueItem(
            audioFile = File(dir, "$name.ogg").apply { writeText(name) },
            transcriptionConfig = TranscriptionConfig("", OnDeviceSpeech.ENDPOINT, "tinyasr", "en", ""),
            addTrailingSpace = false, singleWordStripPunctuation = false, vocabulary = "",
            ppPreferences = null, ppFix = false, ppShorten = false, ppEmoji = false,
            ppRhyme = false, ppTranslate = false, ppTerminal = false,
            editorSessionToken = 1L, workId = name, createdAt = order
        )
    }

    @Test fun `empty local transcript reports the exact work id before the generic empty callback`() = runTest {
        val f = Fixture(this)
        val empty = ArrayList<String>()
        f.queue.bindListener(object : ProcessingQueue.Listener by f.listener {
            override fun onEmptyLocalDictation(editorSessionToken: Long) { empty += f.localEmpty.lastOrNull() ?: "none" }
        })
        f.device.transcribe = { Result.success("   ") }
        f.queue.enqueue(f.item("empty", 1)); runCurrent()
        assertEquals(listOf("empty"), f.localEmpty)
        assertEquals(listOf("empty"), empty)
        assertEquals(1, f.localEmpty.size)
        assertTrue(f.delivered.isEmpty())
    }

    @Test fun `failed local transcription reports its work id and stays parked until cancelled`() = runTest {
        val f = Fixture(this)
        f.device.transcribe = { Result.failure(IOException("boom")) }
        f.queue.enqueue(f.item("broken", 1)); runCurrent()
        assertEquals(listOf("broken"), f.failed)
        assertEquals(listOf("broken"), f.store.recordings.value.map { it.workId })
        assertTrue(f.queue.hasWork("broken"))
        assertTrue(f.queue.cancelWork("broken"))
        runCurrent()
        assertFalse(f.queue.hasWork("broken"))
        assertTrue(f.store.recordings.value.isEmpty())
        assertFalse(f.queue.cancelWork("broken"))
        assertFalse(f.queue.cancelWork("never-existed"))
    }

    @Test fun `cancelWork cancels only the requested recording and releases its reservation`() = runTest {
        val f = Fixture(this)
        val gate = CompletableDeferred<Unit>()
        f.device.transcribe = { name ->
            if (name == "B") gate.await()
            Result.success(name)
        }
        val a = f.item("A", 1); val b = f.item("B", 2); val c = f.item("C", 3)
        f.queue.enqueue(a); f.queue.enqueue(b); f.queue.enqueue(c)
        runCurrent()
        assertTrue(f.queue.hasWork("B"))
        assertTrue(f.queue.cancelWork("B"))
        assertFalse(f.queue.cancelWork("B"))
        gate.complete(Unit); runCurrent()
        assertEquals(listOf("A", "C"), f.delivered)
        assertFalse(b.audioFile.exists())
        assertFalse(f.queue.hasWork("B"))
        assertFalse(f.queue.hasWork("A"))
        assertFalse(f.queue.hasWork("C"))
        // Delivered or unknown work cannot be cancelled after the fact.
        assertFalse(f.queue.cancelWork("A"))
        assertFalse(f.queue.cancelWork("missing"))
    }

    @Test fun `cancelling a bare reservation invokes its capture cancel callback once`() = runTest {
        val f = Fixture(this)
        var aborted = 0
        val reserved = f.queue.reserveDictation { aborted++ }
        assertTrue(f.queue.hasWork(reserved.workId))
        assertTrue(f.queue.cancelWork(reserved.workId))
        assertEquals(1, aborted)
        assertFalse(f.queue.hasWork(reserved.workId))
        assertFalse(f.queue.cancelWork(reserved.workId))
        assertEquals(1, aborted)
    }
}
