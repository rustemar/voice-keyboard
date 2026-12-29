package com.tyraen.voicekeyboard.local

import com.tyraen.voicekeyboard.core.locale.TranscriptionLocale
import com.tyraen.voicekeyboard.feature.transcription.OnDeviceSpeech.Shortcut
import com.tyraen.voicekeyboard.local.LocalModels.Model

/** A language is a catalog filter. Only selecting an installed model changes the route. */
internal object LanguagePlan {
    val codes = TranscriptionLocale.entries.map { it.code }
    private val multi = listOf("en", "de", "es", "fr", "it", "pl", "pt", "be", "ru")
    private val nano = listOf("en", "de", "es", "fr", "it", "pl", "pt", "el", "ja", "ko", "zh", "ar")
    private val parakeet = listOf("en", "de", "es", "fr", "it", "pl", "pt", "fi", "el", "ru")

    fun languages(model: Model): List<String> = when (model.engine) {
        Engine.GIGA -> listOf("en", "ru")
        Engine.TINY -> TinyCatalog.languages(model)
        Engine.MULTI -> multi
        Engine.PARAKEET -> parakeet
        Engine.NANO -> nano
        Engine.WHISPER -> codes
    }

    fun activeCode(model: Model, preferred: String, engineLanguage: String): String =
        if (engineLanguage == "auto" && model.engine != Engine.WHISPER)
            preferred.takeIf { it in languages(model) } ?: languages(model).first()
        else engineLanguage

    fun supportsShortcut(model: Model, code: String) =
        if (code == "auto") model.engine == Engine.WHISPER else code in languages(model)

    /** Only user-selected pairs belong on the IME. One download can serve several shortcuts. */
    fun shortcuts(
        active: Model, preferred: String, engineLanguage: String,
        remembered: (String) -> Model?
    ): List<Shortcut> {
        val current = activeCode(active, preferred, engineLanguage)
        // Keep a stable order across presses, including the legacy auto-detect choice.
        val keys = (codes + "auto" + current).distinct()
        return keys.mapNotNull { code ->
            val selected = code == current
            val model = if (selected) active else remembered(code) ?: return@mapNotNull null
            Shortcut(code, model.id, model.title, selected)
        }
    }

    /** Whisper also supports automatic detection for installed models. */
    fun selectableLanguages(model: Model): List<String> = when (model.engine) {
        Engine.WHISPER -> listOf("auto") + codes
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
            else -> listOf(Engine.TINY)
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

    /** A UI locale alone should never pin Whisper to a single language. */
    fun storedRoute(model: Model, saved: String?, legacyLanguage: String?, device: String): String {
        if (model.engine == Engine.WHISPER) return saved ?: "auto"
        if (model.id == "tinyasr" && saved == "uk") return saved
        return route(model, saved ?: legacyLanguage?.takeIf { it in languages(model) } ?: device)
    }

    fun route(model: Model, preferred: String): String = when (model.engine) {
        Engine.TINY -> preferred.takeIf { it in languages(model) } ?: languages(model).first()
        Engine.WHISPER -> preferred.takeIf { it in codes } ?: "auto"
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
