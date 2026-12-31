package com.tyraen.voicekeyboard.feature.ime

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

class RecordingStatusTest {
    @Test fun elapsedTimeStartsAtCaptureAndSkipsMissedTicks() {
        val recording = InputPhase.Capturing(5600)
        assertEquals(0L, recording.secondsAt(5599))
        assertEquals(0L, recording.secondsAt(6599))
        assertEquals(1L, recording.secondsAt(6600))
        assertEquals(61L, recording.secondsAt(67000))
    }

    @Test fun recordingStatusUsesInterfaceDigitsAndNeverWrapsMinutes() {
        val recording = InputPhase.Capturing(0)
        assertEquals("Recording… 0:00", recording.label("Recording…", 0, Locale.ENGLISH))
        assertEquals("Запись… 1:01", recording.label("Запись…", 61, Locale("ru")))
        assertEquals("Recording… 105:59", recording.label("Recording…", 6359, Locale.ENGLISH))
        assertEquals("تسجيل ١:٠٥", recording.label("تسجيل", 65, Locale("ar")))
    }
}
