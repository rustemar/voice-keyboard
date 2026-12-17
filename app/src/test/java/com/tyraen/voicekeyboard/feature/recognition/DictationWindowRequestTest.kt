package com.tyraen.voicekeyboard.feature.recognition

import org.junit.Assert.*
import org.junit.Test
import java.util.Locale

class DictationWindowRequestTest {
    @Test fun `normal requests need no additional consent`() {
        for (flag in listOf(parseOfflineFlag(false, null), parseOfflineFlag(true, false))) {
            val request = DictationWindowRequest(language = null, preferOffline = flag)
            assertNull(request.languageTag)
            assertFalse(request.needsConsent(alwaysAllow = false, allowOnce = false))
        }
    }

    @Test fun `offline preference prompts before using the provider`() {
        val request = DictationWindowRequest("en-CA", parseOfflineFlag(true, true))
        assertEquals("en-CA", request.languageTag)
        assertTrue(request.needsConsent(alwaysAllow = false, allowOnce = false))
    }

    @Test fun `one time consent does not carry over to another attempt`() {
        val request = DictationWindowRequest(null, true)
        assertFalse(request.needsConsent(alwaysAllow = false, allowOnce = true))
        assertTrue(request.needsConsent(alwaysAllow = false, allowOnce = false))
    }

    @Test fun `disabling the saved exception restores the prompt`() {
        val request = DictationWindowRequest(Locale.CANADA_FRENCH, true)
        assertEquals("fr-CA", request.languageTag)
        assertFalse(request.needsConsent(alwaysAllow = true, allowOnce = false))
        assertTrue(request.needsConsent(alwaysAllow = false, allowOnce = false))
    }

    @Test fun `wrong offline flag type is never treated as permission to use a provider`() {
        for (value in listOf("true", "false", 1, 0, null)) {
            assertThrows(IllegalArgumentException::class.java) { parseOfflineFlag(true, value) }
        }
    }

    @Test(expected = IllegalArgumentException::class)
    fun `unsupported language extra is rejected`() {
        DictationWindowRequest(42, true)
    }

    @Test fun `invalid language tag cannot reach the provider prompt`() {
        assertThrows(IllegalArgumentException::class.java) { DictationWindowRequest("bad tag", true) }
    }

    @Test fun `empty language can use the default locale`() {
        assertEquals("", DictationWindowRequest("", false).languageTag)
    }
}
