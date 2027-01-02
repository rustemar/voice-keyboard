package com.tyraen.voicekeyboard.local

import androidx.annotation.StringRes
import com.tyraen.voicekeyboard.R
import com.tyraen.voicekeyboard.local.LocalModels.Model
import com.tyraen.voicekeyboard.local.QuickStartModel.Device

/** A comparison to try, never a setting inferred from a search, location or interface locale. */
internal data class LanguageTip(val model: Model, @StringRes val message: Int) {
    companion object {
        fun find(
            language: String, device: Device, installed: (Model) -> Boolean, partialBytes: (Model) -> Long
        ): LanguageTip? {
            val (id, message) = when (language) {
                "fa" -> "tinyasr-fa" to R.string.try_persian
                "nl" -> "gigaam-multi-v2" to R.string.try_dutch
                "de" -> "cohere-transcribe-2.0-nano" to R.string.try_swiss_speech
                "ar" -> "tinyasr-ar" to R.string.try_arabic
                "yue" -> "tinyasr-yue" to R.string.try_cantonese
                else -> return null
            }
            val model = LanguagePlan.choices(language).find { it.id == id } ?: return null
            if (!installed(model)) {
                // Be conservative about an optional ~500 MB download. Allow the same 20%
                // system reserve as quick setup, here on a nominal 8 GB phone.
                if (model.engine.largeEncoder &&
                    (device.lowRam || device.totalMemory < 6_400_000_000L || device.processors < 4)) return null
                if (!ModelStore.hasSpace(device.usableSpace, model.size - partialBytes(model))) return null
            }
            return LanguageTip(model, message)
        }
    }
}
