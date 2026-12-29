package com.tyraen.voicekeyboard.feature.setup

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.lifecycle.ViewModelProvider
import com.tyraen.voicekeyboard.R
import com.tyraen.voicekeyboard.core.config.PostProcessingPreferences
import com.tyraen.voicekeyboard.core.config.SettingsTransfer
import com.tyraen.voicekeyboard.core.config.SpeechAuthMode
import com.tyraen.voicekeyboard.core.config.TransferConnections
import com.tyraen.voicekeyboard.core.locale.InterfaceLanguageManager
import com.tyraen.voicekeyboard.core.network.ApiEndpoint
import okhttp3.HttpUrl.Companion.toHttpUrl

class SettingsTransferActivity : AppCompatActivity() {
    internal companion object {
        const val CONNECTIONS = "imported_connections"
        const val KEYBOARD = "imported_keyboard"
    }

    private val model by lazy { ViewModelProvider(this)[SettingsTransferModel::class.java] }
    private val createDocument = registerForActivityResult(
        object : ActivityResultContracts.CreateDocument("application/json") {
            override fun createIntent(context: Context, input: String): Intent =
                super.createIntent(context, input).apply {
                    if (model.pendingIncludesKeys) putExtra(Intent.EXTRA_LOCAL_ONLY, true)
                }
        }
    ) { model.saveFile(it) }
    private val openDocument = registerForActivityResult(ActivityResultContracts.OpenDocument()) {
        if (it != null) model.openFile(it)
    }

    private lateinit var dictionary: CheckBox
    private lateinit var keyboard: CheckBox
    private lateinit var connections: CheckBox
    private lateinit var includeKeys: CheckBox
    private lateinit var primary: Button
    private lateinit var secondary: Button
    private var showingPreview = false

    override fun attachBaseContext(newBase: Context) =
        super.attachBaseContext(InterfaceLanguageManager.applyTo(newBase))

    private lateinit var header: SettingsHeader

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        header = setSettingsContent(R.layout.activity_settings_transfer, R.string.transfer_title)
        dictionary = findViewById(R.id.transferDictionary)
        keyboard = findViewById(R.id.transferKeyboard)
        connections = findViewById(R.id.transferConnections)
        includeKeys = findViewById(R.id.transferIncludeKeys)
        primary = findViewById(R.id.transferPrimary)
        secondary = findViewById(R.id.transferSecondary)
        for (box in listOf(dictionary, keyboard, connections, includeKeys)) {
            box.setOnClickListener {
                model.selection = TransferSelection(dictionary.isChecked, keyboard.isChecked, connections.isChecked)
                model.includeApiKeys = model.preview == null && connections.isChecked && includeKeys.isChecked
                updateActions()
            }
        }
        primary.setOnClickListener {
            val file = model.preview
            if (file == null) model.prepareExport() else confirm(model.selection.select(file))
        }
        secondary.setOnClickListener {
            if (model.preview != null) model.cancelPreview()
            else try {
                model.includeApiKeys = false
                updateActions()
                // Some document providers label JSON as plain text or binary data.
                openDocument.launch(arrayOf("*/*"))
            } catch (_: RuntimeException) {
                notifyUser(R.string.transfer_import_error)
            }
        }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                // A slow external file provider should not trap the user on this screen.
                if (model.busy && model.preview != null) return
                if (model.preview != null) model.cancelPreview() else finish()
            }
        })
        model.updates.observe(this) { render() }
    }

    private fun render() {
        val selected = model.selection
        if (model.imported) {
            setResult(RESULT_OK, Intent().putExtra(CONNECTIONS, selected.connections).putExtra(KEYBOARD, selected.keyboard))
            notifyUser(R.string.transfer_imported)
            finish()
            return
        }
        val file = model.preview
        val importing = file != null
        if (showingPreview != importing) {
            showingPreview = importing
            findViewById<ScrollView>(R.id.transferScroll).scrollTo(0, 0)
        }
        header.setTitle(if (importing) R.string.transfer_preview else R.string.transfer_title)
        findViewById<TextView>(R.id.transferDescription).setText(
            if (importing) R.string.transfer_preview_hint else R.string.transfer_intro
        )
        dictionary.isVisible = file == null || file.dictionary != null
        keyboard.isVisible = file == null || file.keyboard != null
        connections.isVisible = file == null || file.connections != null
        dictionary.isChecked = selected.dictionary
        keyboard.isChecked = selected.keyboard
        connections.isChecked = selected.connections
        findViewById<TextView>(R.id.transferDictionaryHint).apply {
            isVisible = dictionary.isVisible
            text = file?.dictionary?.let {
                getString(R.string.transfer_dictionary_counts, it.recognitionHints.lineSequence().count(String::isNotBlank),
                    it.replacements.size, it.postProcessingVocabulary.lineSequence().count(String::isNotBlank))
            } ?: getString(R.string.transfer_dictionary_hint)
        }
        findViewById<TextView>(R.id.transferKeyboardHint).isVisible = keyboard.isVisible
        findViewById<TextView>(R.id.transferConnectionsHint).isVisible = connections.isVisible
        primary.setText(if (importing) R.string.transfer_import else R.string.transfer_export)
        secondary.setText(if (importing) android.R.string.cancel else R.string.transfer_open)
        for (button in listOf(dictionary, keyboard, connections, secondary)) button.isEnabled = !model.busy
        findViewById<ProgressBar>(R.id.transferProgress).isVisible = model.busy
        updateActions()
        model.message?.let {
            model.message = null
            notifyUser(it)
        }
        model.unsafeContent?.let {
            model.unsafeContent = null
            val label = getString(it.field)
            // Keep the separator in the surrounding direction even between two Latin labels.
            val separator = if (resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL)
                "\u200F ← \u200F" else " → "
            val field = when {
                it.field == R.string.dictionary_replacement_from || it.field == R.string.dictionary_replacement_to ->
                    getString(R.string.dictionary_section_replacements) + " #${it.position}" + separator + label
                it.position != null -> getString(R.string.transfer_profile_number, it.position) + separator + label
                it.field == R.string.pp_endpoint || it.field == R.string.pp_model ->
                    getString(R.string.pp_settings_title) + separator + label
                else -> label
            }
            AlertDialog.Builder(this).setMessage(getString(R.string.transfer_unsafe_field, field))
                .setPositiveButton(android.R.string.ok, null).show()
        }
        if (model.chooseDestination) {
            model.chooseDestination = false
            try {
                val name = if (model.pendingIncludesKeys) "voice-keyboard-with-keys.json" else "voice-keyboard-settings.json"
                createDocument.launch(name)
            } catch (_: RuntimeException) {
                model.saveFile(null)
                notifyUser(R.string.transfer_export_error)
            }
        }
    }

    private fun updateActions() {
        primary.isEnabled = model.selection.any && !model.busy
        primary.alpha = if (primary.isEnabled) 1f else 0.5f
        includeKeys.isVisible = model.preview == null
        includeKeys.isEnabled = model.selection.connections && !model.busy
        includeKeys.isChecked = model.includeApiKeys
        findViewById<TextView>(R.id.transferNotice).apply {
            isVisible = model.preview == null || model.selection.connections
            setText(when {
                model.preview != null -> importNotice(model.preview?.connections)
                model.includeApiKeys -> R.string.transfer_keys_warning
                else -> R.string.transfer_privacy
            })
        }
    }

    private fun importNotice(connections: TransferConnections?) =
        if (connections?.includesApiKeys == true) R.string.transfer_import_keys else R.string.transfer_replace_keys

    private fun confirm(settings: SettingsTransfer) {
        val sections = listOf(dictionary, keyboard, connections).filter { it.isChecked }.joinToString("\n") { "• ${it.text}" }
        val enabled = buildList {
            if (settings.keyboard?.autoRecord == true) add(R.string.settings_auto_record)
            if (settings.keyboard?.autoSendAfterSilenceEnabled == true) add(R.string.settings_auto_send_after_silence)
            if (settings.connections?.postProcessing?.contextEnabled == true) add(R.string.pp_context_enable)
        }
        val message = buildString {
            append(sections)
            if (enabled.isNotEmpty()) {
                append("\n\n").append(getString(R.string.transfer_enabled))
                for (id in enabled) append("\n• ").append(getString(id))
            }
            settings.connections?.let {
                append("\n\n").append(getString(importNotice(it)))
                append("\n\n").append(serverSummary(it))
            }
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.transfer_confirm)
            .setMessage(message)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.transfer_import) { _, _ -> model.applyImport(settings) }
            .show()
    }

    private fun serverSummary(connections: TransferConnections): String = buildString {
        // Use the canonical authority actually used by OkHttp. File-supplied names and paths can
        // obscure a destination. Show the active profile first, including its authentication mode.
        fun server(address: String) = ApiEndpoint.complete(address, "").toHttpUrl()
            .newBuilder().encodedPath("/").query(null).fragment(null).build().toString().removeSuffix("/")
        append(getString(R.string.transfer_servers))
        val profiles = connections.profiles
        val addresses = profiles.map { it.endpoint.ifBlank { getString(R.string.default_endpoint) } }
        for (index in addresses.indices.sortedBy { it != connections.activeIndex }) {
            append(if (index == connections.activeIndex) "\n✓ " else "\n• ").append(server(addresses[index]))
            if (profiles[index].authMode == SpeechAuthMode.NONE) append(" · ").append(getString(R.string.stt_use_without_key))
        }
        val pp = connections.postProcessing
        val textAddress = pp.endpoint.ifBlank { PostProcessingPreferences.defaultEndpoint(pp.provider) }
        append("\n").append(getString(R.string.pp_settings_title)).append(" · ").append(server(textAddress))
        if ((addresses + textAddress).any(ApiEndpoint::isUnencrypted)) {
            append("\n\n").append(getString(R.string.endpoint_unencrypted_warning))
        }
    }

    private fun notifyUser(message: Int) {
        if (message == R.string.transfer_imported || message == R.string.transfer_exported) {
            Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
        } else {
            // Toasts can truncate the instructions for correcting an unsafe export.
            AlertDialog.Builder(this).setMessage(message).setPositiveButton(android.R.string.ok, null).show()
        }
    }
}
