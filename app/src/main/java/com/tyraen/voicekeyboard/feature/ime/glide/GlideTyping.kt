package com.tyraen.voicekeyboard.feature.ime.glide

import android.annotation.SuppressLint
import android.text.InputType
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import com.tyraen.voicekeyboard.feature.ime.DictationSpacing
import com.tyraen.voicekeyboard.feature.ime.EditorField
import com.tyraen.voicekeyboard.feature.ime.QuickCorrectionLayout
import com.tyraen.voicekeyboard.feature.ime.SentenceCapitalization
import java.io.BufferedReader
import java.io.IOException
import java.util.LinkedHashMap
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.withContext

/** A gesture belongs to one editor. No text history, captured gestures or user dictionary on disk. */
internal class GlideTyping(
    private val openDictionary: (String) -> BufferedReader,
    private val connection: () -> InputConnection?,
    private val allowed: () -> Boolean,
    private val showChoices: (List<String>) -> Unit,
    private val unavailable: () -> Unit,
    private val worker: CoroutineDispatcher = Dispatchers.Default,
    private val openPairs: ((String) -> BufferedReader)? = null,
    private val getImeOptions: () -> Int = { 0 },
    private val canReadContext: () -> Boolean = { true }
) {
    private val scope = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob())
    // Keep the two most recently used layouts. Pending strokes retain their own
    // loader even if a quick language switch evicts it from the cache.
    private val dictionaries = LinkedHashMap<String, Deferred<GlideDecoder?>>(4, .75f, true)
    private val input = GlideQueue(scope)
    private var composing: Composition? = null
    private var rejectedFinish: InputConnection? = null
    private var layoutRevision = 0

    private class Composition(
        val owner: InputConnection, val code: String, val prefix: String, val choices: List<String>,
        var confirmed: Boolean = false, var undoRequested: Boolean = false
    ) {
        val text = prefix + choices.first()
    }

    @SuppressLint("InlinedApi") // Honor the bit even on older devices.
    private fun allowsContext() =
        canReadContext() && getImeOptions() and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING == 0

    private fun InputConnection.beforeCursor(length: Int): CharSequence? = try {
        getTextBeforeCursor(length, 0)
    } catch (_: RuntimeException) {
        null
    }

    fun prepare(layout: QuickCorrectionLayout) = dictionaries.getOrPut(layout.code) {
        scope.async(worker) {
            try {
                val pairs = if (GlidePairs.supports(layout.code)) {
                    try {
                        openPairs?.invoke(layout.code)?.useLines { GlidePairs(it) }
                    } catch (_: IOException) {
                        null // The base lexicon is usable without context.
                    }
                } else null
                openDictionary(layout.code).useLines { GlideDecoder(layout, it, pairs) }
            } catch (_: IOException) {
                null
            }
        }
    }.also {
        if (dictionaries.size > 2) dictionaries.remove(dictionaries.keys.first())
    }

    fun stroke(
        layout: QuickCorrectionLayout, points: List<GlidePoint>, shift: Boolean, caps: Boolean,
        autoCase: Boolean = false, forceLower: Boolean = false
    ) {
        val target = connection() ?: return
        val revision = layoutRevision
        val dictionary = prepare(layout)
        input.enqueue {
            val decoder = dictionary.await()
            if (decoder == null) {
                unavailable()
                return@enqueue
            }
            if (target !== connection() || !allowed()) return@enqueue
            // Fetch only at the head of the queue, after the previous word reached
            // this editor. No context request for sensitive fields or other layouts.
            val previous = if (openPairs != null && GlidePairs.supports(layout.code) && allowsContext()) {
                GlidePairs.previous(target.beforeCursor(GlidePairs.WINDOW))
            } else null
            val words = withContext(worker) { decoder.decode(points, previous) }
            if (words.isEmpty() || target !== connection() || !allowed()) return@enqueue
            try {
                target.beginBatchEdit()
                try {
                    if (!finishComposition()) {
                        unavailable()
                        return@enqueue
                    }
                    // A queued stroke may reach the editor after a tap or dictation.
                    val checkCase = autoCase && !forceLower && allowsContext()
                    val before = target.beforeCursor(if (checkCase) SentenceCapitalization.WINDOW else 1)
                    val prefix = prefix(layout.code, before)
                    // The implicit space disambiguates a period after a number or address.
                    val capitalize = shift || (checkCase && SentenceCapitalization.shouldCapitalize(
                        if (prefix.isEmpty()) before else "$before$prefix"
                    ))
                    val choices = words.map {
                        when {
                            caps -> it.uppercase()
                            forceLower -> it
                            capitalize || (layout.code == "en" && it.startsWith("i'")) ->
                                it.replaceFirstChar(Char::uppercaseChar)
                            else -> it
                        }
                    }
                    val word = Composition(target, layout.code, prefix, choices)
                    if (revision != layoutRevision) {
                        // A fast layout switch keeps the word but closes its suggestion strip.
                        if (!target.commitText(word.text, 1)) unavailable()
                    } else if (target.setComposingText(word.text, 1)) {
                        composing = word
                    } else {
                        unavailable()
                    }
                } finally {
                    target.endBatchEdit()
                }
            } catch (_: RuntimeException) {
                finishComposition()
                unavailable()
            }
        }
    }

    fun tap(action: () -> Unit) = tap("", { action() })

    /** A letter after a glide starts a word. Explicitly selecting a candidate lets taps extend it. */
    fun tap(value: String, insert: (String) -> Unit, spaceAfterGlide: Boolean = true) {
        val target = connection()
        input.enqueue {
            if (target !== connection()) return@enqueue
            val active = composing
            if (!finishComposition()) {
                unavailable()
                return@enqueue
            }
            // A cold swipe can still be waiting for its first selection callback.
            val separate = spaceAfterGlide && active != null && target === active.owner &&
                (active.code == "ru" || active.code == "en") && value.singleOrNull()?.isLetter() == true &&
                allowed() && allowsContext() && target.beforeCursor(active.text.length)?.toString() == active.text
            insert(if (separate) " $value" else value)
        }
    }

    /** Only offer replacement after the editor confirms our composition and cursor. */
    fun selection(start: Int, end: Int, from: Int, to: Int) {
        val active = composing ?: return
        if (start != end || end != to || from < 0 || to - from != active.text.length) {
            finishComposition()
        } else if (!active.confirmed) {
            active.confirmed = true
            if (active.undoRequested) replace(null) else showChoices(active.choices)
        }
    }

    fun undo(): Boolean {
        if (input.undoPending()) return true
        // A very fast backspace can arrive before the first selection callback.
        val active = composing ?: return false
        if (!active.confirmed) {
            if (active.undoRequested) {
                finishComposition()
                return false
            }
            active.undoRequested = true
            return true
        }
        return replace(null)
    }

    /** Backspace undoes the last glide (including its implicit space). Never delete by offset. */
    fun replace(choice: String?): Boolean {
        val active = composing ?: return false
        if (!active.confirmed || (choice != null && choice !in active.choices)) return false
        val target = active.owner
        try {
            if (target !== connection() || !allowed() ||
                target.getTextBeforeCursor(active.text.length, 0)?.toString() != active.text
            ) {
                finishComposition()
                return false
            }
            if (target.commitText(if (choice == null) "" else active.prefix + choice, 1)) {
                composing = null
                showChoices(emptyList())
            } else {
                finishComposition()
                unavailable()
            }
        } catch (_: RuntimeException) {
            finishComposition()
            unavailable()
        }
        return true
    }

    fun leaveLayout() {
        layoutRevision++
        finishComposition()
    }

    /** A rejected finish must not let an external transcript overwrite the composed word. */
    fun finishComposition(): Boolean {
        val active = composing
        val owner = active?.owner ?: rejectedFinish ?: return true
        if (active != null) {
            composing = null
            showChoices(emptyList())
        }
        // Retrying needs only the original connection, never its words or choices.
        rejectedFinish = null
        if (owner !== connection()) return active == null
        val finished = try { owner.finishComposingText() } catch (_: RuntimeException) { false }
        if (!finished) rejectedFinish = owner
        return finished
    }

    fun reset() {
        input.clear()
        finishComposition()
    }

    fun destroy() {
        reset()
        rejectedFinish = null
        scope.cancel()
    }

    companion object {
        fun prefix(code: String, before: CharSequence?): String {
            val last = before?.lastOrNull() ?: return ""
            if (code == "zh") return ""
            val mark = when (Character.getType(last)) {
                Character.NON_SPACING_MARK.toInt(), Character.COMBINING_SPACING_MARK.toInt() -> true
                else -> false
            }
            return if (mark || last in "،؛؟।॥" || DictationSpacing.decide(before, null, false).leading) " " else ""
        }

        fun accepts(inputType: Int, terminal: Boolean): Boolean =
            !terminal && inputType and InputType.TYPE_MASK_CLASS == InputType.TYPE_CLASS_TEXT &&
                !EditorField.isPassword(inputType) && inputType and InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS == 0
    }
}
