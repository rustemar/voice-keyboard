package com.tyraen.voicekeyboard.core.config

import android.content.Context
import androidx.annotation.WorkerThread
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

/** An explicitly saved connection can still be awaiting validation across a restart. */
internal class ConnectionChecks(context: Context) {
    private val prefs = context.getSharedPreferences("guided_setup", Context.MODE_PRIVATE)

    fun needsCheck(id: String) = prefs.getBoolean("pending:$id", false)

    /** Persist the gate before DataStore can publish credentials, even across process death. */
    @WorkerThread
    fun requireChecks(ids: List<String>) {
        val edit = prefs.edit()
        ids.forEach { edit.putBoolean("pending:$it", true) }
        check(edit.commit()) { "Could not save pending connection checks" }
    }

    fun writes(store: DataStore<Preferences>) = ConnectionCheckWrites(
        store, ::needsCheck, { requireChecks(listOf(it)) },
        { id -> prefs.edit().remove("pending:$id").apply() }
    )
}

/** A response belongs to exactly one saved version, even across multiple settings windows. */
internal class ConnectionCheckWrites(
    private val store: DataStore<Preferences>,
    private val pending: (String) -> Boolean,
    private val requireCheck: (String) -> Unit,
    private val clear: (String) -> Unit
) {
    companion object {
        // Include rollback in the critical section. DataStore releases its own lock on failure.
        private val lock = Mutex()
        private const val PREFIX = "connection_check:"
        private fun version(id: String) = stringPreferencesKey(PREFIX + id)

        /** Remove obsolete checks in the same transaction that deletes or replaces profiles. */
        fun retainProfiles(data: MutablePreferences, ids: Set<String>) {
            val obsolete = data.asMap().keys.map { it.name }
                .filter { it.startsWith(PREFIX) && it.removePrefix(PREFIX) !in ids }
            obsolete.forEach { data.remove(stringPreferencesKey(it)) }
        }
    }

    suspend fun save(id: String, write: (MutablePreferences) -> Unit): String = lock.withLock {
        val token = UUID.randomUUID().toString()
        var undo = false
        try {
            store.edit { data ->
                write(data)
                data[version(id)] = token
                undo = !pending(id)
                requireCheck(id)
            }
        } catch (error: Exception) {
            if (undo) clear(id)
            throw error
        }
        token
    }

    suspend fun finish(id: String, token: String, success: Boolean): Boolean = lock.withLock {
        var current = false
        store.edit { data ->
            val key = version(id)
            if (data[key] == token && pending(id)) {
                current = true
                data.remove(key)
            }
        }
        if (current && success) clear(id)
        current
    }
}
