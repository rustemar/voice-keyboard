package com.tyraen.voicekeyboard.feature.transcription

import java.text.Normalizer

/**
 * Reviewed patterns, independent of the UI and recognition languages. Noise transcripts
 * are a source of examples, never a blocklist. See Sacha Arbonel's noise dataset
 * https://huggingface.co/datasets/sachaarbonel/whisper-hallucinations
 * and the AGH study https://github.com/DSP-AGH/ICASSP2025_Whisper_Hallucination.
 * Cross-checked against https://huggingface.co/datasets/Scicom-intl/Whisper-Hallucination.
 */
internal object HallucinationPhrases {
    // All of these can be deliberate dictation. Match a whole quiet result only.
    private val shortReplies = setOf("спасибо", "thank you", "vielen dank", "merci", "you")
    private const val SHORT_RECORDING_MS = 1_500L
    private val quietPhrases = setOf(
        "subscribe", "subtitles by", "sous-titres", "untertitel",
        // Voice Keyboard #21 and dhruvyad/uttertype#4. Never match a bare URL.
        "for more information, visit www.fema.org", "for more information visit www.fema.org",
        "for more information, visit www.fema.gov", "for more information visit www.fema.gov"
    )

    // A sign-off can also complete a chain of known subtitle credits.
    private val signOffs = setOf(
        "شكرا على المشاهدة", "شكرا للمشاهدة", "شكرًا للمشاهدة", "شكراً للمشاهدة",
        "дзякуй за прагляд",
        "danke fürs zuschauen", "vielen dank fürs zuschauen",
        "ευχαριστώ που παρακολουθήσατε",
        "thanks for watching", "thank you for watching", "thanks for listening",
        "like and subscribe", "please subscribe",
        "gracias por ver el vídeo", "gracias por ver el video", "suscríbete al canal",
        "ممنون از تماشای شما", "از تماشای شما متشکرم",
        "kiitos kun katsoit", "kiitos kun katsoit videon",
        "merci d'avoir regardé", "merci d'avoir regardé cette vidéo",
        "वीडियो देखने के लिए धन्यवाद",
        "grazie per la visione",
        "ご視聴ありがとうございました", "ご視聴ありがとうございます", "見てくれてありがとう",
        "시청해 주셔서 감사합니다", "시청해주셔서 감사합니다",
        "dziękuję za oglądanie", "dzięki za oglądanie",
        "obrigado por assistir", "obrigada por assistir",
        "продолжение следует", "спасибо за просмотр", "спасибо за внимание",
        "подписывайтесь на мой канал",
        "izlediğiniz için teşekkürler", "izlediğiniz için teşekkür ederim",
        "谢谢观看", "謝謝觀看", "感谢收看", "感謝收看"
    )

    // Highly distinctive credits sometimes follow real speech. No generic subtitle
    // prefixes, URLs on their own or unordered matches of words inside a sentence.
    private val credits = setOf(
        "υπότιτλοι authorwave", "υποτιτλοι authorwave",
        "subtitles by the amara.org community", "subtitles by anonymous",
        "untertitel der amara.org community",
        "cc por antarctica films argentina",
        "subtítulos por la comunidad de amara.org",
        "subtítulos realizados por la comunidad de amara.org",
        "sous-titrage société radio-canada",
        "sous-titres réalisés par la communauté",
        "sous-titres réalisés par la communauté d'amara.org",
        "sottotitoli creati dalla comunità amara.org",
        "sottotitoli e revisione a cura di qtss",
        "napisy stworzone przez społeczność amara.org",
        "legendas pela comunidade amara.org",
        "transcrição e legendas pela comunidade amara.org",
        "字幕由amara.org社区提供", "字幕由 amara.org 社群提供", "字幕由amara.org社群提供"
    )
    private val broadcasterCredit = Regex("""untertitelung im auftrag des zdf, \d{4}""")
    private val torzokCredit = Regex(
        """субтитры (?:создавал|создал|делал|сделал|добавил|подогнал|предоставил|подготовил|выполнил|перев[её]л) """ +
            """(?:dima ?torzok|дима ?тор[жз]ок)"""
    )
    private val editorialCredit = Regex(
        """(?:редактор (?:субтитров|титров):? а\. ?с[её]мкин(?: корректор:? а\. ?егорова)?|""" +
            """корректор:? а\. ?егорова(?:, субтитры)?)"""
    )

    // An ordinary name after a production verb can be real speech too.
    private val otherCredit = Regex(
        """[Сс]убтитры (?:создавал|создал|сделал|подготовил|подогнал|выполнил|перев[её]л) """ +
            """(?:корректор|(?:корректор:? )?(?:[А-ЯЁ]\. ?)?[А-ЯЁ][а-яё-]+)"""
    )

    private val spaces = Regex("""[\s\p{Zs}]+""")
    // Keep an initial and surname together. East Asian sentences need no space.
    private val boundary = Regex("""(?<=[.!?…])(?<!\b[А-ЯЁA-Z]\.)\s+|[\r\n]+|(?<=[。！？।])\s*""")

    private const val MAX_SENTENCE_LENGTH = 160

    fun filter(text: String, quietRecording: Boolean, durationMs: Long): String {
        if (text.isEmpty()) return ""
        val starts = mutableListOf(0)
        boundary.findAll(text).forEach {
            val next = it.range.last + 1
            if (next < text.length) starts.add(next)
        }
        // Keep all original spacing. A quiet phrase alone can never shorten ordinary
        // dictation. Only a distinctive credit or the confirmed ellipsis tail can do so.
        var end = text.length
        var keepUntil = end
        for (start in starts.asReversed()) {
            if (end - start > MAX_SENTENCE_LENGTH) break
            val original = text.substring(start, end).trimEnd()
            val sentence = original.trimEnd { it.isWhitespace() || it in ".,!…。！।" }
            val compact = spaces.replace(Normalizer.normalize(sentence, Normalizer.Form.NFC), " ")
            val key = compact.lowercase().replace('’', '\'').replace("i\u0307", "i")
            when {
                isCredit(key) -> keepUntil = start
                // Confirmed after real speech in the October 2026 recording comparison.
                start > 0 && key == "продолжение следует" &&
                    (original.endsWith("...") || original.endsWith('…')) -> keepUntil = start
                key.removePrefix("¡") in signOffs -> Unit // May follow a credit.
                !quietRecording || !isQuietPhrase(key, compact, durationMs) -> break
            }
            if (quietRecording && start == 0) return ""
            end = start
        }
        return if (keepUntil == text.length) text else text.substring(0, keepUntil).trimEnd()
    }

    private fun isCredit(key: String) = key.replace("amara org", "amara.org") in credits ||
        torzokCredit.matches(key) ||
        editorialCredit.matches(key) || broadcasterCredit.matches(key)

    private fun isQuietPhrase(key: String, compact: String, durationMs: Long) =
        key in quietPhrases || otherCredit.matches(compact) ||
            (durationMs > SHORT_RECORDING_MS && key in shortReplies)
}
