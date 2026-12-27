package com.tyraen.voicekeyboard.feature.ime.glide

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Main-thread queue. A tap after a cold first swipe must wait for the word to be inserted. */
internal class GlideQueue(private val scope: CoroutineScope) {
    private val pending = ArrayDeque<Job>()

    fun enqueue(action: suspend () -> Unit) {
        val prior = pending.lastOrNull()
        val job = scope.launch(start = CoroutineStart.LAZY) {
            prior?.join()
            action()
        }
        pending.addLast(job)
        job.invokeOnCompletion { pending.remove(job) }
        job.start()
    }

    /** Backspace can undo a stroke before any text has reached the editor. */
    fun undoPending(): Boolean {
        val job = pending.removeLastOrNull() ?: return false
        job.cancel()
        return true
    }

    // Cancel waiters first. Cancelling their predecessor can resume join() immediately.
    fun clear() {
        while (pending.isNotEmpty()) undoPending()
    }
}
