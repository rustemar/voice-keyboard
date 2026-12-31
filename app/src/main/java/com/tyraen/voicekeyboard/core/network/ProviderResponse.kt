package com.tyraen.voicekeyboard.core.network

import okhttp3.Response
import org.json.JSONObject
import java.io.IOException

// Includes metadata such as timestamps and word segments. Check decoded bytes too:
// chunked and gzip responses often have no usable Content-Length.
private const val MAX_PROVIDER_BYTES = 4L * 1024 * 1024

internal fun Response.providerText(): String {
    // A job acknowledgement or a byte range is never a final dictation or edit.
    if (code == 202 || code == 206) throw IOException("Incomplete provider response (HTTP $code)")
    val payload = body ?: throw IOException("Empty response")
    if (payload.contentLength() > MAX_PROVIDER_BYTES || payload.source().request(MAX_PROVIDER_BYTES + 1)) {
        // Preserve the status code for authentication, rate limiting and retry decisions.
        if (!isSuccessful) return ""
        throw IOException("Provider response is too large")
    }
    return payload.string()
}

// Some compatible gateways serialize an absent refusal as an empty string.
internal fun JSONObject.hasRefusal(): Boolean =
    !isNull("refusal") && (opt("refusal") as? String)?.isBlank() != true
