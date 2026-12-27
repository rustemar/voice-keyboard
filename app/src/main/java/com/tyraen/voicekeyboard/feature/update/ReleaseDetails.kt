package com.tyraen.voicekeyboard.feature.update

import org.json.JSONObject

internal const val RELEASES = "https://github.com/rustemar/voice-keyboard/releases"

internal class ReleaseDetails(
    private val release: ReleaseVersion,
    val asset: UpdateAsset?,
    val changeNotes: String
) {
    val version get() = release.name
    val tag get() = release.tag
    val pageUrl get() = "$RELEASES/tag/${release.tag}"
}

/** Derive the exact tag and APK name from a validated version, never from a supplied URL. */
internal class UpdateAsset(val version: String, val size: Long, val sha256: String) {
    private val release = requireNotNull(ReleaseVersion.parse(version))
    val url get() = "$RELEASES/download/${release.tag}/${release.apkName}"

    init {
        require(size in 1..64L * 1024 * 1024)
        require(sha256.matches(Regex("[0-9a-f]{64}")))
    }

    companion object {
        fun fromRelease(release: JSONObject, version: ReleaseVersion): UpdateAsset? {
            val assets = release.optJSONArray("assets") ?: return null
            var found: UpdateAsset? = null
            for (i in 0 until assets.length()) {
                val entry = assets.getJSONObject(i)
                if (entry.optString("name") != version.apkName) continue
                require(found == null && entry.getString("state") == "uploaded")
                val digest = entry.getString("digest")
                require(digest.startsWith("sha256:"))
                val size = entry.get("size")
                require(size is Long || size is Int)
                val asset = UpdateAsset(version.name, (size as Number).toLong(), digest.removePrefix("sha256:"))
                require(entry.getString("browser_download_url") == asset.url)
                found = asset
            }
            return found
        }
    }
}
