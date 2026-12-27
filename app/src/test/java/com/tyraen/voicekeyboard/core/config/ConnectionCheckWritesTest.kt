package com.tyraen.voicekeyboard.core.config

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.edit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ConnectionCheckWritesTest {
    @get:Rule val temporary = TemporaryFolder()
    private val address = stringPreferencesKey("address")

    private inner class Fixture(scope: TestScope) {
        val store = PreferenceDataStoreFactory.create(scope = scope.backgroundScope,
            produceFile = { temporary.root.resolve("settings.preferences_pb") })
        val pending = mutableSetOf<String>()
        var fail = false

        fun window() = ConnectionCheckWrites(store, pending::contains, { id ->
            pending.add(id)
            // SharedPreferences can change in memory even when commit returns false.
            check(!fail)
        }, { pending.remove(it) })
    }

    @Test fun `a late success from another window cannot approve a replacement or a failed check`() = runTest {
        val f = Fixture(this)
        val first = f.window()
        val second = f.window()
        val old = first.save("p") { it[address] = "one" }
        val replacement = second.save("p") { it[address] = "two" }
        assertFalse(first.finish("p", old, true))
        assertTrue("p" in f.pending)
        assertTrue(second.finish("p", replacement, false))
        assertFalse(first.finish("p", old, true))
        assertTrue("p" in f.pending)
        val retry = first.save("p") { it[address] = "two" }
        assertFalse(second.finish("p", replacement, true))
        assertTrue(first.finish("p", retry, true))
        assertTrue(f.pending.isEmpty())
    }

    @Test fun `a response after an import or deletion cannot approve a removed profile`() = runTest {
        val f = Fixture(this)
        val window = f.window()
        val old = window.save("old") { it[address] = "one" }
        val kept = window.save("kept") { it[address] = "two" }
        f.store.edit { ConnectionCheckWrites.retainProfiles(it, setOf("kept")) }
        assertFalse(window.finish("old", old, true))
        assertTrue(window.finish("kept", kept, true))
    }

    @Test fun `failed save restores the last check and leaves a previously approved profile usable`() = runTest {
        val f = Fixture(this)
        val first = f.window()
        val second = f.window()
        val token = first.save("p") { it[address] = "original" }
        f.fail = true
        for (id in listOf("p", "other")) {
            val failure = runCatching { second.save(id) { it[address] = "failed" } }.exceptionOrNull()
            assertTrue(failure is IllegalStateException)
            assertEquals("original", f.store.data.first()[address])
            assertEquals(setOf("p"), f.pending)
        }
        assertTrue(first.finish("p", token, true))
        assertTrue(f.pending.isEmpty())
    }
}
