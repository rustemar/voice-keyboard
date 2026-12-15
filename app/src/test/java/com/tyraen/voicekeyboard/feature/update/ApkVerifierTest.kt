package com.tyraen.voicekeyboard.feature.update

import okio.ByteString.Companion.encodeUtf8
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ApkVerifierTest {
    private val first = "first certificate".encodeUtf8()
    private val second = "second certificate".encodeUtf8()
    private val installed = ApkVerifier.Identity("example.keyboard", "1.0", 10L, listOf(first))
    private val candidate = installed.copy(versionName = "1.1", versionCode = 11L)

    @Test fun `a newer release signed by the installed certificate is accepted`() {
        val sameBytes = "first certificate".encodeUtf8()
        assertTrue(ApkVerifier.matches(installed, candidate.copy(certificates = listOf(sameBytes)), "1.1"))
    }

    @Test fun `package and advertised version name must both match exactly`() {
        assertFalse(ApkVerifier.matches(installed, candidate.copy(packageName = "example.other"), "1.1"))
        assertFalse(ApkVerifier.matches(installed, candidate, "1.1.0"))
        assertFalse(ApkVerifier.matches(installed, candidate.copy(versionName = null), "1.1"))
        assertFalse(ApkVerifier.matches(installed, candidate.copy(versionName = ""), ""))
    }

    @Test fun `a greater version code is required even with matching version name`() {
        assertFalse(ApkVerifier.matches(installed, candidate.copy(versionCode = 10L), "1.1"))
        assertFalse(ApkVerifier.matches(installed, candidate.copy(versionCode = 9L), "1.1"))
        val major = 1L shl 32
        assertTrue(ApkVerifier.matches(installed, candidate.copy(versionCode = major), "1.1"))
        assertFalse(ApkVerifier.matches(installed.copy(versionCode = major), candidate, "1.1"))
    }

    @Test fun `missing or empty certificates fail closed even if both sides agree`() {
        for (invalid in listOf(emptyList(), listOf("".encodeUtf8()))) {
            val unsigned = candidate.copy(certificates = invalid)
            assertFalse(ApkVerifier.matches(installed, unsigned, "1.1"))
            assertFalse(ApkVerifier.matches(installed.copy(certificates = invalid), unsigned, "1.1"))
        }
    }

    @Test fun `a different signer or a partial match is refused`() {
        val extra = candidate.copy(certificates = listOf(first, second))
        assertFalse(ApkVerifier.matches(installed, candidate.copy(certificates = listOf(second)), "1.1"))
        assertFalse(ApkVerifier.matches(installed, extra, "1.1"))
        assertFalse(ApkVerifier.matches(installed.copy(certificates = extra.certificates), candidate, "1.1"))
    }

    @Test fun `multiple signers may reorder but may not repeat`() {
        val multi = installed.copy(certificates = listOf(first, second))
        assertTrue(ApkVerifier.matches(multi, candidate.copy(certificates = listOf(second, first)), "1.1"))
        val repeated = candidate.copy(certificates = listOf(first, first))
        assertFalse(ApkVerifier.matches(multi, repeated, "1.1"))
        assertFalse(ApkVerifier.matches(installed, repeated, "1.1"))
        assertFalse(ApkVerifier.matches(installed.copy(certificates = repeated.certificates), repeated, "1.1"))
    }
}
