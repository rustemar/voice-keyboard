package com.tyraen.voicekeyboard.feature.ime

import android.content.Context
import android.widget.Toast
import com.tyraen.voicekeyboard.R
import com.tyraen.voicekeyboard.core.config.ClipboardHistoryPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One queue for capture, reads and edits, including when the IME view is recreated. */
internal class KeyboardClipboard(context: Context) {
    private val preferences = ClipboardHistoryPreferences(context)
    private val store = ClipboardHistoryStore(context)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val app = context.applicationContext
    private var closed = false
    var onChange: (() -> Unit)? = null
    val configured get() = preferences.configured
    val enabled get() = preferences.enabled

    companion object {
        @OptIn(ExperimentalCoroutinesApi::class)
        private val io = Dispatchers.IO.limitedParallelism(1)
    }

    fun setEnabled(value: Boolean) { preferences.enabled = value }

    fun observeEnabled(onChange: () -> Unit): () -> Unit = preferences.observeEnabled(onChange)

    fun excludeCurrent() = preferences.excludeCurrent()

    fun capture(text: CharSequence?, timestamp: Long?, changed: Boolean) {
        if (text.isNullOrEmpty() || !preferences.acceptsClip(timestamp, changed)) return
        if (text.length > ClipboardHistoryStore.MAX_CHARS) {
            if (changed) Toast.makeText(app, R.string.clipboard_history_too_long, Toast.LENGTH_SHORT).show()
            return
        }
        val plain = text.toString()
        run({ capture(plain, timestamp) }) { if (it) onChange?.invoke() }
    }

    fun <T> run(action: ClipboardHistoryStore.() -> T, done: (T) -> Unit = {}) {
        if (closed) return
        scope.launch {
            val result = try {
                withContext(io) { store.action() }
            } catch (_: RuntimeException) {
                // SQLite and editor exceptions can include private data.
                if (!closed) Toast.makeText(app, R.string.clipboard_history_error, Toast.LENGTH_SHORT).show()
                return@launch
            }
            if (!closed) done(result)
        }
    }

    fun close() {
        closed = true
        onChange = null
        scope.launch(io) { store.close() }
    }
}
