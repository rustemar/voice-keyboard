package com.tyraen.voicekeyboard.feature.ime

import android.text.InputType
import android.view.inputmethod.EditorInfo
import org.junit.Assert.*
import org.junit.Test

class ClipboardPreviewTest {
    @Test fun `password variants and private editors get no preview`() {
        val text = InputType.TYPE_CLASS_TEXT
        assertTrue(ClipboardPreview.allowsText(text, EditorInfo.IME_ACTION_SEND))
        assertFalse(ClipboardPreview.allowsText(text, EditorInfo.IME_ACTION_SEND or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING))
        for (input in listOf(
            InputType.TYPE_NULL,
            text or InputType.TYPE_TEXT_VARIATION_PASSWORD or InputType.TYPE_TEXT_FLAG_MULTI_LINE,
            text or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            text or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
            InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
        )) assertFalse(ClipboardPreview.allowsText(input, 0))
    }

    @Test fun `sensitive clips skip text access and documents do not need coercion`() {
        assertNull(ClipboardPreview.text(true) { error("must not read") })
        assertNull(ClipboardPreview.text(false) { null })
        assertEquals("a b c", ClipboardPreview.text(false) { "a\nb\rc" })
    }

    @Test fun `long styled text is read only up to the preview limit`() {
        val huge = object : CharSequence {
            override val length = Int.MAX_VALUE
            override fun get(index: Int): Char {
                check(index in 0..95)
                return if (index == 95) '\uD83D' else 'a'
            }
            override fun subSequence(startIndex: Int, endIndex: Int): CharSequence = error("no spans")
            override fun toString(): String = error("do not materialize")
        }
        assertEquals("a".repeat(95) + "…", ClipboardPreview.text(false) { huge })
    }
}
