package com.tyraen.voicekeyboard.local

import com.tyraen.voicekeyboard.core.locale.LocalLanguageNames
import com.tyraen.voicekeyboard.feature.audio.PcmUploadSource
import com.tyraen.voicekeyboard.feature.transcription.OnDeviceSpeech
import com.tyraen.voicekeyboard.feature.transcription.OnDeviceSpeech.Language
import com.tyraen.voicekeyboard.feature.transcription.OnDeviceSpeech.Shortcut
import com.tyraen.voicekeyboard.local.LocalModels.Model

/** TinyLID hears one spoken language. The selected pair also specifies spelling and weights. */
internal object TinyLanguages {
    private val catalog = TinyCatalog.all.associateBy { it.id }

    fun detectorCode(language: String) = when (language) {
        "nb", "nn" -> "no"
        "ku" -> "ku-Kurmanji"
        "ckb" -> "ku-Sorani"
        else -> language.substringBefore('-')
    }

    fun model(pair: Language) = catalog[pair.model]?.takeIf { pair.language in TinyCatalog.languages(it) }

    fun valid(pairs: List<Language>) = pairs.size >= 2 && pairs.all { model(it) != null } &&
        pairs.distinctBy { detectorCode(it.language) }.size == pairs.size

    /** Keep order, including the fallback. Never substitute a different pack for a missing one. */
    fun encode(pairs: List<Language>) = pairs.joinToString(",") { "${it.model}:${it.language}" }

    fun installed(saved: String?, available: (Model) -> Boolean): List<Language> {
        if (saved.isNullOrEmpty()) return emptyList()
        val pairs = saved.split(',').map { Language(it.substringBefore(':'), it.substringAfter(':')) }
        if (!valid(pairs)) return emptyList()
        return pairs.filter { available(checkNotNull(model(it))) }.takeIf { it.size >= 2 }.orEmpty()
    }

    /** Short speech often has little support for any listed language, or two near ties. */
    fun confident(scores: FloatArray): Int? {
        if (scores.size < 2 || scores.any { it !in 0f..1f }) return null
        val best = scores.indices.maxBy { scores[it] }
        val second = scores.indices.filter { it != best }.maxOf { scores[it] }
        return best.takeIf { scores[it] >= .25f && scores[it] >= 2 * second }
    }

    // Short Arabic utterances can leave little mass on either candidate. Use the
    // mean score across TinyLID's 79 classes as a reference only for this pair.
    private const val MEAN_SCORE = 1f / 79

    private fun recoverArabic(scores: FloatArray, candidates: List<String>): Int? {
        if (candidates.size != 2 || scores.size != 2 || scores.any { it !in 0f..1f }) return null
        val ar = candidates.indexOf("ar")
        val en = candidates.indexOf("en")
        return ar.takeIf { ar >= 0 && en >= 0 && scores[ar] >= 4 * MEAN_SCORE && scores[en] < MEAN_SCORE }
    }

    /** One capture and candidate order. A live prefix must wait for a confident prediction. */
    class Windows(private val finalCandidates: List<String> = emptyList()) {
        private val scores = mutableMapOf<Pair<Int, Int>, FloatArray>()

        fun identify(samples: Int, predict: (Int, Int) -> FloatArray?): Int? =
            TinyLanguages.identify(samples, finalCandidates) { offset, count ->
                val key = offset to count
                scores[key] ?: predict(offset, count)?.also { scores[key] = it }
            }
    }

    /** Allow recovery only after the last normal attempt on the finalized recording. */
    fun identify(
        samples: Int, finalCandidates: List<String> = emptyList(),
        predict: (offset: Int, count: Int) -> FloatArray?
    ): Int? {
        val rate = PcmUploadSource.SAMPLE_RATE
        if (samples <= 0) return null
        val first = predict(0, minOf(samples, 4 * rate)) ?: return null
        confident(first)?.let { return it }
        if (samples <= 4 * rate) return recoverArabic(first, finalCandidates)
        var offset = 0
        while (offset < samples) {
            val count = minOf(samples - offset, 12 * rate)
            val scores = predict(offset, count) ?: return null
            confident(scores)?.let { return it }
            if (offset + count >= samples || first.isNotEmpty()) return recoverArabic(scores, finalCandidates)
            // Only skip verified silence. If the first word was cut at the end of the
            // window, the overlapping two seconds let us hear it in full on the next pass.
            val step = 10 * rate
            if (scores.isNotEmpty()) {
                val earlier = predict(offset, step) ?: return null
                if (earlier.isNotEmpty()) return recoverArabic(scores, finalCandidates)
            }
            offset += step
        }
        return null
    }

    fun alternatives(installed: List<Model>, first: Language): List<Language> =
        installed.sortedBy { it.id != first.model }.flatMap { pack ->
            TinyCatalog.languages(pack).filter { detectorCode(it) != detectorCode(first.language) }
                .map { Language(pack.id, it) }
        }

    /** The original EN/RU/UK pack has no languages in its title. Only disambiguate duplicates. */
    fun packHint(pair: Language, alternatives: List<Language>): String? {
        if (alternatives.none { it.language == pair.language && it.model != pair.model }) return null
        return TinyCatalog.languages(checkNotNull(model(pair))).joinToString(" / ", transform = LocalLanguageNames::key)
    }

    /** Manual selection keeps every script even when speech cannot distinguish them. */
    fun pickerCodes(active: Model, alternatives: List<Language>, shortcuts: List<Shortcut>): List<String> =
        (TinyCatalog.languages(active) + alternatives.map { it.language } + shortcuts.map { it.code } +
            listOfNotNull(OnDeviceSpeech.TINY_AUTO.takeIf { alternatives.isNotEmpty() })).distinct()

    /** An unavailable confident choice waits for its pack. For a weak signal prefer a usable fallback. */
    fun resolve(pairs: List<Language>, detected: String?, available: (Model) -> Boolean): Language {
        require(valid(pairs))
        return pairs.firstOrNull { detectorCode(it.language) == detected }
            ?: pairs.firstOrNull { available(checkNotNull(model(it))) }
            ?: pairs.first()
    }

    fun summary(pairs: List<Language>): String = LocalLanguageNames.summary(pairs.map { it.language })

    fun shortcuts(
        manual: List<Shortcut>, pairs: List<Language>, enabled: Boolean
    ): List<Shortcut> {
        if (pairs.isEmpty()) return manual
        val first = pairs.first()
        val auto = Shortcut(OnDeviceSpeech.TINY_AUTO, first.model, "TinyASR · " + summary(pairs), enabled,
            candidates = pairs)
        val previous = manual.map { if (enabled) it.copy(active = false) else it }
        // A saved manual choice (even GigaAM or another English pack) still owns that shortcut.
        // Keep the cycle stable as the active row changes.
        val languages = pairs.map { pair ->
            previous.firstOrNull { it.code == pair.language }
                ?: Shortcut(pair.language, pair.model, "TinyASR", false, explicitScript = true)
        }
        return listOf(auto) + (languages + previous).distinctBy { it.code }
    }
}
