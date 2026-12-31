package com.tyraen.voicekeyboard.feature.transcription

object HallucinationFilter {

    private val tokenSplitter = Regex("[\\s,;.!?،؛؟…]+")

    /** Need at least this many tokens before we consider a
     *  vocab-echo. One- or two-word answers (a contact's name) must
     *  always pass through; three or more is where dictation ambiguity
     *  starts. */
    private const val VOCAB_ECHO_MIN_TOKENS = 3

    // Short words such as "I", "am" and "in" also start names like Ivan, Amir and India.
    // Accept short terms only as exact matches in either direction.
    private const val MIN_PREFIX_LENGTH = 4

    /** For exactly 3 tokens, require *all* of them to be vocab matches
     *  before flagging — three names like "Альфия Аусу Рустем" might be
     *  a real list dictation (Whisper just garbled "Алсу" → "Аусу") and
     *  must pass when even one token is genuinely out of vocabulary. */
    private const val VOCAB_ECHO_THRESHOLD_3 = 1.0

    /** Four or more tokens: 70 % overlap is enough. Real dictation rarely
     *  hits this density of vocab tokens, while Whisper hallucinations
     *  routinely produce 5–7 names with one or two out-of-vocab garbles. */
    private const val VOCAB_ECHO_THRESHOLD_LONG = 0.7

    // A style prompt can contain everyday words. Never use a prompt substring as evidence.
    @Suppress("UNUSED_PARAMETER")
    fun clean(
        rawText: String,
        prompt: String = "",
        vocabulary: String = "",
        recordingDurationMs: Long = 0L,
        quietRecording: Boolean = false
    ): String {
        val stripped = HallucinationPhrases.filter(rawText.trim(), quietRecording, recordingDurationMs)
        if (stripped.all { it in ".,;:!?،؛؟…·•–—-~​ " }) return ""
        if (isVocabEcho(stripped, vocabulary)) return ""
        return stripped
    }

    /** True when Whisper appears to have regurgitated the vocabulary bias
     *  list as transcription. Triggers when the transcription has at
     *  least three tokens and at least 70 % of them appear in the user's
     *  vocabulary. No duration gate — a real human cannot physically
     *  dictate three names faster than Whisper can hallucinate them, so
     *  the token count alone is the signal.
     *
     *  Imperfect overlap is on purpose — Whisper often jumbles the list
     *  ("Рустем" → "Рустема", duplicates "Азик, Азик", trailing junk),
     *  which would defeat strict-substring matching. */
    private fun isVocabEcho(text: String, vocabulary: String): Boolean {
        if (vocabulary.isBlank()) return false

        val vocabTokens = vocabulary
            .split('\n', ',')
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() }
            .toSet()
        if (vocabTokens.isEmpty()) return false

        val tokens = text.split(tokenSplitter)
            .map { it.lowercase() }
            .filter { it.isNotEmpty() }
        if (tokens.size < VOCAB_ECHO_MIN_TOKENS) return false

        val hits = tokens.count { token ->
            // Preserve inflected names such as "Рустем" → "Рустема" as evidence of a list.
            vocabTokens.any { term ->
                term == token || (minOf(term.length, token.length) >= MIN_PREFIX_LENGTH &&
                    (token.startsWith(term) || term.startsWith(token)))
            }
        }
        val ratio = hits.toDouble() / tokens.size
        val threshold = if (tokens.size == 3) VOCAB_ECHO_THRESHOLD_3 else VOCAB_ECHO_THRESHOLD_LONG
        return ratio >= threshold
    }
}
