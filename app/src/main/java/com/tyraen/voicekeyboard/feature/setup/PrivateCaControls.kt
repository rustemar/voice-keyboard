package com.tyraen.voicekeyboard.feature.setup

import android.widget.Button
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import com.tyraen.voicekeyboard.R
import com.tyraen.voicekeyboard.core.network.PrivateCa
import com.tyraen.voicekeyboard.core.network.UserCaStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Only an explicit confirmation changes the draft. Saving follows the rest of the profile. */
internal class PrivateCaControls(
    private val activity: AppCompatActivity,
    private val scope: CoroutineScope,
    private val onChanged: () -> Unit
) {
    private val button = activity.findViewById<Button>(R.id.btnPrivateCa)
    private var origin: String? = null
    private var revision = 0
    private var loading: Job? = null
    var selected: PrivateCa? = null
        private set

    init {
        button.setOnClickListener {
            val ca = selected
            // The reset action must still work when the CA has been removed from Android.
            if (ca != null) showDetails(ca, revision, reset = true) else origin?.let { choose(it, revision) }
        }
    }

    fun endpointChanged(endpoint: String) {
        val next = PrivateCa.originOf(endpoint)
        if (next != origin || (next == null && selected != null)) {
            val wasSelected = selected != null
            bind(endpoint, null)
            if (wasSelected) onChanged()
        }
    }

    fun bind(endpoint: String, ca: PrivateCa?) {
        revision++
        origin = PrivateCa.originOf(endpoint)
        // Keep a damaged saved binding fail-closed until reset or a change of destination.
        selected = ca
        button.isVisible = origin != null || ca != null
        button.text = when {
            ca == null -> activity.getString(R.string.private_ca_choose)
            !ca.matches(endpoint) -> activity.getString(R.string.private_ca_invalid)
            else -> activity.getString(R.string.private_ca_selected, ca.shortId())
        }
    }

    fun setEnabled(enabled: Boolean) {
        if (!enabled) revision++
        button.isEnabled = enabled
    }

    // Reject a late result even when a new or imported profile has the same server address.
    private fun current(request: Int) = revision == request && button.isEnabled &&
        !activity.isFinishing && !activity.isDestroyed

    private fun choose(server: String, request: Int) {
        if (loading?.isActive == true) return
        loading = scope.launch {
            val choices = withContext(Dispatchers.IO) {
                try {
                    UserCaStore.certificates().map { cert ->
                        val ca = PrivateCa(server, PrivateCa.fingerprint(cert))
                        val subject = cert.subjectX500Principal.name.filterNot {
                            it.isISOControl() || it.category == CharCategory.FORMAT
                        }
                        ca to "${ca.shortId()}\n${subject.take(80)}"
                    }
                } catch (_: Exception) {
                    emptyList()
                }
            }
            if (!current(request)) return@launch
            val dialog = AlertDialog.Builder(activity).setTitle(R.string.private_ca_choose)
            if (choices.isEmpty()) {
                dialog.setMessage(R.string.private_ca_empty).setPositiveButton(android.R.string.ok, null)
            } else {
                dialog.setItems(choices.map { it.second }.toTypedArray()) { _, index ->
                    if (current(request)) showDetails(choices[index].first, request, reset = false)
                }.setNegativeButton(android.R.string.cancel, null)
            }
            dialog.show()
        }
    }

    private fun showDetails(ca: PrivateCa, request: Int, reset: Boolean) {
        val message = if (ca.matches(origin.orEmpty())) {
            val fingerprint = ca.sha256.uppercase().chunked(16).joinToString("\n") {
                "\u200E" + it.chunked(2).joinToString(":")
            }
            activity.getString(R.string.private_ca_confirm, ca.origin) + "\n\nSHA-256\n$fingerprint"
        } else activity.getString(R.string.private_ca_invalid)
        AlertDialog.Builder(activity)
            .setTitle(R.string.private_ca_title)
            .setMessage(message)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(if (reset) R.string.private_ca_reset else R.string.private_ca_trust) { _, _ ->
                if (current(request)) {
                    bind(origin.orEmpty(), if (reset) null else ca)
                    onChanged()
                }
            }.show()
    }

    private fun PrivateCa.shortId() = sha256.take(12).uppercase().chunked(2).joinToString(":")
}
