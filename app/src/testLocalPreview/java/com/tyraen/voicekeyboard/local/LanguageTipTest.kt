package com.tyraen.voicekeyboard.local

import com.tyraen.voicekeyboard.local.QuickStartModel.Device
import org.junit.Assert.*
import org.junit.Test

class LanguageTipTest {
    private val capable = Device(8_000_000_000L, false, 8, 1_000_000_000L)
    private val targets = mapOf("fa" to "tinyasr-fa", "nl" to "gigaam-multi-v2",
        "de" to "cohere-transcribe-2.0-nano", "ar" to "tinyasr-ar", "yue" to "tinyasr-yue")

    @Test fun tipsUseOnlyCompatibleModelsAndLeaveCleanSetupDefaultsAlone() {
        for (code in LanguagePlan.codes) {
            val default = LanguagePlan.choices(code).first()
            val tip = LanguageTip.find(code, capable, { false }, { 0L })
            assertEquals(code, targets[code], tip?.model?.id)
            if (tip != null) {
                assertTrue(code, code in LanguagePlan.languages(tip.model))
                assertNotEquals(code, Engine.WHISPER, tip.model.engine)
            }
            assertSame(default, QuickStartModel.suggest(code, null, null, capable, { false }, { 0L }))
        }
    }

    @Test fun largeOptionalDownloadsRespectTheDeviceBudgetAndReuseVerifiedInstalls() {
        for (small in listOf(capable.copy(lowRam = true), capable.copy(processors = 2),
            capable.copy(totalMemory = 6_000_000_000L))) {
            for ((code, id) in targets) {
                val model = LocalModels.all.single { it.id == id }
                val fit = LanguageTip.find(code, small, { false }, { 0L })
                assertEquals(code, !model.engine.largeEncoder, fit != null)
                assertSame(model, LanguageTip.find(code, small, { it == model }, { error("Installed") })?.model)
            }
        }
    }

    @Test fun tipsRequireSpaceForTheRemainderAndReserve() {
        for ((code, id) in targets) {
            val model = LocalModels.all.single { it.id == id }
            val short = capable.copy(usableSpace = model.size + 16 * 1024 * 1024 - 1)
            assertNull(LanguageTip.find(code, short, { false }, { 0L }))
            assertSame(model, LanguageTip.find(code, short, { false }, { 1L })?.model)
        }
    }

    @Test fun languageComparisonKeepsSupportedInstalledModelsAndTargetsTheChosenDecoder() {
        val all = LocalModels.all
        assertEquals(LanguagePlan.current(all), LanguagePlan.comparisonModels(all, null))
        for (code in LanguagePlan.codes) {
            val choices = LanguagePlan.choices(code)
            assertEquals(choices, LanguagePlan.comparisonModels(all, code))
            assertEquals(choices.drop(1), LanguagePlan.comparisonModels(all - choices.first(), code))
        }
        val persian = LanguagePlan.comparisonModels(TinyCatalog.all, "fa")
        assertEquals(listOf("tinyasr-en-fa", "tinyasr-fa"), persian.map { it.id })
        for (model in persian) assertEquals("fa", LanguagePlan.route(model, "fa"))
        val shared = persian.first()
        assertEquals("en", LanguagePlan.route(shared, "en"))
    }
}
