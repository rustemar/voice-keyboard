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
    private var pendingExport: ByteArray? = null
    var chooseDestination = false
    var message: Int? = null
    var imported = false
        private set

    fun prepareExport() = runTask(R.string.transfer_export_error) {
        val selected = selection
        pendingExport = withContext(Dispatchers.IO) {
            val source = store.snapshotForTransfer()
            SettingsTransferCodec.encode(selected.select(source.settings), source.secrets)
        }
        chooseDestination = true
    }

    fun saveFile(uri: Uri?) {
        val bytes = pendingExport
        pendingExport = null
        if (uri == null) return
        runTask(R.string.transfer_export_error) {
            // If Android killed the process in the picker, never substitute a fresh snapshot.
            checkNotNull(bytes)
            withContext(Dispatchers.IO) {
                check(uri.scheme == "content")
                checkNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
            }
            message = R.string.transfer_exported
        }
    }

    fun openFile(uri: Uri) = runTask(R.string.transfer_import_error) {
        val decoded = withContext(Dispatchers.IO) {
            check(uri.scheme == "content")
            val bytes = checkNotNull(resolver.openInputStream(uri)).use { it.readTransferFile() }
            SettingsTransferCodec.decode(bytes)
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
        withContext(Dispatchers.IO) { store.importSettings(confirmed) }
        // A new text provider must never receive context collected for the old one.
        if (confirmed.connections != null) ServiceLocator.transcriptionQueue.clearPostProcessingContext()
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
            } catch (_: SettingsTransferCodec.UnsafeContentException) {
                message = if (failure == R.string.transfer_export_error) R.string.transfer_unsafe else R.string.transfer_invalid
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
        scope.cancel()
    }
}
