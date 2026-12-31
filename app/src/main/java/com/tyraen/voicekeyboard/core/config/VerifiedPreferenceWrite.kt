package com.tyraen.voicekeyboard.core.config

import android.content.Context
import android.content.SharedPreferences
import android.widget.Toast
import androidx.annotation.MainThread
import com.tyraen.voicekeyboard.R
import com.tyraen.voicekeyboard.core.locale.InterfaceLanguageManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

private const val SAVE_REVISION = "sensitive_settings_revision"

/**
 * A route switch or revocation has to reach the running keyboard synchronously. apply() does
 * that but cannot report a failed disk write. Flush the latest snapshot on the settings queue
 * and tell the user if the previous permission or route might return after a restart.
 */
@MainThread
internal fun SharedPreferences.Editor.applyAndVerify(context: Context, preferences: SharedPreferences) {
    apply()
    val app = context.applicationContext
    SettingsWrites.shared.enqueue("DeviceSettings") {
        try {
            withContext(Dispatchers.IO) {
                // A no-op commit can succeed without writing. Change only a private counter,
                // never replay a captured user value over a newer tap.
                val next = preferences.getLong(SAVE_REVISION, 0L) + 1
                if (!preferences.edit().putLong(SAVE_REVISION, next).commit()) {
                    throw IOException("Could not persist device settings")
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            Toast.makeText(InterfaceLanguageManager.applyTo(app), R.string.settings_save_failed, Toast.LENGTH_LONG).show()
            throw failure
        }
    }
}
