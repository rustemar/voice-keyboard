package com.tyraen.voicekeyboard.feature.ime.glide

import com.tyraen.voicekeyboard.feature.ime.QuickCorrectionLayouts
import java.io.File

/**
 * Standalone JVM replay, outside the application. An in-vocabulary result
 * measures the decoder. The full denominator additionally includes OOV misses.
 */
fun main(args: Array<String>) {
    require(args.size == 2 && args[1] in listOf("none", "reference"))
    val assets = File("app/src/glidePreview/assets/glide")
    val rows = assets.resolve("en.tsv").readLines()
    val lexicon = rows.mapTo(HashSet()) { it.substringBefore('\t') }
    val pairs = assets.resolve("en-pairs.tsv").useLines { GlidePairs(it) }
    val decoder = GlideDecoder(QuickCorrectionLayouts.resolve("en")!!, rows.asSequence(), pairs)
    var total = 0
    var covered = 0
    var first = 0
    var topThree = 0
    File(args[0]).forEachLine { row ->
        val fields = row.split('\t')
        val word = fields[0]
        total++
        if (word !in lexicon) return@forEachLine
        covered++
        val points = fields.drop(2).map {
            GlidePoint(it.substringBefore(' ').toFloat(), it.substringAfter(' ').toFloat())
        }
        // This is a reference-context experiment. It does not simulate error propagation.
        val previous = if (args[1] == "reference") fields[1] else null
        val choices = decoder.decode(points, previous)
        if (choices.firstOrNull() == word) first++
        if (word in choices.take(3)) topThree++
    }
    println("context=${args[1]} all=$total covered=$covered first=$first top3=$topThree")
}
