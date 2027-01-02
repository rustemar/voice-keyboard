package com.tyraen.voicekeyboard.feature.ime.glide

import com.tyraen.voicekeyboard.core.config.TypingLayouts
import com.tyraen.voicekeyboard.feature.ime.QuickCorrectionLayouts
import org.junit.Assert.*
import org.junit.Test

class GlideLayoutSwitchTest {
    private val codes = QuickCorrectionLayouts.all.map { it.code } + "zh"

    @Test fun initialLayoutPrefersSavedChoiceThenInterfaceIncludingTapOnlyLayouts() {
        for (code in codes) {
            assertEquals(code, GlideLayouts.initial("", code).code)
            assertEquals(code, GlideLayouts.initial(code, "cs").code)
        }
        assertEquals("cs", GlideLayouts.initial("unknown", "cs").code)
        assertSame(GlideLayouts.pinyin, GlideLayouts.initial("zh", "cs"))
        assertEquals("en", GlideLayouts.initial("", "ja").code)
    }

    @Test fun everyDistinctPairSurvivesReopeningAndRepeatingTheCurrentLayout() {
        for (first in codes) for (second in codes) {
            if (first == second) continue
            // Start on a layout inferred from the UI, with no stored code yet.
            var history = TypingLayouts().select(first, second)
            for (expected in listOf(first, second, first)) {
                history = TypingLayouts(history.portable, history.pinyin, history.previous)
                val current = history.currentCode
                assertNotEquals("zh", history.portable)
                assertEquals(expected, history.previousCode)
                assertEquals(history, history.select(current, current))
                val next = GlideLayouts.quickSwitch(current, history.previousCode, listOf("fa", "en"), "de")
                assertEquals("$first ↔ $second", expected, next?.code)
                history = history.select(current, next!!.code)
            }
        }
    }

    @Test fun selectingAThirdLayoutReplacesTheOldestEvenWhenReturningFromPinyin() {
        val pair = TypingLayouts("fa").select("fa", "zh")
        assertEquals("fa", pair.portable)
        val changed = pair.select("zh", "pl")
        assertEquals(TypingLayouts("pl", previous = "zh"), changed)
        val restored = changed.select("pl", "zh")
        assertEquals("pl", restored.previousCode)
        assertEquals("pl", restored.portable)
        // An imported keyboard contains only the portable layout. No local pair or Pinyin flag.
        val imported = TypingLayouts(restored.portable)
        assertEquals("pl", imported.currentCode)
        assertNull(imported.previousCode)
    }

    @Test fun legacyPinyinRetainsTheLastRegularLayout() {
        val legacy = TypingLayouts("ar", pinyin = true)
        assertEquals("zh", legacy.currentCode)
        assertEquals("ar", legacy.previousCode)
        assertEquals("ar", GlideLayouts.quickSwitch("zh", legacy.previousCode, listOf("en"), "en")?.code)
    }

    @Test fun preferConfiguredLanguagesThenInterfaceThenEnglishOrThePicker() {
        for (code in codes) {
            val other = if (code == "en") "fr" else "en"
            val unsupported = listOf("auto", "ja", "ko", other)
            val configured = unsupported + listOf(code, "ru")
            assertEquals(code, GlideLayouts.quickSwitch(other, null, configured, "it")?.code)
            assertEquals(code, GlideLayouts.quickSwitch(other, other, unsupported, code)?.code)
            assertEquals(code, GlideLayouts.quickSwitch(other, "invalid", configured, "it")?.code)
            assertEquals("en".takeIf { code != "en" },
                GlideLayouts.quickSwitch(code, null, listOf("auto", code), code)?.code)
        }
        assertNull(GlideLayouts.quickSwitch("en", null, emptyList(), "ja"))
    }

    @Test fun suggestionDirectionDependsOnlyOnTheTypingLayoutAndPreservesTheBestWord() {
        assertEquals(setOf("ar", "fa"), codes.filter(GlideLayouts::rightToLeft).toSet())
        assertEquals(listOf(1, 0, 2), GlideLayouts.suggestionOrder(3, scrolling = false))
        for (size in listOf(1, 2, 3, 12)) {
            assertEquals((0 until size).toList(), GlideLayouts.suggestionOrder(size, scrolling = true))
        }
    }

    @Test fun regionalDictationTagsCycleDistinctLayoutsWithoutOverridingThePreviousLayout() {
        val codes = listOf("en-US", "en-GB", "pt-BR", "fa_IR", "ar-EG", "zh-CN", "es-419")
        assertEquals("pt", GlideLayouts.quickSwitch("en", null, codes, "fr")?.code)
        assertEquals("ru", GlideLayouts.quickSwitch("en", "ru", codes, "fr")?.code)
        assertEquals("fa", GlideLayouts.nextForDictation("pt", codes)?.code)
        assertEquals("zh", GlideLayouts.nextForDictation("ar", codes)?.code)
        assertEquals("es", GlideLayouts.nextForDictation("zh", codes)?.code)
        assertEquals("pt", QuickCorrectionLayouts.nextForDictation("en", codes)?.code)
        assertEquals(listOf("en", "pt", "fa", "ar", "es"),
            QuickCorrectionLayouts.orderedForDictation(codes).take(5).map { it.code })
        assertNull(GlideLayouts.nextForDictation("en", listOf("en-us", "en-gb")))
    }

    @Test fun simplifiedPinyinIsNotOfferedAsTheLayoutForTraditionalChinese() {
        for (code in listOf("zh-Hant", "zh-Hant-CN", "zh-TW", "zh_HK", "zh-MO")) {
            assertNull(code, GlideLayouts.quickSwitch("en", null, listOf(code), "en"))
        }
        for (code in listOf("zh-Hans", "zh-Hans-HK", "zh-CN", "zh_SG")) {
            assertEquals(code, "zh", GlideLayouts.quickSwitch("en", null, listOf(code), "en")?.code)
        }
    }
}
