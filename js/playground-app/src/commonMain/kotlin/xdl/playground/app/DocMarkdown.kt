package xdl.playground.app

// The Markdown of the `///` doc comments that the page shows, read into nodes. The DOM layer builds an element for
// each node, and sets no `innerHTML`. The parser reads paragraphs, fenced code blocks, inline code, strong text,
// emphasis, bullets that start with `- ` or `* `, and inline links. A doc reference, `[Name]` with no destination,
// stays as written. Any other Markdown, such as a heading or a table, stays as literal text. An image `![alt](url)`
// reads as a `!` before the link `[alt](url)`.

/** A block of the Markdown of a doc comment. The text of a [DocNode.Code] block has no info string. */
sealed class DocNode {
    data class Para(val spans: List<DocSpan>) : DocNode()
    data class Code(val text: String) : DocNode()
    data class Bullets(val items: List<List<DocSpan>>) : DocNode()
}

/**
 * A run of inline text. A run of [parseInline] has at most one of [code], [strong], [em] and [href]. [href] is the web
 * address of a link ([webLink]), and null for a link to any other address and for any other run.
 */
data class DocSpan(val text: String, val code: Boolean = false, val strong: Boolean = false, val em: Boolean = false, val href: String? = null)

/**
 * [url], trimmed, when it is a web address (http or https, with text after `://`), or null. A doc link opens only a web
 * address, since the doc comments of a configuration reach the Visual pane with no [xdl.lsp.sanitizeDocMarkdown].
 */
fun webLink(url: String): String? {
    val u = url.trim()
    val scheme = u.substringBefore(':', "").lowercase()
    return u.takeIf { (scheme == "http" || scheme == "https") && u.length > scheme.length + 3 && u.substring(scheme.length).startsWith("://") }
}

/** The blocks of the Markdown [md], none for a blank text. A fence with no closing fence takes the rest of [md]. */
fun parseDocMarkdown(md: String): List<DocNode> {
    val nodes = mutableListOf<DocNode>()
    val lines = md.split('\n')
    val para = StringBuilder()
    val bullets = mutableListOf<List<DocSpan>>()
    fun flushPara() {
        if (para.isNotEmpty()) { nodes += DocNode.Para(parseInline(para.toString())); para.clear() }
    }
    fun flushBullets() {
        if (bullets.isNotEmpty()) { nodes += DocNode.Bullets(bullets.toList()); bullets.clear() }
    }
    var i = 0
    while (i < lines.size) {
        val trimmed = lines[i].trim()
        when {
            trimmed.startsWith("```") -> {
                flushPara(); flushBullets()
                val body = StringBuilder()
                i++
                while (i < lines.size && !lines[i].trim().startsWith("```")) {
                    if (body.isNotEmpty()) body.append('\n')
                    body.append(lines[i])
                    i++
                }
                nodes += DocNode.Code(body.toString())
            }
            trimmed.startsWith("- ") || trimmed.startsWith("* ") -> {
                flushPara()
                bullets += parseInline(trimmed.substring(2))
            }
            trimmed.isEmpty() -> { flushPara(); flushBullets() }
            else -> {
                flushBullets()
                if (para.isNotEmpty()) para.append(' ')
                para.append(trimmed)
            }
        }
        i++
    }
    flushPara(); flushBullets()
    return nodes
}

/**
 * The inline runs of [text]. The markers inside a run are text, such as a `*` in a code span. This function reads `**`
 * before `*`. An emphasis marker opens only before a character that is not a blank, and closes only after one. For
 * example, `2 * 3 * 4` stays literal. A marker with no closing marker is literal text.
 */
internal fun parseInline(text: String): List<DocSpan> {
    val spans = mutableListOf<DocSpan>()
    val plain = StringBuilder()
    fun flushPlain() {
        if (plain.isNotEmpty()) { spans += DocSpan(plain.toString()); plain.clear() }
    }
    fun emphasisClose(marker: String, from: Int): Int {
        var j = text.indexOf(marker, from)
        while (j > 0) {
            if (!text[j - 1].isWhitespace()) return j
            j = text.indexOf(marker, j + 1)
        }
        return -1
    }
    var i = 0
    while (i < text.length) {
        val c = text[i]
        when {
            c == '`' -> {
                val close = text.indexOf('`', i + 1)
                if (close < 0) { plain.append(c); i++ }
                else { flushPlain(); spans += DocSpan(text.substring(i + 1, close), code = true); i = close + 1 }
            }
            c == '[' && link(text, i) != null -> {
                val (label, url, end) = link(text, i)!!
                flushPlain()
                spans += DocSpan(label, href = webLink(url))
                i = end
            }
            c == '*' && text.startsWith("**", i) -> {
                val open = i + 2
                val close = if (open < text.length && !text[open].isWhitespace()) emphasisClose("**", open + 1) else -1
                if (close < 0) { plain.append("**"); i += 2 }
                else { flushPlain(); spans += DocSpan(text.substring(open, close), strong = true); i = close + 2 }
            }
            c == '*' -> {
                val open = i + 1
                val close = if (open < text.length && !text[open].isWhitespace()) emphasisClose("*", open + 1) else -1
                if (close < 0) { plain.append(c); i++ }
                else { flushPlain(); spans += DocSpan(text.substring(open, close), em = true); i = close + 1 }
            }
            else -> { plain.append(c); i++ }
        }
    }
    flushPlain()
    return spans
}

/**
 * The label, the destination and the end index of the link `[label](destination)` that starts at [i], or null
 * for anything else, a doc reference included. A destination with a blank in it makes no link.
 */
private fun link(text: String, i: Int): Triple<String, String, Int>? {
    val close = text.indexOf(']', i + 1)
    if (close < 0 || close + 1 >= text.length || text[close + 1] != '(') return null
    val end = text.indexOf(')', close + 2)
    if (end < 0) return null
    val url = text.substring(close + 2, end)
    if (url.isEmpty() || url.any { it.isWhitespace() }) return null
    return Triple(text.substring(i + 1, close), url, end + 1)
}
