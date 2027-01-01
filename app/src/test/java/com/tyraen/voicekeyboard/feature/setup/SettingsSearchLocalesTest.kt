package com.tyraen.voicekeyboard.feature.setup

import com.tyraen.voicekeyboard.R
import com.tyraen.voicekeyboard.core.locale.TranscriptionLocale
import com.tyraen.voicekeyboard.feature.update.UpdateChannel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** Exercise the real translations. A label on the home screen may differ from the profile label. */
class SettingsSearchLocalesTest {
    private val ids = R.string::class.java.fields.associate { it.name to it.getInt(null) }

    private fun strings(code: String): Map<Int, String> = buildMap {
        val dir = File("src/main/res/" + if (code == "en") "values" else "values-$code")
        val parser = DocumentBuilderFactory.newInstance().newDocumentBuilder()
        for (file in dir.listFiles { file -> file.extension == "xml" }!!) {
            val nodes = parser.parse(file).getElementsByTagName("string")
            for (i in 0 until nodes.length) {
                val element = nodes.item(i) as Element
                val id = ids[element.getAttribute("name")] ?: continue
                put(id, element.textContent)
            }
        }
    }

    @Test fun pickerAndOptionLabelsFindTheirControlsInEveryInterfaceLanguage() {
        val english = strings("en")
        for (locale in TranscriptionLocale.entries) {
            val labels = if (locale.code == "en") english else strings(locale.code)
            for (local in listOf(true, false, null)) {
                val links = settingLinks(GuideMode(local, serverReady = true), true, UpdateChannel.STABLE,
                    supportsLiveDraft = true, supportsRecognition = true, localReady = local == true) { true }
                val index = SettingsIndex(links, labels::getValue, english::getValue)
                fun check(query: String, title: Int, first: Boolean = false) {
                    val results = index.search(query)
                    val context = "${locale.code} local=$local '$query' expected ${labels.getValue(title)}"
                    if (first) assertEquals(context, title, results.firstOrNull()?.title)
                    else assertTrue(context, results.any { it.title == title })
                }

                for (link in links) {
                    check(labels.getValue(link.title), link.title)
                    check(english.getValue(link.title), link.title)
                }
                val language = if (local == true) R.string.cd_dictation_language else R.string.settings_language
                check(labels.getValue(R.string.cd_dictation_language), language, first = true)
                check("dictation language", language, first = true)
                check("record automatically", R.string.settings_auto_record)
                check("stop speaking", R.string.settings_silence_auto_stop)
                check("names", R.string.vocabulary_open_settings)
                if (locale.code == "ru") {
                    check("записывать автоматически", R.string.settings_auto_record)
                    check("перестал говорить", R.string.settings_silence_auto_stop)
                    check("имена", R.string.vocabulary_open_settings)
                }
                check(labels.getValue(R.string.theme_dark), R.string.settings_theme)
                check(labels.getValue(R.string.theme_light), R.string.settings_theme)
                check(labels.getValue(R.string.settings_manage_keyboards), R.string.keyboard_open_settings)
                check(labels.getValue(R.string.guide_granted), R.string.guide_mic)
                check(labels.getValue(R.string.stt_openrouter_custom_model), R.string.stt_openrouter_choose_model)
                check(labels.getValue(R.string.audio_upload_format_wav), R.string.audio_upload_format_label)
                check(labels.getValue(R.string.dictation_code), R.string.settings_language)
                check(labels.getValue(R.string.private_ca_title), R.string.private_ca_choose)
                check(labels.getValue(R.string.logs_save), R.string.logs_section_title)
                check(labels.getValue(R.string.pp_prompt_fix_label), R.string.pp_prompts_title)
                if (local == true) {
                    check(labels.getValue(R.string.local_edit_stop), R.string.local_pp_send)
                    assertFalse(index.search("emoji prompt").any { it.title == R.string.pp_prompts_title })
                } else {
                    check(labels.getValue(R.string.pp_prompt_emoji_label), R.string.pp_prompts_title)
                    check(labels.getValue(R.string.recognition_select), R.string.recognition_apps_allow)
                }
            }
        }
    }

    @Test fun tasksAndCommonKeyboardSpellingsWorkWithoutCopyingTheExactLabel() {
        val links = settingLinks(GuideMode(false, true), true, UpdateChannel.STABLE) { true }
        val cases = mapOf(
            "ar" to ("ايقاف تلقائي" to R.string.settings_silence_auto_stop),
            "be" to ("прабел пасля дыктоўкі" to R.string.settings_add_space),
            "cs" to ("delka pauzy" to R.string.settings_silence_auto_stop_pause),
            "de" to ("personliches worterbuch" to R.string.vocabulary_open_settings),
            "el" to ("αυτοματη διακοπη" to R.string.settings_silence_auto_stop),
            "en" to ("no period after one word" to R.string.settings_single_word_strip_punct),
            "es" to ("edicion de texto" to R.string.pp_open_settings),
            "fa" to ("توقف خودكار" to R.string.settings_silence_auto_stop),
            "fi" to ("kielentunnistus" to R.string.settings_language),
            "fr" to ("arret automatique" to R.string.settings_silence_auto_stop),
            "hi" to ("डिक्टेशन के बाद स्पेस" to R.string.settings_add_space),
            "it" to ("istruzioni di formattazione" to R.string.settings_prompt),
            "ja" to ("ｻｰﾊﾞｰｱﾄﾞﾚｽ" to R.string.server_address_required),
            "ko" to ("저장된 텍스트 버튼" to R.string.settings_saved_actions_position),
            "nl" to ("geen punt na een woord" to R.string.settings_single_word_strip_punct),
            "pl" to ("dlugosc przerwy" to R.string.settings_silence_auto_stop_pause),
            "pt" to ("pontuacao" to R.string.settings_single_word_strip_punct),
            "ru" to ("кнопки сохраненных текстов" to R.string.settings_saved_actions_position),
            "tr" to ("otomatik baslatma" to R.string.settings_auto_record),
            "zh" to ("听写后加空格" to R.string.settings_add_space)
        )
        assertEquals(TranscriptionLocale.entries.map { it.code }.toSet(), cases.keys)
        for ((language, task) in cases) {
            val index = SettingsIndex(links, strings(language)::getValue)
            assertEquals(language, task.second, index.search(task.first).firstOrNull()?.title)
        }
    }
}
