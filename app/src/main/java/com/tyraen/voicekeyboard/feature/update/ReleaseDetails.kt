package com.tyraen.voicekeyboard.feature.update

import org.json.JSONObject

internal const val RELEASES = "https://github.com/rustemar/voice-keyboard/releases"
internal val VERSION = Regex("""[0-9]{1,9}(\.[0-9]{1,9}){1,3}""")

internal data class ReleaseDetails(
    val version: String,
    val asset: UpdateAsset?,
    val changeNotes: String
) {
    val pageUrl get() = "$RELEASES/tag/v$version"
}

/** Only the exact production artifact has an in-app installation path. */
internal class UpdateAsset(val version: String, val size: Long, val sha256: String) {
    val url get() = "$RELEASES/download/v$version/$NAME"

    init {
        require(VERSION.matches(version))
        require(size in 1..64L * 1024 * 1024)
        require(sha256.matches(Regex("[0-9a-f]{64}")))
    }

    companion object {
        private const val NAME = "VoiceKeyboard.apk"

        fun fromRelease(release: JSONObject, version: String): UpdateAsset? {
            val assets = release.optJSONArray("assets") ?: return null
            var found: UpdateAsset? = null
            for (i in 0 until assets.length()) {
                val entry = assets.getJSONObject(i)
                if (entry.optString("name") != NAME) continue
                require(found == null && entry.getString("state") == "uploaded")
                val digest = entry.getString("digest")
                require(digest.startsWith("sha256:"))
                val size = entry.get("size")
                require(size is Long || size is Int)
                val asset = UpdateAsset(version, (size as Number).toLong(), digest.removePrefix("sha256:"))
                require(entry.getString("browser_download_url") == asset.url)
                found = asset
            }
            return found
        }
    }
}
