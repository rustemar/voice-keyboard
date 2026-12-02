package com.tyraen.voicekeyboard.feature.appswitch

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.inputmethod.InputMethodManager
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import com.tyraen.voicekeyboard.core.logging.DiagnosticLog
import com.tyraen.voicekeyboard.feature.ime.DictationInputMethod

@RequiresApi(Build.VERSION_CODES.R)
class AppKeyboardService : AccessibilityService() {
    private val preferences by lazy { AppKeyboardPreferences(this) }
    private val switching by lazy {
        AppKeyboardSwitching(
            ComponentName(this, DictationInputMethod::class.java).flattenToShortString(),
            preferences::readSession, preferences::saveSession, ::switchIme, ::isImeEnabled
        )
    }

    private var connected = false
    private var selectedApps = emptySet<String>()
    private val preferenceListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == AppKeyboardPreferences.ENABLED || key == AppKeyboardPreferences.PACKAGES) {
            updateConfiguration()
        }
    }
    private val imeObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
            if (connected && preferences.readSession() != null) switching.imeChanged(currentIme())
        }
    }
    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_SCREEN_OFF && preferences.readSession() != null) {
                switching.leave(currentIme())
            }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        if (!connected) {
            connected = true
            preferences.register(preferenceListener)
            contentResolver.registerContentObserver(
                Settings.Secure.getUriFor(Settings.Secure.DEFAULT_INPUT_METHOD), false, imeObserver
            )
            ContextCompat.registerReceiver(this, screenReceiver, IntentFilter(Intent.ACTION_SCREEN_OFF),
                ContextCompat.RECEIVER_NOT_EXPORTED)
        }
        updateConfiguration()
    }

    private fun updateConfiguration() {
        selectedApps = if (preferences.isEnabled) preferences.selectedPackages else emptySet()
        val types = if (selectedApps.isEmpty()) 0 else AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        serviceInfo?.let { info ->
            if (info.eventTypes != types) {
                info.eventTypes = types
                serviceInfo = info
            }
        }
        val session = preferences.readSession() ?: return
        if (session.packageName !in selectedApps || !isUnlockedAndInteractive()) {
            switching.leave(currentIme())
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (!connected || selectedApps.isEmpty() || event == null ||
            event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
            event.contentChangeTypes != AccessibilityEvent.CONTENT_CHANGE_TYPE_UNDEFINED ||
            !isUnlockedAndInteractive()) return

        val pkg = event.packageName?.toString() ?: return
        if (pkg !in selectedApps && preferences.readSession() == null) return
        // Android also sends this event for dialogs, IME windows, popup menus and panes.
        // Only a registered Activity establishes a new app visit. Never request event text,
        // the source node, window content or a list of installed apps.
        val activityClass = event.className?.toString() ?: return
        if (!isActivity(pkg, activityClass)) return
        if (pkg in selectedApps) switching.enter(pkg, currentIme())
        else switching.leave(currentIme())
    }

    private fun isUnlockedAndInteractive() =
        getSystemService(PowerManager::class.java)?.isInteractive == true &&
            getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == false

    @Suppress("DEPRECATION")
    private fun isActivity(pkg: String, className: String): Boolean = try {
        packageManager.getActivityInfo(ComponentName(pkg, className), 0)
        true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }

    private fun currentIme(): String? =
        Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)

    private fun switchIme(id: String): Boolean = try {
        softKeyboardController.switchToInputMethod(id)
    } catch (e: RuntimeException) {
        DiagnosticLog.recordFailure("AppKeyboard", "Keyboard switch failed", e)
        false
    }

    private fun isImeEnabled(id: String): Boolean =
        getSystemService(InputMethodManager::class.java)?.enabledInputMethodList?.any { it.id == id } != false

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean {
        disconnect()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        disconnect()
        super.onDestroy()
    }

    private fun disconnect() {
        if (!connected) return
        connected = false
        preferences.unregister(preferenceListener)
        contentResolver.unregisterContentObserver(imeObserver)
        unregisterReceiver(screenReceiver)
        if (preferences.readSession() != null) switching.leave(currentIme())
    }
}
