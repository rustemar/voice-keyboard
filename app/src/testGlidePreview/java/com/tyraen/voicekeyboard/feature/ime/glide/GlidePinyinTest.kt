package com.tyraen.voicekeyboard.feature.ime.glide

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class GlidePinyinTest {
    @Test fun groupedPinyinPathsKeepCommonPhrasesAndOfferHomophones() {
        val layout = GlideLayouts.pinyin
        val spelling = GlideSpelling(layout)
        val counts = HashMap<String, Int>()
        var last = Int.MAX_VALUE
        val decoder = File("src/glidePreview/assets/glide/zh.tsv").useLines { rows ->
            GlideDecoder(layout, rows.filterNot { it.startsWith('#') }.onEach {
                val (word, weight, pronunciation) = it.split('\t')
                assertTrue(word.isNotEmpty())
                assertTrue(weight.toInt() in 1..last)
                last = weight.toInt()
                val path = spelling.encode(pronunciation)!!.toString(Charsets.ISO_8859_1)
                counts[path] = (counts[path] ?: 0) + 1
                assertTrue(counts.getValue(path) <= 12)
            })
        }
        assertEquals(38_899, counts.size)
        val keys = layout.rows.flatMapIndexed { y, row ->
            row.mapIndexed { x, key -> key.single() to GlidePoint(x + (10 - row.size) * .5f, y.toFloat()) }
        }.toMap()
        fun choices(pinyin: String) = decoder.decode(pinyin.map(keys::getValue))
        for ((pinyin, expected) in mapOf(
            "nihao" to "你好", "xiexie" to "谢谢", "zhongguo" to "中国", "zaijian" to "再见",
            "jintian" to "今天", "mingtian" to "明天", "woaini" to "我爱你", "zaoshanghao" to "早上好",
            "nihaoshijie" to "你好世界", "nvhai" to "女孩"
        )) {
            val result = choices(pinyin)
            assertEquals("$pinyin → $result", expected, result.firstOrNull())
        }
        assertEquals(listOf("履行", "旅行"), choices("lvxing").take(2))
        val shi = choices("shi")
        assertTrue(shi.size > 3)
        assertEquals(shi.distinct(), shi)
        assertEquals("是", shi.first())
    }
}
