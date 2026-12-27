package com.tyraen.voicekeyboard.feature.ime.glide

import com.tyraen.voicekeyboard.feature.ime.QuickCorrectionLayouts
import java.io.File
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GlideDictionaryTest {
    @Test fun english() = checkLayout("en", "hello world keyboard voice swipe typing thank you morning coffee please toy your")
    @Test fun russian() = checkLayout("ru", "привет мир клавиатура голос спасибо хорошо можно сейчас пока мама кушать кошачьи примут")

    @Test fun frequencyCanResolveAnAdjacentKeyEvenWhenTheRareWordComesFirst() {
        val layout = QuickCorrectionLayouts.resolve("en")!!
        val trace = listOf(GlidePoint(5f, 0f), GlidePoint(8f, 0f), GlidePoint(7f, 0f))
        fun choices(count: Int) = GlideDecoder(layout, sequenceOf("yoi\t118", "you\t$count")).decode(trace)
        assertEquals(listOf("yoi", "you"), choices(118))
        assertEquals(listOf("you", "yoi"), choices(28787591))
    }

    private fun checkLayout(code: String, examples: String) {
        val layout = QuickCorrectionLayouts.resolve(code)!!
        val rows = File("src/glidePreview/assets/glide/$code.tsv").readLines()
        val words = rows.map { it.substringBefore('\t') }
        assertEquals(if (code == "ru") 75_064 else 75_000, words.distinct().size)
        val counts = rows.map { it.substringAfter('\t').toInt() }
        assertTrue(counts.last() > 0 && counts.zipWithNext().all { (a, b) -> a >= b })
        val decoder = GlideDecoder(layout, rows.asSequence())
        val keys = layout.rows.flatMapIndexed { y, row ->
            val inset = (layout.rows.first().size - row.size) * .5f
            row.mapIndexed { x, key -> key.single() to GlidePoint(inset + x, y.toFloat()) }
        }.toMap()
        fun path(word: String) = word.replace('ё', 'е').replace('ъ', 'ь')
            .filter { it.isLetter() }.map { keys.getValue(it) }

        for (word in examples.split(' ')) {
            val matches = decoder.decode(path(word))
            assertEquals("$word → $matches", word, matches.firstOrNull())
        }
        if (code == "en") {
            for (rare in listOf("yoi", "yoy")) {
                val choices = decoder.decode(path(rare))
                assertEquals(choices.toString(), "you", choices.first())
                assertTrue(choices.toString(), rare in choices)
            }
        } else {
            // A rounded привет with a short final stroke used to rank пиво first.
            val greeting = listOf(
                GlidePoint(4.23f, 1.04f), GlidePoint(4.54f, .77f), GlidePoint(4.74f, .85f),
                GlidePoint(5.22f, 1.50f), GlidePoint(4.85f, 1.66f), GlidePoint(2.75f, 1.38f),
                GlidePoint(2.60f, 1.22f), GlidePoint(3.93f, .52f), GlidePoint(4.76f, .54f),
                GlidePoint(6.08f, 1.37f)
            )
            assertEquals("привет", decoder.decode(greeting).firstOrNull())

            // Generated in key pitches. A cut first turn and a drift back toward т
            // after reaching ь previously gave кошачьи for this trace.
            val drift = listOf(
                GlidePoint(3.21f, .10f), GlidePoint(2.75f, .24f), GlidePoint(6.79f, .08f),
                GlidePoint(2.76f, 1.26f), GlidePoint(5.67f, 2.04f), GlidePoint(7.12f, 1.78f),
                GlidePoint(5.81f, 2.07f)
            )
            assertEquals("кушать", decoder.decode(drift).firstOrNull())
        }
        // Repeatable regression signal only. Generated traces cannot measure real typing accuracy.
        fun measure(
            label: String, sample: List<String>, random: Random, noise: Float, cut: Float,
            minFirst: Int, minTopThree: Int, maxOffset: Float = 0f
        ) {
            var first = 0
            var topThree = 0
            for (word in sample) {
                val dx = if (maxOffset > 0f) (2f * random.nextFloat() - 1f) * maxOffset else 0f
                val dy = if (maxOffset > 0f) (2f * random.nextFloat() - 1f) * maxOffset else 0f
                val turns = path(word).map { point ->
                    GlidePoint(
                        point.x + (random.nextFloat() - .5f) * noise + dx,
                        point.y + (random.nextFloat() - .5f) * noise + dy
                    )
                }
                val rounded = turns.flatMapIndexed { i, point ->
                    if (i == 0 || i == turns.lastIndex) listOf(point) else listOf(i - 1, i + 1).map { j ->
                        GlidePoint(
                            point.x * (1f - cut) + turns[j].x * cut,
                            point.y * (1f - cut) + turns[j].y * cut
                        )
                    }
                }
                val result = decoder.decode(rounded)
                if (result.firstOrNull() == word) first++
                if (word in result) topThree++
            }
            val report = "$code $label n=${sample.size} first=$first top3=$topThree"
            println(report)
            assertTrue(report, first >= minFirst && topThree >= minTopThree)
        }
        val random = Random(783)
        val sample = words.take(5000).filter { path(it).distinct().size > 1 }.shuffled(random).take(500)
        measure("mild", sample, random, .58f, .09f, 470, 490)
        // Keep separate checks for the winner on common words and the alternatives on rare words.
        measure("common", words.take(500), Random(256), 1.25f, .18f, 390, 450)
        if (code == "ru") {
            // A whole stroke shifted off centre plus independent jitter at each turn.
            measure("offset", words.take(500), Random(931), .35f, .12f, 445, 475, maxOffset = .65f)
        }
        val rare = words.drop(5000).shuffled(Random(347)).take(500)
        measure("rare", rare, Random(256), 1.25f, .18f, 230, 400)
    }
}
