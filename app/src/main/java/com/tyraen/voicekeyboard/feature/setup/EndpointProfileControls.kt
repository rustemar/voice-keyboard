package com.tyraen.voicekeyboard.feature.setup

import android.os.Bundle
import android.text.InputFilter
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.PopupMenu
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import com.tyraen.voicekeyboard.R
import com.tyraen.voicekeyboard.core.config.ConnectionChecks
import com.tyraen.voicekeyboard.core.config.EndpointProfile
import com.tyraen.voicekeyboard.core.config.EndpointProfiles
import com.tyraen.voicekeyboard.core.config.PreferenceStore
import com.tyraen.voicekeyboard.core.network.ApiEndpoint
import okhttp3.HttpUrl.Companion.toHttpUrl

/** Only show the origin. A custom URL may contain credentials, including in its path or query. */
internal fun EndpointProfile.displayOrigin(): String = endpoint.toHttpUrl().redact().removeSuffix("/...")

/** Keep setup reachable before a second profile exists, without adding a field to first launch. */
internal enum class BackupStep { SAVE_PRIMARY, ADD_PROFILE, SET_UP_PROFILE, CHOOSE_BACKUP }

internal fun EndpointProfiles.checkedBackup(needsCheck: (String) -> Boolean) =
    backupFor(activeId)?.takeUnless { needsCheck(activeId) || needsCheck(it.id) }

internal fun EndpointProfiles.backupChoices(needsCheck: (String) -> Boolean = { false }) = profiles.filter {
    it.id != activeId && it.configuredForFailover && !needsCheck(it.id)
}

internal fun EndpointProfiles.backupStep(needsCheck: (String) -> Boolean = { false }) = when {
    !active.configuredForFailover || needsCheck(activeId) -> BackupStep.SAVE_PRIMARY
    profiles.size == 1 -> BackupStep.ADD_PROFILE
    backupChoices(needsCheck).isEmpty() -> BackupStep.SET_UP_PROFILE
    else -> BackupStep.CHOOSE_BACKUP
}

/** The button shows the saved profile; opening or cancelling a dialog never changes the selection. */
internal class EndpointProfileControls(
    private val activity: AppCompatActivity,
    private val hasConnectionDraft: () -> Boolean,
    private val change: (suspend (PreferenceStore) -> EndpointProfiles) -> Unit
) {
    private enum class Action { CHOOSE, CREATE, RENAME, DELETE, DISCARD_CREATE, DISCARD_SELECT, BACKUP, CONFIRM_BACKUP }

    private val checks = ConnectionChecks(activity)
    private val choose = activity.findViewById<Button>(R.id.btnEndpointProfile)
    private val manage = activity.findViewById<View>(R.id.btnManageEndpointProfiles)
    private val backupRow = activity.findViewById<View>(R.id.backupProfileRow)
    private val backupButton = activity.findViewById<Button>(R.id.btnBackupProfile)
    private var dialogState: Bundle? = null
    var state: EndpointProfiles? = null
        private set

    init {
        choose.setOnClickListener { show(Action.CHOOSE) }
        manage.setOnClickListener { manageProfiles() }
        backupButton.setOnClickListener { show(Action.BACKUP) }
    }

    fun bind(value: EndpointProfiles) {
        state = value
        val backup = value.checkedBackup(checks::needsCheck)
        choose.text = choiceName(value.active)
        choose.setCompoundDrawablesRelativeWithIntrinsicBounds(
            if (backup == null) 0 else R.drawable.ic_speech_primary, 0, R.drawable.ic_section_expand, 0
        )
        backupRow.isVisible = value.active.configuredForFailover || value.profiles.size > 1
        val selected = value.backupFor(value.activeId)
        backupButton.text = when {
            backup != null -> choiceName(backup)
            selected != null -> choiceName(selected) + "\n" + activity.getString(R.string.guide_save)
            else -> activity.getString(R.string.backup_profile_off)
        }
        backupButton.setCompoundDrawablesRelativeWithIntrinsicBounds(
            if (backup == null) 0 else R.drawable.ic_speech_backup, 0, R.drawable.ic_section_expand, 0
        )
    }

    /** Rechecking the same credentials can suspend or restore failover without changing the profiles. */
    fun refresh() {
        state?.let(::bind)
    }

    fun setEnabled(enabled: Boolean) {
        choose.isEnabled = enabled
        manage.isEnabled = enabled
        backupButton.isEnabled = enabled
    }

    fun saveDialogState(): Bundle? = dialogState?.let { Bundle(it) }

    fun restoreDialog(saved: Bundle?) {
        if (saved == null || state?.activeId != saved.getString("profile")) return
        val action = Action.entries.firstOrNull { it.name == saved.getString("action") } ?: return
        show(action, saved.getString("value", ""))
    }

    private fun displayName(profile: EndpointProfile): String =
        profile.name.ifBlank { activity.getString(R.string.endpoint_profile_default) }

    private fun choiceName(profile: EndpointProfile): String {
        val name = displayName(profile)
        val all = checkNotNull(state).profiles
        return if (all.any { it.id != profile.id && displayName(it) == name }) {
            "${all.indexOf(profile) + 1} · $name"
        } else name
    }

    private fun backupDetails(profile: EndpointProfile): String =
        "${choiceName(profile)}\n\u200E${profile.displayOrigin()}"

    private fun manageProfiles() {
        val current = state ?: return
        val popup = PopupMenu(activity, manage)
        val add = popup.menu.add(R.string.endpoint_profile_new)
        val backup = popup.menu.add(R.string.backup_profile_label)
        val rename = popup.menu.add(R.string.endpoint_profile_rename)
        val delete = popup.menu.add(R.string.endpoint_profile_delete)
        delete.isEnabled = current.profiles.size > 1
        popup.setOnMenuItemClickListener { item ->
            if (state?.activeId == current.activeId) {
                when (item) {
                    add -> show(Action.CREATE)
                    backup -> show(Action.BACKUP)
                    rename -> show(Action.RENAME, displayName(current.active))
                    delete -> show(Action.DELETE)
                }
            }
            true
        }
        popup.show()
    }

    private fun createOrSelect(action: Action, value: String, confirm: Boolean) {
        if (confirm && hasConnectionDraft()) {
            show(action, value)
        } else if (action == Action.DISCARD_CREATE) {
            change { it.createEndpointProfile(value) }
        } else {
            change { it.selectEndpointProfile(value) }
        }
    }

    private fun show(action: Action, value: String = "") {
        val current = state ?: return
        val active = current.active
        val details = Bundle().apply {
            putString("action", action.name)
            putString("profile", active.id)
            putString("value", value)
        }
        val builder = AlertDialog.Builder(activity).setNegativeButton(android.R.string.cancel, null)
        var nameInput: EditText? = null
        fun stillActive() = choose.isEnabled && state?.activeId == active.id
        when (action) {
            Action.CHOOSE -> {
                val choices = current.profiles
                builder.setTitle(R.string.endpoint_profile_label)
                    .setSingleChoiceItems(choices.map(::choiceName).toTypedArray(), choices.indexOf(active)) { dialog, index ->
                        dialog.dismiss()
                        val target = choices[index].id
                        if (stillActive() && target != active.id) createOrSelect(Action.DISCARD_SELECT, target, true)
                    }
            }
            Action.BACKUP -> {
                builder.setTitle(activity.getString(R.string.backup_profile_for, choiceName(active)))
                // A failed check must not stop the user from revoking a previous selection.
                val selectedBackup = current.backupFor(current.activeId)
                if (selectedBackup != null && (checks.needsCheck(active.id) || checks.needsCheck(selectedBackup.id))) {
                    builder.setMessage(backupDetails(selectedBackup) + "\n\n" + activity.getString(R.string.backup_profile_setup))
                        .setPositiveButton(R.string.backup_profile_off) { _, _ ->
                            if (stillActive() && state == current) change { it.setBackupProfile(active, null) }
                        }
                } else when (val step = current.backupStep(checks::needsCheck)) {
                    BackupStep.SAVE_PRIMARY -> builder.setMessage(R.string.backup_profile_setup)
                        .setNegativeButton(android.R.string.ok, null)
                    BackupStep.ADD_PROFILE, BackupStep.SET_UP_PROFILE -> {
                        val create = step == BackupStep.ADD_PROFILE
                        val label = if (create) R.string.endpoint_profile_new else R.string.endpoint_profile_select
                        builder.setMessage(R.string.backup_profile_setup)
                            .setPositiveButton(label) { _, _ ->
                                if (stillActive() && state == current) show(if (create) Action.CREATE else Action.CHOOSE)
                            }
                    }
                    BackupStep.CHOOSE_BACKUP -> {
                        val choices = current.backupChoices(checks::needsCheck)
                        val labels = listOf(activity.getString(R.string.backup_profile_off)) + choices.map(::backupDetails)
                        val selected = choices.indexOfFirst { it.id == active.backupProfileId } + 1
                        builder.setSingleChoiceItems(labels.toTypedArray(), selected) { dialog, index ->
                            dialog.dismiss()
                            if (!stillActive() || state != current || index == selected) return@setSingleChoiceItems
                            if (index == 0) change { it.setBackupProfile(active, null) }
                            else show(Action.CONFIRM_BACKUP, choices[index - 1].id)
                        }
                    }
                }
            }
            Action.CONFIRM_BACKUP -> {
                val backup = current.backupChoices(checks::needsCheck).singleOrNull { it.id == value } ?: return
                if (!active.configuredForFailover || checks.needsCheck(active.id)) return
                if (hasConnectionDraft()) {
                    builder.setMessage(R.string.backup_profile_save_first)
                        .setNegativeButton(android.R.string.ok, null)
                } else {
                    val message = buildString {
                        appendLine(activity.getString(R.string.speech_route_primary))
                        appendLine(backupDetails(active))
                        appendLine()
                        appendLine(activity.getString(R.string.speech_route_backup))
                        appendLine(backupDetails(backup))
                        appendLine()
                        append(activity.getString(R.string.backup_profile_confirm))
                        if (ApiEndpoint.isUnencrypted(backup.endpoint)) {
                            append("\n\n").append(activity.getString(R.string.endpoint_unencrypted_warning))
                        }
                    }
                    builder.setTitle(R.string.backup_profile_label)
                        .setMessage(message)
                        .setPositiveButton(R.string.update_consent_enable) { _, _ ->
                            if (stillActive() && state == current && !hasConnectionDraft() &&
                                !checks.needsCheck(active.id) && !checks.needsCheck(backup.id)) {
                                change { it.setBackupProfile(active, backup) }
                            }
                        }
                }
            }
            Action.CREATE, Action.RENAME -> {
                val input = EditText(activity).apply {
                    privateImeOptions = SettingsMode.SETUP_INPUT
                    id = R.id.editEndpointProfileName
                    setSingleLine()
                    hint = activity.getString(R.string.endpoint_profile_name)
                    filters = arrayOf(InputFilter.LengthFilter(EndpointProfile.MAX_NAME_LENGTH))
                    setText(value)
                    selectAll()
                }
                nameInput = input
                val fields = LinearLayout(activity).apply {
                    val inset = (24 * resources.displayMetrics.density).toInt()
                    setPadding(inset, 0, inset, 0)
                    addView(input, LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                }
                builder.setTitle(if (action == Action.CREATE) R.string.endpoint_profile_new else R.string.endpoint_profile_rename)
                    .setView(fields)
                    .setPositiveButton(R.string.dictionary_save) { _, _ ->
                        if (!stillActive()) return@setPositiveButton
                        val name = input.text.toString().trim()
                        if (action == Action.CREATE) createOrSelect(Action.DISCARD_CREATE, name, true)
                        else change { it.renameEndpointProfile(active.id, name) }
                    }
            }
            Action.DELETE -> {
                if (current.profiles.size < 2) return
                builder.setMessage(activity.getString(R.string.endpoint_profile_delete_confirm, displayName(active)))
                    .setPositiveButton(R.string.saved_texts_delete) { _, _ ->
                        if (stillActive()) change { it.deleteEndpointProfile(active.id) }
                    }
            }
            Action.DISCARD_CREATE, Action.DISCARD_SELECT -> {
                builder.setMessage(R.string.endpoint_profile_discard_confirm)
                    .setPositiveButton(R.string.endpoint_profile_discard) { _, _ ->
                        if (stillActive()) createOrSelect(action, value, false)
                    }
            }
        }
        dialogState = details
        val dialog = builder.show()
        dialog.setOnDismissListener { if (dialogState === details) dialogState = null }
        nameInput?.let { input ->
            val save = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            save.isEnabled = input.text.isNotBlank()
            input.doAfterTextChanged {
                details.putString("value", it?.toString())
                save.isEnabled = !it.isNullOrBlank()
            }
        }
    }
}
