package com.tyraen.voicekeyboard.feature.update

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.pm.PackageInfoCompat
import okio.ByteString
import okio.ByteString.Companion.toByteString
import java.io.File

internal object ApkVerifier {
    /** Run on the download worker. Android verifies the archive when collecting its signers. */
    @Suppress("DEPRECATION")
    @SuppressLint("PackageManagerGetSignatures") // API 24–27 only. Compare every signer below.
    fun isTrustedUpdate(context: Context, apk: File, expectedVersion: String, channel: UpdateChannel): Boolean {
        return try {
            if (!apk.isFile || apk.length() == 0L) return false
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                PackageManager.GET_SIGNING_CERTIFICATES
            } else {
                PackageManager.GET_SIGNATURES
            }
            val pm = context.packageManager
            val installed = pm.getPackageInfo(context.packageName, flags)
            val candidate = pm.getPackageArchiveInfo(apk.absolutePath, flags) ?: return false
            matches(installed.identity(), candidate.identity(), expectedVersion, channel)
        } catch (_: Exception) {
            // A failed lookup or an unreadable archive must never reach the installer.
            false
        }
    }

    @Suppress("DEPRECATION")
    private fun PackageInfo.identity(): Identity {
        // Deliberately exclude past certificates. A signing-key rotation needs a separate policy.
        val current = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            signingInfo?.apkContentsSigners
        } else {
            signatures
        }
        return Identity(
            packageName, versionName, PackageInfoCompat.getLongVersionCode(this),
            current?.map { it.toByteArray().toByteString() }.orEmpty()
        )
    }

    internal data class Identity(
        val packageName: String,
        val versionName: String?,
        val versionCode: Long,
        val certificates: List<ByteString>
    )

    internal fun matches(
        installed: Identity, candidate: Identity, expectedVersion: String,
        channel: UpdateChannel = UpdateChannel.STABLE
    ): Boolean {
        if (installed.packageName.isBlank() || candidate.packageName != installed.packageName) return false
        if (candidate.versionName != expectedVersion) return false
        val current = ReleaseVersion.installed(installed.versionName ?: return false) ?: return false
        val offered = ReleaseVersion.parse(expectedVersion) ?: return false
        if (!channel.accepts(current, offered)) return false
        if (installed.versionCode < 0 || candidate.versionCode < installed.versionCode) return false
        // Only a strictly newer preview in the installed series may reuse its version code.
        // Stable releases always require an increase, including the transition out of preview.
        if (candidate.versionCode == installed.versionCode && !offered.isPreview) return false

        // Compare the complete public certificate bytes by value. Signer order may vary.
        val trusted = installed.certificates.toSet()
        return trusted.isNotEmpty() && trusted.none { it.size == 0 } &&
            trusted.size == installed.certificates.size &&
            trusted.size == candidate.certificates.size &&
            trusted == candidate.certificates.toSet()
    }
}
