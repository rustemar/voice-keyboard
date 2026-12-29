package com.tyraen.voicekeyboard.feature.ime.glide

import android.text.InputType
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import com.tyraen.voicekeyboard.feature.ime.LetterShift
import com.tyraen.voicekeyboard.feature.ime.QuickCorrectionLayouts
import com.tyraen.voicekeyboard.feature.ime.SentenceCapitalization
import java.lang.reflect.Proxy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class GlideTypingTest {
    private val worker = StandardTestDispatcher()
    private val layout = QuickCorrectionLayouts.resolve("en")!!
    private val good = listOf(GlidePoint(4.5f, 1f), GlidePoint(8f, 0f), GlidePoint(2.5f, 1f))
    private var allowed = true
    private var choices = emptyList<String>()
    private var errors = 0
    private var preceding = "very"
    private var composingLength = 0
    private var failRead = false
    private var failCommit = false
    private var failFinish = false
    private val reads = mutableListOf<Int>()
    private val writes = mutableListOf<String>()
    private var editor = connection()
    private lateinit var glide: GlideTyping

    @Before fun setup() {
        Dispatchers.setMain(UnconfinedTestDispatcher(worker.scheduler))
        glide = GlideTyping(
            { code ->
                when (code) {
                    "ru" -> "хоть\t200\nпока\t100\nнеё\t100\nплане\t100"
                    "zh" -> "好\t200\thao"
                    else -> "good\t200\ngod\t100\ni'm\t200"
                }.reader().buffered()
            }, { editor }, { allowed }, { choices = it }, { errors++ }, worker
        )
    }

    @After fun teardown() {
        glide.destroy()
        Dispatchers.resetMain()
    }

    private fun connection() = Proxy.newProxyInstance(
        InputConnection::class.java.classLoader, arrayOf(InputConnection::class.java)
    ) { _, method, args ->
        when (method.name) {
            "getTextBeforeCursor" -> {
                val n = args!![0] as Int
                reads.add(n)
                if (failRead) error("Unavailable text")
                preceding.takeLast(n)
            }
            "beginBatchEdit", "endBatchEdit" -> true
            "finishComposingText" -> {
                writes.add("finish")
                if (!failFinish) composingLength = 0
                !failFinish
            }
            "setComposingText" -> {
                preceding = preceding.dropLast(composingLength) + args!![0]
                composingLength = args[0].toString().length
                writes.add("compose${args[0]}")
            }
            "commitText" -> {
                writes.add("commit${args!![0]}")
                if (!failCommit) {
                    preceding = preceding.dropLast(composingLength) + args[0]
                    composingLength = 0
                }
                !failCommit
            }
            else -> error("Unexpected call: ${method.name}")
        }
    } as InputConnection

    private fun stroke() = glide.stroke(layout, good, shift = false, caps = false)
    private fun russianStroke(keys: String) {
        val ru = QuickCorrectionLayouts.resolve("ru")!!
        val points = keys.map { key ->
            val y = ru.rows.indexOfFirst { key.toString() in it }
            val row = ru.rows[y]
            GlidePoint(row.indexOf(key.toString()) + (ru.rows.first().size - row.size) * .5f, y.toFloat())
        }
        glide.stroke(ru, points, shift = false, caps = false)
    }
    private fun tap(key: String, spaceAfterGlide: Boolean = true) =
        glide.tap(key, { editor.commitText(it, 1) }, spaceAfterGlide)
    private fun drain() = worker.scheduler.advanceUntilIdle()
    private fun confirm() = glide.selection(9, 9, 4, 9)

    @Test fun queuedRussianLetterIsSeparatedFromBothGesturesBeforeAnySelectionCallback() {
        preceding = ""
        russianStroke("хоть")
        tap("и")
        russianStroke("пока")
        drain()
        assertEquals("хоть и пока", preceding)
        assertEquals(listOf("composeхоть", "finish", "commit и", "compose пока"), writes)
    }

    @Test fun letterAfterConfirmedRussianWordIsKeptWhenUndoingTheNextGesture() {
        preceding = "на"
        russianStroke("не")
        drain()
        glide.selection(6, 6, 2, 6)
        assertEquals("неё", choices.first())
        tap("в")
        russianStroke("плане")
        drain()
        assertEquals("на неё в плане", preceding)
        glide.selection(14, 14, 8, 14)
        assertTrue(glide.undo())
        assertEquals("на неё в", preceding)
        assertFalse(glide.undo())
    }

    @Test fun firstLetterOnlyStartsANewWordAndTapsAloneNeverReadTheEditor() {
        preceding = ""
        tap("n")
        tap("o")
        assertEquals("no", preceding)
        assertTrue(reads.isEmpty())
        stroke()
        tap("T")
        tap("V")
        drain()
        assertEquals("no good TV", preceding)
        assertEquals(listOf(1, 5), reads)
    }

    @Test fun choosingTheWordOrAReplacementAllowsTypingASuffix() {
        stroke()
        drain()
        confirm()
        assertTrue(glide.replace("good"))
        tap("s")
        assertEquals("very goods", preceding)
        stroke()
        drain()
        glide.selection(15, 15, 10, 15)
        assertTrue(glide.replace("god"))
        tap("s")
        assertEquals("very goods gods", preceding)
    }

    @Test fun explicitSpacePunctuationDigitsAndPinyinKeepLiteralTaps() {
        stroke()
        tap(" ")
        tap("a")
        stroke()
        tap(",")
        stroke()
        tap("1")
        val hao = listOf(GlidePoint(5.5f, 1f), GlidePoint(.5f, 1f), GlidePoint(8f, 0f))
        glide.stroke(GlideLayouts.pinyin, hao, shift = false, caps = false)
        tap("x")
        drain()
        assertEquals("very good a good, good1好x", preceding)
        assertEquals(listOf(1, 1, 1, 1), reads)
    }

    @Test fun movedCursorChangedTextAndUnavailableContextCancelAutomaticSpacing() {
        stroke()
        drain()
        confirm()
        glide.selection(4, 4, 4, 9)
        tap("s")
        assertEquals("very goods", preceding)
        stroke()
        drain()
        preceding = "something"
        tap("s")
        assertEquals("somethings", preceding)
        stroke()
        drain()
        failRead = true
        tap("s")
        assertEquals("somethings goods", preceding)
    }

    @Test fun restrictedFieldsNeverReadBackAGlideForSpacing() {
        stroke()
        tap("s", spaceAfterGlide = false)
        stroke()
        drain()
        allowed = false
        tap("s")
        assertEquals("very goods goods", preceding)
        assertEquals(listOf(1, 1), reads)
    }

    @Test fun replacementUsesOnlyTheConfirmedComposition() {
        stroke()
        drain()
        assertTrue(choices.isEmpty())
        assertFalse(glide.replace("god"))
        confirm()
        assertEquals(listOf("good", "god"), choices)
        assertFalse(glide.replace("other"))
        assertTrue(glide.replace("god"))
        assertEquals(listOf("compose good", "commit god"), writes)
        assertTrue(choices.isEmpty())
    }

    @Test fun undoBeforeDecodingCannotErasePreviousText() {
        stroke()
        assertTrue(glide.undo())
        drain()
        assertTrue(writes.isEmpty())
    }

    @Test fun undoQueuedLetterRemovesItsImplicitSpaceAndKeepsTheGestureUndoable() {
        stroke()
        tap("a")
        assertTrue(glide.undo())
        drain()
        confirm()
        assertEquals("very good", preceding)
        assertTrue(glide.undo())
        assertEquals("very", preceding)
    }

    @Test fun undoWhileWaitingForSelectionRemovesOneComposition() {
        stroke()
        drain()
        assertTrue(glide.undo())
        confirm()
        assertEquals(listOf("compose good", "commit"), writes)
        assertFalse(glide.undo())
    }

    @Test fun transcriptInSameEditorFinalizesOldWordWithoutDroppingPendingSwipeAndTap() {
        stroke()
        drain()
        confirm()
        stroke()
        glide.tap { writes.add("!") }
        glide.finishComposition()
        assertTrue(choices.isEmpty())
        writes.add("transcript")
        drain()
        assertEquals(listOf("compose good", "finish", "transcript", "compose good", "finish", "!"), writes)
    }

    @Test fun editorRejectingFinishBlocksEveryTranscriptUntilItSucceeds() {
        stroke()
        drain()
        confirm()
        failFinish = true
        assertFalse(glide.finishComposition())
        assertTrue(choices.isEmpty())
        assertFalse(glide.finishComposition())
        failFinish = false
        assertTrue(glide.finishComposition())
        assertTrue(glide.finishComposition())
        assertEquals(listOf("compose good", "finish", "finish", "finish"), writes)
    }

    @Test fun rejectedFinishBlocksQueuedLetterAndEnterUntilEditorRecovers() {
        stroke()
        tap("a")
        glide.tap { writes.add("enter") }
        failFinish = true
        drain()
        assertEquals("very good", preceding)
        assertEquals(listOf("compose good", "finish", "finish"), writes)
        assertEquals(2, errors)
        failFinish = false
        tap("!")
        assertEquals("very good!", preceding)
    }

    @Test fun rejectedFinishDoesNotFollowTypingIntoAnotherEditor() {
        stroke()
        drain()
        failFinish = true
        assertFalse(glide.finishComposition())
        editor = connection()
        composingLength = 0
        preceding = ""
        assertTrue(glide.finishComposition())
        tap("a")
        assertEquals("a", preceding)
        assertEquals(listOf("compose good", "finish", "commita"), writes)
    }

    @Test fun changingEditorDiscardsPendingGestureAndQueuedEnter() {
        stroke()
        glide.tap { writes.add("enter") }
        glide.reset()
        editor = connection()
        drain()
        assertTrue(writes.isEmpty())
    }

    @Test fun evenWithoutResetNeverRetargetQueuedEdits() {
        stroke()
        glide.tap { writes.add("letter") }
        editor = connection()
        drain()
        assertTrue(writes.isEmpty())
    }

    @Test fun switchingLayoutsKeepsPendingWordAndTapOrder() {
        stroke()
        glide.leaveLayout()
        glide.tap { writes.add("!") }
        drain()
        assertEquals(listOf("commit good", "!"), writes)
        assertTrue(choices.isEmpty())
    }

    @Test fun movedCursorAndModifiedWordsCannotBeReplaced() {
        stroke()
        drain()
        confirm()
        glide.selection(8, 8, 4, 9)
        assertFalse(glide.replace("god"))
        preceding = "very"
        stroke()
        drain()
        confirm()
        preceding = "very cool"
        assertFalse(glide.replace("god"))
        assertEquals(listOf("compose good", "finish", "compose good", "finish"), writes)
    }

    @Test fun aRejectedReplacementEndsCompositionBeforeNextTap() {
        stroke()
        drain()
        confirm()
        failCommit = true
        glide.replace("god")
        assertEquals(1, errors)
        assertEquals("finish", writes.last())
        assertTrue(choices.isEmpty())
    }

    @Test fun gesturesRespectLanguageSpecificWordBoundaries() {
        assertEquals("", GlideTyping.prefix("zh", "好"))
        assertEquals("", GlideTyping.prefix("zh", "，"))
        assertEquals(" ", GlideTyping.prefix("hi", "हूँ"))
        assertEquals(" ", GlideTyping.prefix("hi", "ता"))
        assertEquals(" ", GlideTyping.prefix("hi", "।"))
        assertEquals(" ", GlideTyping.prefix("ar", "؟"))
        assertEquals(" ", GlideTyping.prefix("ar", "،"))
        assertEquals(" ", GlideTyping.prefix("fa", "سلام"))
        assertEquals("", GlideTyping.prefix("fa", "می\u200C"))
        assertEquals("", GlideTyping.prefix("en", " "))
    }

    @Test fun queuedInputReadsOnlyTheCurrentEditorWhenAllowed() {
        glide.destroy()
        glide = GlideTyping(
            { "good\t200\ngod\t100".reader().buffered() }, { editor }, { allowed }, { choices = it }, { errors++ },
            worker, openPairs = { "very\tgod\t10".reader().buffered() }
        )
        stroke()
        allowed = false
        drain()
        assertTrue(reads.isEmpty())
        allowed = true
        stroke()
        drain()
        assertEquals(listOf(GlidePairs.WINDOW, 1), reads)
        assertEquals(listOf("compose god"), writes)
    }

    @Test fun noPersonalizedLearningSkipsPreviousWordButKeepsSpacing() {
        glide.destroy()
        var options = EditorInfo.IME_ACTION_SEND
        glide = GlideTyping(
            { "good\t200\ngod\t100".reader().buffered() }, { editor }, { allowed }, { choices = it }, { errors++ },
            worker, openPairs = { "very\tgod\t10".reader().buffered() }, getImeOptions = { options }
        )
        glide.stroke(layout, good, shift = false, caps = false, autoCase = true)
        tap("s")
        options = options or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        drain()
        assertEquals(listOf(1), reads)
        assertEquals("very goods", preceding)
    }

    @Test fun queuedInputRechecksContextPermissionBeforeEachRead() {
        glide.destroy()
        var permission = true
        glide = GlideTyping(
            { "good\t200\ngod\t100".reader().buffered() }, { editor }, { allowed }, { choices = it }, { errors++ },
            worker, openPairs = { "very\tgod\t10".reader().buffered() }, canReadContext = { permission }
        )
        glide.stroke(layout, good, shift = false, caps = false, autoCase = true)
        tap("s")
        permission = false
        drain()
        assertEquals(listOf(1), reads)
        assertEquals("very goods", preceding)
    }

    @Test fun automaticCaseUsesTextAtInsertionAndCapitalizesAllSuggestions() {
        preceding = ""
        glide.stroke(layout, good, shift = false, caps = false, autoCase = true)
        glide.stroke(layout, good, shift = false, caps = false, autoCase = true)
        tap(".")
        glide.stroke(layout, good, shift = false, caps = false, autoCase = true)
        drain()
        assertEquals("Good good. Good", preceding)
        glide.selection(15, 15, 10, 15)
        assertEquals(listOf("Good", "God"), choices)
        assertEquals(List(3) { SentenceCapitalization.WINDOW }, reads)
    }

    @Test fun implicitSpaceEndsSentencesAfterNumbersAndAddresses() {
        for (sentence in listOf("It costs 3.", "Email me@example.org.")) {
            preceding = sentence
            glide.stroke(layout, good, shift = false, caps = false, autoCase = true)
            drain()
            assertEquals("$sentence Good", preceding)
            assertTrue(glide.finishComposition())
        }
    }

    @Test fun explicitLowercaseOverridesEnglishContractionForOneWord() {
        preceding = ""
        val keys = listOf(GlidePoint(7f, 0f), GlidePoint(7.5f, 2f))
        val shift = LetterShift()
        shift.sentenceStart = true
        shift.tap()
        glide.stroke(layout, keys, shift.forcedUpper, shift.locked, shift.automatic, forceLower = shift.forcedLower)
        shift.consume()
        glide.stroke(layout, keys, shift.forcedUpper, shift.locked, shift.automatic, forceLower = shift.forcedLower)
        drain()
        assertEquals("i'm I'm", preceding)
    }

    @Test fun missingContextKeepsLowercaseButHonorsManualShiftAndCapsLock() {
        preceding = ""
        failRead = true
        glide.stroke(layout, good, shift = false, caps = false, autoCase = true)
        tap(" ")
        glide.stroke(layout, good, shift = true, caps = false)
        tap(" ")
        glide.stroke(layout, good, shift = true, caps = true)
        drain()
        assertEquals("good Good GOOD", preceding)
    }

    @Test fun longGestureKeepsBothEndsAndStaysBounded() {
        val points = ArrayList<GlidePoint>()
        for (i in 0..5000) {
            points.add(GlidePoint(i.toFloat(), 0f))
            thinLongStroke(points)
            assertTrue(points.size <= 768)
            assertEquals(0f, points.first().x, 0f)
            assertEquals(i.toFloat(), points.last().x, 0f)
        }
        assertTrue(points.zipWithNext().all { (a, b) -> a.x < b.x })
    }

    @Test fun sensitiveFieldsAndTerminalAreTapOnly() {
        val text = InputType.TYPE_CLASS_TEXT
        assertTrue(GlideTyping.accepts(text or InputType.TYPE_TEXT_FLAG_MULTI_LINE, false))
        assertFalse(GlideTyping.accepts(text, true))
        for (type in listOf(
            text or InputType.TYPE_TEXT_VARIATION_PASSWORD,
            text or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            text or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
            text or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS,
            InputType.TYPE_CLASS_NUMBER, InputType.TYPE_CLASS_PHONE, InputType.TYPE_NULL
        )) assertFalse(GlideTyping.accepts(type, false))
        stroke()
        allowed = false
        drain()
        assertTrue(writes.isEmpty())
    }
}
