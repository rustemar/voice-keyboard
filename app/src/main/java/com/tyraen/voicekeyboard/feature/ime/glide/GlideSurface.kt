package com.tyraen.voicekeyboard.feature.ime.glide

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.view.MotionEvent
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.core.content.ContextCompat
import com.tyraen.voicekeyboard.R
import com.tyraen.voicekeyboard.feature.ime.QuickCorrectionLayout
import kotlin.math.roundToInt

/** Keeps native Button handling (including long press and accessibility) up to a deliberate slide. */
internal class GlideSurface(
    context: Context,
    private val activeLayout: () -> QuickCorrectionLayout?,
    private val onGlideStarted: () -> Unit,
    private val onStroke: (List<GlidePoint>) -> Unit
) : LinearLayout(context) {
    private val trail = Path()
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = 6f * resources.displayMetrics.density
        color = ContextCompat.getColor(context, R.color.mic_idle)
        alpha = 175
    }
    private var originX = 0f
    private var originY = 0f
    private var pitchX = 0f
    private var pitchY = 0f
    private val trace = ArrayList<GlidePoint>()
    private var gliding = false
    private var discard = false

    /** Shared with the ScrollView, so reserve vertical swipes for scrolling if rows are clipped. */
    private fun start(x: Float, y: Float): Boolean {
        val layout = activeLayout() ?: return false
        val row = getChildAt(childCount - layout.rows.size) as? ViewGroup ?: return false
        val first = row.getChildAt(0) ?: return false
        val second = row.getChildAt(1) ?: return false
        pitchX = (second.left - first.left).toFloat()
        pitchY = row.height.toFloat()
        if (pitchX <= 0 || pitchY <= 0) return false
        originX = first.left + first.width * .5f
        originY = row.top + first.height * .5f
        val point = normalize(x, y)
        val index = point.y.roundToInt()
        val letters = layout.rows.getOrNull(index) ?: return false
        val left = (layout.rows.first().size - letters.size) * .5f
        if (point.x < left - .5f || point.x > left + letters.size - .5f) return false
        trace.add(point)
        trail.moveTo(x, y)
        return true
    }

    private fun normalize(x: Float, y: Float) = GlidePoint((x - originX) / pitchX, (y - originY) / pitchY)

    private fun append(x: Float, y: Float) {
        val point = normalize(x, y)
        if (point.distanceSquared(trace.last()) < .0064f) return
        trace.add(point)
        if (thinLongStroke(trace)) {
            trail.rewind()
            trace.forEachIndexed { index, p ->
                val px = originX + p.x * pitchX
                val py = originY + p.y * pitchY
                if (index == 0) trail.moveTo(px, py) else trail.lineTo(px, py)
            }
        } else trail.lineTo(x, y)
        if (!gliding && point.distanceSquared(trace.first()) >= .36f) gliding = true
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        val action = event.actionMasked
        if (action == MotionEvent.ACTION_DOWN) {
            clear()
            if (start(event.x, event.y)) {
                parent.requestDisallowInterceptTouchEvent(true)
                super.dispatchTouchEvent(event)
                return true
            }
        }
        if (discard) return true
        if (trace.isEmpty()) return super.dispatchTouchEvent(event)

        if (event.pointerCount != 1 || action == MotionEvent.ACTION_CANCEL || activeLayout() == null) {
            val owned = gliding
            clear()
            discard = owned && action != MotionEvent.ACTION_CANCEL
            return owned || super.dispatchTouchEvent(event)
        }

        val wasGliding = gliding
        for (i in 0 until event.historySize) append(event.getHistoricalX(i), event.getHistoricalY(i))
        append(event.x, event.y)
        if (!wasGliding && gliding) {
            onGlideStarted()
            val cancel = MotionEvent.obtain(event)
            cancel.action = MotionEvent.ACTION_CANCEL
            super.dispatchTouchEvent(cancel)
            cancel.recycle()
        }
        if (!gliding) {
            super.dispatchTouchEvent(event)
            if (action == MotionEvent.ACTION_UP) clear()
        } else if (action == MotionEvent.ACTION_UP) {
            val result = trace.toList()
            clear()
            onStroke(result)
        } else {
            invalidate()
        }
        return true
    }

    fun cancelStroke() {
        if (trace.isEmpty()) return
        if (!gliding) {
            val cancel = MotionEvent.obtain(0, 0, MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
            super.dispatchTouchEvent(cancel)
            cancel.recycle()
        }
        clear()
        discard = true
    }

    private fun clear() {
        if (gliding) invalidate()
        gliding = false
        discard = false
        trace.clear()
        trail.rewind()
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        if (gliding) canvas.drawPath(trail, ink)
    }
}

// High-rate devices can deliver a burst of historical points in a single event.
// Compact at 769 samples, keeping both endpoints instead of losing the word.
internal fun thinLongStroke(trace: ArrayList<GlidePoint>): Boolean {
    if (trace.size <= 768) return false
    var write = 1
    for (read in 2 until trace.lastIndex step 2) trace[write++] = trace[read]
    trace[write++] = trace.last()
    trace.subList(write, trace.size).clear()
    return true
}
