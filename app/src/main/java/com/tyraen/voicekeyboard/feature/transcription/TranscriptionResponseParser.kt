package com.tyraen.voicekeyboard.feature.transcription

import okhttp3.MediaType
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener

/** Multipart providers can return a plain transcript or a JSON object with a root text field. */
object TranscriptionResponseParser {
    private val page = Regex("""^<(?:!doctype\s+html|html|head|body)\b""", RegexOption.IGNORE_CASE)

    fun extractText(rawBody: String, contentType: MediaType? = null): String {
        val body = rawBody.trim()
        val subtype = contentType?.subtype
        // A custom server can label ordinary text as HTML. Reject actual markup and login
        // pages, even if a gateway returned HTTP 200 without a Content-Type.
        if (page.containsMatchIn(body) || (body.startsWith('<') && subtype in setOf("html", "xhtml+xml"))) {
            throw IllegalArgumentException("Got a web page instead of a transcript. Check the endpoint URL.")
        }
        val expectsJson = subtype == "json" || subtype?.endsWith("+json") == true
        if (expectsJson || body.startsWith('{')) {
            try {
                val tokens = JSONTokener(body)
                val json = JSONObject(tokens)
                // Never pass an error envelope or partial result to the editor. Avoid reflecting
                // the response itself, which can include parts of the request.
                require(json.isNull("error")) { "Speech provider returned an error instead of a transcript" }
                val text = json.opt("text")
                if (text is String) {
                    // A proxy can append a second result or an error even in text mode.
                    require(tokens.nextClean() == '\u0000') { "Unexpected data after transcript" }
                    return text.trim()
                }
            } catch (_: JSONException) {
                // In text mode a transcript can legitimately start with a brace.
            }
            require(!expectsJson) { "Invalid JSON transcript. Check the endpoint URL and model." }
        }
        return body
    }
}
