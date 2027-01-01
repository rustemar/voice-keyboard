package com.tyraen.voicekeyboard.feature.ime.glide

import com.tyraen.voicekeyboard.feature.ime.QuickCorrectionLayout
import com.tyraen.voicekeyboard.feature.ime.QuickCorrectionLayouts

/** Preview-only variants. The normal layout list and portable settings stay unchanged. */
internal object GlideLayouts {
    val pinyin = QuickCorrectionLayouts.resolve("en")!!.copy(
        code = "zh", nativeName = "中文拼音 · Pinyin", extraCharacters = emptyList()
    )

    fun resolve(code: String): QuickCorrectionLayout? = if (code == "zh") pinyin
        else QuickCorrectionLayouts.resolve(code)?.let(GlideSpelling::layoutFor)

    /** A layout can be the initial choice even without a gesture dictionary. */
    fun initial(storedCode: String, interfaceCode: String): QuickCorrectionLayout =
        resolve(storedCode) ?: resolve(interfaceCode) ?: resolve("en")!!

    private val supported = setOf("en", "ru", "ar", "fa", "hi", "zh")
    val count get() = supported.size
    fun supports(code: String) = code in supported

    /** A recent layout wins even if it is only used for typing. Null opens the picker. */
    fun quickSwitch(current: String, previous: String?, languages: List<String>, ui: String): QuickCorrectionLayout? =
        (sequenceOf(previous) + languages.asSequence().map(QuickCorrectionLayouts::dictationLayoutCode) + sequenceOf(ui, "en"))
            .filterNotNull().filter { it != current }.firstNotNullOfOrNull(::resolve)

    fun rightToLeft(code: String) = code == "ar" || code == "fa"

    /** Put the best word in the middle of a short trio, first in a scrolling strip. */
    fun suggestionOrder(count: Int, scrolling: Boolean): List<Int> =
        if (!scrolling && count == 3) listOf(1, 0, 2) else (0 until count).toList()

    private fun configured(codes: List<String>) =
        codes.map(QuickCorrectionLayouts::dictationLayoutCode).distinct().mapNotNull(::resolve)

    fun ordered(preferred: List<String>): List<QuickCorrectionLayout> =
        (configured(preferred) + QuickCorrectionLayouts.all.map(GlideSpelling::layoutFor) + pinyin)
            .distinctBy { it.code }
            .sortedByDescending { supports(it.code) }

    /** Space follows the configured order, including Pinyin and tap-only layouts. */
    fun nextForDictation(currentCode: String, codes: List<String>): QuickCorrectionLayout? {
        val layouts = configured(codes)
        if (layouts.size < 2) return null
        val current = layouts.indexOfFirst { it.code == currentCode }
        return layouts[(current + 1) % layouts.size]
    }
}
