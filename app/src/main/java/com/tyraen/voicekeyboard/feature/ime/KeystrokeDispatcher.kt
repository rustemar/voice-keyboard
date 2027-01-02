package com.tyraen.voicekeyboard.feature.ime

import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.inputmethod.InputConnection
import android.widget.Toast
import com.tyraen.voicekeyboard.R
import java.util.concurrent.CancellationException

class KeystrokeDispatcher(private val connectionProvider: () -> InputConnection?) {

    private val handler by lazy { Handler(Looper.getMainLooper()) }
    private var repeatRunnable: Runnable? = null

    /** A disappearing editor must not crash the IME or detach its listener from the queue. */
    private inline fun <T> withEditor(action: (InputConnection) -> T): T? {
        val ic = connectionProvider() ?: return null
        return try {
            action(ic)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: RuntimeException) {
            // Never retry on another connection. An editor exception can contain private text.
            null
        }
    }

    fun deleteBack() {
        withEditor { ic ->
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL))
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DEL))
        }
    }

    private var backspaceInterval = BACKSPACE_INITIAL_INTERVAL

    companion object {
        private const val BACKSPACE_INITIAL_DELAY = 500L
        private const val BACKSPACE_INITIAL_INTERVAL = 120L
        private const val BACKSPACE_MIN_INTERVAL = 20L
        private const val BACKSPACE_ACCEL_STEP = 10L
    }

    fun startBackspaceRepeat(deleteImmediately: Boolean = true) {
        stopBackspaceRepeat()
        val owner = connectionProvider() ?: return
        backspaceInterval = BACKSPACE_INITIAL_INTERVAL
        val repeat = object : Runnable {
            override fun run() {
                if (repeatRunnable !== this) return
                if (owner !== connectionProvider()) {
                    repeatRunnable = null
                    return
                }
                deleteBack()
                if (repeatRunnable !== this) return
                if (backspaceInterval > BACKSPACE_MIN_INTERVAL) {
                    backspaceInterval -= BACKSPACE_ACCEL_STEP
                    if (backspaceInterval < BACKSPACE_MIN_INTERVAL) {
                        backspaceInterval = BACKSPACE_MIN_INTERVAL
                    }
                }
                handler.postDelayed(this, backspaceInterval)
            }
        }
        repeatRunnable = repeat
        if (deleteImmediately) deleteBack()
        if (repeatRunnable === repeat) handler.postDelayed(repeat, BACKSPACE_INITIAL_DELAY)
    }

    fun stopBackspaceRepeat() {
        repeatRunnable?.let { handler.removeCallbacks(it) }
        repeatRunnable = null
    }

    fun insertText(text: String): Boolean = withEditor { it.commitText(text, 1) } == true

    /** Terminal editors may expose no cursor context. Never add whitespace or send a key. */
    internal fun insertTerminalText(text: String, position: DictationPosition? = null): Boolean {
        if (!TerminalInput.canInsert(text)) return false
        return withEditor { it.commit(text, position) } == true
    }

    /**
     * Commit a dictated chunk with context-aware padding: a space in front when the cursor sits
     * right after a word, the configured trailing space only when nothing is already there.
     * Returns false if context cannot be read, the connection/session changes, or commit fails,
     * so the caller can retain the text. A remote editor can still ignore an acknowledged commit.
     */
    internal fun insertDictation(
        text: String,
        addTrailingSpace: Boolean,
        position: DictationPosition? = null,
        canInsert: () -> Boolean = { true }
    ): Boolean = withEditor { ic ->
        DictationInsertion.insert(
            text = text,
            addTrailingSpace = addTrailingSpace,
            readBefore = { ic.getTextBeforeCursor(1, 0) },
            readAfter = { ic.getTextAfterCursor(1, 0) },
            canCommit = { connectionProvider() === ic && canInsert() },
            commit = { ic.commit(it, position) }
        )
    } == true

    private fun InputConnection.commit(text: String, position: DictationPosition?) =
        position?.commit(text.length) { commitText(text, 1) } ?: commitText(text, 1)

    /**
     * Type a punctuation mark the way a person would: dictation leaves "hello " behind, and a
     * tap on the period key should produce "hello." rather than "hello .".
     */
    fun insertPunctuation(mark: String) {
        withEditor<Unit> { ic ->
            ic.beginBatchEdit()
            try {
                val before = ic.getTextBeforeCursor(1, 0)
                if (connectionProvider() !== ic) return@withEditor
                if (DictationSpacing.eatsPrecedingSpace(before)) ic.deleteSurroundingText(1, 0)
                if (connectionProvider() === ic) ic.commitText(mark, 1)
            } finally {
                ic.endBatchEdit()
            }
        }
    }

    fun sendEnter() {
        withEditor { ic ->
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
        }
    }

    /** Enter as the field wants it: its editor action (Search, Go, Send…) or a plain Enter key. */
    fun pressEnter(enter: EditorField.Enter) {
        when (enter) {
            EditorField.Enter.NewLine -> sendEnter()
            is EditorField.Enter.Action -> withEditor { it.performEditorAction(enter.id) }
        }
    }

    /**
     * Dispatch an explicit Send action once. A false result must not trigger a fallback: an
     * editor may already have acted on the request. The result only acknowledges dispatch,
     * not delivery of a message. Null retains Ctrl+Enter for the manual Send button only;
     * automatic sending must require a declared action.
     */
    fun pressSend(action: EditorField.Enter.Action?): Boolean = withEditor { ic ->
        if (action != null) ic.performEditorAction(action.id) else sendCtrlEnter(ic)
    } == true

    /** A line break typed as text, for fields where the Enter key runs an action instead. */
    fun insertNewLine() {
        insertText("\n")
    }

    fun sendCtrlEnter(): Boolean = pressSend(null)

    private fun sendCtrlEnter(ic: InputConnection): Boolean {
        val now = android.os.SystemClock.uptimeMillis()
        val downAccepted = ic.sendKeyEvent(
            KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER, 0, KeyEvent.META_CTRL_ON)
        )
        val upAccepted = ic.sendKeyEvent(
            KeyEvent(now, now, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER, 0, KeyEvent.META_CTRL_ON)
        )
        return downAccepted && upAccepted
    }

    fun cutAll(): Boolean = withEditor { ic ->
        val extracted = ic.getExtractedText(android.view.inputmethod.ExtractedTextRequest(), 0)
        !extracted?.text.isNullOrEmpty() &&
            connectionProvider() === ic && ic.performContextMenuAction(android.R.id.selectAll) &&
            connectionProvider() === ic && ic.performContextMenuAction(android.R.id.cut)
    } == true

    fun pasteFromClipboard(context: Context, terminalTarget: Boolean) {
        try {
            pasteCurrentClip(context, terminalTarget)
        } catch (_: RuntimeException) {
            // Clipboard access may be refused or the editor may have gone away. Never retry
            // through a different connection or a less restrictive paste path.
            Toast.makeText(context, R.string.saved_texts_insert_failed, Toast.LENGTH_SHORT).show()
        }
    }

    private fun pasteCurrentClip(context: Context, terminalTarget: Boolean) {
        val connection = connectionProvider() ?: return
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = clipboard.primaryClip ?: return
        if (clip.itemCount == 0 || connectionProvider() !== connection) return
        // Never open a clipboard provider in the keyboard. An ordinary editor can perform its
        // own explicit paste of a document. In a terminal only verified text may be committed.
        val text = clip.getItemAt(0).text?.toString()
        if (terminalTarget && (text == null || !TerminalInput.canInsert(text))) {
            Toast.makeText(context, R.string.terminal_insert_blocked, Toast.LENGTH_LONG).show()
        } else if (text == null) {
            connection.performContextMenuAction(android.R.id.pasteAsPlainText)
        } else if (text.isNotEmpty()) {
            connection.commitText(text, 1)
        }
    }
}
