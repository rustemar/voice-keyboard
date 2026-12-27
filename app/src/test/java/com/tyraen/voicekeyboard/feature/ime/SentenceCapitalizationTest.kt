package com.tyraen.voicekeyboard.feature.ime

import android.text.InputType
import android.view.inputmethod.EditorInfo
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SentenceCapitalizationTest {
    private val text = InputType.TYPE_CLASS_TEXT

    @Test fun onlyProseFieldsCanSupplyContext() {
        for (variation in listOf(
            InputType.TYPE_TEXT_VARIATION_NORMAL, InputType.TYPE_TEXT_VARIATION_SHORT_MESSAGE,
            InputType.TYPE_TEXT_VARIATION_LONG_MESSAGE, InputType.TYPE_TEXT_VARIATION_EMAIL_SUBJECT,
            InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT
        )) {
            val type = text or variation or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            assertTrue(SentenceCapitalization.allowed(type, EditorInfo.IME_ACTION_SEND, terminal = false))
        }
    }

    @Test fun neverRequestContextInSensitiveOrStructuredFields() {
        assertFalse(SentenceCapitalization.allowed(text, 0, terminal = true))
        val options = EditorInfo.IME_ACTION_SEND or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        assertFalse(SentenceCapitalization.allowed(text, options, terminal = false))
        for (type in listOf(
            InputType.TYPE_NULL, InputType.TYPE_CLASS_PHONE, InputType.TYPE_CLASS_NUMBER,
            InputType.TYPE_CLASS_DATETIME, InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD,
            text or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS, text or InputType.TYPE_TEXT_VARIATION_URI,
            text or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS, text or InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS,
            text or InputType.TYPE_TEXT_VARIATION_PASSWORD, text or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
            text or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD, text or InputType.TYPE_TEXT_VARIATION_FILTER,
            text or InputType.TYPE_TEXT_VARIATION_POSTAL_ADDRESS, text or InputType.TYPE_TEXT_VARIATION_PERSON_NAME
        )) {
            assertFalse("inputType=$type", SentenceCapitalization.allowed(type, 0, terminal = false))
        }
    }

    @Test fun unknownContextIsDifferentFromAnEmptyField() {
        assertFalse(SentenceCapitalization.shouldCapitalize(null))
        assertTrue(SentenceCapitalization.shouldCapitalize(""))
        assertTrue(SentenceCapitalization.shouldCapitalize(StringBuilder("   «")))
    }

    @Test fun aNewLineAlwaysStartsFresh() {
        for (prefix in listOf("Dr.\n", "слово\r\n  ", "word\r", "text\u2028", "text\u2029 «")) {
            assertTrue(prefix, SentenceCapitalization.shouldCapitalize(prefix))
        }
    }

    @Test fun terminalPunctuationWorksBeforeOrAfterAnExplicitSpace() {
        for (mark in listOf(".", "!", "?", "?!", "...", "…", "。", "！", "？", "؟", "।", "॥")) {
            for (gap in listOf("", " ", "\t  ", "\u00A0")) {
                assertTrue(mark, SentenceCapitalization.shouldCapitalize("Готово$mark$gap"))
            }
        }
    }

    @Test fun quotesAndBracketsPreserveSentenceBoundaries() {
        for (prefix in listOf("«Готово!» ", "(Done.)", "“Done?” ‘", "Yes. \"", "¡", "Hi! ¿", "Слово\n— ")) {
            assertTrue(prefix, SentenceCapitalization.shouldCapitalize(prefix))
        }
        for (prefix in listOf("mid", "a word  ", "Да, ", "Hi: ", "foo; ", "say «", "«word» ", "can't")) {
            assertFalse(prefix, SentenceCapitalization.shouldCapitalize(prefix))
        }
    }

    @Test fun numbersAndAddressesCanContinueImmediatelyAfterPunctuation() {
        for (prefix in listOf("3.", "v2.1.", "192.168.", "user@example.", "www.", "WWW.site.", "https://site.org?")) {
            assertFalse(prefix, SentenceCapitalization.shouldCapitalize(prefix))
        }
        assertTrue(SentenceCapitalization.shouldCapitalize("It costs 3. "))
        assertTrue(SentenceCapitalization.shouldCapitalize("Email me@example.org. "))
        assertTrue(SentenceCapitalization.shouldCapitalize("It costs 3?"))
    }

    @Test fun commonAbbreviationsAndInitialsKeepTheCurrentSentence() {
        for (prefix in listOf("Dr. ", "MR.", "A. ", "U.S.A. ", "e.g.", "г. ", "ул. ", "А.С. ", "т. д. ", "т.е.")) {
            assertFalse(prefix, SentenceCapitalization.shouldCapitalize(prefix))
        }
    }
}
