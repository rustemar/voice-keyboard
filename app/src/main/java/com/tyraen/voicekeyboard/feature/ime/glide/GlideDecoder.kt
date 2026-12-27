package com.tyraen.voicekeyboard.feature.ime.glide

import com.tyraen.voicekeyboard.feature.ime.QuickCorrectionLayout
import java.util.PriorityQueue
import kotlin.math.ln
import kotlin.math.sqrt

/** Coordinates in key pitches, relative to the centre of the first letter of the top row. */
internal data class GlidePoint(val x: Float, val y: Float) {
    fun distanceSquared(other: GlidePoint): Float = square(x - other.x) + square(y - other.y)
}

private fun square(v: Float) = v * v

/**
 * Index by the first and last physical keys. Keep only the turns (one byte per letter)
 * in memory. Interpolating entire paths for every dictionary would be expensive.
 */
internal class GlideDecoder(
    layout: QuickCorrectionLayout, dictionary: Sequence<String>, private val pairs: GlidePairs? = null
) {
    private val code = layout.code
    private val homophones = HashMap<Word, MutableList<String>>()
    private val keys = layout.rows.flatMapIndexed { y, row ->
        val offset = (layout.rows.first().size - row.size) * 0.5f
        row.indices.map { x -> GlidePoint(x + offset, y.toFloat()) }
    }
    private val buckets = Array(keys.size * keys.size) { ArrayList<Word>() }
    private val distances = Array(keys.size) { i ->
        FloatArray(keys.size) { j -> sqrt(keys[i].distanceSquared(keys[j])) }
    }

    private class Word(val text: String, val path: ByteArray, val length: Float, val logCount: Float)
    private class Match(val word: Word, val bias: Float, val cost: Float)

    init {
        val spelling = GlideSpelling(layout)
        // The Pinyin list is sorted by descending count. One template per physical
        // path lets homophones share the alignment cost and a single shortlist slot.
        val seen = if (code == "zh") HashMap<String, Word>() else null
        dictionary.forEach { line ->
            val separator = line.indexOf('\t')
            if (separator <= 0) return@forEach
            val end = if (seen == null) line.length else line.indexOf('\t', separator + 1)
            if (end <= separator) return@forEach
            val count = line.substring(separator + 1, end).toIntOrNull() ?: return@forEach
            if (count <= 0) return@forEach
            val text = line.substring(0, separator)
            val path = spelling.encode(if (seen == null) text else line.substring(end + 1)) ?: return@forEach
            val key = if (seen != null) path.toString(Charsets.ISO_8859_1) else null
            if (seen != null && key != null) {
                val existing = seen[key]
                if (existing != null) {
                    homophones.getOrPut(existing) { ArrayList() }.add(text)
                    return@forEach
                }
            }
            var length = 0f
            for (i in 1 until path.size) length += distances[path[i - 1].toInt()][path[i].toInt()]
            val bucket = path.first() * keys.size + path.last()
            val word = Word(text, path, length, ln(count.toFloat()))
            buckets[bucket].add(word)
            if (seen != null && key != null) seen[key] = word
        }
    }

    fun decode(trace: List<GlidePoint>, previous: String? = null): List<String> {
        if (trace.size < 2) return emptyList()
        val input = Samples()
        val length = input.sample(trace.size) { trace[it] }
        if (length < .6f || !length.isFinite()) return emptyList()
        val template = Samples()
        val shortlist = PriorityQueue<Match>(compareByDescending { it.cost })
        val starts = trace.first()
        val endErrors = FloatArray(keys.size) { input.endError(keys[it]) }
        for (start in keys.indices) {
            val startError = keys[start].distanceSquared(starts)
            if (startError > 1.5f) continue
            for (end in keys.indices) {
                val endError = endErrors[end]
                if (endError > 1.5f) continue
                val endpointCost = .16f * startError + .12f * endError
                for (word in buckets[start * keys.size + end]) {
                    // Rounded corners tend to shorten a real gesture, especially at reversals.
                    if (word.length < length * .53f - 1f || word.length > length * 1.85f + 1.5f) continue
                    val bias = endpointCost + .45f * square((length - word.length) / (word.length + 2f))
                    template.sampleWord(word)
                    val cost = bias + input.meanError(template) - .015f * word.logCount
                    if (shortlist.size == 48) {
                        if (cost >= shortlist.element().cost) continue
                        shortlist.poll()
                    }
                    shortlist.add(Match(word, bias, cost))
                }
            }
        }

        // Re-align local bends on the best paths. A missing or rounded corner should not
        // shift the rest of the word. Reuse scratch space across candidates.
        val scratch = FloatArray(COUNT + 1)
        val matches = shortlist.map { candidate ->
            template.sampleWord(candidate.word)
            val sharp = input.alignedError(template, scratch, code == "ru")
            val word = candidate.word
            // Match both precise turns and the cuts made while sliding between keys.
            val aligned = if (word.path.size < 3 || sharp <= ROUNDING_COST) sharp else {
                template.sampleRounded(word.path, cut)
                val normal = minOf(sharp, input.alignedError(template, scratch, code == "ru") + ROUNDING_COST)
                if (code == "ru" && normal > .09f && word.length > length * 1.22f) {
                    template.sampleRounded(word.path, wideCut)
                    minOf(normal, input.alignedError(template, scratch, true) + .071f)
                } else normal
            }
            Match(word, candidate.bias, candidate.bias + aligned)
        }.filter { it.cost < .95f }
        return rank(matches, length, pairs?.get(previous))
    }

    private fun rank(matches: List<Match>, length: Float, context: Map<String, Float>?): List<String> {
        val closest = matches.minWithOrNull(compareBy<Match> { it.cost }.thenByDescending { it.word.logCount })
            ?: return emptyList()
        // The log count difference is the log frequency ratio. Give frequency more
        // influence when even the best path is a poor fit.
        val uncertainty = ((closest.cost - .065f) / .16f).coerceIn(0f, 1f)
        // Short English strokes frequently end one key early or late. Keep the
        // original frequency weight for well-aligned paths and unmeasured layouts.
        val shortBias = if (code == "en" && length < 5f) .032f * (closest.cost / .11f).coerceAtMost(1f) else 0f
        val weight = .009f + .026f * uncertainty + shortBias
        // Russian spellings can share a path (не, нее and неё). Extra positional noise
        // does not help distinguish them. Keep the pair evidence on an equal footing.
        val best = matches.minBy {
            val logRatio = it.word.logCount - closest.word.logCount
            // A gap of more than e^6 (about 400x) can outweigh a small
            // endpoint mistake even when a rare path matches exactly.
            val bonus = .026f * (logRatio - 6f).coerceAtLeast(0f)
            val evidence = context?.get(it.word.text) ?: 0f
            val sameShape = code == "ru" && evidence > 0f && it.word.path.contentEquals(closest.word.path)
            val scale = if (sameShape) .009f else weight
            it.cost - scale * logRatio - bonus - evidence
        }
        // Keep alternatives closer to the finger path. Even a very rare shape
        // winner should remain selectable when a much more common word wins.
        val others = matches.filter { it !== best }.sortedBy {
            it.cost - .017f * it.word.logCount - (context?.get(it.word.text) ?: 0f)
        }
        val choices = (listOf(best) + others.take(2)).toMutableList()
        if (closest !in choices) choices[choices.lastIndex] = closest
        if (code != "zh") return choices.map { it.word.text }
        val candidates = linkedSetOf(best.word.text)
        candidates.addAll(homophones[best.word].orEmpty())
        for (match in choices.drop(1)) {
            candidates.add(match.word.text)
            candidates.addAll(homophones[match.word].orEmpty())
        }
        return candidates.take(18)
    }

    // Cut each corner along its two adjacent segments. Use the wider cut only
    // for short, poorly aligned traces on the measured Russian layout.
    private val cut = cuts(.15f)
    private val wideCut = if (code == "ru") cuts(.32f) else cut

    private fun cuts(fraction: Float) = Array(keys.size) { i ->
        Array(keys.size) { j ->
            val a = keys[i]
            val b = keys[j]
            GlidePoint((1f - fraction) * a.x + fraction * b.x, (1f - fraction) * a.y + fraction * b.y)
        }
    }

    private fun Samples.sampleRounded(path: ByteArray, corners: Array<Array<GlidePoint>>) {
        val last = 2 * path.size - 3
        sample(last + 1) { i ->
            when (i) {
                0 -> keys[path.first().toInt()]
                last -> keys[path.last().toInt()]
                else -> {
                    val corner = (i + 1) / 2
                    val neighbor = if (i % 2 == 0) corner + 1 else corner - 1
                    corners[path[corner].toInt()][path[neighbor].toInt()]
                }
            }
        }
    }

    private fun Samples.sampleWord(word: Word) {
        sample(word.path.size) { keys[word.path[it].toInt()] }
    }

    private class Samples {
        val x = FloatArray(COUNT)
        val y = FloatArray(COUNT)

        /** Sample by travelled distance, independent of event rate, pauses and finger speed. */
        inline fun sample(size: Int, point: (Int) -> GlidePoint): Float {
            var length = 0f
            for (i in 1 until size) length += sqrt(point(i - 1).distanceSquared(point(i)))
            var next = 0
            var total = 0f
            for (i in 1 until size) {
                val a = point(i - 1)
                val b = point(i)
                val segment = sqrt(a.distanceSquared(b))
                if (segment == 0f) continue
                while (next < COUNT && length * next / (COUNT - 1) <= total + segment) {
                    val t = (length * next / (COUNT - 1) - total) / segment
                    x[next] = a.x + (b.x - a.x) * t
                    y[next] = a.y + (b.y - a.y) * t
                    next++
                }
                total += segment
            }
            x[COUNT - 1] = point(size - 1).x
            y[COUNT - 1] = point(size - 1).y
            return length
        }

        // The finger can drift just after reaching the final letter. Check the last
        // tenth of the stroke with a small penalty for each sample before lift-off.
        fun endError(key: GlidePoint): Float {
            var best = Float.POSITIVE_INFINITY
            for (i in COUNT - 4 until COUNT) {
                val d = square(x[i] - key.x) + square(y[i] - key.y)
                best = minOf(best, d + .16f * (COUNT - 1 - i))
            }
            return best
        }

        private fun error(i: Int, other: Samples, j: Int) =
            square(x[i] - other.x[j]) + square(y[i] - other.y[j])

        fun meanError(other: Samples): Float {
            var sum = 0f
            for (i in x.indices) {
                // Approximate local alignment in the first pass. Missing a small turn
                // should not remove a plausible word before full alignment.
                var d = error(i, other, i)
                if (d > .12f && i in 2 until COUNT - 2) {
                    d = minOf(d, .12f + minOf(error(i, other, i - 2), error(i, other, i + 2)))
                }
                sum += d
            }
            return sum / COUNT
        }

        /** Banded dynamic time warping. Penalize stretching so backtracking remains meaningful. */
        fun alignedError(other: Samples, row: FloatArray, allowOffset: Boolean): Float {
            row.fill(Float.POSITIVE_INFINITY)
            row[0] = 0f
            for (i in x.indices) {
                val left = maxOf(0, i - 5)
                val right = minOf(COUNT - 1, i + 5)
                var diagonal = row[left]
                row[left] = Float.POSITIVE_INFINITY
                for (j in left..right) {
                    val above = row[j + 1]
                    row[j + 1] = error(i, other, j) + minOf(diagonal, .075f + minOf(above, row[j]))
                    diagonal = above
                }
            }
            val aligned = row[COUNT] / COUNT
            return if (allowOffset && aligned > OFFSET_COST) minOf(aligned, offsetError(other)) else aligned
        }

        // A finger can follow the whole word slightly off the key centres. Separate the
        // mean displacement from the variation around it. Compare equal-distance samples
        // here so a local missed turn cannot be disguised by stretching the path as well.
        private fun offsetError(other: Samples): Float {
            var sx = 0f
            var sy = 0f
            var distance = 0f
            for (i in x.indices) {
                val dx = x[i] - other.x[i]
                val dy = y[i] - other.y[i]
                sx += dx
                sy += dy
                distance += square(dx) + square(dy)
            }
            // Discount up to 0.8 key pitches of consistent offset. The first and last
            // keys still pay their full endpoint costs in both passes.
            val shift = minOf(square(.8f), square(sx / COUNT) + square(sy / COUNT))
            val residual = distance / COUNT - shift
            return OFFSET_COST + .2f * shift + 1.5f * residual
        }
    }

    private companion object {
        const val COUNT = 32
        const val ROUNDING_COST = .015f
        const val OFFSET_COST = .04f
    }
}
