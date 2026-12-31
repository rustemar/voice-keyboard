package com.tyraen.voicekeyboard.feature.ime

import com.tyraen.voicekeyboard.core.config.EndpointProfile
import com.tyraen.voicekeyboard.core.config.EndpointProfiles
import com.tyraen.voicekeyboard.core.config.PostProcessingPreferences
import com.tyraen.voicekeyboard.core.config.SpeechAuthMode
import com.tyraen.voicekeyboard.core.network.PrivateCa
import com.tyraen.voicekeyboard.feature.transcription.OnDeviceSpeech
import com.tyraen.voicekeyboard.feature.transcription.OnDeviceSpeech.Language
import com.tyraen.voicekeyboard.feature.transcription.OnDeviceSpeech.Segment
import com.tyraen.voicekeyboard.feature.transcription.TranscriptionConfig
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * A recording that could not be transcribed yet, in a form that can be persisted to disk so it
 * survives input-view rebuilds and process death.
 *
 * Secrets are deliberately NOT stored here: the Whisper and post-processing API keys are re-read
 * from [com.tyraen.voicekeyboard.core.config.PreferenceStore] at retry time via [toQueueItem].
 * This keeps a single source of truth for keys (rotation works on retry) and avoids duplicating
 * them into a second on-disk file. Durable fields preserve the toggle/config state at record time.
 * Recent dictation context is deliberately excluded: neither its text, capture generation nor
 * opt-in is serialized, so a delayed retry cannot reuse an unrelated session's history.
 */
data class ParkedRecording(
    val id: String,
    val audioPath: String,
    val state: State,
    val attemptCount: Int,
    val addTrailingSpace: Boolean,
    val singleWordStripPunctuation: Boolean,
    val vocabulary: String,
    val endpoint: String,
    val model: String,
    val language: String,
    val prompt: String,
    val recordingDurationMs: Long,
    val pp: Pp?,
    val flags: Flags,
    /** Stable capture identity/order; retrying is not a new dictation. */
    val workId: String = id,
    val createdAt: Long = legacyCreatedAt(id),
    val postProcessingVocabulary: String = "",
    val replacementRules: String = "",
    val endpointProfileId: String = EndpointProfile.DEFAULT_ID,
    val authMode: SpeechAuthMode = SpeechAuthMode.API_KEY,
    val quietRecording: Boolean = false,
    val privateCa: PrivateCa? = null,
    /** Set only after switching. A retry must still be authorized by this primary profile. */
    val backupForId: String? = null,
    val candidates: List<Language> = emptyList(),
    val languageResolved: Boolean = false,
    val segments: List<Segment> = emptyList(),
    /** Preserve insertion restrictions without the editor identity or permission to edit text. */
    val terminalCapture: Boolean = false
) {
    enum class State {
        /** The live queue owns the first attempt. On startup the previous owner is gone. */
        QUEUED,

        /** Transient failure — keep auto-retrying whenever the network is available. */
        WAITING_NETWORK,

        /** Permanent failure (bad/missing API key, 4xx other than 408 and a rate-limit 429). Stop
         *  auto-retrying; wait for the user to fix settings and tap resend, which promotes it back
         *  to [WAITING_NETWORK]. */
        NEEDS_ATTENTION,

        /** Durable cancellation marker: never retry, even if deletion is interrupted. */
        CANCELLED
    }

    /** Non-secret post-processing config snapshot. */
    data class Pp(
        val provider: String,
        val endpoint: String,
        val model: String,
        val temperature: Float,
        val promptFix: String,
        val promptShorten: String,
        val promptEmoji: String,
        val promptSuffix: String,
        val translateLang: String,
        val translateModel: String,
        val terminalVisible: Boolean
    )

    data class Flags(
        val fix: Boolean,
        val shorten: Boolean,
        val emoji: Boolean,
        val rhyme: Boolean,
        val translate: Boolean,
        val terminal: Boolean
    )

    fun toJson(): String {
        val o = JSONObject()
        o.put("id", id)
        o.put("audioPath", audioPath)
        o.put("state", state.name)
        o.put("attemptCount", attemptCount)
        o.put("workId", workId)
        o.put("createdAt", createdAt)
        o.put("addTrailingSpace", addTrailingSpace)
        o.put("singleWordStripPunctuation", singleWordStripPunctuation)
        o.put("vocabulary", vocabulary)
        o.put("postProcessingVocabulary", postProcessingVocabulary)
        o.put("replacementRules", replacementRules)
        o.put("endpointProfileId", endpointProfileId)
        o.put("backupForId", backupForId)
        o.put("authMode", authMode.name)
        o.put("privateCa", privateCa?.toJson())
        o.put("endpoint", endpoint)
        o.put("model", model)
        o.put("language", language)
        if (endpoint == OnDeviceSpeech.ENDPOINT && candidates.isNotEmpty()) {
            o.put("candidates", JSONArray().apply {
                for (pair in candidates) put(JSONObject().put("model", pair.model).put("language", pair.language))
            })
            o.put("languageResolved", languageResolved)
            if (languageResolved && segments.isNotEmpty()) {
                o.put("segments", JSONArray().apply {
                    for ((end, choice) in segments) {
                        put(JSONObject().put("endSample", end).put("candidate", candidates.indexOf(choice)))
                    }
                })
            }
        }
        o.put("prompt", prompt)
        o.put("recordingDurationMs", recordingDurationMs)
        o.put("quietRecording", quietRecording)
        if (terminalCapture) o.put("terminalCapture", true)
        pp?.let {
            val p = JSONObject()
            p.put("provider", it.provider)
            p.put("endpoint", it.endpoint)
            p.put("model", it.model)
            p.put("temperature", it.temperature.toDouble())
            p.put("promptFix", it.promptFix)
            p.put("promptShorten", it.promptShorten)
            p.put("promptEmoji", it.promptEmoji)
            p.put("promptSuffix", it.promptSuffix)
            p.put("translateLang", it.translateLang)
            p.put("translateModel", it.translateModel)
            p.put("terminalVisible", it.terminalVisible)
            o.put("pp", p)
        }
        val f = JSONObject()
        f.put("fix", flags.fix)
        f.put("shorten", flags.shorten)
        f.put("emoji", flags.emoji)
        f.put("rhyme", flags.rhyme)
        f.put("translate", flags.translate)
        f.put("terminal", flags.terminal)
        o.put("flags", f)
        return o.toString()
    }

    /** Null parks a mismatched route; the empty string is an explicitly keyless credential. */
    internal fun speechKeyFrom(profiles: EndpointProfiles): String? {
        if (backupForId != null && profiles.backupFor(backupForId)?.id != endpointProfileId) return null
        val profile = profiles.profiles.singleOrNull { it.id == endpointProfileId } ?: return null
        val destination = endpoint.toHttpUrlOrNull() ?: return null
        if (profile.endpoint.toHttpUrlOrNull() != destination || profile.authMode != authMode) return null
        if (profile.privateCa != privateCa || privateCa?.matches(endpoint) == false) return null
        if (!authMode.isConfigured(endpoint, profile.apiKey)) return null
        return if (authMode == SpeechAuthMode.NONE) "" else profile.apiKey
    }

    /** A settings import can change the text provider between the two preference reads. */
    internal fun postProcessingKeyFrom(current: PostProcessingPreferences): String {
        val saved = pp ?: return ""
        if (!current.enabled || saved.provider != current.provider) return ""
        val destination = PostProcessingPreferences(provider = saved.provider, endpoint = saved.endpoint)
            .resolvedEndpoint().toHttpUrlOrNull() ?: return ""
        return if (current.resolvedEndpoint().toHttpUrlOrNull() == destination) current.apiKey else ""
    }

    /** Rebuild a processable [ProcessingQueue.QueueItem], re-injecting the keys read from prefs. */
    fun toQueueItem(apiKey: String, ppApiKey: String): ProcessingQueue.QueueItem {
        val config = TranscriptionConfig(
            apiKey = apiKey,
            authMode = authMode,
            privateCa = privateCa,
            endpoint = endpoint,
            model = model,
            language = language,
            candidates = candidates,
            languageResolved = languageResolved,
            segments = segments,
            prompt = prompt,
            vocabulary = vocabulary,
            recordingDurationMs = recordingDurationMs,
            quietRecording = quietRecording
        )
        val ppPreferences = pp?.let {
            PostProcessingPreferences(
                enabled = true,
                provider = it.provider,
                apiKey = ppApiKey,
                endpoint = it.endpoint,
                model = it.model,
                temperature = it.temperature,
                promptFix = it.promptFix,
                promptShorten = it.promptShorten,
                promptEmoji = it.promptEmoji,
                promptSuffix = it.promptSuffix,
                translateLang = it.translateLang,
                translateModel = it.translateModel,
                terminalVisible = it.terminalVisible
            )
        }
        return ProcessingQueue.QueueItem(
            audioFile = File(audioPath),
            transcriptionConfig = config,
            endpointProfileId = endpointProfileId,
            backupForId = backupForId,
            addTrailingSpace = addTrailingSpace,
            singleWordStripPunctuation = singleWordStripPunctuation,
            vocabulary = vocabulary,
            ppPreferences = ppPreferences,
            ppFix = flags.fix,
            ppShorten = flags.shorten,
            ppEmoji = flags.emoji,
            ppRhyme = flags.rhyme,
            ppTranslate = flags.translate,
            ppTerminal = flags.terminal,
            terminalCapture = terminalCapture,
            parkedId = id,
            isReplay = true,
            workId = workId,
            createdAt = createdAt,
            postProcessingVocabulary = postProcessingVocabulary,
            replacementRules = replacementRules
        )
    }

    companion object {
        private fun legacyCreatedAt(id: String): Long =
            id.removePrefix("parked_").substringBefore('_').toLongOrNull() ?: 0L

        /** Losing an optional list must not orphan the WAV or replace an already pinned pair. */
        private fun readCandidates(o: JSONObject): List<Language> {
            if (o.optString("endpoint") != OnDeviceSpeech.ENDPOINT) return emptyList()
            val list = o.optJSONArray("candidates") ?: return emptyList()
            if (list.length() < 2 || o.opt("languageResolved") !is Boolean) return emptyList()
            val pairs = List(list.length()) { index ->
                val pair = list.optJSONObject(index) ?: return emptyList()
                val model = pair.opt("model") as? String ?: return emptyList()
                val code = pair.opt("language") as? String ?: return emptyList()
                if (model.isBlank() || code.isBlank()) return emptyList()
                Language(model, code)
            }
            val saved = Language(o.optString("model"), o.optString("language"))
            return pairs.takeIf {
                if (o.optBoolean("languageResolved")) saved in it else it.first() == saved
            }.orEmpty()
        }

        /** A damaged optional plan must never orphan the WAV or select a different pack. */
        private fun readSegments(o: JSONObject, candidates: List<Language>): List<Segment> {
            if (candidates.size != 2 || o.opt("languageResolved") != true) return emptyList()
            val list = o.optJSONArray("segments") ?: return emptyList()
            if (list.length() !in 1..OnDeviceSpeech.MAX_SEGMENTS) return emptyList()
            val segments = List(list.length()) { index ->
                val part = list.optJSONObject(index) ?: return emptyList()
                val end = part.opt("endSample") as? Int ?: return emptyList()
                val candidate = part.opt("candidate") as? Int ?: return emptyList()
                Segment(end, candidates.getOrNull(candidate) ?: return emptyList())
            }
            val first = Language(o.optString("model"), o.optString("language"))
            return segments.takeIf { OnDeviceSpeech.validSegments(it, candidates, first) }.orEmpty()
        }

        fun fromJson(text: String): ParkedRecording? = try {
            val o = JSONObject(text)
            val ppObj = o.optJSONObject("pp")
            val pp = ppObj?.let {
                Pp(
                    provider = it.optString("provider"),
                    endpoint = it.optString("endpoint"),
                    model = it.optString("model"),
                    temperature = it.optDouble("temperature", PostProcessingPreferences.DEFAULT_TEMPERATURE.toDouble()).toFloat(),
                    promptFix = it.optString("promptFix"),
                    promptShorten = it.optString("promptShorten"),
                    promptEmoji = it.optString("promptEmoji"),
                    promptSuffix = it.optString("promptSuffix"),
                    translateLang = it.optString("translateLang", "en"),
                    translateModel = it.optString("translateModel"),
                    terminalVisible = it.optBoolean("terminalVisible")
                )
            }
            val f = o.getJSONObject("flags")
            val candidates = readCandidates(o)
            ParkedRecording(
                id = o.getString("id"),
                audioPath = o.getString("audioPath"),
                // Every released format stores the state. Missing or unknown values cannot
                // authorize an automatic upload after a crash or a downgrade.
                state = State.values().firstOrNull { it.name == o.opt("state") } ?: State.NEEDS_ATTENTION,
                attemptCount = o.optInt("attemptCount", 0),
                workId = o.optString("workId", o.getString("id")),
                createdAt = o.optLong("createdAt", legacyCreatedAt(o.getString("id"))),
                addTrailingSpace = o.optBoolean("addTrailingSpace", true),
                singleWordStripPunctuation = o.optBoolean("singleWordStripPunctuation", false),
                vocabulary = o.optString("vocabulary"),
                postProcessingVocabulary = o.optString("postProcessingVocabulary"),
                replacementRules = o.optString("replacementRules"),
                authMode = SpeechAuthMode.fromStorage(o.optString("authMode")),
                privateCa = PrivateCa.readFrom(o),
                endpointProfileId = if (o.has("endpointProfileId")) o.optString("endpointProfileId", "")
                    else EndpointProfile.DEFAULT_ID,
                backupForId = if (o.has("backupForId")) o.optString("backupForId", "") else null,
                endpoint = o.optString("endpoint"),
                model = o.optString("model"),
                language = o.optString("language"),
                candidates = candidates,
                languageResolved = candidates.isNotEmpty() && o.opt("languageResolved") == true,
                segments = readSegments(o, candidates),
                prompt = o.optString("prompt"),
                recordingDurationMs = o.optLong("recordingDurationMs", 0L),
                quietRecording = o.opt("quietRecording") == true,
                terminalCapture = o.opt("terminalCapture") == true,
                pp = pp,
                flags = Flags(
                    fix = f.optBoolean("fix"),
                    shorten = f.optBoolean("shorten"),
                    emoji = f.optBoolean("emoji"),
                    rhyme = f.optBoolean("rhyme"),
                    translate = f.optBoolean("translate"),
                    terminal = f.optBoolean("terminal")
                )
            )
        } catch (e: Exception) {
            null
        }

        fun fromQueueItem(
            item: ProcessingQueue.QueueItem,
            id: String,
            audioPath: String,
            state: State,
            attemptCount: Int
        ): ParkedRecording {
            val c = item.transcriptionConfig
            val ppPref = item.ppPreferences
            val pp = ppPref?.let {
                Pp(
                    provider = it.provider,
                    endpoint = it.endpoint,
                    model = it.model,
                    temperature = it.temperature,
                    promptFix = it.promptFix,
                    promptShorten = it.promptShorten,
                    promptEmoji = it.promptEmoji,
                    promptSuffix = it.promptSuffix,
                    translateLang = it.translateLang,
                    translateModel = it.translateModel,
                    terminalVisible = it.terminalVisible
                )
            }
            return ParkedRecording(
                id = id,
                audioPath = audioPath,
                state = state,
                attemptCount = attemptCount,
                workId = item.workId,
                createdAt = item.createdAt,
                addTrailingSpace = item.addTrailingSpace,
                singleWordStripPunctuation = item.singleWordStripPunctuation,
                vocabulary = item.vocabulary,
                postProcessingVocabulary = item.postProcessingVocabulary,
                replacementRules = item.replacementRules,
                endpointProfileId = item.endpointProfileId,
                backupForId = item.backupForId,
                authMode = c.authMode,
                privateCa = c.privateCa,
                endpoint = c.endpoint,
                model = c.model,
                language = c.language,
                candidates = c.candidates,
                languageResolved = c.languageResolved,
                segments = c.segments,
                prompt = c.prompt,
                recordingDurationMs = c.recordingDurationMs,
                quietRecording = c.quietRecording,
                terminalCapture = item.terminalCapture ||
                    (item.anchor != null && item.anchor.target != DictationTarget.EDITOR),
                pp = pp,
                flags = Flags(
                    fix = item.ppFix,
                    shorten = item.ppShorten,
                    emoji = item.ppEmoji,
                    rhyme = item.ppRhyme,
                    translate = item.ppTranslate,
                    terminal = item.ppTerminal
                )
            )
        }
    }
}
