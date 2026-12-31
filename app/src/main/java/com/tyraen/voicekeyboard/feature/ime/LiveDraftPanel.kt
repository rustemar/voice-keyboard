package com.tyraen.voicekeyboard.feature.ime

import android.content.Context
import android.view.Gravity
import android.view.MotionEvent
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.doOnPreDraw
import com.tyraen.voicekeyboard.R
import kotlin.math.roundToInt

/** A read-only view of the current microphone session. It never has an editor connection. */
internal class LiveDraftPanel(context: Context, singleLine: Boolean) : LinearLayout(context) {
    constructor(context: Context) : this(context, false)

    private val pad = (8 * resources.displayMetrics.density).roundToInt()
    private val words = TextView(context).apply {
        textSize = 16f
        includeFontPadding = false
        textDirection = TEXT_DIRECTION_FIRST_STRONG
        textAlignment = TEXT_ALIGNMENT_TEXT_START
        setTextColor(ContextCompat.getColor(context, R.color.key_text))
        isSaveEnabled = false
        setPadding(0, 0, pad, 0)
    }
    private var touching = false
    private var follow = true
    private var updating = false
    private val viewport = object : ScrollView(context) {
        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> touching = true
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> touching = false
            }
            return super.dispatchTouchEvent(event)
        }

        override fun onScrollChanged(x: Int, y: Int, oldX: Int, oldY: Int) {
            super.onScrollChanged(x, y, oldX, oldY)
            if (!updating || touching) follow = !canScrollVertically(1)
        }
    }

    init {
        gravity = Gravity.CENTER_VERTICAL
        visibility = GONE
        isSaveEnabled = false
        setPadding(pad, pad / 2, pad, 0)
        addView(TextView(context).apply {
            setText(R.string.live_draft_label)
            textSize = 13f
            maxWidth = resources.displayMetrics.widthPixels / 3
            setTextColor(ContextCompat.getColor(context, R.color.settings_accent))
            setPadding(0, 0, pad, 0)
        }, LayoutParams(-2, -2))
        viewport.isVerticalScrollBarEnabled = true
        viewport.addView(words, -1, -2)
        val lines = if (singleLine || resources.configuration.screenHeightDp <= 420) 1 else 2
        addView(viewport, LayoutParams(0, words.lineHeight * lines, 1f))
    }

    fun render(value: String?) {
        if (value == null) {
            visibility = GONE
            words.text = ""
            follow = true
            touching = false
            return
        }
        if (value.isBlank() && visibility != VISIBLE) return
        visibility = VISIBLE
        updating = true
        words.text = value
        viewport.doOnPreDraw {
            if (isShown && follow && !touching) viewport.scrollTo(0, words.height)
            updating = false
        }
    }
}
