package com.tyraen.voicekeyboard.core.network

import android.net.http.X509TrustManagerExtensions
import okhttp3.Call
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Request
import java.security.KeyStore
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

internal object UserCaStore {
    /** Read on an IO thread. AndroidCAStore also contains system roots, so ask Android about each CA. */
    fun certificates(): List<X509Certificate> {
        val store = KeyStore.getInstance("AndroidCAStore").apply { load(null, null) }
        val extensions = X509TrustManagerExtensions(trustManager(null))
        return store.aliases().asSequence()
            .mapNotNull { store.getCertificate(it) as? X509Certificate }
            .filter { extensions.isUserAddedCertificate(it) && it.isUsableCa() }
            .distinct()
            .toList()
    }
}

private fun X509Certificate.isUsableCa(): Boolean {
    if (basicConstraints < 0) return false
    // When present, KeyUsage must include keyCertSign (bit 5).
    val usage = keyUsage
    if (usage != null && usage.getOrNull(5) != true) return false
    return try {
        checkValidity()
        true
    } catch (_: CertificateException) {
        false
    }
}

private fun trustManager(store: KeyStore?): X509TrustManager =
    TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply {
        init(store)
    }.trustManagers.filterIsInstance<X509TrustManager>().single()

/** Keep the private trust manager local to one request, including the silent validation probe. */
internal fun OkHttpClient.newSpeechCall(
    request: Request,
    privateCa: PrivateCa?,
    certificates: () -> List<X509Certificate> = UserCaStore::certificates
): Call {
    if (privateCa == null) return newCall(request)
    if (!privateCa.matches(request.url.toString())) {
        throw CertificateException("The selected CA does not match the speech server.")
    }
    // A PKIX trust anchor's dates need not be checked during chain validation. Recheck the
    // installed certificate on every call, even if a previous request completed moments ago.
    val ca = certificates().firstOrNull { PrivateCa.fingerprint(it) == privateCa.sha256 && it.isUsableCa() }
        ?: throw CertificateException("The selected CA is missing or no longer valid.")
    val store = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
        load(null, null)
        setCertificateEntry("speech", ca)
    }
    val manager = trustManager(store)
    if (manager.acceptedIssuers.singleOrNull() != ca) {
        throw CertificateException("Could not isolate the selected CA.")
    }
    val tls = SSLContext.getInstance("TLS").apply { init(null, arrayOf(manager), null) }
    // Each call owns a fresh pool and TLS context. Allow its HTTP/2 reader to drain:
    // zero idle capacity can close the socket while OkHttp is still reading the response.
    // No subsequent call shares this pool, even when it selects the same CA.
    return newBuilder()
        .connectionPool(ConnectionPool(1, 1, TimeUnit.SECONDS))
        .sslSocketFactory(tls.socketFactory, manager)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()
        .newCall(request)
}
