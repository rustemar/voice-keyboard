package com.tyraen.voicekeyboard.feature.ime

import android.content.Context
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.core.database.sqlite.transaction
import java.io.File
import java.security.MessageDigest

internal data class ClipboardHistoryEntry(val id: Long, val preview: String)

/**
 * Call on the keyboard's serialized I/O dispatcher. The database opens on first use.
 * Text stays in app-private, non-backed-up storage until the user removes it.
 */
internal class ClipboardHistoryStore(context: Context) {
    companion object {
        private const val DATABASE_NAME = "clipboard-history.db"
        const val PAGE_SIZE = 24
        // Bound the size of a text passed back across the editor's Binder connection.
        const val MAX_CHARS = 128 * 1024

        internal fun canStore(text: String): Boolean = text.isNotEmpty() && text.length <= MAX_CHARS
    }

    private val appContext = context.applicationContext
    private var helper: HistoryDatabase? = null

    /**
     * Remember the source independently of the saved row. Reopening the panel or switching apps
     * can expose the same system clip after the user has edited, deleted or cleared its history.
     */
    fun capture(text: String, timestamp: Long?): Boolean {
        if (!canStore(text)) return false
        val source = ClipboardHistorySource(fingerprint(text), timestamp)
        val database = database()
        return database.transaction {
            val previous = rawQuery("SELECT fingerprint, copied_at FROM clipboard_source", null).use {
                if (it.moveToFirst()) {
                    ClipboardHistorySource(it.getBlob(0), if (it.isNull(1)) null else it.getLong(1))
                } else {
                    null
                }
            }
            if (source.matches(previous)) {
                false
            } else {
                execSQL(
                    "INSERT OR REPLACE INTO clipboard_entries (fingerprint, preview, body) VALUES (?, ?, ?)",
                    arrayOf(source.fingerprint, preview(text), text)
                )
                execSQL(
                    "INSERT OR REPLACE INTO clipboard_source (slot, fingerprint, copied_at) VALUES (1, ?, ?)",
                    arrayOf(source.fingerprint, source.copiedAt)
                )
                true
            }
        }
    }

    /** Reset legacy source matching when a real clipboard change confirms it was cleared. */
    fun observeEmpty() {
        database().delete("clipboard_source", "copied_at IS NULL", null)
    }

    fun page(beforeId: Long? = null, filter: String = ""): List<ClipboardHistoryEntry> {
        val clauses = mutableListOf<String>()
        val args = mutableListOf<String>()
        if (beforeId != null) {
            clauses += "id < ?"
            args += beforeId.toString()
        }
        if (filter.isNotEmpty()) {
            // Match the whole clip, including text beyond the preview. Treat % and _ literally.
            clauses += "instr(lower(body), lower(?)) > 0"
            args += filter
        }
        val where = if (clauses.isEmpty()) "" else clauses.joinToString(" AND ", prefix = "WHERE ")
        return database().rawQuery(
            "SELECT id, preview FROM clipboard_entries $where ORDER BY id DESC LIMIT $PAGE_SIZE",
            args.toTypedArray()
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(ClipboardHistoryEntry(cursor.getLong(0), cursor.getString(1)))
            }
        }
    }

    fun read(id: Long): String? = database().rawQuery(
        "SELECT body FROM clipboard_entries WHERE id = ?", arrayOf(id.toString())
    ).use { if (it.moveToFirst()) it.getString(0) else null }

    /** Keep the edited item at its existing position and merge any duplicate text. */
    fun edit(id: Long, text: String): Boolean {
        if (!canStore(text)) return false
        return database().compileStatement(
            "UPDATE OR REPLACE clipboard_entries SET fingerprint = ?, preview = ?, body = ? WHERE id = ?"
        ).use {
            it.bindBlob(1, fingerprint(text))
            it.bindString(2, preview(text))
            it.bindString(3, text)
            it.bindLong(4, id)
            it.executeUpdateDelete() > 0
        }
    }

    fun delete(id: Long): Boolean =
        database().delete("clipboard_entries", "id = ?", arrayOf(id.toString())) > 0

    fun clear() {
        database().delete("clipboard_entries", null, null)
    }

    fun close() {
        helper?.close()
        helper = null
    }

    private fun database(): SQLiteDatabase {
        val databaseHelper = helper ?: HistoryDatabase(appContext).also { helper = it }
        return databaseHelper.writableDatabase
    }

    private fun fingerprint(text: String): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))

    private fun preview(text: String): String = checkNotNull(ClipboardPreview.text(false) { text })

    private class HistoryDatabase(context: Context) : SQLiteOpenHelper(
        context,
        File(context.noBackupFilesDir, DATABASE_NAME).absolutePath,
        null,
        1,
        // Leave unreadable data in place instead of letting the default handler delete history.
        DatabaseErrorHandler {}
    ) {
        init {
            setWriteAheadLoggingEnabled(false)
        }

        override fun onConfigure(db: SQLiteDatabase) {
            db.rawQuery("PRAGMA secure_delete = ON", null).use { it.moveToFirst() }
        }

        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE clipboard_entries (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    fingerprint BLOB UNIQUE NOT NULL,
                    preview TEXT NOT NULL,
                    body TEXT NOT NULL
                )
                """.trimIndent()
            )
            db.execSQL(
                """
                CREATE TABLE clipboard_source (
                    slot INTEGER PRIMARY KEY CHECK (slot = 1),
                    fingerprint BLOB NOT NULL,
                    copied_at INTEGER
                )
                """.trimIndent()
            )
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            error("Unexpected clipboard database upgrade from $oldVersion to $newVersion")
        }
    }
}

internal class ClipboardHistorySource(val fingerprint: ByteArray, val copiedAt: Long?) {
    fun matches(other: ClipboardHistorySource?): Boolean =
        other != null && copiedAt == other.copiedAt && fingerprint.contentEquals(other.fingerprint)
}
