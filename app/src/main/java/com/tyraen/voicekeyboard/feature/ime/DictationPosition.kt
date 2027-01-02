package com.tyraen.voicekeyboard.feature.ime

/** RAM only. A parked retry in this process must keep both checks or neither. */
internal data class DictationOrigin(val session: Long?, val anchor: DictationAnchor?)

/** Shared by overlapping captures. Never retain a view, connection, selection or editor text. */
class DictationAnchor internal constructor(internal val target: DictationTarget, valid: Boolean) {
    internal var valid = valid
        private set

    internal fun revoke() { valid = false }
}

/**
 * Main-thread tracker owned by the IME, across panel rebuilds. Only Android's selection
 * metadata is needed. A return to a previous offset never restores an old capture.
 */
internal class DictationPosition {
    private var start = -1
    private var end = -1
    private var composing = false
    var anchor: DictationAnchor? = null
        private set
    private val pending = ArrayDeque<Int>()

    /** Inserting into an offsetless host is compatible with ordinary dictation. Sending is stricter. */
    val canAutoSend: Boolean
        get() = start >= 0 && end >= 0 && anchor?.target == DictationTarget.EDITOR && anchor?.valid == true

    val draftOffset: Int? get() = start.takeIf { canAutoSend && start == end && !composing && pending.isEmpty() }

    fun acknowledgeDraft(cursor: Int) {
        start = cursor
        end = cursor
    }

    fun reset(start: Int = -1, end: Int = -1) {
        edited()
        composing = false
        this.start = start
        this.end = end
    }

    /** A user edit (including a glide) can precede its selection callback. */
    fun edited() {
        anchor?.revoke()
        anchor = null
        pending.clear()
    }

    fun capture(target: DictationTarget, requireSelection: Boolean = true): DictationAnchor {
        // Termux exposes no cursor (-1, -1). Respect explicit direct insertion
        // while the same terminal session remains untouched. Delivery still
        // checks the target, review setting, pipeline outcome and safe characters.
        // Ordinary dictation also works in editors that omit selection metadata but provide
        // both spacing reads. Still track manual edits, visibility and any later callbacks.
        val noOffsets = start == -1 && end == -1 &&
            (target == DictationTarget.TERMINAL_DIRECT || !requireSelection)
        if (!noOffsets && (start < 0 || end < 0)) return DictationAnchor(target, false)
        anchor?.let {
            if (it.target == target) return it
            it.revoke()
        }
        return DictationAnchor(target, true).also { anchor = it }
    }

    /**
     * An earlier dictation may arrive during a new recording. Expect its actual padded UTF-16
     * length, replacing any existing selection. An editor may batch several acknowledgements.
     */
    fun commit(length: Int, insert: () -> Boolean): Boolean {
        val offset = pending.lastOrNull() ?: minOf(start, end)
        if (offset >= 0) {
            // Bound state even if a host accepts writes but never updates its selection.
            if (pending.size >= 16 || length > Int.MAX_VALUE - offset) reset()
            else pending.addLast(offset + length)
        }
        var accepted = false
        try {
            accepted = insert()
            return accepted
        } finally {
            if (!accepted) reset()
        }
    }

    fun selection(
        oldStart: Int, oldEnd: Int, newStart: Int, newEnd: Int,
        candidatesStart: Int = -1, candidatesEnd: Int = -1
    ) {
        val moved = start != newStart || end != newEnd
        // Some WebViews and terminal hosts repeat the same "no cursor" report. A transition
        // to or from a known position, inconsistent history or composition still revokes it.
        if (!moved && start == -1 && end == -1 && oldStart == -1 && oldEnd == -1 &&
            candidatesStart == -1 && candidatesEnd == -1) return
        val hasComposition = candidatesStart >= 0 && candidatesEnd > candidatesStart
        if (newStart < 0 || newEnd < 0 || oldStart != start || oldEnd != end || hasComposition) {
            reset(newStart, newEnd)
        } else if (moved || pending.firstOrNull() == newStart) {
            val index = if (newStart == newEnd) pending.indexOf(newStart) else -1
            if (index < 0) edited() else repeat(index + 1) { pending.removeFirst() }
            start = newStart
            end = newEnd
        }
        composing = hasComposition
    }
}
