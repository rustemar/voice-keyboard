package com.tyraen.voicekeyboard.core.locale

import android.content.Context
import java.text.Normalizer
import java.util.Locale

/** Dictation can cover more languages and writing systems than the UI or letter layouts. */
internal object LocalLanguageNames {
    // Older Android releases use legacy language codes even for BCP 47 tags.
    fun deviceCode(locale: Locale): String = when (val language = locale.language) {
        "iw" -> "he"
        "in" -> "id"
        "no" -> if (locale.variant == "NY") "nn" else "nb"
        "sr" -> if (locale.script == "Latn") "sr-Latn" else "sr"
        "uz" -> if (locale.script == "Cyrl") "uz-Cyrl" else "uz"
        "zh" -> if (locale.script == "Hant" || (locale.script.isEmpty() &&
            locale.country in setOf("TW", "HK", "MO"))) "zh-Hant" else "zh"
        else -> language
    }

    // Explicit scripts distinguish both rows while keeping existing model and queue keys valid.
    private fun tag(code: String) = when (code) {
        "sr" -> "sr-Cyrl"
        "uz" -> "uz-Latn"
        "zh" -> "zh-Hans"
        else -> code
    }

    fun display(context: Context, code: String) = display(context.resources.configuration.locales[0], code)

    fun display(ui: Locale, code: String): String {
        val locale = Locale.forLanguageTag(tag(code))
        val name = locale.getDisplayName(ui)
        return if (name.isBlank() || name.equals(locale.language, ignoreCase = true)) nativeName(code)
        else name.replaceFirstChar { it.titlecase(ui) }
    }

    fun nativeName(code: String): String = when (code) {
        "sr" -> "Српски (ћирилица)"
        "sr-Latn" -> "Srpski (latinica)"
        "uz" -> "Oʻzbekcha (lotin)"
        "uz-Cyrl" -> "Ўзбекча (кирилл)"
        "zh" -> "简体中文"
        "zh-Hant" -> "繁體中文"
        "ku" -> "Kurmancî"
        "ckb" -> "کوردیی ناوەندی"
        "yue" -> "廣東話"
        else -> TranscriptionLocale.resolve(code)?.displayName ?: Locale.forLanguageTag(code).let {
            it.getDisplayLanguage(it).replaceFirstChar { ch -> ch.titlecase(it) }
        }
    }

    // A compact hint fits both the dictation and letter keyboard keys.
    fun key(code: String): String = when (code) {
        "sr-Latn" -> "SR-L"
        "uz-Cyrl" -> "UZ-C"
        "zh-Hant" -> "ZH-T"
        else -> TranscriptionLocale.shortLabel(code)
    }

    private val accents = Regex("\\p{Mn}+")
    private fun fold(text: String) = Normalizer.normalize(text.lowercase(Locale.ROOT), Normalizer.Form.NFD)
        .replace(accents, "").replace('_', '-')

    /** Compute this once per row when opening the picker, never on a microphone or recording path. */
    fun searchText(code: String, name: String): String {
        val aliases = when (code) {
            "sr", "sr-Latn" -> "српски srpski"
            "uz", "uz-Cyrl" -> "ўзбекча oʻzbekcha ozbek"
            "zh", "zh-Hant" -> "中文"
            "ku" -> "Kurdish Kurmanji"
            "ckb" -> "Kurdish Sorani"
            "nb", "nn" -> "no norsk"
            else -> ""
        }
        return fold("$code ${tag(code)} $name ${nativeName(code)} ${display(Locale.ENGLISH, code)} $aliases")
    }

    fun matches(searchText: String, query: String) = searchText.contains(fold(query))
}
