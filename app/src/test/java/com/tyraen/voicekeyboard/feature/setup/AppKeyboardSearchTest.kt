package com.tyraen.voicekeyboard.feature.setup

import org.junit.Assert.assertEquals
import org.junit.Test

class AppKeyboardSearchTest {
    private val chat = AppKeyboardChoice("com.example.chat", "Чат")
    private val workChat = AppKeyboardChoice("org.work.chat", "Чат")
    private val notes = AppKeyboardChoice("com.example.notes", "Notes")
    private val apps = listOf(notes, chat, workChat)

    @Test fun `localized name matches retain duplicate labels and their display order`() {
        assertEquals(listOf(chat, workChat), apps.matchingAppQuery(" чА "))
    }

    @Test fun `package search distinguishes apps with identical labels`() {
        assertEquals(listOf(workChat), apps.matchingAppQuery("WORK.CH"))
        assertEquals(emptyList<AppKeyboardChoice>(), apps.matchingAppQuery("missing"))
    }

    @Test fun `clearing search restores every app in order`() {
        assertEquals(apps, apps.matchingAppQuery("   "))
    }
}
