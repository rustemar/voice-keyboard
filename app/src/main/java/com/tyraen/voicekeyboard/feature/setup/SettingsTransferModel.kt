package com.tyraen.voicekeyboard.feature.setup

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import com.tyraen.voicekeyboard.R
import com.tyraen.voicekeyboard.app.ServiceLocator
import com.tyraen.voicekeyboard.core.config.SettingsTransfer
import com.tyraen.voicekeyboard.core.config.SettingsTransferCodec
import com.tyraen.voicekeyboard.core.config.SettingsWrites
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.InputStream

internal data class TransferSelection(
    val dictionary: Boolean = true,
    val keyboard: Boolean = true,
    val connections: Boolean = true
) {
    val any get() = dictionary || keyboard || connections

    fun select(source: SettingsTransfer) = SettingsTransfer(
        dictionary = source.dictionary.takeIf { dictionary },
        keyboard = source.keyboard.takeIf { keyboard },
        connections = source.connections.takeIf { connections }
    )
}

// A document provider can omit its size or report a stale one. Bound the actual stream.
internal fun InputStream.readTransferFile(): ByteArray {
    val bytes = ByteArrayOutputStream()
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    while (true) {
        val count = read(buffer)
        if (count < 0) return bytes.toByteArray()
        require(count > 0 && bytes.size() + count <= SettingsTransferCodec.MAX_BYTES)
        bytes.write(buffer, 0, count)
    }
}

/** Retain the exact preview across rotation. Never put file contents or credentials in a Bundle. */
internal class SettingsTransferModel(application: Application) : AndroidViewModel(application) {
    private val scope = MainScope()
    private val resolver = application.contentResolver
    private val store = ServiceLocator.preferenceStore
    private val changes = MutableLiveData<Unit>(Unit)
    val updates: LiveData<Unit> = changes

    var busy = false
        private set
    var preview: SettingsTransfer? = null
        private set
    private var exportSelection = TransferSelection()
    var selection = exportSelection
    // One export attempt only. Never persist consent or restore it from an import preview.
    var includeApiKeys = false
    var pendingIncludesKeys = false
        private set
    private var pendingExport: ByteArray? = null
    var chooseDestination = false
    var message: Int? = null
    var unsafeContent: SettingsTransferCodec.UnsafeContentException? = null
    var imported = false
        private set

    fun prepareExport() = runTask(R.string.transfer_export_error) {
        val selected = selection
        val withKeys = selected.connections && includeApiKeys
        includeApiKeys = false
        SettingsWrites.shared.awaitPending()
        pendingExport = withContext(Dispatchers.IO) {
            val source = store.snapshotForTransfer(includeApiKeys = withKeys)
            SettingsTransferCodec.encode(selected.select(source.settings), source.secrets)
        }
        pendingIncludesKeys = withKeys
        chooseDestination = true
    }

    fun saveFile(uri: Uri?) {
        val bytes = pendingExport
        pendingExport = null
        pendingIncludesKeys = false
        if (uri == null) {
            bytes?.fill(0)
            return
        }
        runTask(R.string.transfer_export_error) {
            // If Android killed the process in the picker, never substitute a fresh snapshot.
            checkNotNull(bytes)
            try {
                withContext(Dispatchers.IO) {
                    check(uri.scheme == "content")
                    checkNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
                }
            } finally {
                bytes.fill(0)
            }
            message = R.string.transfer_exported
        }
    }

    fun openFile(uri: Uri) = runTask(R.string.transfer_import_error) {
        includeApiKeys = false
        val decoded = withContext(Dispatchers.IO) {
            check(uri.scheme == "content")
            val bytes = checkNotNull(resolver.openInputStream(uri)).use { it.readTransferFile() }
            try {
                SettingsTransferCodec.decode(bytes)
            } finally {
                bytes.fill(0)
            }
        }
        exportSelection = selection
        selection = TransferSelection(decoded.dictionary != null, decoded.keyboard != null, decoded.connections != null)
        preview = decoded
    }

    fun cancelPreview() {
        preview = null
        selection = exportSelection
        changes.value = Unit
    }

    fun applyImport(confirmed: SettingsTransfer) = runTask(R.string.transfer_save_error) {
        SettingsWrites.shared.awaitPending()
        // The store can commit even if this window disappears during the write.
        // Invalidate the old provider's history before the switch and drop any
        // text collected while the import was pending, including on cancellation.
        val queue = if (confirmed.connections != null) ServiceLocator.transcriptionQueue else null
        queue?.clearPostProcessingContext()
        try {
            withContext(Dispatchers.IO) { store.importSettings(confirmed) }
        } finally {
            queue?.clearPostProcessingContext()
        }
        imported = true
    }

    private fun runTask(failure: Int, action: suspend () -> Unit) {
        if (busy) return
        busy = true
        changes.value = Unit
        scope.launch {
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (unsafe: SettingsTransferCodec.UnsafeContentException) {
                if (failure == R.string.transfer_export_error) unsafeContent = unsafe
                else message = R.string.transfer_invalid
            } catch (_: IllegalArgumentException) {
                message = if (failure == R.string.transfer_import_error) R.string.transfer_invalid else failure
            } catch (_: Exception) {
                // Provider and parser exceptions may contain private text or file paths.
                message = failure
            } finally {
                busy = false
                changes.value = Unit
            }
        }
    }

    override fun onCleared() {
        pendingExport?.fill(0)
        scope.cancel()
    }
}
