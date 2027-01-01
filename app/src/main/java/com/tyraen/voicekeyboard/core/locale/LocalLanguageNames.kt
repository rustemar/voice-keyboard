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
        "kmr" -> "ku"
        "ku" -> if (locale.script == "Arab") "ckb" else "ku"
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

    fun otherScript(code: String): String? = when (code) {
        "sr" -> "sr-Latn"
        "sr-Latn" -> "sr"
        "uz" -> "uz-Cyrl"
        "uz-Cyrl" -> "uz"
        "zh" -> "zh-Hant"
        "zh-Hant" -> "zh"
        else -> null
    }

    fun display(context: Context, code: String, explicitScript: Boolean = true) =
        display(context.resources.configuration.locales[0], code, explicitScript)

    fun display(ui: Locale, code: String, explicitScript: Boolean = true): String {
        val locale = Locale.forLanguageTag(if (explicitScript) tag(code) else code)
        val name = locale.getDisplayName(ui)
        return if (name.isBlank() || name.equals(locale.language, ignoreCase = true)) nativeName(code, explicitScript)
        else name.replaceFirstChar { it.titlecase(ui) }
    }

    fun nativeName(code: String, explicitScript: Boolean = true): String = when (code) {
        "sr" -> if (explicitScript) "Српски (ћирилица)" else "Српски"
        "sr-Latn" -> "Srpski (latinica)"
        "uz" -> if (explicitScript) "Oʻzbekcha (lotin)" else "Oʻzbekcha"
        "uz-Cyrl" -> "Ўзбекча (кирилл)"
        "zh" -> if (explicitScript) "简体中文" else "中文"
        "zh-Hant" -> "繁體中文"
        "ku" -> "Kurmancî"
        "ckb" -> "کوردیی ناوەندی"
        "ba" -> "Башҡорт теле"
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

    fun summary(codes: List<String>): String =
        codes.take(3).joinToString(" / ", transform = ::key) + if (codes.size > 3) " +${codes.size - 3}" else ""

    private val accents = Regex("\\p{Mn}+")
    private fun fold(text: String) = Normalizer.normalize(text.lowercase(Locale.ROOT), Normalizer.Form.NFD)
        .replace(accents, "").replace('_', '-')

    class SearchText(val names: String, val regions: List<String> = emptyList())

    /** Detection rows aren't language tags, but still need their code and English search names. */
    fun detectionSearchText(name: String, aliases: String) = SearchText(fold("$name $aliases auto detect automatically"))

    // Regional names lead to the same Spanish shortcut and model choices.
    private fun spanishRegions(ui: Locale) = buildList {
        for (tag in listOf("es-AR", "es-419", "es-ES")) {
            val region = Locale.forLanguageTag(tag)
            add(tag)
            add(region.getDisplayName(ui))
            add(region.getDisplayName(region))
            add(region.getDisplayName(Locale.ENGLISH))
        }
        addAll(listOf("Español argentino", "Español de Argentina", "Español rioplatense",
            "Español latinoamericano", "Español de América Latina", "Español LATAM", "Español de España",
            "Argentine Spanish", "Argentinian Spanish", "Latin American Spanish"))
    }.map { fold(it).withoutParentheses() }

    private fun String.withoutParentheses() = replace("(", "").replace(")", "")

    /** Compute this once per row when opening the picker, never on a microphone or recording path. */
    fun searchText(code: String, name: String, ui: Locale): SearchText {
        val aliases = when (code) {
            "sr", "sr-Latn" -> "српски srpski"
            "uz", "uz-Cyrl" -> "ўзбекча oʻzbekcha o‘zbek o'zbek ozbek"
            "zh", "zh-Hant" -> "中文"
            "ku" -> "Kurdish Kurmanji Kurdî kmr"
            "ckb" -> "Kurdish Sorani"
            "bn" -> "Bengali Bangla"
            "or" -> "Oriya Odia"
            "yue" -> "粵語 粤语 广东话"
            "nb", "nn" -> "no norsk"
            else -> ""
        }
        val names = fold("$code ${tag(code)} $name ${nativeName(code)} ${display(Locale.ENGLISH, code)} $aliases")
        return SearchText(names, if (code == "es") spanishRegions(ui) else emptyList())
    }

    fun matches(searchText: SearchText, query: String): Boolean {
        val term = fold(query)
        if (term.isBlank()) return false
        if (term in searchText.names) return true
        if (searchText.regions.isEmpty()) return false
        // Keep two-letter codes such as "ar" from matching "Argentina".
        val region = term.withoutParentheses()
        return region.length >= 3 && searchText.regions.any { region in it }
    }
}
