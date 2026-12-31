package com.tyraen.voicekeyboard.feature.setup

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.tyraen.voicekeyboard.BuildConfig
import com.tyraen.voicekeyboard.R
import com.tyraen.voicekeyboard.core.config.PreferenceStore
import java.io.IOException

/** The one place that knows how to obtain RECORD_AUDIO, shared by the setup screen and the keyboard. */
object MicPermission {

    internal val requiresDisclosure: Boolean
        get() = BuildConfig.COMBINED_KEYBOARD || BuildConfig.BUILD_TYPE == "setupPreview"

    internal val privacyUrl: String
        get() {
            val branch = if (BuildConfig.BUILD_TYPE == "localPreview")
                "test-builds/keyboard-2-preview" else "main"
            return "https://github.com/rustemar/voice-keyboard/blob/$branch/PRIVACY.md"
        }

    const val REQUEST_CODE = 100

    fun isGranted(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    /** A failed read is distinct from a first launch. Do not start a consent flow on failure. */
    internal suspend fun disclosureAccepted(activity: Activity, store: PreferenceStore): Boolean? = try {
        store.isMicDisclosureAccepted()
    } catch (_: IOException) {
        Toast.makeText(activity, R.string.settings_load_failed, Toast.LENGTH_LONG).show()
        null
    }

    internal suspend fun acceptDisclosure(activity: Activity, store: PreferenceStore): Boolean = try {
        store.setMicDisclosureAccepted()
        true
    } catch (_: IOException) {
        Toast.makeText(activity, R.string.settings_save_failed, Toast.LENGTH_LONG).show()
        false
    }

    /**
     * Show the system prompt, or, once the system will not show it any more ("Don't ask again"),
     * open the app's settings page with a hint. Callers decide *when* to ask; this decides *how*.
     * Returns true when the prompt was shown, i.e. `onRequestPermissionsResult` will follow.
     */
    suspend fun requestOrOpenSettings(activity: Activity, store: PreferenceStore): Boolean {
        if (isGranted(activity)) return false
        if (MicPermission.requiresDisclosure &&
            activity !is MicrophonePermissionActivity && !(disclosureAccepted(activity, store) ?: return false)
        ) {
            activity.startActivity(Intent(activity, MicrophonePermissionActivity::class.java))
            return true
        }
        val deniedForever = try {
            store.isMicPermissionDeniedForever()
        } catch (_: IOException) {
            Toast.makeText(activity, R.string.settings_load_failed, Toast.LENGTH_LONG).show()
            return false
        }
        val canPrompt = !deniedForever ||
            ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.RECORD_AUDIO)
        if (canPrompt) {
            ActivityCompat.requestPermissions(activity, arrayOf(Manifest.permission.RECORD_AUDIO), REQUEST_CODE)
            return true
        } else {
            Toast.makeText(activity, R.string.mic_permission_open_settings, Toast.LENGTH_LONG).show()
            try {
                activity.startActivity(
                    Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package", activity.packageName, null)
                    )
                )
            } catch (_: Exception) {}
            return false
        }
    }

    /**
     * Remember the outcome of a prompt. Android reports "never asked" and "denied, don't ask again"
     * identically, so the flag is derived from an explicit denial with the rationale gone; a
     * dismissed or cancelled prompt (empty results) changes nothing, and a grant clears it.
     */
    suspend fun recordResult(activity: Activity, store: PreferenceStore, grantResults: IntArray) {
        if (grantResults.isEmpty()) return
        val granted = grantResults[0] == PackageManager.PERMISSION_GRANTED
        if (!granted && ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.RECORD_AUDIO)) return
        try {
            store.setMicPermissionDeniedForever(!granted)
        } catch (_: IOException) {
            Toast.makeText(activity, R.string.settings_save_failed, Toast.LENGTH_LONG).show()
        }
    }
}
