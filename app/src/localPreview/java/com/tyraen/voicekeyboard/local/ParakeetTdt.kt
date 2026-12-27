package com.tyraen.voicekeyboard.local

/** Greedy token-and-duration decoding for the fixed 8192-piece v3 vocabulary. */
internal object ParakeetTdt {
    const val BLANK = 8192
    private const val DURATIONS = 5 // Independent logits for advancing by 0, 1, 2, 3 or 4 frames.
    const val SCORES = BLANK + 1 + DURATIONS
    private const val MAX_SYMBOLS = 10

    fun piece(line: String, id: Int): String {
        check(line.substringAfterLast(' ').toInt() == id)
        val token = line.substringBeforeLast(' ')
        if (id == BLANK) check(token == "<blk>")
        // The export includes language tags, control symbols, <unk> and <pad>.
        return if (token.startsWith('<') && token.endsWith('>')) "" else token.replace('▁', ' ')
    }

    /** The predictor advances only on a label. A blank can skip several frames at once. */
    inline fun decode(
        frames: Int, pieces: List<String>, predict: (Int) -> Unit, join: (Int, FloatArray) -> Unit
    ): String {
        val scores = FloatArray(SCORES)
        val text = StringBuilder()
        var time = 0
        var emitted = 0
        predict(BLANK)
        while (time < frames) {
            join(time, scores)
            var token = 0
            for (i in 1..BLANK) if (scores[i] > scores[token]) token = i
            var duration = BLANK + 1
            for (i in duration + 1 until SCORES) if (scores[i] > scores[duration]) duration = i
            val skip = duration - (BLANK + 1)
            if (token != BLANK) {
                text.append(pieces[token])
                predict(token)
                emitted++
            }
            if (skip > 0 || token == BLANK || emitted == MAX_SYMBOLS) {
                time += maxOf(1, skip)
                emitted = 0
            }
        }
        return text.toString()
    }
}
