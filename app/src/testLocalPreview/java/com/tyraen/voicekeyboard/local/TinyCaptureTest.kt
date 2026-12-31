package com.tyraen.voicekeyboard.local

import com.tyraen.voicekeyboard.feature.audio.PcmCaptureFile
import com.tyraen.voicekeyboard.feature.transcription.OnDeviceSpeech
import com.tyraen.voicekeyboard.feature.transcription.OnDeviceSpeech.Language
import com.tyraen.voicekeyboard.feature.transcription.OnDeviceSpeech.Route
import com.tyraen.voicekeyboard.feature.transcription.TranscriptionConfig
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class TinyCaptureTest {
    @get:Rule val folder = TemporaryFolder()
    private val first = Language("pack1", "en")
    private val second = Language("pack2", "ar")
    private val commit = """{"type":"commit","words":[{"text":"left"}]}"""
    private val partial = """{"type":"partial","open":[{"text":"draft"}],"tail":[{"text":"!" ,"join":true}]}"""
    private val last = """{"type":"commit","words":[{"text":"right"}]}"""

    @Test fun onlyConfirmedWordsSurviveFinishAndParagraphsCanReplaceThem() {
        val words = TinyWords()
        assertEquals("draft!", words.accept("[$partial]".toByteArray()))
        assertEquals("", words.result)
        assertEquals("left draft!", words.accept("[$commit,$partial]".toByteArray()))
        assertEquals("left", words.result)
        assertEquals("left right", words.accept("[$last]".toByteArray()))
        assertEquals("left right", words.result)
        words.accept("""[{"type":"replace","words":[{"text":"你"},{"text":"好","join":true}]}]""".toByteArray())
        assertEquals("你好", words.result)
    }

    private inner class Fixture(scope: TestScope, auto: Boolean = false) : TinyStream {
        val source = PcmCaptureFile(folder.newFile())
        val received = ByteArrayOutputStream()
        val calls = mutableListOf<Int>()
        var firstPush: CompletableDeferred<Unit>? = null
        var opened: Language? = null
        var closed = 0
        var delivered = 0
        var detectAt = 64000
        val windows = mutableListOf<Int>()
        var finish = "[$last]"
        var start = "[$commit,$partial]"
        val capture = TinyCapture(scope, Route(first.model, first.language,
            if (auto) listOf(first, second) else emptyList()), { 500 },
            detect = { _, count -> windows += count; second.takeIf { count >= detectAt } },
            open = { assertNull(opened); opened = it; this },
            deliver = { file, config, live ->
                delivered++
                Result.success(live.completed(file, config) ?: "from file")
            })
        var size = 0
        fun append(n: Int, report: Boolean = true) {
            assertTrue(source.append(ShortArray(n) { (it + size).toShort() }, n))
            size += n
            if (report) capture.progress(source.file, size.toLong())
        }
        fun seal(): File {
            capture.stop()
            val file = source.finish(0)!!
            capture.finalized()
            return folder.newFile().also { assertTrue(file.renameTo(it)) }
        }

        suspend fun text(file: File, lang: Language = first) = capture.transcribe(file,
            TranscriptionConfig("", OnDeviceSpeech.ENDPOINT, lang.model, lang.language, "")).getOrThrow()

        override suspend fun push(bytes: ByteArray, samples: Int, preview: Boolean): ByteArray {
            calls.add(samples)
            received.write(bytes, 0, samples * 2)
            if (calls.size == 1) firstPush?.await()
            return when {
                samples == 0 -> finish
                calls.size == 1 -> start
                else -> "[]"
            }.toByteArray()
        }
        override suspend fun close() { closed++ }
    }

    @Test fun drainsTheLastWriteAfterStopThroughTheSameDescriptor() = runTest {
        val f = Fixture(this)
        f.append(4100)
        runCurrent()
        assertEquals("left draft!", f.capture.draft.value)
        f.append(12)
        f.append(8180)
        f.capture.stop()
        assertEquals("", f.capture.draft.value)
        f.append(4002, report = false)
        val file = f.seal()
        runCurrent()
        assertEquals(listOf(4096, 4096, 4096, f.size - 12288, 0), f.calls)
        assertEquals("left right", f.text(file))
        assertEquals(1, f.delivered)
        assertEquals(1, f.closed)
        assertEquals("", f.capture.draft.value)
        assertFalse(f.capture.recoveredFromPreview)
        assertArrayEquals(file.readBytes().drop(44).toByteArray(), f.received.toByteArray())
    }

    @Test fun autoWaitsForACompleteWindowThenCatchesUpFromSampleZero() = runTest {
        for (window in listOf(64000, 192000, 352000)) {
            val f = Fixture(this, auto = true)
            f.detectAt = window
            f.append(63999)
            runCurrent()
            assertTrue(f.windows.isEmpty())
            for (limit in listOf(64000, 192000, 352000)) {
                if (limit > window) break
                assertNull(f.opened)
                f.append(limit - f.size)
                runCurrent()
            }
            assertEquals(window, f.windows.last())
            assertEquals(second, f.opened)
            f.append(7)
            val file = f.seal()
            assertEquals(second, f.capture.selectedLanguage())
            assertEquals("left right", f.text(file, second))
            assertArrayEquals(file.readBytes().drop(44).toByteArray(), f.received.toByteArray())
            assertEquals(1, f.calls.count { it == 0 })
        }
    }

    @Test fun shortAutoRecordingUsesFileWithoutAttemptingAStream() = runTest {
        val f = Fixture(this, auto = true)
        f.append(63999)
        runCurrent()
        val file = f.seal()
        assertNull(f.capture.selectedLanguage())
        assertEquals("from file", f.text(file))
        assertFalse(f.capture.recoveredFromPreview)
        assertTrue(f.calls.isEmpty())
    }

    @Test fun emptyOrCorruptCommitWrongLanguageOrMismatchedPcmUseTheFile() = runTest {
        for (case in listOf("partial only", "malformed", "language", "length", "short read")) {
            val f = Fixture(this)
            when (case) {
                "partial only" -> { f.start = "[$partial]"; f.finish = "[]" }
                "malformed" -> f.finish = """[{"type":"commit","words":[{"text":null}]}]"""
            }
            f.append(4096)
            runCurrent()
            if (case == "short read") {
                f.capture.progress(f.source.file, 8192)
                runCurrent()
            }
            val file = f.seal()
            val other = if (case != "length") file else PcmCaptureFile(folder.newFile()).run {
                append(ShortArray(123), 123)
                finish(0)!!
            }
            assertEquals(case, "from file", f.text(other, if (case == "language") second else first))
            assertTrue(case, f.capture.recoveredFromPreview)
            assertEquals(1, f.closed)
        }
    }

    @Test fun cancellationDuringPushReleasesOneDecoderAndDiscardsAllWords() = runTest {
        val f = Fixture(this)
        f.firstPush = CompletableDeferred()
        f.append(8192)
        runCurrent()
        f.capture.cancel()
        f.capture.cancel()
        f.firstPush!!.complete(Unit)
        runCurrent()
        assertEquals("", f.capture.draft.value)
        assertEquals(0, f.delivered)
        assertEquals(listOf(4096), f.calls)
        assertEquals(1, f.closed)
        f.source.cancel()
    }
}
