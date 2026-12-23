package com.tyraen.voicekeyboard.core.logging

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object DiagnosticLog {

    // Older builds could log free-form, multiline content. Never read or export that journal.
    private const val LEGACY_FILE = "app_log.txt"
    private const val ENTRIES_FILE = "app_log_v2.txt"
    private const val CAPACITY = 500
    private const val TRIM_CHECK_EVERY = 50

    @Volatile
    private var target: File? = null
    private val lock = Any()
    private var writesSinceTrim = 0

    fun init(filesDir: File) = synchronized(lock) {
        target = File(filesDir, ENTRIES_FILE)
        writesSinceTrim = 0
    }

    fun record(tag: String, message: String) {
        val file = target ?: return
        val stamp = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US).format(Date())
        synchronized(lock) {
            try {
                file.appendText("$stamp [$tag] $message\n")
                writesSinceTrim++
                if (writesSinceTrim >= TRIM_CHECK_EVERY) {
                    writesSinceTrim = 0
                    enforce(file)
                }
            } catch (_: Exception) {}
        }
    }

    fun recordFailure(tag: String, message: String, cause: Throwable? = null) {
        // Provider and parser exceptions can echo dictated text, credentials or response bodies.
        // Keep only the fixed call-site context and exception type in a shareable log.
        val detail = if (cause != null) "$message: ${cause.javaClass.simpleName}" else message
        record(tag, "ERROR $detail")
    }

    fun hasEntries(): Boolean = synchronized(lock) {
        (target?.length() ?: 0L) > 0L
    }

    fun readEntries(): String = synchronized(lock) {
        target?.takeIf { it.isFile }?.readText().orEmpty()
    }

    fun purge() {
        synchronized(lock) {
            val file = target ?: return
            file.delete()
            File(file.parentFile, LEGACY_FILE).delete()
            writesSinceTrim = 0
        }
    }

    fun exportToFile(context: Context): File? {
        return try {
            exportToFile(context.getExternalFilesDir(null) ?: return null)
        } catch (_: Exception) {
            null
        }
    }

    internal fun exportToFile(externalFilesDir: File): File? {
        val entries = readEntries()
        if (entries.isEmpty()) return null
        val dir = File(externalFilesDir, "logs")
        dir.mkdirs()
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val dest = File(dir, "voicekeyboard_log_$stamp.txt")
        dest.writeText(entries)
        return dest
    }

    private fun enforce(file: File) {
        try {
            val lines = file.readLines()
            // Once the new journal fills the buffer, all earlier entries have aged out.
            if (lines.size >= CAPACITY) File(file.parentFile, LEGACY_FILE).delete()
            if (lines.size > CAPACITY) {
                file.writeText(lines.takeLast(CAPACITY).joinToString("\n") + "\n")
            }
        } catch (_: Exception) {}
    }
}
