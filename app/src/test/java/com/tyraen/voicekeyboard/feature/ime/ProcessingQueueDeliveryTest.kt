package com.tyraen.voicekeyboard.feature.ime

import com.tyraen.voicekeyboard.core.config.PostProcessingPreferences
import com.tyraen.voicekeyboard.feature.transcription.SpeechToTextClient
import com.tyraen.voicekeyboard.feature.transcription.TranscriptionConfig
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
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
import java.io.IOException

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class ProcessingQueueDeliveryTest {
    @get:Rule val temporary = TemporaryFolder()

    private inner class Fixture(val test: TestScope, val dir: File = temporary.newFolder()) {
        val scope = CoroutineScope(test.backgroundScope.coroutineContext +
            SupervisorJob(test.backgroundScope.coroutineContext[Job]))
        val dispatcher = StandardTestDispatcher(test.testScheduler)
        val store = ParkedRecordingStore(File(dir, "parked"), dispatcher)
        val saved = PendingTranscriptStore(File(dir, "saved"), dispatcher)
        var currentEditor = 1L
        var acceptsInsertion = true
        var online = true
        val inserted = ArrayList<String>()
        val requested = ArrayList<String>()
        var insertAttempts = 0
        var transcribe: suspend (String) -> Result<String> = { Result.success(it) }
        var beforeSave: suspend () -> Unit = {}
        var afterCheckpoint: () -> Unit = {}
        var afterInsertion: () -> Unit = {}
        var savedExists: suspend (String) -> Boolean = { saved.isCompleted(it) }
        val queue = ProcessingQueue(
            object : SpeechToTextClient {
                override suspend fun transcribe(audioFile: File, config: TranscriptionConfig): Result<String> {
                    val text = audioFile.readText()
                    requested += text
                    return transcribe(text)
                }

                override suspend fun validateCredentials(
                    config: TranscriptionConfig, cacheDir: File
                ) = Result.success("OK")
            },
            { _, _, _ -> error("Post-processing is not enabled") },
            store, { online }, { queueTestProfiles("synthetic-key") }, { PostProcessingPreferences() },
            { transcript ->
                beforeSave()
                saved.save(transcript)
            },
            scope, { 0L }, { savedExists(it) }, { saved.acknowledgeAudioCleanup(it) },
            checkpointEditorDelivery = { saved.checkpointEditorDelivery(it); afterCheckpoint() },
            discardEditorCheckpoint = saved::discardEditorCheckpoint
        )
        val listener = object : ProcessingQueue.Listener {
            override fun onTextReady(text: String, addTrailingSpace: Boolean, editorSessionToken: Long): Boolean {
                insertAttempts++
                if (editorSessionToken != currentEditor || !acceptsInsertion) return false
                inserted += text
                afterInsertion()
                return true
            }

            override fun onQueueCountChanged(count: Int) {}
            override fun onProcessingPhaseChanged(phase: ProcessingQueue.ProcessingPhase) {}
            override fun onFailedCountChanged(count: Int) {}
            override fun onError(message: String) {}
        }

        init { queue.bindListener(listener) }

        fun item(name: String, order: Long = 1L) = ProcessingQueue.QueueItem(
            audioFile = File(dir, "$name.ogg").apply { writeText(name) },
            transcriptionConfig = TranscriptionConfig("synthetic-key", "https://test.invalid", "test", "en", ""),
            addTrailingSpace = true, singleWordStripPunctuation = false, vocabulary = "",
            ppPreferences = null, ppFix = false, ppShorten = false, ppEmoji = false,
            ppRhyme = false, ppTranslate = false, ppTerminal = false,
            editorSessionToken = currentEditor, workId = name, createdAt = order
        )
    }

    @Test fun `a result accepted by its original editor does not create a saved duplicate`() = runTest {
        val f = Fixture(this)
        val item = f.item("first")
        f.queue.enqueue(item); runCurrent()
        assertEquals(listOf("first"), f.inserted)
        assertTrue(f.saved.transcripts.value.isEmpty())
        assertTrue(File(f.dir, "saved").listFiles()!!.isEmpty())
        assertFalse(item.audioFile.exists())
        assertFalse(f.queue.hasCancellableWork)
    }

    @Test fun `late ordinary dictation cannot replace a new selection even if the cursor returns`() = runTest {
        val f = Fixture(this)
        val cursor = DictationPosition().apply { reset(2, 2) }
        val waiting = CompletableDeferred<Unit>()
        f.transcribe = { waiting.await(); Result.success(it) }
        val policy = AutoSendPolicy()
        val item = f.item("ordinary").copy(
            anchor = cursor.capture(DictationTarget.EDITOR, requireSelection = false),
            autoSendRequest = policy.prepare(true)
        )
        f.queue.enqueue(item)
        runCurrent()
        assertTrue(f.queue.hasCancellableWork)
        cursor.selection(2, 2, 2, 5)
        cursor.selection(2, 5, 2, 2)
        waiting.complete(Unit)
        runCurrent()
        assertEquals(0, f.insertAttempts)
        assertFalse(policy.isCurrent(item.autoSendRequest))
        assertEquals("ordinary", f.saved.transcripts.value.single().text)
        assertFalse(f.queue.hasCancellableWork)
        f.queue.enqueue(f.item("fresh").copy(anchor = cursor.capture(DictationTarget.EDITOR)))
        runCurrent()
        assertEquals(listOf("fresh"), f.inserted)
    }

    @Test fun `selection changes during a checkpoint save once without calling either editor`() = runTest {
        for (target in listOf(DictationTarget.EDITOR, DictationTarget.TERMINAL_DIRECT)) {
            val f = Fixture(this)
            val cursor = DictationPosition().apply { reset(2, 2) }
            val policy = AutoSendPolicy()
            val item = f.item("delayed").copy(anchor = cursor.capture(target), autoSendRequest = policy.prepare(true))
            var terminalAttempts = 0
            var lost = 0
            f.queue.bindListener(object : ProcessingQueue.Listener by f.listener {
                override fun dictationTarget(editorSessionToken: Long) = target
                override fun onTerminalTextReady(text: String, editorSessionToken: Long): Boolean {
                    terminalAttempts++
                    return true
                }
                override fun onPositionLost() { lost++ }
            })
            f.afterCheckpoint = { cursor.selection(2, 2, 2, 4) }
            f.queue.enqueue(item)
            runCurrent()
            assertEquals(0, f.insertAttempts)
            assertEquals(0, terminalAttempts)
            assertEquals(1, lost)
            assertFalse(policy.isCurrent(item.autoSendRequest))
            val restarted = PendingTranscriptStore(File(f.dir, "saved"), f.dispatcher)
            restarted.ensureLoaded()
            val result = restarted.transcripts.value.single()
            assertEquals("delayed", result.text)
            assertEquals(target != DictationTarget.EDITOR, result.terminal)
            assertFalse(item.audioFile.exists())
        }
    }

    @Test fun `a guarded command remains a command after losing its original terminal`() = runTest {
        val f = Fixture(this)
        val cursor = DictationPosition().apply { reset(0, 0) }
        val item = f.item("command").copy(anchor = cursor.capture(DictationTarget.TERMINAL_DIRECT))
        cursor.reset(0, 0)
        f.queue.enqueue(item)
        runCurrent()
        assertEquals(0, f.insertAttempts)
        assertTrue(f.saved.transcripts.value.single().terminal)
    }

    @Test fun `terminal review survives a restart without restoring an editor or requesting command processing`() = runTest {
        for (target in DictationTarget.values()) {
            val original = Fixture(this)
            original.online = false
            val cursor = DictationPosition().apply { reset(0, 0) }
            val item = original.item("delayed").copy(anchor = cursor.capture(target))
            original.queue.enqueue(item)
            runCurrent()
            val parked = original.store.recordings.value.single()
            val json = File(original.dir, "parked/${parked.id}.json").readText()
            // Ordinary and legacy recordings omit the optional field.
            val terminal = target != DictationTarget.EDITOR
            assertEquals(terminal, json.contains("\"terminalCapture\""))
            val replay = ParkedRecording.fromJson(json)!!.toQueueItem("synthetic-key", "")
            assertEquals(terminal, replay.terminalCapture)
            assertFalse(replay.ppTerminal)
            assertNull(replay.editorSessionToken)
            assertNull(replay.anchor)
            original.scope.cancel()
            runCurrent()

            val restored = Fixture(this, original.dir)
            restored.transcribe = { Result.success("one\ntwo") }
            restored.queue.bootstrap()
            runCurrent()
            assertEquals(0, restored.insertAttempts)
            val result = restored.saved.transcripts.value.single()
            assertEquals("one\ntwo", result.text)
            assertEquals(terminal, result.terminal)
            assertEquals(!terminal, result.canInsertInto(terminalTarget = false))
        }
    }

    @Test fun `a same-process retry cannot bypass a cursor move in the original editor`() = runTest {
        val f = Fixture(this)
        val cursor = DictationPosition().apply { reset(0, 0) }
        f.online = false
        f.queue.enqueue(f.item("delayed").copy(anchor = cursor.capture(DictationTarget.EDITOR)))
        runCurrent()
        assertEquals(1, f.store.count.value)
        cursor.selection(0, 0, 1, 1)
        f.online = true
        f.queue.retryFailed()
        runCurrent()
        assertEquals(0, f.insertAttempts)
        assertEquals("delayed", f.saved.transcripts.value.single().text)
    }

    @Test fun `direct terminal insertion clears its checkpoint only after acceptance`() = runTest {
        for (accepted in listOf(true, false)) {
            val f = Fixture(this)
            val attempts = mutableListOf<String>()
            val reviews = mutableListOf<String>()
            f.queue.bindListener(object : ProcessingQueue.Listener by f.listener {
                override fun dictationTarget(editorSessionToken: Long) = DictationTarget.TERMINAL_DIRECT
                override fun onTerminalTextReady(text: String, editorSessionToken: Long): Boolean {
                    assertTrue(f.saved.transcripts.value.isEmpty())
                    assertTrue(File(f.dir, "saved").listFiles()!!.any { it.extension == "json" })
                    attempts += text
                    return accepted
                }
                override fun onCommandSaved(id: String, editorSessionToken: Long) { reviews += id }
            })
            val cursor = DictationPosition().apply { reset(0, 0) }
            f.queue.enqueue(f.item("one-line").copy(anchor = cursor.capture(DictationTarget.TERMINAL_DIRECT)))
            runCurrent()
            assertEquals(listOf("one-line"), attempts)
            assertEquals(0, f.insertAttempts)
            val restarted = PendingTranscriptStore(File(f.dir, "saved"), f.dispatcher)
            restarted.ensureLoaded()
            if (accepted) {
                assertTrue(reviews.isEmpty())
                assertTrue(restarted.transcripts.value.isEmpty())
            } else {
                assertEquals(listOf("one-line"), reviews)
                val result = restarted.transcripts.value.single()
                assertEquals("one-line", result.text)
                assertTrue(result.terminal)
            }
        }
    }

    @Test fun `changing editor or restoring review during the checkpoint stops terminal insertion`() = runTest {
        for (changed in listOf(DictationTarget.EDITOR, DictationTarget.TERMINAL_REVIEW)) {
            val f = Fixture(this)
            var target = DictationTarget.TERMINAL_DIRECT
            f.afterCheckpoint = { target = changed }
            f.queue.bindListener(object : ProcessingQueue.Listener by f.listener {
                override fun dictationTarget(editorSessionToken: Long) = target
                override fun onTerminalTextReady(text: String, editorSessionToken: Long): Boolean {
                    fail("Must not commit after the target changes")
                    return false
                }
            })
            f.queue.enqueue(f.item("check-again"))
            runCurrent()
            assertEquals(0, f.insertAttempts)
            assertTrue(f.saved.transcripts.value.single().terminal)
        }
    }

    @Test fun `changing editor during command storage keeps the result private without opening a stale review`() = runTest {
        val f = Fixture(this)
        val reviews = mutableListOf<String>()
        fun editor(name: String) = object : ProcessingQueue.Listener by f.listener {
            override fun onCommandSaved(id: String, editorSessionToken: Long) { reviews += name }
        }
        f.queue.bindListener(editor("original"))
        f.beforeSave = { f.queue.bindListener(editor("replacement")) }
        val item = f.item("command").copy(ppTerminal = true)
        f.queue.enqueue(item)
        runCurrent()

        assertEquals(0, f.insertAttempts)
        assertTrue(reviews.isEmpty())
        val restarted = PendingTranscriptStore(File(f.dir, "saved"), f.dispatcher)
        restarted.ensureLoaded()
        val result = restarted.transcripts.value.single()
        assertTrue(result.terminal)
        assertEquals("command", result.text)
        assertFalse(item.audioFile.exists())
    }

    @Test fun `process loss at editor acknowledgement restores the finished text without recognition or insertion`() = runTest {
        val original = Fixture(this)
        original.afterInsertion = {
            assertTrue(original.saved.transcripts.value.isEmpty())
            assertTrue(File(original.dir, "saved").listFiles()!!.any { it.extension == "json" })
            assertTrue(File(original.dir, "parked").listFiles()!!.any { it.extension == "ogg" })
            original.scope.cancel()
        }
        original.queue.enqueue(original.item("acknowledged-by-editor"))
        runCurrent()
        assertEquals(listOf("acknowledged-by-editor"), original.inserted)

        val restored = Fixture(this, original.dir)
        restored.queue.bootstrap()
        runCurrent()
        assertTrue(restored.requested.isEmpty())
        assertEquals(0, restored.insertAttempts)
        assertEquals(listOf("acknowledged-by-editor"), restored.saved.transcripts.value.map { it.text })
        assertTrue(File(restored.dir, "parked").listFiles()!!.isEmpty())
    }

    @Test fun `a delayed result is saved when a different editor becomes active`() = runTest {
        val f = Fixture(this)
        val answer = CompletableDeferred<Unit>()
        f.transcribe = { answer.await(); Result.success(it) }
        val item = f.item("for-editor-A")
        f.queue.enqueue(item); runCurrent()
        f.currentEditor = 2L
        answer.complete(Unit); runCurrent()
        assertTrue(f.inserted.isEmpty())
        assertEquals("for-editor-A", f.saved.transcripts.value.single().text)
        assertTrue(f.saved.transcripts.value.single().addTrailingSpace)
        assertFalse(item.audioFile.exists())
    }

    @Test fun `several results completed without a keyboard survive independently after restart`() = runTest {
        val f = Fixture(this)
        val answer = CompletableDeferred<Unit>()
        f.transcribe = { answer.await(); Result.success(it) }
        val first = f.item("first", 1); val second = f.item("second", 2)
        f.queue.enqueue(first); f.queue.enqueue(second); runCurrent()
        f.queue.unbindListener(f.listener)
        answer.complete(Unit); runCurrent()
        assertTrue(f.inserted.isEmpty())
        assertEquals(listOf("first", "second"), f.saved.transcripts.value.map { it.text })
        val restarted = PendingTranscriptStore(File(f.dir, "saved"), f.dispatcher)
        restarted.ensureLoaded()
        assertEquals(listOf("first", "second"), restarted.transcripts.value.map { it.text })
        assertFalse(first.audioFile.exists()); assertFalse(second.audioFile.exists())
    }

    @Test fun `a rejected dictation appears first in Saved texts even after restart`() = runTest {
        val f = Fixture(this)
        val first = f.saved.save("first", "First saved text", false, 1)
        val second = f.saved.save("second", "Second saved text", false, 2)
        val text = "Third dictation ".repeat(10).take(159)
        f.transcribe = { Result.success(text) }
        f.acceptsInsertion = false
        val item = f.item("disconnected-editor", 3)
        f.queue.enqueue(item)
        runCurrent()

        assertEquals(1, f.insertAttempts)
        assertTrue(f.inserted.isEmpty())
        assertFalse(item.audioFile.exists())
        val newest = PendingTranscript(item.workId, text, item.addTrailingSpace, item.createdAt)
        val expected = listOf(newest, second, first)
        assertEquals(expected, f.saved.transcripts.value.inPanelOrder())

        val restarted = PendingTranscriptStore(File(f.dir, "saved"), f.dispatcher)
        restarted.ensureLoaded()
        assertEquals(expected, restarted.transcripts.value.inPanelOrder())
    }

    @Test fun `a restored recording without a runtime editor session cannot insert automatically`() = runTest {
        val f = Fixture(this)
        val fresh = f.item("restored")
        val parked = f.store.park(fresh, fresh.audioFile, ParkedRecording.State.WAITING_NETWORK, 1)!!
        val restored = parked.toQueueItem("synthetic-key", "")
        assertNull(restored.editorSessionToken)
        f.queue.enqueue(restored); runCurrent()
        assertEquals(0, f.insertAttempts)
        assertTrue(f.inserted.isEmpty())
        assertEquals("restored", f.saved.transcripts.value.single().text)
        assertFalse(File(parked.audioPath).exists())
        assertEquals(0, f.store.count.value)
    }

    @Test fun `process restart recovers both the first request and a newer queued recording exactly once`() = runTest {
        val original = Fixture(this)
        original.transcribe = { awaitCancellation() }
        val first = original.item("first", 1)
        original.queue.enqueue(first)
        runCurrent()
        original.queue.enqueue(original.item("second", 2))
        original.queue.retryFailed()
        original.queue.onNetworkAvailable()
        runCurrent()
        assertEquals(listOf("first"), original.requested)
        assertEquals(2, original.queue.pendingCount)
        assertEquals(0, original.store.count.value)
        assertEquals(0, original.store.discardUnsent())
        val sidecars = File(original.dir, "parked").listFiles()!!.filter { it.extension == "json" }
        assertEquals(2, sidecars.size)
        for (file in sidecars) {
            assertFalse(file.readText().contains(first.transcriptionConfig.apiKey))
            val rec = ParkedRecording.fromJson(file.readText())!!
            assertEquals(ParkedRecording.State.QUEUED, rec.state)
            assertEquals(rec.workId, File(rec.audioPath).readText())
        }
        original.scope.cancel()
        runCurrent()

        val restored = Fixture(this, original.dir)
        restored.online = false
        restored.queue.bootstrap()
        runCurrent()
        assertEquals(listOf("first", "second"), restored.store.recordings.value.map { it.workId })
        assertTrue(restored.requested.isEmpty())
        restored.online = true
        restored.queue.onNetworkAvailable()
        restored.queue.retryFailed()
        runCurrent()
        assertEquals(listOf("first", "second"), restored.requested)
        assertEquals(0, restored.insertAttempts)
        assertEquals(listOf("first", "second"), restored.saved.transcripts.value.map { it.text })
        assertTrue(File(original.dir, "parked").listFiles()!!.isEmpty())
        restored.scope.cancel()

        val third = Fixture(this, original.dir)
        third.queue.bootstrap()
        runCurrent()
        assertTrue(third.requested.isEmpty())
        assertEquals(0, third.store.count.value)
    }

    @Test fun `temporary storage failure keeps the source and waits to contact the provider`() = runTest {
        val f = Fixture(this)
        val dir = File(f.dir, "parked")
        assertTrue(dir.delete())
        dir.writeText("Storage unavailable")
        val first = f.item("waiting-for-storage")
        f.queue.enqueue(first)
        runCurrent()
        assertTrue(first.audioFile.exists())
        assertTrue(f.requested.isEmpty())
        assertEquals(1, f.queue.pendingCount)

        assertTrue(dir.delete())
        assertTrue(dir.mkdir())
        advanceTimeBy(1000)
        runCurrent()
        assertEquals(listOf("waiting-for-storage"), f.inserted)
        assertEquals(1, f.requested.size)
        assertFalse(first.audioFile.exists())
        assertTrue(dir.listFiles()!!.isEmpty())
    }

    @Test fun `failed recording cap protects live queued audio and claimed retries`() = runTest {
        val f = Fixture(this)
        val claimedItem = f.item("claimed")
        val claimed = f.store.park(claimedItem, claimedItem.audioFile, ParkedRecording.State.WAITING_NETWORK, 1)!!
        assertEquals(listOf(claimed), f.store.claimWaiting())
        val active = f.item("live")
        val queued = f.store.park(active, active.audioFile, ParkedRecording.State.QUEUED, 0)!!
        repeat(51) { index ->
            val item = f.item("failed-$index")
            val rec = f.store.park(item, item.audioFile, ParkedRecording.State.QUEUED, 0)!!
            f.store.update(rec.id, ParkedRecording.State.NEEDS_ATTENTION)
        }
        // Of the two oldest entries only failed-0 can be evicted until the claim is released.
        assertEquals(51, f.store.count.value)
        assertTrue(File(claimed.audioPath).isFile)
        assertTrue(File(queued.audioPath).isFile)
        assertFalse(f.store.recordings.value.any { it.workId == "failed-0" })
        assertTrue(f.store.recordings.value.any { it.workId == "failed-1" })
        f.store.markDone(claimed.id)
        assertEquals(50, f.store.count.value)
        assertTrue(File(queued.audioPath).isFile)
    }

    @Test fun `a full batch of claimed retries cannot evict the newest failed recording`() = runTest {
        val f = Fixture(this)
        repeat(50) { index ->
            val item = f.item("older-$index", index.toLong())
            f.store.park(item, item.audioFile, ParkedRecording.State.WAITING_NETWORK, 1)
        }
        val fresh = f.item("newest", 50L)
        val queued = f.store.park(fresh, fresh.audioFile, ParkedRecording.State.QUEUED, 0)!!
        val claimed = f.store.claimWaiting()
        assertEquals(50, claimed.size)
        f.store.update(queued.id, ParkedRecording.State.WAITING_NETWORK)
        assertEquals(51, f.store.count.value)
        assertTrue(f.store.recordings.value.any { it.id == queued.id })
        assertEquals("newest", File(queued.audioPath).readText())

        f.store.update(claimed.first().id, ParkedRecording.State.NEEDS_ATTENTION)
        assertEquals(50, f.store.count.value)
        assertFalse(File(claimed.first().audioPath).exists())
        val restored = ParkedRecordingStore(File(f.dir, "parked"), f.dispatcher)
        restored.ensureLoaded()
        assertEquals(50, restored.count.value)
        assertEquals(queued.id, restored.recordings.value.last().id)
        assertEquals("newest", File(queued.audioPath).readText())
    }

    @Test fun `same-process retry retains its original editor instead of following the new one`() = runTest {
        val f = Fixture(this)
        f.online = false
        f.queue.enqueue(f.item("delayed-offline")); runCurrent()
        assertEquals(1, f.store.count.value)
        f.currentEditor = 2L
        f.online = true
        f.queue.retryFailed(); runCurrent()
        assertTrue(f.inserted.isEmpty())
        assertEquals("delayed-offline", f.saved.transcripts.value.single().text)
        assertEquals(0, f.store.count.value)
    }

    @Test fun `a finished result with leftover parked audio is recovered without another provider call`() = runTest {
        val f = Fixture(this)
        val original = f.item("already-finished")
        val parked = f.store.park(original, original.audioFile, ParkedRecording.State.WAITING_NETWORK, 1)!!
        val result = f.saved.save(original.workId, "The completed result", false, original.createdAt)

        // This is the on-disk state after a crash between save and source-audio cleanup.
        assertTrue(File(parked.audioPath).exists())
        f.queue.retryFailed(); runCurrent()

        assertTrue(f.requested.isEmpty())
        assertEquals(0, f.insertAttempts)
        assertTrue(f.inserted.isEmpty())
        assertEquals(listOf(result), f.saved.transcripts.value)
        assertFalse(File(parked.audioPath).exists())
        assertEquals(0, f.store.count.value)
        assertFalse(f.queue.hasCancellableWork)
    }

    @Test fun `offline startup cleans completed audio after its saved text was already consumed`() = runTest {
        val f = Fixture(this)
        val original = f.item("consumed-before-audio-cleanup")
        val parked = f.store.park(original, original.audioFile, ParkedRecording.State.WAITING_NETWORK, 1)!!
        f.saved.save(original.workId, "Already manually inserted", false, original.createdAt)
        assertTrue(f.saved.remove(original.workId))
        assertTrue(f.saved.transcripts.value.isEmpty())
        assertTrue(f.saved.isCompleted(original.workId))
        assertTrue(File(parked.audioPath).exists())

        // A restart can be offline for hours. Consumption must not make this old capture eligible
        // for another request or recreate a deleted/inserted result when connectivity returns.
        f.online = false
        f.queue.bootstrap(); runCurrent()
        assertTrue(f.requested.isEmpty())
        assertTrue(f.inserted.isEmpty())
        assertTrue(f.saved.transcripts.value.isEmpty())
        assertFalse(File(parked.audioPath).exists())
        assertEquals(0, f.store.count.value)
        assertFalse(f.saved.isCompleted(original.workId))

        f.online = true
        f.queue.retryFailed(); runCurrent()
        assertTrue(f.requested.isEmpty())
        assertTrue(f.saved.transcripts.value.isEmpty())
    }

    @Test fun `failed saved-result lookup keeps audio recoverable without a provider request`() = runTest {
        val f = Fixture(this)
        f.savedExists = { throw IOException("Synthetic saved-result lookup failure") }
        f.queue.enqueue(f.item("must-not-be-retranscribed")); runCurrent()

        assertTrue(f.requested.isEmpty())
        assertTrue(f.inserted.isEmpty())
        assertEquals(1, f.store.count.value)
        assertTrue(File(f.store.recordings.value.single().audioPath).exists())
        assertTrue(f.queue.hasCancellableWork)

        f.savedExists = { f.saved.isCompleted(it) }
        f.queue.retryFailed(); runCurrent()
        assertEquals(listOf("must-not-be-retranscribed"), f.inserted)
        assertEquals(0, f.store.count.value)
    }

    @Test fun `failed result persistence keeps durable audio and remains cancellable`() = runTest {
        val f = Fixture(this)
        f.acceptsInsertion = false
        f.beforeSave = { throw IOException("Synthetic disk write failure") }
        f.queue.enqueue(f.item("must-survive")); runCurrent()
        assertTrue(f.inserted.isEmpty())
        assertTrue(f.saved.transcripts.value.isEmpty())
        assertEquals(1, f.store.count.value)
        assertTrue(File(f.store.recordings.value.single().audioPath).exists())
        assertTrue(f.queue.hasCancellableWork)
        assertTrue(f.queue.cancelLatest()); runCurrent()
        assertEquals(0, f.store.count.value)
        assertTrue(f.saved.transcripts.value.isEmpty())
    }

    @Test fun `a failed save can retry successfully without dropping or duplicating the result`() = runTest {
        val f = Fixture(this)
        f.acceptsInsertion = false
        f.beforeSave = { throw IOException("Synthetic disk write failure") }
        f.queue.enqueue(f.item("save-after-retry")); runCurrent()
        assertEquals(1, f.store.count.value)
        f.beforeSave = {}
        f.queue.retryFailed(); runCurrent()
        assertEquals(listOf("save-after-retry"), f.saved.transcripts.value.map { it.text })
        assertEquals(0, f.store.count.value)
        assertFalse(f.queue.hasCancellableWork)
    }

    @Test fun `cancellation before a delayed response saves nothing`() = runTest {
        val f = Fixture(this)
        val answer = CompletableDeferred<Unit>()
        f.transcribe = { answer.await(); Result.success(it) }
        f.acceptsInsertion = false
        val item = f.item("cancelled")
        f.queue.enqueue(item); runCurrent()
        assertTrue(f.queue.cancelLatest())
        answer.complete(Unit); runCurrent()
        assertTrue(f.saved.transcripts.value.isEmpty())
        assertTrue(f.inserted.isEmpty())
        assertFalse(item.audioFile.exists())
    }

    @Test fun `cancellation during the durable save transaction affects only later work`() = runTest {
        val f = Fixture(this)
        val saving = CompletableDeferred<Unit>()
        f.beforeSave = { saving.await() }
        f.acceptsInsertion = false
        val first = f.item("first", 1); val second = f.item("second", 2)
        f.queue.enqueue(first); f.queue.enqueue(second); runCurrent()
        assertTrue(f.saved.transcripts.value.isEmpty())
        val durableAudio = File(f.dir, "parked").listFiles()!!.filter { it.extension == "ogg" }
        assertEquals(setOf("first", "second"), durableAudio.map { it.readText() }.toSet())
        assertTrue(f.queue.cancelLatest()); runCurrent()
        assertFalse(second.audioFile.exists())
        assertFalse("The result is already committing to durable storage", f.queue.cancelLatest())
        saving.complete(Unit); runCurrent()
        assertEquals(listOf("first"), f.saved.transcripts.value.map { it.text })
        assertFalse(first.audioFile.exists())
        assertTrue(durableAudio.none { it.exists() })
        assertFalse(f.queue.hasCancellableWork)
        assertEquals(0, f.queue.pendingCount)
    }
}
