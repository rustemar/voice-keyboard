package com.tyraen.voicekeyboard.feature.update

import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Test

class ReleaseNoteFormattingTest {
    private val checker = ReleaseChecker(OkHttpClient())
    private data class Run(val label: String, val bold: Boolean = false, val url: String? = null)

    private fun format(text: String) = buildList {
        checker.formatReleaseNotes(text) { label, bold, url -> add(Run(label, bold, url)) }
    }

    @Test fun `compact release headings and links keep their own formatting across versions`() {
        val notes = "**Upgrading** — Finish recording.\n\n**Download and source**\n\n" +
            "[APK]($RELEASES/latest) · [Source]($RELEASES/tag/v2.5.0)\n\n" +
            "--- v2.4.3 ---\nSelect **All languages**."
        assertEquals(listOf(
            Run("Upgrading", true), Run(" — Finish recording.\n\n"),
            Run("Download and source", true), Run("\n\n"),
            Run("APK", url = "$RELEASES/latest"), Run(" · "), Run("Source", url = "$RELEASES/tag/v2.5.0"),
            Run("\n\n--- v2.4.3 ---\nSelect "), Run("All languages", true), Run(".")
        ), format(notes))
    }

    @Test fun `bold link labels keep the validated destination`() {
        val target = "https://example.org/a**b**"
        assertEquals(listOf(
            Run("APK", true, RELEASES), Run(" "), Run("Source", true, target), Run(" "),
            Run("Build", true, target), Run(" "), Run(RELEASES, true, RELEASES)
        ), format("**[APK]($RELEASES)** [**Source**]($target) **[Build]($target)** **$RELEASES**"))
    }

    @Test fun `unsafe links remain plain with bold text nearby`() {
        val invalid = "[APK](http://example.org) [**label**](https://user@example.org)"
        val runs = format("**Download** $invalid $RELEASES")
        assertEquals("Download $invalid $RELEASES", runs.joinToString("") { it.label })
        assertEquals(listOf(RELEASES), runs.mapNotNull { it.url })
    }

    @Test fun `stars in a rejected destination cannot create a shorter clickable address`() {
        val link = "[APK](https://user**name@example.org/file)"
        assertEquals(listOf(Run(link, true)), format("**$link**"))
    }

    @Test fun `literal stars and unpaired markers cannot consume another line`() {
        val plain = "*, ***, ****, *italics*, ** spaced ** and \\**escaped**\n**open\nclose**"
        assertEquals(listOf(Run("$plain\n"), Run("فارسی", true)), format("$plain\n**فارسی**"))
    }
}
