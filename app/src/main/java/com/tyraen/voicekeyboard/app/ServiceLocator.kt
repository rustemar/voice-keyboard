package com.tyraen.voicekeyboard.app

import android.content.Context
import com.tyraen.voicekeyboard.BuildConfig
import com.tyraen.voicekeyboard.core.config.ConnectionChecks
import com.tyraen.voicekeyboard.core.config.PreferenceStore
import com.tyraen.voicekeyboard.core.network.ApiEndpoint
import com.tyraen.voicekeyboard.core.network.ConnectivityMonitor
import com.tyraen.voicekeyboard.core.network.HttpClientProvider
import com.tyraen.voicekeyboard.feature.audio.RecordingSoundPlayer
import com.tyraen.voicekeyboard.feature.ime.ParkedRecordingStore
import com.tyraen.voicekeyboard.feature.ime.PendingTranscriptStore
import com.tyraen.voicekeyboard.feature.ime.ProcessingQueue
import com.tyraen.voicekeyboard.feature.postprocessing.PostProcessingClient
import com.tyraen.voicekeyboard.feature.setup.LocalSpeechSupport
import com.tyraen.voicekeyboard.feature.transcription.ChatCompletionsSpeechClient
import com.tyraen.voicekeyboard.feature.transcription.OnDeviceSpeech
import com.tyraen.voicekeyboard.feature.transcription.SpeechToTextClient
import com.tyraen.voicekeyboard.feature.transcription.TranscriptionConfig
import com.tyraen.voicekeyboard.feature.transcription.WhisperApiClient
import com.tyraen.voicekeyboard.feature.update.ReleaseChecker
import okhttp3.OkHttpClient
import java.io.File

object ServiceLocator {

    private lateinit var appContext: Context

    fun initialize(context: Context) {
        appContext = context.applicationContext
    }

    val httpClient: OkHttpClient by lazy { HttpClientProvider.create() }

    val preferenceStore: PreferenceStore by lazy { PreferenceStore(appContext) }

    val recordingSounds: RecordingSoundPlayer by lazy { RecordingSoundPlayer(appContext) }

    internal val expectsLocalEngine by lazy { LocalSpeechSupport.expectsEngine(appContext) }

    val onDeviceSpeech: OnDeviceSpeech?
        get() = if (expectsLocalEngine) appContext as? OnDeviceSpeech else null

    val speechToTextClient: SpeechToTextClient by lazy {
        val whisper = WhisperApiClient(httpClient)
        val chat = ChatCompletionsSpeechClient(httpClient)
        object : SpeechToTextClient {
            private fun forEndpoint(endpoint: String): SpeechToTextClient {
                require(endpoint != OnDeviceSpeech.ENDPOINT)
                return if (ApiEndpoint.usesChatCompletions(endpoint)) chat else whisper
            }

            override suspend fun transcribe(audioFile: File, config: TranscriptionConfig) =
                forEndpoint(config.endpoint).transcribe(audioFile, config)

            override suspend fun validateCredentials(config: TranscriptionConfig, cacheDir: File) =
                forEndpoint(config.endpoint).validateCredentials(config, cacheDir)
        }
    }

    val postProcessingClient: PostProcessingClient by lazy {
        PostProcessingClient(httpClient, preferenceStore::loadPostProcessing)
    }

    // The updater handles its own permitted HTTPS hops independently of the provider client.
    val releaseChecker: ReleaseChecker by lazy { ReleaseChecker(HttpClientProvider.create()) }

    val connectivityMonitor: ConnectivityMonitor by lazy { ConnectivityMonitor(appContext) }

    val parkedRecordingStore: ParkedRecordingStore by lazy { ParkedRecordingStore(appContext) }

    val pendingTranscriptStore: PendingTranscriptStore by lazy { PendingTranscriptStore(appContext) }

    /** Process-wide transcription engine. Survives IME view rebuilds so work is never orphaned. */
    val transcriptionQueue: ProcessingQueue by lazy {
        val checks = if (BuildConfig.COMBINED_KEYBOARD) {
            ConnectionChecks(appContext)
        } else null
        ProcessingQueue(
            speechClient = speechToTextClient,
            postProcessingClient = postProcessingClient,
            store = parkedRecordingStore,
            connectivity = connectivityMonitor,
            preferenceStore = preferenceStore,
            pendingTranscriptStore = pendingTranscriptStore,
            onDeviceSpeech = onDeviceSpeech,
            needsConnectionCheck = { checks?.needsCheck(it) == true }
        )
    }
}
