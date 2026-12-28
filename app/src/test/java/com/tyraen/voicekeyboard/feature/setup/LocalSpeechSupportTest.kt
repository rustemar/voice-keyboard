package com.tyraen.voicekeyboard.feature.setup

import com.tyraen.voicekeyboard.feature.setup.LocalSpeechSupport.*
import org.junit.Assert.*
import org.junit.Test

class LocalSpeechSupportTest {
    private fun support(
        sdk: Int = 29, is64Bit: Boolean = true, arch: String? = "aarch64",
        dir: String? = "/data/app/example/lib/arm64", lowRam: Boolean = false, ram: Long = 4_000_000_000L
    ) = LocalSpeechSupport.evaluate(sdk, is64Bit, arch, dir, lowRam, ram)

    @Test fun `Android 7 through 9 take precedence over architecture and memory`() {
        for (sdk in 24..28) {
            assertEquals(OLD_ANDROID, support(sdk))
            assertEquals(OLD_ANDROID, support(sdk, is64Bit = false, lowRam = true))
        }
        assertEquals(SUPPORTED, support(29))
    }

    @Test fun `both the process and installed JNI libraries must be arm64`() {
        assertEquals(SUPPORTED, support(35, arch = "arm64", dir = "/app/lib/arm64-v8a/"))
        assertEquals(UNSUPPORTED_ABI, support(is64Bit = false))
        assertEquals(UNSUPPORTED_ABI, support(arch = "x86_64"))
        assertEquals(UNSUPPORTED_ABI, support(arch = null))
        for (dir in listOf("/lib/arm", "/lib/armeabi-v7a", "/lib/x86", "/lib/x86_64", "/lib/arm64-other", null)) {
            assertEquals(UNSUPPORTED_ABI, support(dir = dir, lowRam = true))
        }
    }

    @Test fun `memory warning leaves a margin for hardware reservations`() {
        assertEquals(SUPPORTED, support(ram = 2_000_000_000L))
        assertEquals(SUPPORTED, support(ram = 1_700_000_000L))
        assertEquals(LIMITED_MEMORY, support(ram = 1_500_000_000L))
        assertEquals(LIMITED_MEMORY, support(lowRam = true))
        assertEquals(SUPPORTED, support(ram = 0L))
    }

    @Test fun `release gates the engine independently of the bundled keyboard and preview emulators`() {
        for (api in 24..37) {
            val arm = support(api)
            val emulator = support(api, arch = "x86_64", dir = "/app/lib/x86_64")
            assertEquals(api >= 29, arm.supportsEngine("release"))
            assertEquals(api >= 29, support(api, lowRam = true).supportsEngine("release"))
            assertFalse(emulator.supportsEngine("release"))
            assertEquals(api >= 29, emulator.supportsEngine("localPreview"))
            assertFalse(support(api, is64Bit = false, arch = "arm", dir = "/app/lib/arm").supportsEngine("release"))
        }
    }

    @Test fun `low memory changes the suggestion and leaves manual choice available`() {
        for (state in LocalSpeechSupport.values()) {
            assertEquals(state == SUPPORTED, state.suggestLocalFirst)
            assertEquals(state == SUPPORTED || state == LIMITED_MEMORY, state.canUseLocal)
        }
    }
}
