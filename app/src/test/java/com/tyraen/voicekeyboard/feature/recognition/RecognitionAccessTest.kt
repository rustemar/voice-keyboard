package com.tyraen.voicekeyboard.feature.recognition

import com.tyraen.voicekeyboard.core.config.AudioUploadFormat
import com.tyraen.voicekeyboard.core.config.SpeechAuthMode
import com.tyraen.voicekeyboard.core.config.UserPreferences
import com.tyraen.voicekeyboard.core.network.PrivateCa
import com.tyraen.voicekeyboard.feature.recognition.RecognitionAccess.Allowed
import com.tyraen.voicekeyboard.feature.recognition.RecognitionAccess.AllowedLocal
import com.tyraen.voicekeyboard.feature.recognition.RecognitionAccess.Denied
import com.tyraen.voicekeyboard.feature.recognition.RecognitionAccess.RequestContext
import com.tyraen.voicekeyboard.feature.transcription.OnDeviceSpeech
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
    private val route = OnDeviceSpeech.Route("tinyasr", "ar")
    private var current = original
    private var enabled = true
    private var disclosed = true
    private var local = false
    private var routeNow: OnDeviceSpeech.Route? = null
    private var verified = true
    private var beforeLoad: suspend () -> Unit = {}
    private var loads = 0
    private val access = RecognitionAccess(
        { enabled }, { local }, { disclosed }, { beforeLoad(); loads++; current }, { verified }, { routeNow }
    )

    @Test fun serverOnlyDevicesWorkButMissingExpectedEngineIsNotPermissionToUpload() {
        assertTrue(RecognitionAccess.serverMode(expectsEngine = false, local = null))
        assertFalse(RecognitionAccess.serverMode(expectsEngine = true, local = null))
        assertTrue(RecognitionAccess.serverMode(expectsEngine = true, local = false))
        assertFalse(RecognitionAccess.serverMode(expectsEngine = true, local = true))
    }

    @Test fun serverOptInDisclosureModeAndVerificationAreIndependentGates() = runTest {
        for (previous in listOf(null, RequestContext.Server(original))) {
            enabled = false
            assertEquals(Denied.DISABLED, access.check(previous))
            enabled = true
            disclosed = false
            assertEquals(Denied.DISCLOSURE, access.check(previous))
            disclosed = true
            verified = false
            assertEquals(Denied.PROFILE, access.check(previous))
            verified = true
            assertSame(original, (access.check(previous) as Allowed).preferences)
        }
    }

    @Test fun localDictationNeedsOptInDisclosureAndInstalledModelButNoServerSettings() = runTest {
        local = true
        routeNow = null
        current = original.copy(apiKey = "", endpoint = "", model = "")
        verified = false
        beforeLoad = { error("Local dictation must not load server settings") }
        enabled = false
        assertEquals(Denied.DISABLED, access.check())
        enabled = true
        disclosed = false
        assertEquals(Denied.DISCLOSURE, access.check())
        disclosed = true
        assertEquals(Denied.LOCAL_MODEL, access.check())
        routeNow = route
        val allowed = access.check() as AllowedLocal
        assertEquals(route, allowed.route)
        assertEquals(0, loads)
    }

    @Test fun localWindowPinsItsRouteAndRejectsAModeOrModelChange() = runTest {
        local = true
        routeNow = route
        beforeLoad = { error("Local dictation must not load server settings") }
        assertEquals(AllowedLocal(route).route, (access.check(RequestContext.Local(route)) as AllowedLocal).route)
        assertEquals(Denied.PROFILE, access.check(RequestContext.Server(original)))
        routeNow = route.copy(language = "en")
        assertEquals(Denied.PROFILE, access.check(RequestContext.Local(route)))
        routeNow = null
        assertEquals(Denied.LOCAL_MODEL, access.check(RequestContext.Local(route)))
        assertEquals(Denied.LOCAL_MODEL, access.check())
        assertEquals(0, loads)
    }

    @Test fun serverModeRejectsALocalWindowAndNeverFallsBack() = runTest {
        routeNow = route
        verified = true
        assertEquals(Denied.PROFILE, access.check(RequestContext.Local(route)))
        assertTrue(access.check(RequestContext.Server(original)) is Allowed)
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
            assertEquals(Denied.PROFILE, access.check(RequestContext.Server(original)))
        }
        current = original.copy(addTrailingSpace = true)
        assertTrue(access.check(RequestContext.Server(original)) is Allowed)
    }

    @Test fun windowsHaveIndependentSingleUseRequestsThatCannotFollowAProfileSwitch() = runTest {
        val first = WindowRecognitionProfiles.reserve(this, RequestContext.Server(original)) { fail("Already claimed") }
        val second = WindowRecognitionProfiles.reserve(this, RequestContext.Server(original)) { fail("Already claimed") }
        val localRequest = WindowRecognitionProfiles.reserve(this, RequestContext.Local(route)) { fail("Already claimed") }
        assertNotEquals(first, second)
        assertNull(WindowRecognitionProfiles.take("unknown"))
        current = original.copy(endpointProfileId = "changed")
        val profile = requireNotNull(WindowRecognitionProfiles.take(first))
        assertEquals(RequestContext.Server(original), profile)
        assertEquals(Denied.PROFILE, access.check(profile))
        assertNull(WindowRecognitionProfiles.take(first))
        assertEquals(RequestContext.Local(route), WindowRecognitionProfiles.take(localRequest))
        assertNull(WindowRecognitionProfiles.take(localRequest))
        val secondContext = requireNotNull(WindowRecognitionProfiles.take(second))
        assertTrue(secondContext is RequestContext.Server)
        assertSame(original, (secondContext as RequestContext.Server).preferences)
        assertNull(WindowRecognitionProfiles.take(second))
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test fun cancellingOrRecreatingAWindowDropsItsRequestAndAnUnclaimedRequestExpires() = runTest {
        val cancelled = WindowRecognitionProfiles.reserve(this, RequestContext.Server(original)) { fail("Cancelled") }
        WindowRecognitionProfiles.take(cancelled)
        val recreated = WindowRecognitionProfiles.reserve(this, RequestContext.Server(original)) { fail("Recreated") }
        WindowRecognitionProfiles.take(recreated)
        var timeouts = 0
        val next = WindowRecognitionProfiles.reserve(this, RequestContext.Server(original)) { timeouts++ }
        advanceUntilIdle()
        assertEquals(1, timeouts)
        for (id in listOf(cancelled, recreated, next)) assertNull(WindowRecognitionProfiles.take(id))
    }

    @Test fun modeOptInAndVerificationAreRecheckedAfterWaitingForSettings() = runTest {
        for (denial in listOf(Denied.DISABLED, Denied.PROFILE)) {
            val loading = CompletableDeferred<Unit>()
            val resume = CompletableDeferred<Unit>()
            beforeLoad = { loading.complete(Unit); resume.await() }
            local = false
            routeNow = null
            enabled = true
            verified = true
            val pending = async { access.check(RequestContext.Server(original)) }
            loading.await()
            when (denial) {
                Denied.DISABLED -> enabled = false
                Denied.PROFILE -> verified = false
                else -> error("Unexpected denial")
            }
            resume.complete(Unit)
            assertEquals(denial, pending.await())
        }
    }

    @Test fun switchingToLocalModeWhileServerSettingsLoadRejectsThePinnedRequest() = runTest {
        val loading = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        beforeLoad = { loading.complete(Unit); resume.await() }
        local = false
        routeNow = null
        val pending = async { access.check(RequestContext.Server(original)) }
        loading.await()
        local = true
        routeNow = route
        resume.complete(Unit)
        assertEquals(Denied.PROFILE, pending.await())
    }
}
