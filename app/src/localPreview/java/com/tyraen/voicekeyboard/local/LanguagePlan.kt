package com.tyraen.voicekeyboard.local

import com.tyraen.voicekeyboard.core.locale.LocalLanguageNames
import com.tyraen.voicekeyboard.core.locale.TranscriptionLocale
import com.tyraen.voicekeyboard.feature.transcription.OnDeviceSpeech.Language
import com.tyraen.voicekeyboard.feature.transcription.OnDeviceSpeech.Shortcut
import com.tyraen.voicekeyboard.local.LocalModels.Model

/** A language is a catalog filter. Only selecting an installed model changes the route. */
internal object LanguagePlan {
    // Keep the existing shortcut order. A UI translation alone cannot enable a dictation language.
    val codes = buildList {
        val remaining = TinyCatalog.all.flatMap(TinyCatalog::languages).toMutableSet()
        for (locale in TranscriptionLocale.entries) if (remaining.remove(locale.code)) add(locale.code)
        addAll(remaining)
    }

    // The pinned ONNX exports use automatic detection. Keep English first for unmatched devices.
    private val multi = "en de es fr it pl pt be ru kk ky uz ba ka hy ro tk az tg nl tt".split(' ')
    private val nano = "en de es fr it pl pt el ja ko zh ar nl vi".split(' ')
    private val parakeet = "en de es fr it pl pt fi el ru bg hr cs da nl et hu lv lt ro sk sl sv uk".split(' ')

    // Exact language tokens shared by the catalog and whisper.cpp v1.9.6. Base and Small
    // have 99 language tokens. Only Large v3 Turbo has the additional Cantonese token.
    private val whisper = codes.intersect(
        ("af am ar as az ba be bg bn bs cs da de el en es et fa fi fr gu he hi hr hu hy id is it " +
            "ja ka kk km kn ko lo lt lv mk ml mn mr ms my nl nn pa pl pt ro ru si sk sl sq sr sv " +
            "ta te tg th tk tr tt uk ur uz vi zh").split(' ')
    ).toList()
    private val whisperTurbo = whisper + "yue"

    fun languages(model: Model): List<String> = when (model.engine) {
        Engine.GIGA -> listOf("en", "ru")
        Engine.TINY -> TinyCatalog.languages(model)
        Engine.MULTI -> multi
        Engine.PARAKEET -> parakeet
        Engine.NANO -> nano
        Engine.WHISPER -> if (model.id == "large-v3-turbo") whisperTurbo else whisper
    }

    fun activeCode(model: Model, preferred: String, engineLanguage: String): String =
        if (engineLanguage == "auto" && model.engine != Engine.WHISPER)
            preferred.takeIf { it in languages(model) } ?: languages(model).first()
        else engineLanguage

    fun supportsShortcut(model: Model, code: String) =
        if (code == "auto") model.engine == Engine.WHISPER else code in languages(model)

    // The Downloads tab has no language filter. A partial file may predate language tracking
    // or the user may have picked a different route since pausing the download.
    fun resumedLanguage(model: Model, saved: String?, savedRevision: Long, revision: Long): String? =
        saved?.takeIf { revision >= 0 && savedRevision == revision && it in languages(model) }

    // The IME pairs these names with a language. Keep the catalogue and setup titles intact.
    private val Model.keyboardName: String
        get() = when (engine) {
            Engine.TINY -> "TinyASR"
            Engine.PARAKEET -> "Parakeet v3"
            Engine.MULTI -> "GigaAM Multi v2"
            Engine.NANO -> "Nano 2.0"
            Engine.GIGA -> title
            Engine.WHISPER -> if (id == "large-v3-turbo") "Whisper v3 Turbo" else title
        }

    fun keyboardStatus(model: Model, code: String, candidates: List<Language>, auto: String): String {
        val language = when {
            candidates.isNotEmpty() -> {
                val shown = candidates.take(2).joinToString("/") { LocalLanguageNames.key(it.language) }
                val more = if (candidates.size > 2) " +${candidates.size - 2}" else ""
                "$auto $shown$more"
            }
            code == "auto" -> auto
            else -> LocalLanguageNames.key(code)
        }
        return "${model.keyboardName} · $language"
    }

    /** Only user-selected pairs belong on the IME. One download can serve several shortcuts. */
    fun shortcuts(
        active: Model?, preferred: String, engineLanguage: String,
        remembered: (String) -> Model?
    ): List<Shortcut> {
        // A detector's fallback is not the user's manual choice for the same language.
        val current = active?.let { activeCode(it, preferred, engineLanguage) }
        // Keep a stable order across presses, including the legacy auto-detect choice.
        val keys = (codes + "auto" + listOfNotNull(current)).distinct()
        return keys.mapNotNull { code ->
            val selected = code == current
            val model = (if (selected) active else remembered(code)) ?: return@mapNotNull null
            val tiny = model.engine == Engine.TINY
            Shortcut(code, model.id, if (tiny) "TinyASR" else model.title, selected,
                explicitScript = tiny, keyboardTitle = model.keyboardName)
        }
    }

    /** Whisper also supports automatic detection for installed models. */
    fun selectableLanguages(model: Model): List<String> = when (model.engine) {
        Engine.WHISPER -> listOf("auto") + languages(model)
        Engine.TINY -> languages(model)
        else -> emptyList()
    }

    /** Ranking uses the private reference trials. It never silently replaces a chosen model. */
    fun choices(code: String): List<Model> {
        require(code in codes)
        val order = when (code) {
            "en" -> listOf(Engine.GIGA, Engine.PARAKEET, Engine.MULTI, Engine.NANO, Engine.TINY)
            "de", "es", "pt" -> listOf(Engine.MULTI, Engine.NANO, Engine.PARAKEET, Engine.TINY)
            "fr" -> listOf(Engine.PARAKEET, Engine.MULTI, Engine.NANO, Engine.TINY)
            "it" -> listOf(Engine.MULTI, Engine.TINY, Engine.PARAKEET, Engine.NANO)
            "pl" -> listOf(Engine.NANO, Engine.PARAKEET, Engine.MULTI, Engine.TINY)
            "el" -> listOf(Engine.NANO, Engine.TINY, Engine.PARAKEET)
            "ja", "ko", "zh", "ar" -> listOf(Engine.NANO, Engine.TINY)
            "ru" -> listOf(Engine.GIGA, Engine.TINY, Engine.MULTI, Engine.PARAKEET)
            "be" -> listOf(Engine.MULTI, Engine.TINY)
            "fi" -> listOf(Engine.TINY, Engine.PARAKEET)
            // Without reference trials, suggest the compact pack, then automatic models by size.
            else -> listOf(Engine.TINY, Engine.NANO, Engine.MULTI, Engine.PARAKEET)
        } + Engine.WHISPER
        return LocalModels.all.filter { code in languages(it) }
            .sortedWith(compareBy<Model> { order.indexOf(it.engine).takeIf { rank -> rank >= 0 } ?: order.size }
                .thenBy { it.size })
    }

    /** Keep all installed models in comparisons, with the slower Whisper runs last. */
    fun current(installed: List<Model>): List<Model> {
        val (whisper, others) = installed.partition { it.engine == Engine.WHISPER }
        return others + whisper.sortedBy { it.size }
    }

    /** On the language tab compare the same decoder target, even on a shared TinyASR pack. */
    fun comparisonModels(installed: List<Model>, language: String?): List<Model> =
        if (language == null) current(installed) else choices(language).filter { it in installed }

    /** A UI locale alone should never pin Whisper to a single language. */
    fun storedRoute(model: Model, saved: String?, legacyLanguage: String?, device: String): String {
        // All Whisper sizes share a preference. A saved Turbo language may be unavailable.
        if (model.engine == Engine.WHISPER) return route(model, saved ?: "auto")
        return route(model, saved ?: legacyLanguage?.takeIf { it in languages(model) } ?: device)
    }

    fun route(model: Model, preferred: String): String = when (model.engine) {
        Engine.TINY -> preferred.takeIf { it in languages(model) } ?: languages(model).first()
        Engine.WHISPER -> preferred.takeIf { it in languages(model) } ?: "auto"
        else -> "auto"
    }

    // Use the identical Local.6 sample for all models that can transcribe Russian.
    fun benchmarkCode(model: Model): String =
        when {
            "ru" in languages(model) -> "ru"
            model.engine == Engine.NANO -> "pl" // No English clip is bundled.
            else -> languages(model).first()
        }
}
