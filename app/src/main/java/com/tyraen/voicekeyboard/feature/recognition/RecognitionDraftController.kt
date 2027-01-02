package com.tyraen.voicekeyboard.feature.recognition

import android.view.MotionEvent
import android.view.View
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.doOnPreDraw

/** Binds the live preview card in the dictation sheet to the streamed draft text. */
internal class RecognitionDraftController(
    private val card: View,
    private val viewport: ScrollView,
    private val words: TextView
) {
    private var touching = false
    private var follow = true
    private var updating = false

    init {
        viewport.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> touching = true
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> touching = false
            }
            false
        }
        viewport.viewTreeObserver.addOnScrollChangedListener {
            if (!updating || touching) follow = !viewport.canScrollVertically(1)
        }
    }

    fun render(value: String?) {
        if (value == null) {
            card.visibility = View.GONE
            words.text = ""
            viewport.scrollTo(0, 0)
            follow = true
            touching = false
            updating = false
            return
        }
        if (card.visibility != View.VISIBLE) {
            card.visibility = View.VISIBLE
            follow = true
        }
        updating = true
        words.text = value
        viewport.doOnPreDraw {
            if (viewport.isShown && follow && !touching) viewport.scrollTo(0, words.height)
            updating = false
        }
    }
}
