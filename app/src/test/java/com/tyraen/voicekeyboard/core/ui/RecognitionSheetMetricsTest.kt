package com.tyraen.voicekeyboard.core.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class RecognitionSheetMetricsTest {
    private val density = 2.75f
    private val displayHeight = 2400

    @Test
    fun fallbackMatchesMeasuredSwiftKeyHeightOnRedmiNote13() {
        // Measured SwiftKey IME frame on the Redmi Note 13: [0,1122][1080,2400] -> 1278 px at 440 dpi.
        assertEquals(1278, RecognitionSheetMetrics.resolveHeightPx(
            observedPx = null, saved = null, density = density, displayHeightPx = displayHeight))
    }

    @Test
    fun liveObservationWinsOverSavedAndFallback() {
        val saved = SavedImeHeight(heightPx = 1278, displayHeightPx = displayHeight)
        assertEquals(1100, RecognitionSheetMetrics.resolveHeightPx(
            observedPx = 1100, saved = saved, density = density, displayHeightPx = displayHeight))
    }

    @Test
    fun savedHeightIsExactForSameDisplayHeight() {
        val saved = SavedImeHeight(heightPx = 1278, displayHeightPx = displayHeight)
        assertEquals(1278, RecognitionSheetMetrics.resolveHeightPx(
            observedPx = null, saved = saved, density = density, displayHeightPx = displayHeight))
    }

    @Test
    fun savedHeightScalesWhenDisplayHeightChanges() {
        val saved = SavedImeHeight(heightPx = 1278, displayHeightPx = 2400)
        assertEquals(575, RecognitionSheetMetrics.resolveHeightPx(
            observedPx = null, saved = saved, density = density, displayHeightPx = 1080))
    }

    @Test
    fun invalidSavedOrObservedValuesAreIgnored() {
        for (saved in listOf(
            SavedImeHeight(heightPx = 0, displayHeightPx = 2400),
            SavedImeHeight(heightPx = 1278, displayHeightPx = 0),
            SavedImeHeight(heightPx = 2400, displayHeightPx = 2400),
            SavedImeHeight(heightPx = 2600, displayHeightPx = 2400)
        )) {
            assertEquals(1278, RecognitionSheetMetrics.resolveHeightPx(
                observedPx = null, saved = saved, density = density, displayHeightPx = displayHeight))
        }
        assertEquals(1278, RecognitionSheetMetrics.resolveHeightPx(
            observedPx = 0, saved = null, density = density, displayHeightPx = displayHeight))
    }

    @Test
    fun largeObservationIsClampedToDisplayLimit() {
        // 65% of a 2400 px display is 1560 px.
        assertEquals(1560, RecognitionSheetMetrics.resolveHeightPx(
            observedPx = 2200, saved = null, density = density, displayHeightPx = displayHeight))
        // Landscape: 65% of 1080 px is 702 px, instead of the 1278 px portrait fallback.
        assertEquals(702, RecognitionSheetMetrics.resolveHeightPx(
            observedPx = null, saved = null, density = density, displayHeightPx = 1080))
    }

    @Test
    fun tinyDisplayClampsToDisplayLimit() {
        // 65% of 200 px is 130 px, which is below the 160 dp floor.
        assertEquals(130, RecognitionSheetMetrics.resolveHeightPx(
            observedPx = null, saved = null, density = 1f, displayHeightPx = 200))
    }
}
