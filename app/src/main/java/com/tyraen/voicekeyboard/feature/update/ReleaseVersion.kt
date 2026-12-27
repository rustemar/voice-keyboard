package com.tyraen.voicekeyboard.feature.update

internal enum class UpdateChannel {
    STABLE, PREVIEW;

    fun allowsCheck(manual: Boolean) = this == STABLE || manual

    /** Use the same rule for GitHub metadata and the actual installed and downloaded packages. */
    fun accepts(installed: ReleaseVersion, candidate: ReleaseVersion): Boolean {
        if (candidate <= installed) return false
        return when (this) {
            STABLE -> !candidate.isPreview
            PREVIEW -> installed.isPreview && (!candidate.isPreview || installed.base == candidate.base)
        }
    }

    companion object {
        fun forBuild(buildType: String) = if (buildType == "localPreview") PREVIEW else STABLE
    }
}

internal class ReleaseVersion private constructor(
    val name: String,
    val base: String,
    private val stage: String? = null,
    private val revision: Int = 0
) : Comparable<ReleaseVersion> {
    val isPreview get() = stage != null
    val tag get() = if (isPreview) "preview-$name" else "v$name"
    val apkName get() = if (isPreview) "VoiceKeyboard-$name.apk" else "VoiceKeyboard.apk"
    private val parts = base.split('.').map(String::toInt)

    override fun compareTo(other: ReleaseVersion): Int {
        // Keep support for historical two- and four-part stable versions.
        for (i in 0 until maxOf(parts.size, other.parts.size)) {
            val cmp = parts.getOrElse(i) { 0 }.compareTo(other.parts.getOrElse(i) { 0 })
            if (cmp != 0) return cmp
        }
        // alpha < beta < rc < stable. Compare the sequence numbers numerically within each stage.
        if (stage == null) return if (other.stage == null) 0 else 1
        if (other.stage == null) return -1
        val cmp = stage.compareTo(other.stage)
        return if (cmp == 0) revision.compareTo(other.revision) else cmp
    }

    companion object {
        private val stable = Regex("""[0-9]{1,9}(\.[0-9]{1,9}){1,3}""")
        private const val NUMBER = "(?:0|[1-9][0-9]{0,8})"
        private val preview = Regex("""($NUMBER\.$NUMBER\.$NUMBER)-(alpha|beta|rc)\.($NUMBER)""")

        fun parse(name: String): ReleaseVersion? {
            if (stable.matches(name)) return ReleaseVersion(name, name)
            val (base, stage, revision) = preview.matchEntire(name)?.destructured ?: return null
            return ReleaseVersion(name, base, stage, revision.toInt())
        }

        // Preserve the installed version of a fork such as 1.9.1-jf.6. Never strip a remote suffix.
        fun installed(name: String) = parse(name) ?: parse(name.substringBefore('-'))
    }
}
