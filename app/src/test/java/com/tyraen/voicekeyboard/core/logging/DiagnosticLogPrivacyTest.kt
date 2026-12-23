package com.tyraen.voicekeyboard.core.logging

import com.tyraen.voicekeyboard.feature.postprocessing.PostProcessingClient
import java.io.File
import java.io.IOException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DiagnosticLogPrivacyTest {
    @get:Rule val temporary = TemporaryFolder()

    // Exercise the real file-writing path without adding an Android mocking dependency.
    private val targetField = DiagnosticLog::class.java.getDeclaredField("target").apply {
        isAccessible = true
    }
    private var previousTarget: File? = null
    private lateinit var logFile: File

    @Before
    fun useTemporaryLog() {
        previousTarget = targetField.get(null) as File?
        logFile = File(temporary.root, "app_log_v2.txt")
        DiagnosticLog.init(temporary.root)
    }

    @After
    fun restoreLogTarget() {
        targetField.set(null, previousTarget)
    }

    @Test
    fun `failure log excludes exception messages nested causes and stack traces`() {
        val transcript = "PRIVATE_DICTATION_SENTINEL"
        val apiKey = "sk-PRIVATE_KEY_SENTINEL"
        val endpoint = "https://private-endpoint.invalid/transcribe?token=PRIVATE_TOKEN"
        val nestedSecret = "PRIVATE_NESTED_CAUSE_SENTINEL"
        val stackSecret = "PRIVATE_STACK_SENTINEL"
        val error = IOException(
            "$transcript $apiKey $endpoint",
            IllegalArgumentException(nestedSecret)
        ).apply {
            stackTrace = arrayOf(StackTraceElement(stackSecret, "request", "Private.kt", 42))
        }

        DiagnosticLog.recordFailure("Queue", "Transcription failed", error)

        val exportedContents = logFile.readText()
        assertTrue(exportedContents.contains("[Queue] ERROR Transcription failed: IOException"))
        for (secret in listOf(transcript, apiKey, endpoint, nestedSecret, stackSecret)) {
            assertFalse("Log exposed $secret", exportedContents.contains(secret))
        }
    }

    @Test
    fun `provider error bodies cannot enter the log through ApiException`() {
        val responseBody = """{"error":{"message":"PRIVATE_SELECTION_SENTINEL sk-PRIVATE_KEY_SENTINEL"}}"""

        DiagnosticLog.recordFailure(
            "Queue", "Post-processing failed, using raw text",
            PostProcessingClient.ApiException(400, responseBody)
        )

        val exportedContents = logFile.readText()
        assertTrue(exportedContents.contains("Post-processing failed, using raw text: ApiException"))
        assertFalse(exportedContents.contains(responseBody))
        assertFalse(exportedContents.contains("PRIVATE_SELECTION_SENTINEL"))
        assertFalse(exportedContents.contains("sk-PRIVATE_KEY_SENTINEL"))
    }

    @Test
    fun `fixed diagnostic context remains available without an exception`() {
        DiagnosticLog.recordFailure("PostProcessing", "Failed: HTTP 400")

        assertTrue(logFile.readText().contains("[PostProcessing] ERROR Failed: HTTP 400"))
    }

    @Test
    fun `old journals never enter shared or exported logs after upgrade and restart`() {
        val oldContents = """
            [ProcessingQueue] Transcription success: PRIVATE_DICTATION
            second line of a private dictation
            [PostProcessing] Success: PRIVATE_RESULT
            [Queue] ERROR Transcription failed: IOException: PRIVATE_ERROR
            [DictationIME] Manual send package=private.host inputType=1
            [DictationIME] Send stage=prepare route=TELEGRAM_COMPOSER_SEND reason=option_off package=org.telegram.messenger
        """.trimIndent()
        val legacy = temporary.newFile("app_log.txt").apply { writeText(oldContents) }
        val external = temporary.newFolder("external")
        DiagnosticLog.init(temporary.root)
        assertFalse(DiagnosticLog.hasEntries())
        assertEquals("", DiagnosticLog.readEntries())
        assertNull(DiagnosticLog.exportToFile(external))

        DiagnosticLog.record("DictationIME", "onWindowShown")
        DiagnosticLog.init(temporary.root)
        DiagnosticLog.record("DictationIME", "onWindowHidden")
        assertTrue(DiagnosticLog.hasEntries())
        val current = logFile.readText()
        assertEquals(listOf("onWindowShown", "onWindowHidden"), current.lines()
            .filter { it.isNotEmpty() }.map { it.substringAfter("[DictationIME] ") })
        assertEquals(current, DiagnosticLog.readEntries())
        assertEquals(current, DiagnosticLog.exportToFile(external)!!.readText())
        assertEquals(oldContents, legacy.readText())
    }

    @Test
    fun `clear removes both private journals and leaves exports and crash reports alone`() {
        val legacy = temporary.newFile("app_log.txt").apply { writeText("old log") }
        val crash = temporary.newFile("pending_crash.txt").apply { writeText("crash") }
        DiagnosticLog.record("DictationIME", "onWindowShown")
        val export = DiagnosticLog.exportToFile(temporary.newFolder("external"))!!
        val saved = export.readText()

        DiagnosticLog.purge()

        assertFalse(legacy.exists())
        assertFalse(logFile.exists())
        assertFalse(DiagnosticLog.hasEntries())
        assertEquals(saved, export.readText())
        assertEquals("crash", crash.readText())
    }

    @Test
    fun `scheduled rotation retires the legacy file when the current journal fills`() {
        val legacy = temporary.newFile("app_log.txt").apply { writeText("old log") }
        repeat(450) { DiagnosticLog.record("Test", "event $it") }
        DiagnosticLog.init(temporary.root)
        repeat(49) { DiagnosticLog.record("Test", "event ${450 + it}") }
        assertTrue(legacy.exists())
        DiagnosticLog.record("Test", "event 499")
        assertFalse(legacy.exists())
        assertEquals(500, logFile.readLines().size)

        repeat(50) { DiagnosticLog.record("Test", "event ${500 + it}") }
        assertEquals((50..549).map { "event $it" }, logFile.readLines().map { it.substringAfter("[Test] ") })
    }
}
