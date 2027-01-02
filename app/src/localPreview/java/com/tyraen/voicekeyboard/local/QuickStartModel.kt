package com.tyraen.voicekeyboard.local

import android.app.ActivityManager
import android.content.Context
import com.tyraen.voicekeyboard.local.LocalModels.Model

/** LocalSpeechSupport gates Android and the native ABI before opening phone setup. */
internal object QuickStartModel {
    data class Device(val totalMemory: Long, val lowRam: Boolean, val processors: Int, val usableSpace: Long)

    fun device(context: Context): Device {
        val manager = context.getSystemService(ActivityManager::class.java)
        val memory = ActivityManager.MemoryInfo()
        manager?.getMemoryInfo(memory)
        return Device(memory.totalMem, manager?.isLowRamDevice == true,
            Runtime.getRuntime().availableProcessors(), context.noBackupFilesDir.usableSpace)
    }

    fun suggest(context: Context, language: String, preferred: Model?, active: Model?): Model {
        return suggest(language, preferred, active, device(context),
            installed = { LocalModels.installed(context, it) },
            partialBytes = { LocalModels.partialBytes(context, it) })
    }

    fun suggest(
        language: String, preferred: Model?, active: Model?, device: Device,
        installed: (Model) -> Boolean, partialBytes: (Model) -> Long
    ): Model {
        val first = LocalGuide.suggested(language, preferred, active, installed)
        if (first.engine == Engine.TINY || installed(first)) return first

        // Advisory only. The encoders use up to four CPU threads. Allow 20% for
        // reserved memory on nominal 4 GB (GigaAM v4) and 6 GB (larger model) phones.
        val nominalRam = if (first.engine == Engine.GIGA) 4_000_000_000L else 6_000_000_000L
        val remaining = TinyCatalog.all.filter { language in TinyCatalog.languages(it) }
            .associateWith { it.size - partialBytes(it) }
        // Resume a pack that fits. For a fresh English download the existing pack
        // transcribed more of the test clips than the slightly smaller FA/EN pack.
        val compact = remaining.filter { (pack, bytes) ->
            bytes < pack.size && ModelStore.hasSpace(device.usableSpace, bytes)
        }.minByOrNull { it.value }?.key
            ?: remaining.keys.firstOrNull {
                it.id == "tinyasr-en-es-it-pt" && ModelStore.hasSpace(device.usableSpace, it.size)
            }
            ?: remaining.minBy { it.value }.key
        if (device.lowRam || device.totalMemory < nominalRam * 4 / 5 || device.processors < 4) return compact

        // A paused download can itself account for much of the space in use.
        val partial = partialBytes(first)
        if (partial == 0L && partialBytes(compact) > 0L) return compact
        return if (ModelStore.hasSpace(device.usableSpace, first.size - partial)) first else compact
    }
}
