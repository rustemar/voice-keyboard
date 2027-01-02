package com.tyraen.voicekeyboard.core.ui

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.WindowManager
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import kotlin.math.roundToInt

internal data class SavedImeHeight(val heightPx: Int, val displayHeightPx: Int)

/** Pure sizing rules for the external dictation sheet. All values are pixels unless named Dp. */
internal object RecognitionSheetMetrics {
    /** SwiftKey height measured on the Redmi Note 13: 1278 px at 440 dpi including the IME inset. */
    const val FALLBACK_HEIGHT_DP = 464.7f
    const val MAX_DISPLAY_FRACTION = 0.65f
    private const val MIN_HEIGHT_DP = 160f

    fun resolveHeightPx(
        observedPx: Int?,
        saved: SavedImeHeight?,
        density: Float,
        displayHeightPx: Int
    ): Int {
        val safeDensity = if (density.isFinite() && density > 0f) density else 1f
        val fallbackPx = (FALLBACK_HEIGHT_DP * safeDensity).roundToInt()
        val savedPx = saved
            ?.takeIf { it.heightPx > 0 && it.displayHeightPx > 0 && it.heightPx < it.displayHeightPx }
            ?.let {
                if (displayHeightPx > 0 && displayHeightPx != it.displayHeightPx) {
                    (it.heightPx.toDouble() * displayHeightPx / it.displayHeightPx).roundToInt()
                } else {
                    it.heightPx
                }
            }
        val chosen = observedPx?.takeIf { it > 0 } ?: savedPx ?: fallbackPx
        val minPx = (MIN_HEIGHT_DP * safeDensity).roundToInt()
        if (displayHeightPx <= 0) return chosen.coerceAtLeast(minPx)
        val limit = minOf(displayHeightPx, maxOf((displayHeightPx * MAX_DISPLAY_FRACTION).roundToInt(), 1))
        val lower = minOf(minPx, limit)
        return chosen.coerceIn(lower, limit)
    }
}

/**
 * Remembers the real IME height observed while a keyboard is open over any Voice Keyboard screen.
 * RecognitionActivity uses the height saved for the current IME so the dictation panel replaces the
 * keyboard slot exactly, with a measured fallback when no keyboard height has been seen yet.
 */
object ImeHeightTracker {
    private const val PREFS = "recognition_sheet_metrics"
    private const val PREFIX_HEIGHT = "ime_height_px:"
    private const val PREFIX_DISPLAY = "ime_display_height_px:"

    fun resolveHeightPx(context: Context, observedPx: Int? = null): Int {
        val id = currentImeId(context)
        val prefs = prefs(context)
        val height = prefs.getInt(PREFIX_HEIGHT + id, 0)
        val display = prefs.getInt(PREFIX_DISPLAY + id, 0)
        val saved = if (height > 0 && display > 0) SavedImeHeight(height, display) else null
        return RecognitionSheetMetrics.resolveHeightPx(
            observedPx,
            saved,
            context.resources.displayMetrics.density,
            displayHeightPx(context)
        )
    }

    fun record(context: Context, heightPx: Int) {
        if (heightPx <= 0) return
        val displayHeight = displayHeightPx(context)
        if (displayHeight <= 0 || heightPx >= displayHeight) return
        val prefs = prefs(context)
        val heightKey = PREFIX_HEIGHT + currentImeId(context)
        val displayKey = PREFIX_DISPLAY + currentImeId(context)
        if (prefs.getInt(heightKey, 0) == heightPx && prefs.getInt(displayKey, 0) == displayHeight) return
        prefs.edit()
            .putInt(heightKey, heightPx)
            .putInt(displayKey, displayHeight)
            .apply()
    }

    fun observe(activity: Activity) {
        // Read insets after layout instead of installing a listener on DecorView. Replacing the
        // window's listener would bypass DecorView's own system-bar/IME fitting for every screen.
        val decor = activity.window.decorView
        val capture = {
            val ime = ViewCompat.getRootWindowInsets(decor)
                ?.getInsets(WindowInsetsCompat.Type.ime())?.bottom ?: 0
            if (ime > 0) record(activity, ime)
        }
        decor.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> capture() }
        decor.viewTreeObserver.addOnGlobalLayoutListener { capture() }
    }

    fun activityCallbacks(): Application.ActivityLifecycleCallbacks =
        object : Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
                observe(activity)
            }

            override fun onActivityStarted(activity: Activity) {}
            override fun onActivityResumed(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivityStopped(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        }

    private fun currentImeId(context: Context): String =
        Settings.Secure.getString(context.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
            ?.takeIf { it.isNotBlank() }
            ?: "default"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun displayHeightPx(context: Context): Int {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            // maximumWindowMetrics stays full-display while a resized window is shrunk by an IME.
            val wm = context.getSystemService(WindowManager::class.java)
            val height = wm?.maximumWindowMetrics?.bounds?.height() ?: 0
            if (height > 0) return height
        }
        return context.resources.displayMetrics.heightPixels
    }
}
