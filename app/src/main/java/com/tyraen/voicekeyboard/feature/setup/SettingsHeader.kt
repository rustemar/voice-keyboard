package com.tyraen.voicekeyboard.feature.setup

import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.LayoutRes
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import com.tyraen.voicekeyboard.R

/** Outside the scrolling form. Use the same guards and history as Android Back. */
internal class SettingsHeader(host: AppCompatActivity) : LinearLayout(host) {
    private val title: TextView

    init {
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = (56 * resources.displayMetrics.density + .5f).toInt()
        host.layoutInflater.inflate(R.layout.settings_header, this, true)
        findViewById<View>(R.id.settingsBack).apply {
            ViewCompat.setTooltipText(this, contentDescription)
            setOnClickListener { host.onBackPressedDispatcher.onBackPressed() }
        }
        title = findViewById(R.id.settingsHeaderTitle)
        ViewCompat.setAccessibilityHeading(title, true)
    }

    fun setTitle(@StringRes res: Int) = setTitle(context.getString(res))

    fun setTitle(label: CharSequence) {
        title.text = label
        ViewCompat.setAccessibilityPaneTitle(this, label)
    }
}

internal fun AppCompatActivity.setSettingsContent(
    @LayoutRes content: Int,
    @StringRes title: Int? = null
): SettingsHeader {
    val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    val header = SettingsHeader(this)
    if (title == null) header.visibility = View.GONE else header.setTitle(title)
    root.addView(header, MATCH_PARENT, WRAP_CONTENT)
    root.addView(layoutInflater.inflate(content, root, false), LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
    setContentView(root)
    return header
}
