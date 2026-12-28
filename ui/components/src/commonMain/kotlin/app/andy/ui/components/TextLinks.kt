package app.andy.ui.components

/**
 * A clickable link span found in plain text. [start]/[end] is the hit target: the visible label
 * for markdown links, the URL itself for autolinks. [markdownRange] covers the full
 * `[label](url)` source when the link came from markdown, so callers can dim the chrome.
 */
data class TextLink(
    val start: Int,
    val end: Int,
    val url: String,
    val markdownRange: IntRange? = null,
)

/** Inline `` `code` `` spans; links inside them are not detected. */
val InlineCodePattern = Regex("""`([^`\n]+)`""")

/** Markdown `[label](url)`, allowing balanced parentheses inside the URL. */
val MarkdownLinkPattern = Regex("""\[([^\]\n]+)]\(((?:[^\s()]|\((?:[^\s()]|\([^\s()]*\))*\))+)\)""")

/** Bare `http(s)://…` autolinks. */
val AutolinkPattern = Regex("""https?://[^\s<>\]]+""", RegexOption.IGNORE_CASE)

/** Drop trailing sentence punctuation commonly glued onto pasted URLs. */
fun trimAutolinkLength(raw: String): Int {
    var end = raw.length
    while (end > 0 && raw[end - 1] in ".,;:!?)]}>\"'") end--
    return end
}

/** Markdown `[label](url)` labels and bare `http(s)://…` autolinks, skipping inline code. */
fun findTextLinks(text: String): List<TextLink> {
    if (text.isEmpty()) return emptyList()
    val occupied = BooleanArray(text.length)
    fun mark(start: Int, end: Int) {
        for (i in start until end) occupied[i] = true
    }
    fun free(start: Int, end: Int): Boolean {
        if (start < 0 || end > text.length || start >= end) return false
        for (i in start until end) if (occupied[i]) return false
        return true
    }

    InlineCodePattern.findAll(text).forEach { match ->
        mark(match.range.first, match.range.last + 1)
    }

    val links = ArrayList<TextLink>()
    MarkdownLinkPattern.findAll(text).forEach { match ->
        val fullStart = match.range.first
        val fullEnd = match.range.last + 1
        if (!free(fullStart, fullEnd)) return@forEach
        val label = match.groupValues[1]
        val url = match.groupValues[2]
        if (!url.startsWith("http://", ignoreCase = true) &&
            !url.startsWith("https://", ignoreCase = true)
        ) {
            mark(fullStart, fullEnd)
            return@forEach
        }
        val labelStart = fullStart + 1
        val labelEnd = labelStart + label.length
        links += TextLink(labelStart, labelEnd, url, fullStart until fullEnd)
        mark(fullStart, fullEnd)
    }
    AutolinkPattern.findAll(text).forEach { match ->
        val rawStart = match.range.first
        val trimmedLen = trimAutolinkLength(match.value)
        if (trimmedLen <= 0) return@forEach
        val end = rawStart + trimmedLen
        if (!free(rawStart, end)) return@forEach
        links += TextLink(rawStart, end, match.value.take(trimmedLen))
        mark(rawStart, end)
    }
    return links.sortedBy { it.start }
}

/** First link containing [offset], if any. */
fun textLinkAt(text: String, offset: Int): TextLink? {
    if (offset < 0 || offset >= text.length) return null
    return findTextLinks(text).firstOrNull { offset in it.start until it.end }
}
