package com.tyraen.voicekeyboard.feature.setup

import android.content.Context
import android.content.Intent
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import com.tyraen.voicekeyboard.feature.appswitch.AppKeyboardPreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import java.text.Collator
import java.util.Locale

internal data class AppKeyboardChoice(val packageName: String, val label: String)

internal fun List<AppKeyboardChoice>.matchingAppQuery(text: CharSequence): List<AppKeyboardChoice> {
    val query = text.trim().toString()
    if (query.isEmpty()) return this
    return filter { app ->
        app.label.contains(query, ignoreCase = true) || app.packageName.contains(query, ignoreCase = true)
    }
}

/** Retain this one picker load across rotations. Closing the picker releases its list. */
internal class AppKeyboardPickerModel : ViewModel() {
    private val scope = CoroutineScope(Dispatchers.IO)
    private var started = false
    val choices = MutableLiveData<Result<List<AppKeyboardChoice>>>()

    fun load(app: Context, locale: Locale) {
        if (started) return
        started = true
        scope.launch {
            try {
                val pm = app.packageManager
                val selected = AppKeyboardPreferences(app).selectedPackages
                val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                val apps = mutableMapOf<String, AppKeyboardChoice>()
                for (entry in pm.queryIntentActivities(launcher, 0)) {
                    ensureActive()
                    val info = entry.activityInfo.applicationInfo
                    val pkg = info.packageName
                    if (pkg in selected || pkg in apps) continue
                    val label = info.loadLabel(pm).toString().ifBlank { pkg }
                    apps[pkg] = AppKeyboardChoice(pkg, label)
                }
                val byName = compareBy<AppKeyboardChoice, String>(Collator.getInstance(locale)) { it.label }
                val sorted = apps.values.sortedWith(byName.thenBy { it.packageName })
                choices.postValue(Result.success(sorted))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: RuntimeException) {
                choices.postValue(Result.failure(error))
            }
        }
    }

    override fun onCleared() = scope.cancel()
}
