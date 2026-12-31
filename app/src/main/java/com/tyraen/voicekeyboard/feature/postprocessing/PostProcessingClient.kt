package com.tyraen.voicekeyboard.feature.postprocessing

import com.tyraen.voicekeyboard.core.config.PostProcessingPreferences
import com.tyraen.voicekeyboard.core.logging.DiagnosticLog
import com.tyraen.voicekeyboard.core.network.awaitResponse
import com.tyraen.voicekeyboard.core.network.providerText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

class PostProcessingClient(
    private val httpClient: OkHttpClient,
    private val loadPreferences: (suspend () -> PostProcessingPreferences)? = null
) {

    companion object {
        private const val TAG = "PostProcessing"

        // A self-hosted service may log a request in an unrelated error. Only recognize
        // explicit rejections, never a model name or an echoed JSON field.
        private val TEMPERATURE_REJECTION = Regex(
            """^(?:the )?(?:temperature(?: parameter)?(?: is)? (?:unsupported|not supported|deprecated|""" +
                """invalid|not allowed|not permitted|not accepted|must be|cannot be set|does not support)|""" +
                """(?:unsupported|unknown|invalid)(?: (?:parameter|argument|value)(?: for)?)?:? temperature|""" +
                """(?:this )?model does not (?:support|accept)(?: the)? temperature)(?:[.,:;!\s]|$)"""
        )

        /**
         * Turns an HTTP failure into the line shown under the Apply button. The provider's own
         * message is appended when the body carries one: a 404 from OpenRouter means "unknown
         * model" as often as "wrong URL", and only the server can tell the user which it was.
         */
        fun describeFailure(statusCode: Int, body: String): String {
            val base = when (statusCode) {
                401 -> "Invalid API key"
                403 -> "Access denied (check region/permissions)"
                404 -> "Not found: check the endpoint URL and the model name"
                400, 422 -> "Request rejected: check the model name and settings"
                in 500..599 -> "Server error, try again later"
                else -> "API error $statusCode"
            }
            val detail = PostProcessingResponseParser.errorMessage(body)
                ?.replace(Regex("\\s+"), " ")
                ?.take(200)
            return if (detail.isNullOrBlank()) base else "$base ($detail)"
        }
    }

    class ApiException(val statusCode: Int, val body: String) :
        Exception("API error $statusCode: ${body.take(200)}")

    suspend fun process(
        prompt: PromptParts,
        prefs: PostProcessingPreferences,
        modelOverride: String? = null
    ): Result<String> = submit(prompt, prefs, modelOverride, local = false)

    /** Local dictation authorizes only this final transcript and the one visible instruction. */
    suspend fun processLocal(text: String, prefs: PostProcessingPreferences): Result<String> =
        submit(PromptParts(prefs.resolvedPromptFix(), text), prefs, modelOverride = null, local = true)

    private suspend fun submit(
        prompt: PromptParts, prefs: PostProcessingPreferences, modelOverride: String?, local: Boolean
    ): Result<String> = withContext(Dispatchers.IO) {
        try {
            if (local) require(prompt.userText.isNotBlank())
            val result = complete(prompt.systemInstruction, prompt.userText, prefs,
                modelOverride ?: prefs.resolvedModel(), local)
            if (local) {
                checkLocalConsent(prefs)
                check(result.isNotBlank())
            }
            DiagnosticLog.record(TAG, "Success: ${result.length} characters")
            Result.success(result)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Provider error bodies can echo the selected passage. Keep editor text out of logs.
            val failure = if (e is ApiException) "HTTP ${e.statusCode}" else e.javaClass.simpleName
            DiagnosticLog.recordFailure(TAG, "Failed: $failure")
            // The local fallback never needs provider text, even in an exception.
            Result.failure(if (local) IOException("Text processing unavailable") else e)
        }
    }

    suspend fun validateCredentials(
        prefs: PostProcessingPreferences
    ): Result<String> = withContext(Dispatchers.IO) {
        try {
            complete(null, "Reply with exactly: OK", prefs, prefs.resolvedModel(), local = false)
            DiagnosticLog.record(TAG, "Validation success")
            Result.success("API key is valid.")
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiException) {
            DiagnosticLog.recordFailure(TAG, "Validation failed", e)
            if (e.statusCode == 429) {
                Result.success("Rate limit exceeded, but key is valid")
            } else {
                Result.failure(Exception(describeFailure(e.statusCode, e.body)))
            }
        } catch (e: Exception) {
            DiagnosticLog.recordFailure(TAG, "Validation failed", e)
            Result.failure(Exception(e.message ?: "Unknown error"))
        }
    }

    private suspend fun complete(
        systemInstruction: String?,
        userText: String,
        prefs: PostProcessingPreferences,
        model: String,
        local: Boolean
    ): String {
        val claude = prefs.provider == PostProcessingPreferences.PROVIDER_CLAUDE
        val messages = JSONArray()
        if (!claude && systemInstruction != null) {
            messages.put(JSONObject().put("role", "system").put("content", systemInstruction))
        }
        messages.put(JSONObject().put("role", "user").put("content", userText))
        val body = JSONObject().apply {
            put("model", model)
            put("messages", messages)
            val temperature = prefs.resolvedTemperature().toDouble()
            if (claude) {
                if (systemInstruction != null) put("system", systemInstruction)
                put("temperature", temperature.coerceIn(0.0, 1.0))
                put("max_tokens", if (systemInstruction == null) 50 else 16384)
            } else {
                // OpenAI's reasoning models reject max_tokens, even on credential checks.
                put("temperature", temperature)
                if (model == PostProcessingPreferences.OPENAI_LUNA_MODEL && prefs.usesDirectOpenAi()) {
                    put("reasoning_effort", "none")
                }
            }
        }

        // Only one explicit retry. Some models don't accept a custom temperature.
        var (code, response) = post(prefs, body, local)
        if (code == 400 && rejectsTemperature(response, local)) {
            // Settings validation carries no user text. Local consent is checked in post.
            if (!local && systemInstruction != null && loadPreferences != null) {
                val live = loadPreferences.invoke()
                check(live.permitsRequest(prefs) && (!prefs.contextEnabled || live.contextEnabled))
            }
            DiagnosticLog.record(TAG, "Model rejects temperature, retrying without it")
            body.remove("temperature")
            val retry = post(prefs, body, local)
            code = retry.first
            response = retry.second
        }
        if (code !in 200..299) throw ApiException(code, response)
        // Only the credential probe can accept a truncated answer. Every other
        // request may replace editor text or feed an automatic send.
        val requireComplete = systemInstruction != null
        return if (claude) PostProcessingResponseParser.claudeText(response, requireComplete)
            else PostProcessingResponseParser.openAiText(response, requireComplete)
    }

    private fun rejectsTemperature(response: String, local: Boolean): Boolean {
        if (!response.contains("temperature", ignoreCase = true)) return false
        if (!local) return true
        // Some gateways echo the original request in unrelated errors. Don't replay it
        // unless the parameter or an explicit rejection message identifies temperature.
        val detail = when (response.trimStart().firstOrNull()) {
            '{' -> {
                val error = runCatching { JSONObject(response).optJSONObject("error") }.getOrNull()
                val parameter = error?.opt("param") as? String
                if (parameter != null) return parameter.equals("temperature", ignoreCase = true)
                PostProcessingResponseParser.errorMessage(response) ?: return false
            }
            '<', '[' -> return false
            else -> response.trim()
        }.lowercase()
        val plain = detail.filterNot { it == '\'' || it == '"' || it == '`' }
        return TEMPERATURE_REJECTION.containsMatchIn(plain)
    }

    private suspend fun post(
        prefs: PostProcessingPreferences, body: JSONObject, local: Boolean
    ): Pair<Int, String> {
        val payload = body.toString().toRequestBody("application/json".toMediaType())
        val request = Request.Builder().url(prefs.resolvedEndpoint()).apply {
            if (prefs.provider == PostProcessingPreferences.PROVIDER_CLAUDE) {
                addHeader("x-api-key", prefs.apiKey)
                addHeader("anthropic-version", "2023-06-01")
            } else {
                addHeader("Authorization", "Bearer ${prefs.apiKey}")
            }
            addHeader("Content-Type", "application/json")
            // A 503 with Retry-After: 0 can replay a buffered POST even with connection retries off.
            post(if (!local) payload else object : RequestBody() {
                override fun isOneShot() = true
                override fun contentType() = payload.contentType()
                override fun contentLength() = payload.contentLength()
                override fun writeTo(sink: BufferedSink) = payload.writeTo(sink)
            })
        }.build()
        val client = if (local) {
            checkLocalConsent(prefs)
            localClient(prefs)
        } else httpClient
        return client.newCall(request).awaitResponse { response ->
            val text = response.providerText()
            response.code to text
        }
    }

    private suspend fun checkLocalConsent(prefs: PostProcessingPreferences) {
        currentCoroutineContext().ensureActive()
        check(loadPreferences?.invoke()?.permitsLocalRequest(prefs) == true)
    }

    private fun localClient(prefs: PostProcessingPreferences): OkHttpClient {
        // OkHttp may queue a call or wait for DNS/TLS. Recheck after each wait, on its own
        // worker thread. Interceptors must throw IOException to report a refusal safely.
        val guard = Interceptor { chain ->
            try {
                runBlocking { checkLocalConsent(prefs) }
            } catch (_: Exception) {
                throw IOException("Local text processing no longer permitted")
            }
            if (chain.call().isCanceled() || chain.request().url != chain.call().request().url) {
                throw IOException("Local text request changed or cancelled")
            }
            chain.proceed(chain.request())
        }
        return httpClient.newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .addInterceptor(guard)
            .addNetworkInterceptor(guard)
            .build()
    }
}
