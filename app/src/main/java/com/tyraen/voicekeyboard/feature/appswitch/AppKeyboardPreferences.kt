package com.tyraen.voicekeyboard.feature.appswitch

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ComponentName
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.view.accessibility.AccessibilityManager

class AppKeyboardPreferences(context: Context) {
    private val app = context.applicationContext
    private val preferences = app.getSharedPreferences("app_keyboards", Context.MODE_PRIVATE)

    var isEnabled: Boolean
        get() = preferences.getBoolean(ENABLED, false)
        set(value) { preferences.edit().putBoolean(ENABLED, value).apply() }

    val selectedPackages: Set<String>
        get() = preferences.getStringSet(PACKAGES, null).orEmpty().toSet()

    fun setSelectedPackages(packages: Set<String>) {
        preferences.edit().putStringSet(PACKAGES, packages.toSet()).apply()
    }

    fun isServiceEnabled(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
        val manager = app.getSystemService(AccessibilityManager::class.java) ?: return false
        val service = ComponentName(app, AppKeyboardService::class.java)
        return manager.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
            .any { ComponentName.unflattenFromString(it.id) == service }
    }

    internal fun register(listener: SharedPreferences.OnSharedPreferenceChangeListener) =
        preferences.registerOnSharedPreferenceChangeListener(listener)

    internal fun unregister(listener: SharedPreferences.OnSharedPreferenceChangeListener) =
        preferences.unregisterOnSharedPreferenceChangeListener(listener)

    internal fun readSession(): AppKeyboardSession? {
        val pkg = preferences.getString("active_selected_app", null) ?: return null
        return AppKeyboardSession(pkg, preferences.getString("previous_ime", null))
    }

    internal fun saveSession(session: AppKeyboardSession?): Boolean = preferences.edit()
        .putString("active_selected_app", session?.packageName)
        .putString("previous_ime", session?.previousIme)
        .commit()

    internal companion object {
        const val ENABLED = "enabled"
        const val PACKAGES = "selected_packages"
    }
}
