package com.tyraen.voicekeyboard.feature.setup

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.Process
import com.tyraen.voicekeyboard.BuildConfig

internal enum class LocalSpeechSupport {
    OLD_ANDROID, UNSUPPORTED_ABI, LIMITED_MEMORY, SUPPORTED;

    val canUseLocal: Boolean get() = this == SUPPORTED || this == LIMITED_MEMORY
    val suggestLocalFirst: Boolean get() = this == SUPPORTED

    // The test APK also builds x86_64 JNI libraries for the emulator. Stable builds
    // keep the keyboard and server path on every ABI, with offline speech on ARM64.
    fun supportsEngine(buildType: String): Boolean =
        canUseLocal || (buildType == "localPreview" && this == UNSUPPORTED_ABI)

    companion object {
        // A nominal 2 GB device can report less total RAM after hardware reservations.
        // Allow a 20% margin for this suggestion. Free RAM fluctuates during normal use.
        private const val MEMORY_ADVISORY_BYTES = 2_000_000_000L * 4 / 5

        fun expectsEngine(context: Context): Boolean =
            BuildConfig.COMBINED_KEYBOARD && current(context).supportsEngine(BuildConfig.BUILD_TYPE)

        fun current(context: Context): LocalSpeechSupport {
            val manager = context.getSystemService(ActivityManager::class.java)
            val memory = ActivityManager.MemoryInfo()
            manager?.getMemoryInfo(memory)
            return evaluate(
                Build.VERSION.SDK_INT, Process.is64Bit(), System.getProperty("os.arch"),
                context.applicationInfo.nativeLibraryDir, manager?.isLowRamDevice == true, memory.totalMem
            )
        }

        fun evaluate(
            sdk: Int, is64Bit: Boolean, processArch: String?, nativeLibraryDir: String?,
            lowRam: Boolean, totalMemoryBytes: Long
        ): LocalSpeechSupport {
            if (sdk < Build.VERSION_CODES.Q) return OLD_ANDROID
            // The APK extracts JNI libraries. Check the selected ABI as well as the process:
            // a 64-bit phone may run a 32-bit app, and x86 devices may advertise ARM translation.
            val abi = nativeLibraryDir?.trimEnd('/')?.substringAfterLast('/')
            if (!is64Bit || (processArch != "aarch64" && processArch != "arm64") ||
                (abi != "arm64" && abi != "arm64-v8a")
            ) return UNSUPPORTED_ABI
            if (lowRam || totalMemoryBytes in 1L until MEMORY_ADVISORY_BYTES) return LIMITED_MEMORY
            return SUPPORTED
        }
    }
}
