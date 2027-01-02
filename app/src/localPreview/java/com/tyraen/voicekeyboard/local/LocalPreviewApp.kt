package com.tyraen.voicekeyboard.local

import android.app.Activity
import android.content.SharedPreferences
import com.tyraen.voicekeyboard.feature.setup.KeyboardNotices
import android.os.SystemClock
import androidx.core.app.LocaleManagerCompat
import com.tyraen.voicekeyboard.R
import com.tyraen.voicekeyboard.core.config.applyAndVerify
import com.tyraen.voicekeyboard.core.locale.LocalLanguageNames
import com.tyraen.voicekeyboard.app.DictationApp
import com.tyraen.voicekeyboard.feature.transcription.OnDeviceSpeech
import com.tyraen.voicekeyboard.feature.transcription.HallucinationFilter
import com.tyraen.voicekeyboard.feature.transcription.OnDeviceSpeech.Language
import com.tyraen.voicekeyboard.feature.transcription.TranscriptionConfig
import com.tyraen.voicekeyboard.local.LocalModels.Model
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import java.io.File

/** Model downloads and the local speech engine are independent of provider credentials. */
class LocalPreviewApp : DictationApp(), OnDeviceSpeech, KeyboardNotices {
    override val licenseLabel get() = R.string.local_license
    override fun showNotices(activity: Activity) = activity.showLicenses()

    override val settingsActivity get() = LocalSetupActivity::class.java
    val options by lazy { getSharedPreferences("local_dictation", MODE_PRIVATE) }

    // A prior Local installation must keep processing dictation on the device after upgrade.
    override var localEnabled: Boolean
        get() = options.getBoolean("localEnabled", true)
        set(value) { options.edit().putBoolean("localEnabled", value).applyAndVerify(this, options) }

    override fun observeMode(onChange: () -> Unit): () -> Unit {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == "localEnabled" || key == "choiceRevision") onChange()
        }
        options.registerOnSharedPreferenceChangeListener(listener)
        return { options.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    private fun installedSelection() = LocalModels.selected(this)?.takeIf { LocalModels.installed(this, it) }

    override val localModelTitle: String?
        get() = installedSelection()?.let { model ->
            if (model.engine == Engine.TINY) {
                val pairs = activeCandidates(model)
                if (pairs.isEmpty()) "Telegram TinyASR · " + LocalLanguageNames.key(language(model))
                else "TinyASR · " + getString(R.string.tiny_auto) + " · " + TinyLanguages.summary(pairs)
            } else model.title
        }

    override val keyboardModelTitle: String?
        get() = installedSelection()?.let { model ->
            val code = LanguagePlan.activeCode(model, preferredLanguage(), language(model))
            LanguagePlan.keyboardStatus(model, code, activeCandidates(model), getString(R.string.tiny_auto))
        }

    private val earlyScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    internal val liveProgress = MutableStateFlow<Int?>(null)
    internal var liveDraft: Boolean
        get() = options.getBoolean("tinyDraft", false)
        set(value) { options.edit().putBoolean("tinyDraft", value).apply() }

    override var liveFieldDraft: Boolean
        get() = options.getBoolean("tinyFieldDraft", false)
        set(value) { options.edit().putBoolean("tinyFieldDraft", value).apply() }

    override val supportsLiveDraft: Boolean get() = localEnabled && LocalModels.selected(this)?.let {
        it.engine == Engine.TINY && LocalModels.installed(this, it)
    } == true

    internal var transcribeWhileRecording: Boolean
        get() = options.getBoolean("earlyGiga", true)
        set(value) { options.edit().putBoolean("earlyGiga", value).apply() }

    override fun beginEarly(route: OnDeviceSpeech.Route): OnDeviceSpeech.Early? {
        SpeechBenchmark.interruptForDictation()
        val model = LocalModels.all.find { it.id == route.model } ?: return null
        if (model.engine == Engine.TINY && (liveDraft || liveFieldDraft)) {
            val codes = route.candidates.map { TinyLanguages.detectorCode(it.language) }
            val windows = TinyLanguages.Windows()
            return TinyCapture(earlyScope, route, SystemClock::elapsedRealtime,
                detect = { file, samples ->
                    val detected = TinyAsrEngine.detectPrefix(file, samples, codes, windows)
                    detected?.let { route.candidates.getOrNull(codes.indexOf(it)) }
                },
                open = { choice ->
                    val selected = checkNotNull(TinyLanguages.model(choice))
                    LocalRecognition.stream(this, selected, choice.language)
                },
                deliver = { file, config, live -> recognizeFile(file, config, null, live) }
            )
        }
        if (!model.engine.supportsEarly) return null
        return GigaCapture(
            earlyScope, transcribeWhileRecording, SystemClock::elapsedRealtime,
            display = { liveProgress.value = it },
            recognize = { file, offset, available -> LocalRecognition.next(this, model, file, offset, available) },
            finish = { file, config, capture ->
                recognizeFile(file, config, capture.takeIf { config.model == route.model && config.language == route.language })
            }
        )
    }

    override fun onCreate() {
        super.onCreate()
        TinyAsrEngine.initialize(applicationContext)
        clearMissingDetection()
    }

    private fun languageKey(model: Model) = when {
        model.id == "tinyasr" -> "tinyLanguage"
        model.engine == Engine.WHISPER -> "language"
        else -> "language.${model.id}"
    }

    // Android 13+ can change the per-app locale after the base application
    // context has been attached. Explicit dictation choices still take priority.
    internal fun systemLanguage(): String? = LocaleManagerCompat.getSystemLocales(this)[0]
        ?.let(LocalLanguageNames::deviceCode)?.takeIf { it in LanguagePlan.codes }

    private fun defaultLanguage(): String =
        LocaleManagerCompat.getApplicationLocales(this)[0]?.let(LocalLanguageNames::deviceCode)
            ?.takeIf { it in LanguagePlan.codes } ?: systemLanguage() ?: "en"

    fun preferredLanguage(): String {
        options.getString("preferredLanguage", null)?.takeIf { it in LanguagePlan.codes }?.let { return it }
        val selected = LocalModels.selected(this)
        return if (selected?.engine == Engine.TINY) language(selected) else defaultLanguage()
    }

    fun language(model: Model): String {
        val saved = options.getString(languageKey(model), null)
        // Avoid a system locale service call on every refresh of a configured keyboard.
        if (saved != null) return LanguagePlan.route(model, saved)
        return LanguagePlan.storedRoute(model, null, options.getString("language", null), defaultLanguage())
    }

    val choiceRevision get() = options.getLong("choiceRevision", 0L)

    /** Per-language choices and the active route only change through an explicit UI action. */
    fun activate(model: Model, code: String): Boolean {
        val auto = model.engine == Engine.WHISPER && code == "auto"
        if (!LanguagePlan.supportsShortcut(model, code)) return false
        if (!LocalModels.installed(this, model)) return false
        val edit = options.edit().putString(languageKey(model), LanguagePlan.route(model, code))
            .putBoolean("tinyAuto", false)
        // Older installs can have an active model but no per-language preference yet.
        val old = LocalModels.selected(this)
        if (old != null) {
            val previous = LanguagePlan.activeCode(old, preferredLanguage(), language(old))
            if (LanguagePlan.supportsShortcut(old, previous) && !options.contains("choice.$previous") &&
                LocalModels.installed(this, old)) edit.putString("choice.$previous", old.id)
        }
        if (!auto) edit.putString("preferredLanguage", code)
        if (!LocalModels.select(this, model)) return false
        edit.putString("choice.$code", model.id).putLong("choiceRevision", choiceRevision + 1).apply()
        return true
    }

    fun remembered(code: String): Model? {
        val id = options.getString("choice.$code", null) ?: return null
        return LocalModels.all.find { it.id == id && LanguagePlan.supportsShortcut(it, code) && LocalModels.installed(this, it) }
    }

    internal fun savedCandidates(): List<Language> {
        val saved = options.getString("tinyCandidates", null) ?: return emptyList()
        if (!LocalModels.installed(this, TinyCatalog.detector)) return emptyList()
        return TinyLanguages.installed(saved) { LocalModels.installed(this, it) }
    }

    /** Main thread. Repair a missing detector before offering to recover an old WAV.
     * Restoring that dependency must not restore Auto for future recordings. */
    internal fun clearMissingDetection() {
        val saved = options.getString("tinyCandidates", null) ?: return
        if (LocalModels.installed(this, TinyCatalog.detector)) return
        val selected = LocalModels.selected(this)
        val pairs = TinyLanguages.installed(saved) { LocalModels.installed(this, it) }
        val fallback = pairs.firstOrNull()?.takeIf {
            options.getBoolean("tinyAuto", false) && selected != null &&
                it == Language(selected.id, language(selected))
        }
        clearDetection(fallback)
    }

    internal fun clearDetection(first: Language? = selectedRoute()?.candidates?.firstOrNull()) {
        if (first != null) {
            val manual = remembered(first.language) ?: checkNotNull(TinyLanguages.model(first))
            if (manual != LocalModels.selected(this)) activate(manual, first.language)
        }
        options.edit().remove("tinyCandidates").remove("tinyAuto")
            .putLong("choiceRevision", choiceRevision + 1).apply()
    }

    /** Reinstalling a package for an old recording must not add it back to new recordings. */
    internal fun removeDetectionPack(remaining: List<Language>, detecting: Boolean) {
        // After deletion selectedRoute() can no longer recover the previous fallback.
        if (remaining.size < 2) return clearDetection(remaining.firstOrNull()?.takeIf { detecting })
        // The user can also delete a local model while dictating on a server.
        if (detecting && LocalModels.selected(this) == null && saveDetection(remaining)) return
        options.edit().putString("tinyCandidates", TinyLanguages.encode(remaining))
            .putBoolean("tinyAuto", detecting).putLong("choiceRevision", choiceRevision + 1).apply()
    }

    private fun activeCandidates(model: Model): List<Language> {
        if (model.engine != Engine.TINY || !options.getBoolean("tinyAuto", false)) return emptyList()
        return savedCandidates().takeIf { it.firstOrNull() == Language(model.id, language(model)) }.orEmpty()
    }

    internal fun useDetection(pairs: List<Language>) = localEnabled && saveDetection(pairs)

    private fun saveDetection(pairs: List<Language>): Boolean {
        if (!TinyLanguages.valid(pairs) || !LocalModels.installed(this, TinyCatalog.detector)) return false
        val first = pairs.first()
        if (pairs.any { !LocalModels.installed(this, checkNotNull(TinyLanguages.model(it))) }) return false
        val model = checkNotNull(TinyLanguages.model(first))
        if (!LocalModels.select(this, model)) return false
        options.edit().putString(languageKey(model), first.language).putString("preferredLanguage", first.language)
            .putString("tinyCandidates", TinyLanguages.encode(pairs)).putBoolean("tinyAuto", true)
            .putLong("choiceRevision", choiceRevision + 1).apply()
        return true
    }

    override fun shortcuts(): List<OnDeviceSpeech.Shortcut> {
        if (!localEnabled) return emptyList()
        val model = installedSelection() ?: return emptyList()
        val saved = savedCandidates()
        val code = language(model)
        val enabled = options.getBoolean("tinyAuto", false) && saved.firstOrNull() == Language(model.id, code)
        val manual = LanguagePlan.shortcuts(model.takeUnless { enabled }, preferredLanguage(), code, ::remembered)
        return TinyLanguages.shortcuts(manual, saved, enabled)
    }

    override fun useShortcut(shortcut: OnDeviceSpeech.Shortcut): Boolean {
        // A popup can outlive a settings change or model deletion.
        if (!localEnabled || shortcut.active || shortcut !in shortcuts()) return false
        if (shortcut.code == OnDeviceSpeech.TINY_AUTO) return useDetection(shortcut.candidates)
        val model = LocalModels.all.find { it.id == shortcut.model } ?: return false
        return activate(model, shortcut.code)
    }

    override fun selectedRoute(): OnDeviceSpeech.Route? {
        val model = installedSelection() ?: return null
        return OnDeviceSpeech.Route(model.id, language(model), activeCandidates(model))
    }

    override suspend fun detectSegments(audio: File, candidates: List<Language>): List<OnDeviceSpeech.Segment> {
        if (!TinyPhrases.supports(candidates)) return emptyList()
        return try {
            TinyAsrEngine.detectSegments(this, audio, candidates)
        } catch (e: CancellationException) {
            throw e
        } catch (_: LinkageError) {
            emptyList()
        } catch (_: Exception) {
            // If phrase detection is unavailable, retain the normal final language decision.
            emptyList()
        }
    }

    override suspend fun detectLanguage(audio: File, candidates: List<Language>): Language {
        // A restored list can refer to an obsolete pack or duplicate a language.
        // Its first pair still matches the recording's original manual route.
        if (!TinyLanguages.valid(candidates)) return candidates.first()
        val detected = try {
            // An unresolved recording needs the detector. Let the queue retain the WAV
            // for manual retry instead of permanently guessing after model removal.
            if (!LocalModels.installed(this, TinyCatalog.detector)) throw LocalModels.InvalidModel()
            TinyAsrEngine.detect(audio, candidates.map { TinyLanguages.detectorCode(it.language) })
        } catch (e: java.io.IOException) {
            LocalModels.discardBrokenDetector(this)
            withContext(Dispatchers.Main.immediate) { clearMissingDetection() }
            throw e
        }
        return TinyLanguages.resolve(candidates, detected) { LocalModels.installed(this, it) }
    }

    override suspend fun validateCredentials(config: TranscriptionConfig, cacheDir: File) =
        Result.failure<String>(UnsupportedOperationException())

    override suspend fun transcribe(audioFile: File, config: TranscriptionConfig): Result<String> =
        recognizeFile(audioFile, config, null)

    private suspend fun recognizeFile(
        audioFile: File, config: TranscriptionConfig, capture: GigaCapture?, live: TinyCapture? = null
    ): Result<String> {
        SpeechBenchmark.interruptForDictation()
        val model = LocalModels.all.find { it.id == config.model }
        if (config.endpoint != OnDeviceSpeech.ENDPOINT || model == null ||
            !LocalModels.installed(this, model)) return failed(R.string.local_missing)
        return try {
            val pieces = capture?.completed().orEmpty()
            val streamed = if (live == null || config.segments.isNotEmpty()) null else withContext(Dispatchers.IO) {
                live.completed(audioFile, config)?.let {
                    LocalRecognition.Transcript(HallucinationFilter.clean(it,
                        recordingDurationMs = config.recordingDurationMs, quietRecording = config.quietRecording),
                        live.elapsedMs)
                }
            }
            val result = when {
                streamed != null -> streamed
                config.segments.isNotEmpty() -> LocalRecognition.transcribeSegments(this, audioFile, config)
                else -> LocalRecognition.run(this, model, audioFile, config.language,
                    config.recordingDurationMs, config.quietRecording, ready = pieces)
            }
            val stopped = capture?.stoppedAt ?: live?.stoppedAt
            val latency = stopped?.takeIf { it >= 0 }?.let { SystemClock.elapsedRealtime() - it } ?: -1L
            options.edit().putString("lastModel", model.title)
                .putLong("recording", config.recordingDurationMs)
                .putLong("inference", result.elapsedMs)
                .putLong("stopLatency", latency)
                .putBoolean("earlyEnabled", capture?.enabled == true || streamed != null)
                .putInt("readySamples", capture?.readySamples ?: live?.readySamples?.takeIf { streamed != null } ?: 0)
                .putString("result", if (result.text.isEmpty()) "empty" else "done").apply()
            Result.success(result.text)
        } catch (e: CancellationException) {
            throw e
        } catch (_: LinkageError) {
            failed(R.string.local_engine_error)
        } catch (_: Exception) {
            failed(R.string.local_engine_error)
        }
    }

    private suspend fun failed(message: Int): Result<String> {
        withContext(Dispatchers.Main) {
            android.widget.Toast.makeText(this@LocalPreviewApp, message, android.widget.Toast.LENGTH_LONG).show()
        }
        return Result.failure(IllegalStateException("Local model unavailable"))
    }
}
