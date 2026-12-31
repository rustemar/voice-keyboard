package com.tyraen.voicekeyboard.feature.setup

import android.content.Context
import android.view.View
import android.widget.LinearLayout
import com.tyraen.voicekeyboard.R
import kotlin.math.roundToInt

/** One surface per set of related actions. Dividers align with the labels after the icons. */
internal class SettingsGroup(context: Context) : LinearLayout(context) {
    init {
        orientation = VERTICAL
        setBackgroundResource(R.drawable.settings_group)
        clipToOutline = true
    }

    fun addAction(action: View, hasIcon: Boolean) {
        if (childCount > 0) {
            addView(View(context).apply { setBackgroundResource(R.color.divider) },
                LayoutParams(LayoutParams.MATCH_PARENT, dp(1)).apply {
                    marginStart = dp(if (hasIcon) 52 else 16)
                    marginEnd = dp(16)
                })
        }
        addView(action, LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()
}
