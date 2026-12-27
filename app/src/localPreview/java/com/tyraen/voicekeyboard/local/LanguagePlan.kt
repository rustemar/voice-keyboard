package com.tyraen.voicekeyboard.local

import com.tyraen.voicekeyboard.core.locale.TranscriptionLocale
import com.tyraen.voicekeyboard.feature.transcription.OnDeviceSpeech.Shortcut
import com.tyraen.voicekeyboard.local.LocalModels.Model

/** A language is a catalog filter. Only selecting an installed model changes the route. */
internal object LanguagePlan {
    val codes = TranscriptionLocale.entries.map { it.code }
    private val multi = listOf("en", "de", "es", "fr", "it", "pl", "pt", "be", "ru")
    private val parakeet = listOf("en", "de", "es", "fr", "it", "pl", "pt", "fi", "el", "ru")

    fun languages(model: Model): List<String> = when (model.engine) {
        Engine.GIGA -> listOf("ru", "en")
        Engine.TINY -> TinyCatalog.languages(model)
        Engine.MULTI -> multi
        Engine.PARAKEET -> parakeet
        Engine.WHISPER -> codes
    }

    fun activeCode(model: Model, preferred: String, engineLanguage: String): String =
        if (engineLanguage == "auto" && model.engine != Engine.WHISPER)
            preferred.takeIf { it in languages(model) } ?: languages(model).first()
        else engineLanguage

    fun supportsShortcut(model: Model, code: String) =
        if (code == "auto") model.engine == Engine.WHISPER else code in languages(model)

    /** Only user-selected pairs belong on the IME. A multilingual pack is not 10 shortcuts. */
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
        val preferred = when (code) {
            "ru", "en" -> Engine.GIGA
            "fr", "pl" -> Engine.PARAKEET
            "de", "es", "it", "pt", "be" -> Engine.MULTI
            else -> Engine.TINY
        }
        return LocalModels.all.filter { code in languages(it) }
            .sortedWith(compareBy<Model> { it.engine == Engine.WHISPER }
                .thenBy { it.engine != preferred }
                .thenBy { it.size })
    }

    /** Keep all installed models in comparisons, with the slower Whisper runs last. */
    fun current(installed: List<Model>): List<Model> {
        val (whisper, others) = installed.partition { it.engine == Engine.WHISPER }
        return others + whisper.sortedBy { it.size }
    }

    fun route(model: Model, preferred: String): String = when (model.engine) {
        Engine.TINY -> preferred.takeIf { it in languages(model) } ?: languages(model).first()
        Engine.WHISPER -> preferred.takeIf { it in codes } ?: "auto"
        else -> "auto"
    }

    // Use the identical Local.6 sample for all models that can transcribe Russian.
    fun benchmarkCode(model: Model): String =
        if ("ru" in languages(model)) "ru" else languages(model).first()
}
