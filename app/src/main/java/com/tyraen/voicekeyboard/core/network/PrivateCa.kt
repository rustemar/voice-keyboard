package com.tyraen.voicekeyboard.core.network

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okio.ByteString.Companion.toByteString
import org.json.JSONObject
import java.security.cert.X509Certificate

/** A local choice for one speech profile. Only the public fingerprint and origin are persisted. */
data class PrivateCa(val origin: String, val sha256: String) {
    fun matches(endpoint: String): Boolean = origin == originOf(endpoint) && SHA256.matches(sha256)

    internal fun toJson(): JSONObject = JSONObject().put("origin", origin).put("sha256", sha256)

    companion object {
        private val SHA256 = Regex("[0-9a-f]{64}")

        /** Use the same URL parser as the HTTP client. Never persist user info, paths or query strings here. */
        fun originOf(endpoint: String): String? {
            val url = ApiEndpoint.complete(endpoint, "").toHttpUrlOrNull() ?: return null
            if (!url.isHttps || ApiEndpoint.isKnownProviderHost(url.host) ||
                url.username.isNotEmpty() || url.password.isNotEmpty()) return null
            val host = if (':' in url.host) "[${url.host}]" else url.host
            return "https://$host:${url.port}"
        }

        fun fingerprint(cert: X509Certificate): String = cert.encoded.toByteString().sha256().hex()

        internal fun readFrom(record: JSONObject): PrivateCa? {
            if (!record.has("privateCa")) return null // Legacy profile or system trust.
            // A damaged selection must fail the request, never silently change its trust policy.
            val ca = record.optJSONObject("privateCa")
            return PrivateCa(ca?.optString("origin").orEmpty(), ca?.optString("sha256").orEmpty())
        }
    }
}
