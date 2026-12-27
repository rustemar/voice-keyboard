package com.tyraen.voicekeyboard.feature.update

import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test

class ReleaseCheckerTest {

    private val checker = ReleaseChecker(OkHttpClient())
    private fun version(name: String) = requireNotNull(ReleaseVersion.installed(name))

    @Test fun `newer patch version is detected`() {
        assertTrue(version("1.7.3") > version("1.7.2"))
    }

    @Test fun `newer minor version is detected`() {
        assertTrue(version("1.8.0") > version("1.7.9"))
    }

    @Test fun `newer major version is detected`() {
        assertTrue(version("2.0.0") > version("1.99.99"))
    }

    @Test fun `same version is not newer`() {
        assertFalse(version("1.7.2") > version("1.7.2"))
    }

    @Test fun `older version is not newer`() {
        assertFalse(version("1.7.1") > version("1.7.2"))
        assertFalse(version("1.6.99") > version("1.7.0"))
    }

    @Test fun `versions of different lengths compare correctly`() {
        assertTrue(version("1.7.2.1") > version("1.7.2"))
        assertFalse(version("1.7") > version("1.7.0"))
        assertFalse(version("1.7.0") > version("1.7"))
    }

    @Test fun `non-numeric segments are ignored without crash`() {
        // "1.7.2-rc1" → the suffix after '-' is dropped, treated as 1.7.2
        assertFalse(version("1.7.2-rc1") > version("1.7.2"))
    }

    @Test fun `double-digit parts compare as numbers, not text`() {
        assertTrue(version("1.10.0") > version("1.9.3"))
        assertTrue(version("1.9.10") > version("1.9.2"))
    }

    @Test fun `newer releases sort newest first`() {
        val sorted = listOf("1.9.3", "1.10.0", "1.9.10").sortedByDescending(::version)
        assertEquals(listOf("1.10.0", "1.9.10", "1.9.3"), sorted)
    }

    @Test fun `older sections are cut from a release body`() {
        val body = "- New thing\r\n- Other thing\r\n\r\nv1.9.0 — Previous release\r\n\r\n- Old thing\r\n"
        assertEquals("- New thing\n- Other thing", checker.ownNotes(body))
    }

    @Test fun `a body with only its own notes is kept whole`() {
        assertEquals("- Only this\n- And this", checker.ownNotes("- Only this\n- And this\n"))
        assertEquals("", checker.ownNotes(""))
    }

    @Test fun `a version mentioned inside a note is not a heading`() {
        val body = "- Fixes a bug from v1.9.0 — thanks for the report\n- Another"
        assertEquals(body, checker.ownNotes(body))
    }

    @Test fun `a fork's build suffix does not shift the version`() {
        assertFalse(version("1.9.1-jf.6") > version("1.9.1"))
        assertTrue(version("1.9.2") > version("1.9.1-jf.6"))
    }

    private val digest = "f1".repeat(32)
    private fun release(version: String = "1.20.2") = JSONObject()
        .put("tag_name", "v$version").put("draft", false).put("prerelease", false)
        .put("body", "Notes $version")
        .put("assets", JSONArray().put(JSONObject()
            .put("name", "VoiceKeyboard.apk").put("state", "uploaded")
            .put("size", 1024).put("digest", "sha256:$digest")
            .put("browser_download_url", "$RELEASES/download/v$version/VoiceKeyboard.apk")))

    private fun JSONObject.apk() = getJSONArray("assets").getJSONObject(0)

    private fun preview(version: String = "2.0.0-alpha.3") = release(version).apply {
        put("tag_name", "preview-$version")
        put("prerelease", true)
        val name = "VoiceKeyboard-$version.apk"
        apk().put("name", name).put("browser_download_url", "$RELEASES/download/preview-$version/$name")
    }

    private fun previews(entries: JSONArray, current: String = "2.0.0-alpha.2") =
        checker.parseReleases(entries, current, UpdateChannel.PREVIEW)

    @Test fun `only manual localPreview checks include public previews`() {
        val channel = UpdateChannel.forBuild("localPreview")
        assertFalse(channel.allowsCheck(manual = false))
        assertTrue(channel.allowsCheck(manual = true))
        val entries = JSONArray().put(preview()).put(release("1.22.0"))
        assertEquals("2.0.0-alpha.3", checker.parseReleases(entries, "2.0.0-alpha.2", channel).single().version)
        for (type in listOf("release", "debug", "setupPreview", "audioTest", "noiseLocal")) {
            val stable = UpdateChannel.forBuild(type)
            assertTrue(stable.allowsCheck(manual = false))
            assertTrue(stable.allowsCheck(manual = true))
            assertEquals("1.22.0", checker.parseReleases(entries, "1.21.0", stable).single().version)
        }
    }

    @Test fun `preview revisions sort numerically with the exact current series APK`() {
        val results = previews(JSONArray().put(preview("2.0.0-alpha.10"))
            .put(preview("2.0.0-alpha.1")).put(preview("2.0.0-alpha.2")).put(preview()))
        assertEquals(listOf("2.0.0-alpha.10", "2.0.0-alpha.3"), results.map { it.version })
        assertNull(results.last().asset)
        val latest = results.first()
        assertEquals("$RELEASES/tag/preview-2.0.0-alpha.10", latest.pageUrl)
        assertEquals("$RELEASES/download/preview-2.0.0-alpha.10/VoiceKeyboard-2.0.0-alpha.10.apk",
            latest.asset!!.url)
        assertEquals(digest, latest.asset.sha256)
    }

    @Test fun `preview progresses through beta and rc to the final release and later stable versions`() {
        val entries = JSONArray().put(preview("2.0.0-beta.1")).put(preview("2.0.0-rc.2"))
            .put(preview("2.0.0-alpha.90")).put(release("2.0.0")).put(release("1.22.0"))
        val results = previews(entries)
        assertEquals(listOf("2.0.0", "2.0.0-rc.2", "2.0.0-beta.1", "2.0.0-alpha.90"),
            results.map { it.version })
        assertEquals("$RELEASES/download/v2.0.0/VoiceKeyboard.apk", results.first().asset!!.url)
        assertEquals("2.0.1", previews(entries.put(release("2.0.1")), "2.0.0-rc.3").first().version)
    }

    @Test fun `drafts inconsistent tags malformed previews and other series are ignored`() {
        val entries = JSONArray().put(preview().put("draft", true)).put(preview().put("draft", "false"))
            .put(preview().put("prerelease", false)).put(preview().put("prerelease", "true"))
            .put(preview().put("tag_name", "v2.0.0-alpha.3"))
            .put(preview().put("tag_name", "audio-test-20261023.1"))
            .put(release("2.0.0").put("prerelease", true)).put(release("2.0.0-alpha.3"))
        for (v in listOf("2.1.0-alpha.1", "2.0.1-alpha.3", "2.0.0-dev.4", "2.0.0-alpha.03",
            "2.0.0-alpha.3/other", "2.0.0-alpha.3333333333", "2.0.0-alpha.3+fork", "2.0.0-rc1")) {
            entries.put(preview(v))
        }
        assertTrue(previews(entries).isEmpty())
        assertTrue(previews(JSONArray().put(preview()), "1.21.0").isEmpty())
        assertTrue(previews(JSONArray().put(preview()), "2.0.0-test.2").isEmpty())
    }

    @Test fun `preview APK requires the exact published asset and digest`() {
        val wrongName = preview().also { it.apk().put("name", "VoiceKeyboard.apk") }
        val onlyPage = previews(JSONArray().put(wrongName)).single()
        assertNull(onlyPage.asset)
        assertEquals("$RELEASES/tag/preview-2.0.0-alpha.3", onlyPage.pageUrl)
        for ((key, value) in listOf(
            "digest" to "sha256:abc", "state" to "open", "size" to 0,
            "browser_download_url" to "$RELEASES/download/preview-2.0.0-alpha.2/VoiceKeyboard-2.0.0-alpha.3.apk",
            "browser_download_url" to "https://example.org/VoiceKeyboard-2.0.0-alpha.3.apk"
        )) {
            val entry = preview().also { it.apk().put(key, value) }
            assertThrows(IllegalArgumentException::class.java) { previews(JSONArray().put(entry)) }
        }
        val duplicate = preview()
        duplicate.getJSONArray("assets").put(preview().apk())
        assertThrows(IllegalArgumentException::class.java) { previews(JSONArray().put(duplicate)) }
    }

    @Test fun `only the latest stable release supplies the exact production APK`() {
        val old = release("1.20.1").also { it.apk().remove("digest") }
        val latest = release()
        latest.getJSONArray("assets").put(JSONObject().put("name", "Other.apk"))
        val results = checker.parseReleases(JSONArray()
            .put(old).put(release("1.20.4").put("prerelease", true))
            .put(release("1.20.3").put("draft", true)).put(latest)
            .put(release("1.20.5/other")).put(release("1.20.6-rc"))
            .put(release("1.20.7").put("tag_name", "1.20.7"))
            .put(release("1.19.1")), "1.20.0")
        assertEquals(listOf("1.20.2", "1.20.1"), results.map { it.version })
        assertEquals("Notes 1.20.1", results.last().changeNotes)
        assertNull(results.last().asset)
        val asset = results.first().asset!!
        assertEquals("1.20.2", asset.version)
        assertEquals(1024L, asset.size)
        assertEquals(digest, asset.sha256)
        assertEquals("$RELEASES/download/v1.20.2/VoiceKeyboard.apk", asset.url)
    }

    @Test fun `no matching asset exposes only the official release page`() {
        val entry = release().put("html_url", "https://example.org/fake")
        entry.apk().put("name", "Another.apk")
        val latest = checker.parseReleases(JSONArray().put(entry), "1.0").single()
        assertNull(latest.asset)
        assertEquals("$RELEASES/tag/v1.20.2", latest.pageUrl)
    }

    @Test fun `ambiguous or invalid metadata fails closed`() {
        val duplicate = release()
        duplicate.getJSONArray("assets").put(release().apk())
        assertThrows(IllegalArgumentException::class.java) {
            checker.parseReleases(JSONArray().put(duplicate), "1.0")
        }
        for ((key, value) in listOf(
            "size" to 0, "size" to 67108865, "size" to "123", "size" to 2.5,
            "state" to "open", "digest" to "sha512:$digest", "digest" to "sha256:abc",
            "digest" to "sha256:${"z".repeat(64)}", "digest" to JSONObject.NULL,
            "browser_download_url" to "$RELEASES/download/v1.20.1/VoiceKeyboard.apk",
            "browser_download_url" to "https://example.org/VoiceKeyboard.apk"
        )) {
            val entry = release().also { it.apk().put(key, value) }
            assertTrue("accepted $key = $value", runCatching {
                checker.parseReleases(JSONArray().put(entry), "1.0")
            }.isFailure)
        }
    }

    @Test fun `release links are HTTPS without credentials`() {
        val official = "$RELEASES/tag/v1.20.2"
        assertEquals(official, checker.safeLink(official))
        for (invalid in listOf("intent://example.org", "http://example.org", "file:///local",
            "https://user@example.org", "https://example.org\\other", "https://example.org/\nabc")) {
            assertNull(checker.safeLink(invalid))
        }
    }
}
