package com.tyraen.voicekeyboard.feature.transcription

import org.junit.Assert.assertEquals
import org.junit.Test

class HallucinationFilterTest {

    private val vocab = "Ильдус\nАльфия\nАлсу\nКадрия\nАхмадеев\nРустем\nВасилий\nИльшат"

    @Test fun `keeps real speech unchanged`() {
        assertEquals("Hello world", HallucinationFilter.clean("Hello world"))
    }

    @Test fun `trims surrounding whitespace`() {
        assertEquals("Hello", HallucinationFilter.clean("  Hello  "))
    }

    @Test fun `empty input returns empty`() {
        assertEquals("", HallucinationFilter.clean(""))
        assertEquals("", HallucinationFilter.clean("   "))
    }

    @Test fun `punctuation-only input returns empty`() {
        assertEquals("", HallucinationFilter.clean("..."))
        assertEquals("", HallucinationFilter.clean(". , !"))
        assertEquals("", HallucinationFilter.clean("—"))
        assertEquals("", HallucinationFilter.clean("،؛؟"))
    }

    private fun quiet(text: String, duration: Long = 5_000) = HallucinationFilter.clean(
        text, quietRecording = true, recordingDurationMs = duration
    )

    @Test fun `localized sign-offs require evidence of a quiet recording in every app locale`() {
        val phrases = listOf(
            "شكراً للمشاهدة!", "Дзякуй за прагляд!", "Danke fürs Zuschauen.",
            "Ευχαριστώ που παρακολουθήσατε!", "Thanks for watching!", "Gracias por ver el vídeo.",
            "ممنون از تماشای شما!", "از تماشای شما متشکرم.",
            "Kiitos kun katsoit videon.", "Merci d’avoir regardé cette vidéo.",
            "वीडियो देखने के लिए धन्यवाद।", "Grazie per la visione!", "ご視聴ありがとうございました。",
            "시청해 주셔서 감사합니다.", "Dziękuję za oglądanie!", "Obrigado por assistir.",
            "Спасибо за внимание.", "İzlediğiniz için teşekkürler.", "谢谢观看！", "謝謝觀看。",
            "Продолжение следует...", "Спасибо за просмотр", "Subscribe!", "Please subscribe.",
            "¡Gracias por ver el video!", "¡Suscríbete al canal!"
        )
        for (text in phrases) {
            assertEquals(text, "", quiet(text, 1_719))
            assertEquals(text, text, HallucinationFilter.clean(text))
            assertEquals(text, text, HallucinationFilter.clean(text, recordingDurationMs = 60_000))
        }
    }

    @Test fun `short replies require both silence and a long recording`() {
        for (text in listOf("THANK YOU!", "Спасибо.", "Vielen Dank.", "Merci.", "You")) {
            assertEquals("", quiet(text))
            assertEquals(text, quiet(text, 1_500))
            assertEquals(text, quiet(text, 0))
            assertEquals(text, HallucinationFilter.clean(text))
            assertEquals(text, HallucinationFilter.clean(text, recordingDurationMs = 5_000))
        }
    }

    @Test fun `FEMA sign-off reported in issue 21 only matches complete quiet results`() {
        val fema = "For more information, visit www.fema.org."
        for (text in listOf(fema, "FOR MORE INFORMATION   VISIT www.fema.org!",
            "For more information, visit www.fema.gov.", "$fema $fema")) {
            assertEquals(text, "", quiet(text))
            assertEquals(text, HallucinationFilter.clean(text, recordingDurationMs = 60_000))
        }
        for (text in listOf("www.fema.org", "I used www.fema.org.", "For more information, visit www.fema.org/help.",
            "For more information, visit www.fema.org?", "For more information, visit www.fema.org.uk.",
            "He said: \"$fema\"", "Go to the shelter. $fema", "$fema Is that the right site?")) {
            assertEquals(text, quiet(text))
        }
    }

    @Test fun `possible speech about subtitles and longer requests never match a prefix`() {
        for (text in listOf(
            "Subtitles are out of sync.", "Subtitles by default are off.", "Closed captions are missing.",
            "Okay. Thanks for watching the baby.", "Ready. Subscribe to the security mailing list.",
            "Sous-titres en français, s’il vous plaît.", "Ja. Untertitel helfen mir beim Lernen.",
            "Субтитры были на английском.", "Корректор придёт завтра.", "Редактор субтитров не работает.",
            "Вчера редактор проверил субтитры.", "Мне написал Дима Торжок.", "Субтитры создавал DimaTorzok?",
            "Субтитры создавал DimaTorzok по просьбе режиссёра.", "Спасибо за внимание к этой проблеме.",
            "И это всё. Спасибо за внимание.", "Спасибо за просмотр. Это название ролика.",
            "The meeting is over. Thank you.", "Спасибо большое за помощь", "Thank you for the gift",
            "Did you say “Thanks for watching”?", "请打开字幕。谢谢观看。"
        )) {
            assertEquals(text, quiet(text))
            assertEquals(text, HallucinationFilter.clean(text))
        }
    }

    @Test fun `a generic personal credit might be intentional`() {
        for (text in listOf("Субтитры создал Иван", "Субтитры сделал корректор",
            "Субтитры подготовил И. Иванов", "Субтитры выполнил И. Иванов",
            "Субтитры сделал корректор: Иван", "Субтитры подготовил корректор А. Егорова")) {
            assertEquals(text, "", quiet(text))
            assertEquals(text, HallucinationFilter.clean(text))
            assertEquals("Привет. $text", HallucinationFilter.clean("Привет. $text"))
        }
    }

    @Test fun `distinctive localized credits can follow paragraphs without altering the original`() {
        val original = "Первый.  Второй.\n\nТретий."
        for (credit in listOf(
            "Субтитры создавал Дима Торжок.", "Субтитры добавил DimaTorzok.",
            "Субтитры делал DimaTorzok", "Субтитры предоставил DimaTorzok.",
            "Subtitles by the Amara.org community.", "Untertitel der Amara.org Community.",
            "Υπότιτλοι AUTHORWAVE", "Υποτιτλοι AUTHORWAVE", "Subtítulos realizados por la comunidad de Amara.org.",
            "Subtitles by the Amara org community.", "CC por Antarctica Films Argentina.",
            "Sous-titrage Société Radio-Canada.",
            "Sous-titres réalisés par la communauté d’Amara.org.",
            "Sottotitoli e revisione a cura di QTSS.", "Napisy stworzone przez społeczność Amara.org.",
            "Legendas pela comunidade Amara.org.", "字幕由Amara.org社区提供。"
        )) {
            assertEquals(credit, "", HallucinationFilter.clean(credit))
            assertEquals(credit, original, HallucinationFilter.clean("$original\n$credit"))
            assertEquals(credit, "你好。", HallucinationFilter.clean("你好。$credit"))
            assertEquals(credit, "$credit Next.", HallucinationFilter.clean("$credit Next."))
        }
    }

    @Test fun `the ellipsis tail from the audio comparison is stripped without banning the spoken phrase`() {
        val phrase = "Продолжение следует"
        for (dots in listOf("...", "…")) {
            assertEquals("Готово.", HallucinationFilter.clean("Готово. $phrase$dots"))
            assertEquals("$phrase$dots", HallucinationFilter.clean("$phrase$dots"))
        }
        for (text in listOf("Готово. $phrase.", "Готово. $phrase завтра...", "Готово. «$phrase...»")) {
            assertEquals(text, HallucinationFilter.clean(text))
        }
    }

    @Test fun `subtitle credit lines are dropped regardless of duration`() {
        val short = 500L
        assertEquals("", HallucinationFilter.clean("Субтитры создавал DimaTorzok", recordingDurationMs = short))
        assertEquals("", HallucinationFilter.clean("Субтитры подогнал DimaTorzok", recordingDurationMs = short))
        assertEquals("", HallucinationFilter.clean("Subtitles by Anonymous", recordingDurationMs = short))
        assertEquals("", HallucinationFilter.clean("Sous-titres réalisés par la communauté"))
        assertEquals("", HallucinationFilter.clean("Untertitelung im Auftrag des ZDF, 2018"))
    }

    @Test fun `legitimate sentences mentioning subtitles are kept`() {
        assertEquals(
            "Включи субтитры пожалуйста",
            HallucinationFilter.clean("Включи субтитры пожалуйста")
        )
        assertEquals(
            "I disabled subtitles in the player",
            HallucinationFilter.clean("I disabled subtitles in the player")
        )
    }

    @Test fun `editor-and-subtitles co-occurrence shape is dropped`() {
        // Real Whisper output (probe_vocab.py with a prompt biased by names):
        // "Редактор субтитров А.Семкин Корректор А.Егорова" — stable
        // hallucination on silence + busy prompt.
        assertEquals(
            "",
            HallucinationFilter.clean("Редактор субтитров А.Семкин Корректор А.Егорова")
        )
        // Reverse order (corrector mentioned first, then subtitle stem)
        assertEquals(
            "",
            HallucinationFilter.clean("Корректор А.Егорова, субтитры")
        )
    }

    @Test fun `single words from the style prompt are NOT filtered as echoes`() {
        // Real bug: with prompt "Привет, как дела? У меня всё хорошо. ...",
        // saying just "Привет" used to be wiped because the substring-based
        // echo detector flagged it. The detector was removed; one-word
        // outputs that happen to appear in the prompt must survive.
        val ruPrompt = "Привет, как дела? У меня всё хорошо. Это правильно отформатированное предложение."
        assertEquals("Привет", HallucinationFilter.clean("Привет", prompt = ruPrompt))
        assertEquals("Привет!", HallucinationFilter.clean("Привет!", prompt = ruPrompt))
        assertEquals("Хорошо.", HallucinationFilter.clean("Хорошо.", prompt = ruPrompt))
        assertEquals("Дела", HallucinationFilter.clean("Дела", prompt = ruPrompt))

        val enPrompt = "Hello, how are you? I'm doing well."
        assertEquals("Hello", HallucinationFilter.clean("Hello", prompt = enPrompt))
        assertEquals("Well.", HallucinationFilter.clean("Well.", prompt = enPrompt))
    }

    @Test fun `short words sharing only the start of vocabulary terms survive dictation`() {
        val cases = listOf(
            "Я и ты" to "Ярослав\nИгорь\nТынянов",
            "I am in." to "Ivan\nAmir\nIndia",
            "Eu te amo" to "Europa\nTesla\nAmor",
            "Da bin ich." to "Das\nBindung\nIchiro",
            "An apple a day" to "A\nD"
        )
        for ((text, vocabulary) in cases) {
            assertEquals(text, HallucinationFilter.clean(text, vocabulary = vocabulary))
        }
        assertEquals("", HallucinationFilter.clean("API, UI, UX", vocabulary = "API\nUI\nUX"))
    }

    @Test fun `short dictionary prefixes do not erase phrases with or without word spaces`() {
        val cases = listOf(
            "我 爱 你" to "我们\n爱好\n你好",
            "私、今、行く" to "私立\n今日\n行く予定",
            "我,爱,你" to "我们\n爱好\n你好",
            "나 집 가" to "나라\n집중\n가족",
            "我爱你" to "我\n爱\n你",
            "大好きです。" to "大\n好き\nです",
            "من في دبي" to "منير\nفيصل\nدبي"
        )
        for ((text, vocabulary) in cases) {
            assertEquals(text, HallucinationFilter.clean(text, vocabulary = vocabulary))
        }
        assertEquals("", HallucinationFilter.clean("東京,大阪,京都", vocabulary = "東京\n大阪\n京都"))
    }

    @Test fun `vocab echo at 3+ tokens with full overlap is dropped`() {
        // Real log evidence: dur=3033ms, all tokens from vocab.
        val long = 3_000L
        assertEquals(
            "",
            HallucinationFilter.clean(
                "Альфия, Алсу, Кадрия, Ахмадеев, Рустем",
                vocabulary = vocab,
                recordingDurationMs = long
            )
        )
    }

    @Test fun `vocab echo handles whisper's inflections and duplicates`() {
        // Real log: "Альфия, Алсу, Кадрия, Ахмадеев, Рустем, Азик, Азик"
        // — Whisper added an out-of-vocab token "Азик" twice. 5/7 = 71 %
        // vocab → above 70 % threshold for 4+ token mode → dropped.
        val long = 1_700L
        assertEquals(
            "",
            HallucinationFilter.clean(
                "Альфия, Алсу, Кадрия, Ахмадеев, Рустем, Азик, Азик",
                vocabulary = vocab,
                recordingDurationMs = long
            )
        )
        // 3-token case: Whisper inflection "Рустем" → "Рустема" is a
        // prefix-match → all three tokens hit vocab → 100 % → dropped.
        assertEquals(
            "",
            HallucinationFilter.clean(
                "Ахмадеев, Рустема Ахмадеев",
                vocabulary = vocab,
                recordingDurationMs = long
            )
        )
    }

    @Test fun `three-token list with one out-of-vocab survives as legit dictation`() {
        // Real probe evidence: dictating "Альфия Алсу Рустем" — Whisper
        // garbles "Алсу" → "Аусу", which prefix-matches neither way. So
        // 2/3 = 67 % vocab hits — below the 100 % requirement for the
        // 3-token case. Must pass through (legitimate user dictation).
        // The same shape with all-vocab tokens (e.g. real list "Альфия,
        // Алсу, Рустем" with no garble) does get filtered, but on real
        // user devices Whisper's stochasticity reliably introduces a
        // garble in genuine dictation, so the false-positive risk is low.
        assertEquals(
            "Альфия, Аусу, Рустем",
            HallucinationFilter.clean(
                "Альфия, Аусу, Рустем",
                vocabulary = vocab,
                recordingDurationMs = 2_697
            )
        )
        // And: a 3-token sentence where two tokens are common words and
        // one matches a vocab name must always pass.
        assertEquals(
            "Альфия пришла домой",
            HallucinationFilter.clean(
                "Альфия пришла домой",
                vocabulary = vocab,
                recordingDurationMs = 3_000
            )
        )
    }

    @Test fun `single name dictation always passes through`() {
        // Real log: dictating one contact name is a primary use case.
        // Vocab-echo must NOT eat single-token outputs even though the
        // token is in the vocab.
        val short = 900L
        assertEquals("Альфия.", HallucinationFilter.clean("Альфия.", vocabulary = vocab, recordingDurationMs = short))
        assertEquals("Рустем", HallucinationFilter.clean("Рустем", vocabulary = vocab, recordingDurationMs = short))
        assertEquals("Василий", HallucinationFilter.clean("Василий", vocabulary = vocab, recordingDurationMs = 1500))
    }

    @Test fun `two-name dictation passes through`() {
        // "Василий, привет!" — real example, 2 tokens, only one in vocab.
        // "Рустем Ахмадеев" — both in vocab but only 2 tokens, must survive.
        val long = 2_000L
        assertEquals(
            "Василий, привет!",
            HallucinationFilter.clean("Василий, привет!", vocabulary = vocab, recordingDurationMs = long)
        )
        assertEquals(
            "Рустем Ахмадеев",
            HallucinationFilter.clean("Рустем Ахмадеев", vocabulary = vocab, recordingDurationMs = long)
        )
    }

    @Test fun `vocab echo fires regardless of recording duration`() {
        // Real evidence: 839 ms silent recording produced
        // "Ахмадеев, Рустем, Василий, Ильдус, Азик, Рома, Азик."
        // — 7 vocab tokens. A human physically cannot dictate seven
        // names in 0.8 s, so duration is not a useful gate here.
        assertEquals(
            "",
            HallucinationFilter.clean(
                "Ахмадеев, Рустем, Василий, Ильдус, Азик, Рома, Азик.",
                vocabulary = "$vocab\nАзик\nРома",
                recordingDurationMs = 839
            )
        )
        // 3 tokens, 100 % vocab match → also dropped on a short clip.
        assertEquals(
            "",
            HallucinationFilter.clean(
                "Альфия, Алсу, Кадрия",
                vocabulary = vocab,
                recordingDurationMs = 600
            )
        )
    }

    @Test fun `vocab echo ignores empty vocabulary`() {
        assertEquals(
            "Альфия, Алсу, Кадрия",
            HallucinationFilter.clean(
                "Альфия, Алсу, Кадрия",
                vocabulary = "",
                recordingDurationMs = 5_000L
            )
        )
    }

    @Test fun `mixed vocab and real speech survives below threshold`() {
        // 2 of 5 tokens are in vocab → 40 %, below 80 % threshold.
        val long = 5_000L
        assertEquals(
            "Альфия пришла, я думаю",
            HallucinationFilter.clean(
                "Альфия пришла, я думаю",
                vocabulary = vocab,
                recordingDurationMs = long
            )
        )
    }

    @Test fun `trailing subtitle credit after legitimate speech is stripped`() {
        // Real log evidence: a long legitimate dictation ended with
        // "Субтитры создавал DimaTorzok" appended by Whisper. The start-
        // anchored regex never fired because the whole text isn't a
        // credit — only the trailing sentence is. The tail-strip should
        // remove the credit and leave the real text intact.
        val text = "Я уже твёрдо намерен идти завтра или послезавтра. " +
            "Субтитры создавал DimaTorzok"
        assertEquals(
            "Я уже твёрдо намерен идти завтра или послезавтра.",
            HallucinationFilter.clean(text, recordingDurationMs = 60_000)
        )
    }

    @Test fun `trailing credit handles RU verb variants`() {
        val variants = listOf(
            "Привет. Субтитры создавал DimaTorzok",
            "Привет. Субтитры подогнал DimaTorzok",
            "Привет. Субтитры перевёл DimaTorzok",
            "Привет. Субтитры перевел DimaTorzok",
            "Привет. Редактор субтитров А.Сёмкин",
            "Привет. Корректор: А.Егорова"
        )
        for (text in variants) {
            assertEquals(
                "expected tail-strip for: $text",
                "Привет.",
                HallucinationFilter.clean(text)
            )
        }
    }

    @Test fun `trailing credit handles non-russian variants`() {
        assertEquals(
            "Hello there.",
            HallucinationFilter.clean("Hello there. Subtitles by Anonymous")
        )
        assertEquals(
            "Bonjour.",
            HallucinationFilter.clean("Bonjour. Sous-titres réalisés par la communauté")
        )
        assertEquals(
            "Guten Tag.",
            HallucinationFilter.clean("Guten Tag. Untertitelung im Auftrag des ZDF, 2018")
        )
    }

    @Test fun `multiple trailing credit sentences are stripped in one pass`() {
        val text = "Я закончил мысль. Субтитры создавал DimaTorzok. Спасибо за просмотр."
        assertEquals(
            "Я закончил мысль.",
            HallucinationFilter.clean(text)
        )
    }

    @Test fun `trailing sentence starting with субтитры but not a credit survives`() {
        // The tail-strip requires a production verb after the subtitle stem,
        // so a legitimate sentence that happens to start with "Субтитры"
        // ("Субтитры были на английском") must pass through.
        assertEquals(
            "Я смотрел фильм. Субтитры были на английском.",
            HallucinationFilter.clean("Я смотрел фильм. Субтитры были на английском.")
        )
        assertEquals(
            "Включи субтитры пожалуйста.",
            HallucinationFilter.clean("Включи субтитры пожалуйста.")
        )
    }

    @Test fun `legitimate text continuing after the credit is preserved`() {
        // Defensive: if Whisper somehow puts a credit shape mid-text and
        // continues with more legitimate speech afterwards, we leave the
        // text alone — the tail-strip only fires when the credit IS the
        // trailing sentence(s).
        val text = "Привет. Субтитры создавал DimaTorzok. Это интересное наблюдение."
        assertEquals(text, HallucinationFilter.clean(text))
    }
}
