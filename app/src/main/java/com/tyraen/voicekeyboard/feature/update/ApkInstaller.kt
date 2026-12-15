package com.tyraen.voicekeyboard.feature.update

import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.core.content.FileProvider
import com.tyraen.voicekeyboard.R
import com.tyraen.voicekeyboard.core.logging.DiagnosticLog
import java.io.File

internal object ApkInstaller {
    fun promptInstall(context: Context, file: File) {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file
        )

        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        // A device with its package installer disabled answers with ActivityNotFoundException.
        try {
            context.startActivity(intent)
        } catch (e: RuntimeException) {
            DiagnosticLog.record("ApkInstaller", "No installer: ${e.javaClass.simpleName}")
            Toast.makeText(context, R.string.update_download_failed, Toast.LENGTH_LONG).show()
        }
    }
}
