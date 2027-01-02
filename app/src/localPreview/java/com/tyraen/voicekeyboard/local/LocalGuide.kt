package com.tyraen.voicekeyboard.local

import com.tyraen.voicekeyboard.local.LocalModels.Model

/** SetupActivity owns step one. The candidate stays private to this flow until Finish. */
internal data class LocalGuide(val language: String, val candidate: Model, val access: Boolean = false) {
    val step get() = if (access) 3 else 2
    fun previous(): LocalGuide? = if (access) copy(access = false) else null
    fun canFinish(installed: Boolean, mic: Boolean, enabled: Boolean, disclosed: Boolean) =
        access && installed && mic && enabled && disclosed

    companion object {
        /** Reuse a compatible download before asking for another one in simple setup. */
        fun suggested(
            language: String, preferred: Model?, active: Model?, installed: (Model) -> Boolean
        ): Model {
            val choices = LanguagePlan.choices(language)
            // Only a deliberate choice for this language may reuse Whisper. An install
            // or an active route for a different language does not make it a suggestion.
            val automatic = choices.filterNot { it.engine == Engine.WHISPER }
            return preferred?.takeIf { it in choices && installed(it) }
                ?: active?.takeIf { it in automatic && installed(it) }
                ?: automatic.firstOrNull(installed)
                ?: automatic.first()
        }

        fun initial(
            language: String, preferred: Model?, savedModel: String? = null, access: Boolean = false
        ): LocalGuide {
            val choices = LanguagePlan.choices(language)
            val restored = choices.find { it.id == savedModel }
            val model = restored ?: preferred?.takeIf { it in choices } ?: choices.first()
            return LocalGuide(language, model, access && restored != null)
        }
    }
}
