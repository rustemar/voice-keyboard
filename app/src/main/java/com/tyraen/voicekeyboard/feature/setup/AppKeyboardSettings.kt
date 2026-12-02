package com.tyraen.voicekeyboard.feature.setup

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.SwitchCompat
import androidx.core.view.isVisible
import com.tyraen.voicekeyboard.R
import com.tyraen.voicekeyboard.feature.appswitch.AppKeyboardPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.Collator

internal class AppKeyboardSettings(
    private val activity: AdvancedSettingsActivity,
    private val scope: CoroutineScope
) {
    private val preferences = AppKeyboardPreferences(activity)
    private val packageManager = activity.packageManager
    private val section = activity.findViewById<View>(R.id.appKeyboardSection)
    private val toggle = section.findViewById<SwitchCompat>(R.id.switchAppKeyboard)
    private val picker = activity.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val selected = result.data?.component?.packageName
            if (selected != null) addApp(selected) else showLocalPicker()
        }
    }

    init {
        section.isVisible = true
        toggle.isChecked = preferences.isEnabled
        toggle.setOnCheckedChangeListener { _, enabled ->
            preferences.isEnabled = enabled
            refresh()
        }
        section.findViewById<View>(R.id.btnAppKeyboardAdd).setOnClickListener {
            val request = Intent(Intent.ACTION_PICK_ACTIVITY).putExtra(Intent.EXTRA_INTENT, launcherIntent())
            try {
                picker.launch(request)
            } catch (_: ActivityNotFoundException) {
                showLocalPicker()
            } catch (_: SecurityException) {
                showLocalPicker()
            }
        }
        section.findViewById<View>(R.id.btnAppKeyboardAccessibility).setOnClickListener {
            openSettings(Settings.ACTION_ACCESSIBILITY_SETTINGS, R.string.app_keyboard_settings_unavailable)
        }
        section.findViewById<View>(R.id.btnAppKeyboardEnableIme).setOnClickListener {
            openSettings(Settings.ACTION_INPUT_METHOD_SETTINGS, R.string.settings_enable_instructions)
        }
    }

    fun refresh() {
        toggle.isChecked = preferences.isEnabled
        val serviceEnabled = preferences.isServiceEnabled()
        val showServiceSettings = toggle.isChecked || serviceEnabled
        section.findViewById<TextView>(R.id.appKeyboardServiceStatus).apply {
            setText(if (serviceEnabled) R.string.app_keyboard_service_on else R.string.app_keyboard_service_off)
            isVisible = showServiceSettings
        }
        section.findViewById<View>(R.id.btnAppKeyboardAccessibility).isVisible = showServiceSettings
        section.findViewById<View>(R.id.appKeyboardControls).isVisible = toggle.isChecked
        if (!toggle.isChecked) return

        val keyboards = activity.getSystemService(InputMethodManager::class.java)?.enabledInputMethodList.orEmpty()
        section.findViewById<View>(R.id.btnAppKeyboardEnableIme).isVisible = keyboards.none { it.packageName == activity.packageName }
        val packages = preferences.selectedPackages
        section.findViewById<View>(R.id.appKeyboardEmpty).isVisible = packages.isEmpty()
        val rows = section.findViewById<LinearLayout>(R.id.appKeyboardSelected)
        rows.removeAllViews()
        val collator = Collator.getInstance(activity.resources.configuration.locales[0])
        for ((pkg, label) in packages.associateWith(::appLabel).entries.sortedWith(compareBy(collator) { it.value })) {
            val row = activity.layoutInflater.inflate(R.layout.item_app_keyboard, rows, false)
            row.findViewById<TextView>(R.id.selectedAppLabel).text = label
            row.findViewById<ImageButton>(R.id.btnRemoveApp).apply {
                contentDescription = activity.getString(R.string.app_keyboard_remove, label)
                setOnClickListener {
                    preferences.setSelectedPackages(preferences.selectedPackages - pkg)
                    refresh()
                }
            }
            rows.addView(row)
        }
    }

    private fun appLabel(pkg: String): String = try {
        packageManager.getApplicationInfo(pkg, 0).loadLabel(packageManager).toString()
    } catch (_: PackageManager.NameNotFoundException) {
        pkg // Keep uninstalled or unavailable apps removable.
    }

    private fun launcherIntent() = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)

    // Some devices omit the system activity picker. Only look up launchable apps after an explicit tap.
    private fun showLocalPicker() {
        scope.launch {
            val collator = Collator.getInstance(activity.resources.configuration.locales[0])
            val choices = withContext(Dispatchers.IO) {
                val selected = preferences.selectedPackages
                packageManager.queryIntentActivities(launcherIntent(), 0)
                    .map { it.activityInfo.packageName }.distinct()
                    .filterNot { it in selected }
                    .map { it to appLabel(it) }.sortedWith(compareBy(collator) { it.second })
            }
            if (choices.isEmpty()) {
                Toast.makeText(activity, R.string.app_keyboard_no_apps, Toast.LENGTH_SHORT).show()
                return@launch
            }
            AlertDialog.Builder(activity)
                .setTitle(R.string.app_keyboard_add)
                .setItems(choices.map { it.second }.toTypedArray()) { _, index -> addApp(choices[index].first) }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
    }

    private fun addApp(pkg: String) {
        preferences.setSelectedPackages(preferences.selectedPackages + pkg)
        refresh()
    }

    private fun openSettings(action: String, hint: Int) {
        try {
            activity.startActivity(Intent(action))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(activity, hint, Toast.LENGTH_LONG).show()
        } catch (_: SecurityException) {
            Toast.makeText(activity, hint, Toast.LENGTH_LONG).show()
        }
    }
}
