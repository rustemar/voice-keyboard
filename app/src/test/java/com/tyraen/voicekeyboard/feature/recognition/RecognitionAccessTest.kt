package com.tyraen.voicekeyboard.feature.recognition

import com.tyraen.voicekeyboard.core.config.AudioUploadFormat
import com.tyraen.voicekeyboard.core.config.SpeechAuthMode
import com.tyraen.voicekeyboard.core.config.UserPreferences
import com.tyraen.voicekeyboard.core.network.PrivateCa
import com.tyraen.voicekeyboard.feature.recognition.RecognitionAccess.Allowed
import com.tyraen.voicekeyboard.feature.recognition.RecognitionAccess.Denied
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class RecognitionAccessTest {
    private val original = UserPreferences(
        apiKey = "test-key", endpoint = "https://speech.example/v1/audio/transcriptions", model = "test",
        languages = "en", activeLanguage = "en", autoRecord = false, addTrailingSpace = false, prompt = ""
    )
    private var current = original
    private var enabled = true
    private var disclosed = true
    private var server = true
    private var verified = true
    private var beforeLoad: suspend () -> Unit = {}
    private val access = RecognitionAccess(
        { enabled }, { server }, { disclosed }, { beforeLoad(); current }, { verified }
    )

    @Test fun serverOnlyDevicesWorkButMissingExpectedEngineIsNotPermissionToUpload() {
        assertTrue(RecognitionAccess.serverMode(expectsEngine = false, local = null))
        assertFalse(RecognitionAccess.serverMode(expectsEngine = true, local = null))
        assertTrue(RecognitionAccess.serverMode(expectsEngine = true, local = false))
        assertFalse(RecognitionAccess.serverMode(expectsEngine = true, local = true))
    }

    @Test fun callerOptInDisclosureModeAndVerificationAreIndependentGates() = runTest {
        for (previous in listOf(null, original)) {
            enabled = false
            assertEquals(Denied.DISABLED, access.check(previous))
            enabled = true
            disclosed = false
            assertEquals(Denied.DISCLOSURE, access.check(previous))
            disclosed = true
            server = false
            assertEquals(Denied.SERVER_ONLY, access.check(previous))
            server = true
            verified = false
            assertEquals(Denied.PROFILE, access.check(previous))
            verified = true
            assertSame(original, (access.check(previous) as Allowed).preferences)
        }
    }

    @Test fun offlineConsentAndRecordingsCannotFollowChangedProfiles() = runTest {
        for (changed in listOf(
            original.copy(endpointProfileId = "other"),
            original.copy(endpoint = original.endpoint + "/another"),
            original.copy(apiKey = "changed"),
            original.copy(model = "other"),
            original.copy(authMode = SpeechAuthMode.NONE),
            original.copy(audioUploadFormat = AudioUploadFormat.WAV),
            original.copy(privateCa = PrivateCa("https://speech.example", "a".repeat(64)))
        )) {
            current = changed
            assertEquals(Denied.PROFILE, access.check(original))
        }
        current = original.copy(addTrailingSpace = true)
        assertTrue(access.check(original) is Allowed)
    }

    @Test fun windowsHaveIndependentSingleUseRequestsThatCannotFollowAProfileSwitch() = runTest {
        val first = WindowRecognitionProfiles.reserve(this, original) { fail("Already claimed") }
        val second = WindowRecognitionProfiles.reserve(this, original) { fail("Already claimed") }
        assertNotEquals(first, second)
        assertNull(WindowRecognitionProfiles.take("unknown"))
        current = original.copy(endpointProfileId = "changed")
        val profile = requireNotNull(WindowRecognitionProfiles.take(first))
        assertEquals(Denied.PROFILE, access.check(profile))
        assertNull(WindowRecognitionProfiles.take(first))
        assertSame(original, WindowRecognitionProfiles.take(second))
        assertNull(WindowRecognitionProfiles.take(second))
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test fun cancellingOrRecreatingAWindowDropsItsRequestAndAnUnclaimedRequestExpires() = runTest {
        val cancelled = WindowRecognitionProfiles.reserve(this, original) { fail("Cancelled") }
        WindowRecognitionProfiles.take(cancelled)
        val recreated = WindowRecognitionProfiles.reserve(this, original) { fail("Recreated") }
        WindowRecognitionProfiles.take(recreated)
        var timeouts = 0
        val next = WindowRecognitionProfiles.reserve(this, original) { timeouts++ }
        advanceUntilIdle()
        assertEquals(1, timeouts)
        for (id in listOf(cancelled, recreated, next)) assertNull(WindowRecognitionProfiles.take(id))
    }

    @Test fun modeOptInAndVerificationAreRecheckedAfterWaitingForSettings() = runTest {
        for (denial in listOf(Denied.SERVER_ONLY, Denied.DISABLED, Denied.PROFILE)) {
            val loading = CompletableDeferred<Unit>()
            val resume = CompletableDeferred<Unit>()
            beforeLoad = { loading.complete(Unit); resume.await() }
            val pending = async { access.check(original) }
            loading.await()
            server = denial != Denied.SERVER_ONLY
            verified = denial != Denied.PROFILE
            enabled = denial != Denied.DISABLED
            resume.complete(Unit)
            assertEquals(denial, pending.await())
            server = true
            enabled = true
            verified = true
        }
    }
}
