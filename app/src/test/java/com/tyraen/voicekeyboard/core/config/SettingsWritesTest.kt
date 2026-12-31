package com.tyraen.voicekeyboard.core.config

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart.UNDISPATCHED
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsWritesTest {
    @Test fun rapidTapsSurviveAClosingWindowAndKeepTheirOrder() = runTest {
        val writes = SettingsWrites(this)
        val blocked = CompletableDeferred<Unit>()
        val saved = mutableListOf<String>()
        val closing = launch(start = UNDISPATCHED) {
            writes.enqueue("Setup") {
                blocked.await()
                saved += "setup"
            }.await()
        }
        closing.cancelAndJoin()
        writes.enqueue("IME") { saved += "first" }
        writes.enqueue("IME") { saved += "second" }
        val nextView = async { writes.readLatest { saved.toList() } }
        runCurrent()
        assertTrue(saved.isEmpty())
        assertFalse(nextView.isCompleted)
        blocked.complete(Unit)
        assertEquals(listOf("setup", "first", "second"), nextView.await())
    }

    @Test fun aTapWhileLoadingCannotBeUndoneByThePreviousSnapshot() = runTest {
        val writes = SettingsWrites(this)
        val ready = CompletableDeferred<Unit>()
        var language = "ru"
        var reads = 0
        val shown = async(start = UNDISPATCHED) {
            writes.readLatest {
                reads++
                val value = language
                ready.await()
                value
            }
        }
        writes.enqueue("IME") { language = "es" }
        writes.enqueue("IME") { language = "de" }
        ready.complete(Unit)
        assertEquals("de", shown.await())
        assertEquals(2, reads)
    }

    @Test fun aFailedSaveIsReportedWithoutLosingLaterChoices() = runTest {
        val writes = SettingsWrites(this)
        var applied = false
        val first = writes.enqueue("Setup") { throw IOException() }
        val second = writes.enqueue("IME") { applied = true }
        writes.awaitPending()
        assertTrue(first.await().exceptionOrNull() is IOException)
        assertTrue(second.await().isSuccess)
        assertTrue(applied)
    }
}
