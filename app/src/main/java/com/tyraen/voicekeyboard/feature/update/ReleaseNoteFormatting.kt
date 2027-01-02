package com.tyraen.voicekeyboard.feature.update

private const val MARKDOWN_LINK = """\[([^\[\]\r\n]+)]\(([^()\s]+)\)"""
private val links = Regex("""$MARKDOWN_LINK|https://\S+""")
// Match paired ** on one line. Consume whole links so stars in a URL cannot end the bold text.
private val strong = Regex("""(?<![\\*])\*\*(?!\s)(?:$MARKDOWN_LINK|[^*\r\n])++(?<!\s)\*\*(?!\*)""")
private val markup = Regex("""${links.pattern}|${strong.pattern}""")

/** Emit visible text, allowing bold inside link labels and links inside bold text. */
internal fun ReleaseChecker.formatReleaseNotes(
    text: String,
    emit: (label: String, bold: Boolean, url: String?) -> Unit
) {
    fun append(source: String, bold: Boolean = false, url: String? = null) {
        // Never interpret the contents of a URL as formatting or a label as another link.
        val pattern = when {
            bold -> links
            url != null -> strong
            else -> markup
        }
        var cursor = 0
        for (match in pattern.findAll(source)) {
            if (cursor < match.range.first) emit(source.substring(cursor, match.range.first), bold, url)
            if (match.value.startsWith("**")) {
                val label = match.value.drop(2).dropLast(2)
                if (url == null) append(label, bold = true) else emit(label, true, url)
            } else {
                val target = safeLink(match.groupValues[2].ifEmpty { match.value })
                val label = match.groupValues[1]
                when {
                    target == null -> emit(match.value, bold, null)
                    label.isEmpty() -> emit(match.value, bold, target)
                    bold -> emit(label, true, target)
                    else -> append(label, url = target)
                }
            }
            cursor = match.range.last + 1
        }
        if (cursor < source.length) emit(source.substring(cursor), bold, url)
    }
    append(text)
}
