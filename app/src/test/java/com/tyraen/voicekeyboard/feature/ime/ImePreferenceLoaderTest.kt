package com.tyraen.voicekeyboard.feature.ime

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart.UNDISPATCHED
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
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
class ImePreferenceLoaderTest {
    @Test fun `a failed settings read cannot authorize auto record and a fresh tap can reload`() = runTest {
        var damaged = true
        val loader = ImePreferenceLoader { if (damaged) throw IOException("truncated settings") }
        val failures = mutableListOf<Exception>()
        assertFalse(loader.loadForPanel { failures += it })
        assertTrue(failures.single() is IOException)
        assertFalse(loader.isLoading)
        damaged = false
        assertTrue(loader.loadForPanel { error("Unexpected failure") })
    }

    @Test fun `only the newest failed read can replace the panel with an error`() = runTest {
        val first = CompletableDeferred<Unit>()
        var reads = 0
        val loader = ImePreferenceLoader {
            if (++reads == 1) first.await()
            throw IOException("read $reads")
        }
        val failures = mutableListOf<String?>()
        val create = async(start = UNDISPATCHED) { loader.loadForPanel { failures += it.message } }
        val show = async(start = UNDISPATCHED) { loader.loadForPanel { failures += it.message } }
        first.complete(Unit)
        assertFalse(create.await())
        assertFalse(show.await())
        assertEquals(listOf("read 2"), failures)
    }

    @Test fun `disposing the keyboard cancels the read without displaying a storage error`() = runTest {
        val loader = ImePreferenceLoader { awaitCancellation() }
        val show = launch(start = UNDISPATCHED) {
            loader.loadForPanel { error("A cancelled view has no status line") }
            error("Cancellation must propagate")
        }
        show.cancelAndJoin()
        assertFalse(loader.isLoading)
    }

    @Test fun `a fast show cannot overtake the initial read and lose auto-start`() = runTest {
        val first = CompletableDeferred<Unit>()
        var reads = 0
        var server = ""
        val loader = ImePreferenceLoader {
            if (++reads == 1) {
                first.await()
                server = "old"
            } else server = "current"
        }

        val create = async(start = UNDISPATCHED) { loader.load() }
        val show = async(start = UNDISPATCHED) { loader.load() }
        assertEquals(1, reads)
        assertFalse(show.isCompleted)
        assertTrue(loader.isLoading)

        first.complete(Unit)
        assertFalse(create.await())
        assertTrue(show.await())
        assertFalse(loader.isLoading)
        assertEquals("current", server)
    }

    @Test fun `a queued show keeps the server unavailable between reads`() = runTest {
        val first = CompletableDeferred<Unit>()
        val second = CompletableDeferred<Unit>()
        var reads = 0
        val loader = ImePreferenceLoader { if (++reads == 1) first.await() else second.await() }
        val create = async(start = UNDISPATCHED) { loader.load() to loader.isLoading }
        val show = async(start = UNDISPATCHED) { loader.load() }

        first.complete(Unit)
        runCurrent()
        assertEquals(false to true, create.await())
        assertTrue(loader.isLoading)
        second.complete(Unit)
        assertTrue(show.await())
        assertFalse(loader.isLoading)
    }

    @Test fun `a show after initialization uses fresh settings`() = runTest {
        var reads = 0
        val loader = ImePreferenceLoader { reads++ }
        assertTrue(loader.load())
        assertTrue(loader.load())
        assertEquals(2, reads)
        assertFalse(loader.isLoading)
    }

    @Test fun `only the last show can request a start and a later letters load supersedes it`() = runTest {
        val first = CompletableDeferred<Unit>()
        val loader = ImePreferenceLoader { first.await() }
        val create = async(start = UNDISPATCHED) { loader.load() }
        val show = async(start = UNDISPATCHED) { loader.load() }
        val letters = async(start = UNDISPATCHED) { loader.load() }
        first.complete(Unit)
        assertFalse(create.await())
        assertFalse(show.await())
        assertTrue(letters.await())
        assertFalse(loader.isLoading)
    }

    @Test fun `cancelling the view releases both active and waiting loads`() = runTest {
        var reads = 0
        val loader = ImePreferenceLoader {
            if (++reads == 1) awaitCancellation()
        }
        val create = launch(start = UNDISPATCHED) { loader.load() }
        val show = launch(start = UNDISPATCHED) { loader.load() }
        show.cancelAndJoin()
        assertTrue(loader.isLoading)
        create.cancelAndJoin()
        assertFalse(loader.isLoading)
        assertEquals(1, reads)
        assertTrue(loader.load())
    }

    @Test fun `a failed read releases a waiting show`() = runTest {
        val first = CompletableDeferred<Unit>()
        var reads = 0
        val loader = ImePreferenceLoader {
            if (++reads == 1) {
                first.await()
                throw IOException()
            }
        }
        val create = async(start = UNDISPATCHED) { runCatching { loader.load() } }
        val show = async(start = UNDISPATCHED) { loader.load() }
        first.complete(Unit)
        assertTrue(create.await().exceptionOrNull() is IOException)
        assertTrue(show.await())
        assertFalse(loader.isLoading)
    }
}
