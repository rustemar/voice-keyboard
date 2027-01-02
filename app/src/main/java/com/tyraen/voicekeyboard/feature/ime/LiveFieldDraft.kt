package com.tyraen.voicekeyboard.feature.ime

import android.view.inputmethod.InputConnection

/**
 * One recording owns at most one Android composing range. Never delete surrounding text
 * or try to reconstruct a missing range from the cursor. A lost range revokes delivery
 * so the queue can retain the final transcript instead of inserting a second copy.
 */
internal class LiveFieldDraft(
    val workId: String,
    private val editor: InputConnection,
    private val position: DictationPosition,
    private val origin: Int,
    private val current: () -> Boolean
) {
    private val anchor = position.anchor
    private var provisional = ""
    private var confirmed = false
    private var leading = ""
    private var finished = false
    private var speech = ""
    // TinyASR revises the whole utterance. Keep literal keystrokes separate from
    // speech and replay them at the spoken word boundary where they were typed.
    private val edits = sortedMapOf<Int, String>()
    private val word = Regex("""\S+""")

    private fun render(words: String): String {
        if (edits.isEmpty()) return words
        if (words.isEmpty()) return edits.values.joinToString("")
        val ends = word.findAll(words).map { it.range.last + 1 }.toList()
        return buildString {
            var offset = 0
            for ((count, literal) in edits) {
                val boundary = if (count == 0) 0 else ends.getOrNull(count - 1) ?: words.length
                if (boundary > offset) append(words, offset, boundary)
                offset = maxOf(offset, boundary)
                append(literal)
                if (literal.last().isWhitespace()) {
                    while (offset < words.length && words[offset].isWhitespace()) offset++
                } else if (count == 0 && words.first().isLetterOrDigit()) append(' ')
            }
            append(words, offset, words.length)
        }
    }

    fun insertManual(text: String): Boolean {
        if (!valid() || text.isEmpty()) return false
        return try {
            if (provisional.isEmpty()) {
                if (position.draftOffset != origin || !editor.getSelectedText(0).isNullOrEmpty()) return false
            } else if (!matches()) return false
            val count = word.findAll(speech).count()
            val literal = edits[count].orEmpty() + text
            val next = provisional + text
            if (!valid() || !editor.setComposingText(next, 1)) return false
            edits[count] = literal
            provisional = next
            confirmed = false
            true
        } catch (_: RuntimeException) {
            false
        }
    }

    private fun valid() = !finished && anchor?.valid == true && current()

    fun selection(start: Int, end: Int, from: Int, to: Int): Boolean {
        if (finished || provisional.isEmpty()) return false
        if (from != origin || to != origin + provisional.length || start != to || end != to) {
            abandon()
            return false
        }
        confirmed = true
        position.acknowledgeDraft(to)
        return true
    }

    private fun matches(): Boolean = confirmed && valid() &&
        editor.getTextBeforeCursor(provisional.length, 0)?.toString() == provisional &&
        editor.getSelectedText(0).isNullOrEmpty() && valid()

    fun show(words: String): Boolean {
        if (!valid()) return false
        if (words.isBlank()) {
            // A decoder reset withdraws the current draft. Further words use the keyboard.
            if (provisional.isNotEmpty()) finish("", false)
            return false
        }
        return try {
            if (provisional.isEmpty()) {
                val before = editor.getTextBeforeCursor(1, 0) ?: return false
                if (!editor.getSelectedText(0).isNullOrEmpty() || !valid() || position.draftOffset != origin) return false
                leading = if (DictationSpacing.decide(before, null, false).leading) " " else ""
            } else {
                if (!confirmed) return true
                if (!matches()) {
                    abandon()
                    return false
                }
            }
            speech = words
            val next = leading + render(words)
            if (next == provisional) return true
            if (!editor.setComposingText(next, 1)) {
                abandon()
                return false
            }
            // Some hosts omit selection callbacks for corrections of the same length.
            confirmed = next.length == provisional.length
            provisional = next
            true
        } catch (_: RuntimeException) {
            abandon()
            false
        }
    }

    /** null means no provisional write was made. Use the ordinary insertion path. */
    fun finish(text: String, trailing: Boolean): Boolean? {
        if (finished || provisional.isEmpty()) return null
        return try {
            if (!matches()) return false
            val after = editor.getTextAfterCursor(1, 0) ?: return false
            if (!valid()) return false
            val suffix = if (DictationSpacing.decide(null, after, trailing).trailing) " " else ""
            val rendered = render(text)
            val replacement = if (text.isEmpty()) rendered else leading + rendered +
                if (rendered.lastOrNull()?.isWhitespace() == true) "" else suffix
            val accepted = position.commit(replacement.length - provisional.length) {
                editor.commitText(replacement, 1)
            }
            finished = accepted
            accepted
        } catch (_: RuntimeException) {
            false
        } finally {
            if (!finished) abandon()
        }
    }

    fun abandon() {
        if (finished) return
        finished = true
        if (provisional.isEmpty()) return
        anchor?.revoke()
        try {
            if (current()) editor.finishComposingText()
        } catch (_: RuntimeException) {
            // An editor may already be disconnected.
        }
    }
}
