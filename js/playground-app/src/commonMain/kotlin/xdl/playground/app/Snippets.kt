package xdl.playground.app

// The snippets of completion items (the LSP 3.17 specification, "Snippet Syntax"), read into plain text and tab
// stops. The textareas of the page have no snippets of their own.

/**
 * The tab stop [n] of [ParsedSnippet.text], from [start] to [end], end excluded. [choices] holds the alternatives of a
 * `${N|a,b|}` stop, the first of which is the text of the stop, and is empty for any other stop. [SnippetSession.cycle]
 * shows the others in turn.
 */
data class TabStop(val n: Int, val start: Int, val end: Int, val choices: List<String> = emptyList())

/** The text that a snippet inserts, and its [stops] in the order of Tab: by number, with `$0` last. */
data class ParsedSnippet(val text: String, val stops: List<TabStop>)

private val LEADING_DIGITS = Regex("^\\d+")
private val CHOICE = Regex("^(\\d+)\\|([^|]*)\\|$")
private val DEFAULT = Regex("^(\\d+):([\\s\\S]*)$")
private val BARE = Regex("^(\\d+)$")

/**
 * The snippet [src] as plain text and tab stops. It reads `$N`, `${N}`, `${N:text}`, `${N|a,b|}` and the escape `\$`,
 * and no other form of the grammar, such as a variable or a nested placeholder.
 *
 * TODO: End a choice at its `|}`, as the snippet grammar of LSP 3.17 does. Today every placeholder ends at the first
 * `}` after its `${`, so `${1|a}b,c|}` gives the text `b,c|}` and no stop.
 *
 * @throws IndexOutOfBoundsException on the JVM, when a `${` of [src] that is not escaped has no `}` after it.
 */
fun parseSnippet(src: String): ParsedSnippet {
    val text = StringBuilder()
    val stops = mutableListOf<TabStop>()
    var i = 0
    while (i < src.length) {
        val c = src[i]
        if (c == '\\' && i + 1 < src.length && src[i + 1] == '$') {
            text.append('$'); i += 2; continue
        }
        if (c != '$') {
            text.append(c); i++; continue
        }
        i++
        val digits = LEADING_DIGITS.find(src.substring(i))
        if (digits != null) {
            stops += TabStop(digits.value.toInt(), text.length, text.length)
            i += digits.value.length
        } else if (i < src.length && src[i] == '{') {
            val close = src.indexOf('}', i)
            val inner = src.substring(i + 1, close)
            i = close + 1
            val choice = CHOICE.find(inner)
            val default = DEFAULT.find(inner)
            val bare = BARE.find(inner)
            when {
                choice != null -> {
                    val choices = choice.groupValues[2].split(',')
                    val first = choices[0]
                    stops += TabStop(choice.groupValues[1].toInt(), text.length, text.length + first.length, choices)
                    text.append(first)
                }
                default != null -> {
                    val body = default.groupValues[2]
                    stops += TabStop(default.groupValues[1].toInt(), text.length, text.length + body.length)
                    text.append(body)
                }
                bare != null ->
                    stops += TabStop(bare.groupValues[1].toInt(), text.length, text.length)
            }
        } else {
            text.append('$')
        }
    }
    val sorted = stops.sortedWith { a, b ->
        when {
            a.n == 0 -> 1
            b.n == 0 -> -1
            else -> a.n - b.n
        }
    }
    return ParsedSnippet(text.toString(), sorted)
}

/**
 * The snippet [src] ([parseSnippet]) for an insertion on a line whose leading whitespace is [indent]. Each line after
 * the first starts with [indent], the indentation of `InsertTextMode.adjustIndentation` in LSP 3.17. Each stop moves
 * with its line.
 *
 * @throws IndexOutOfBoundsException on the JVM, when a `${` of [src] that is not escaped has no `}` after it.
 */
fun expandSnippet(src: String, indent: String): ParsedSnippet {
    val parsed = parseSnippet(src)
    val lines = parsed.text.split('\n')
    val text = StringBuilder()
    var consumed = 0
    data class LineShift(val from: Int, val shift: Int)
    val lineShift = mutableListOf<LineShift>()
    for ((li, line) in lines.withIndex()) {
        if (li > 0) { text.append('\n'); text.append(indent) }
        lineShift += LineShift(consumed, text.length - consumed)
        text.append(line)
        consumed += line.length + 1
    }
    fun shiftAt(p: Int): Int {
        var s = 0
        for (ls in lineShift) if (p >= ls.from) s = ls.shift
        return p + s
    }
    return ParsedSnippet(text.toString(), parsed.stops.map { it.copy(start = shiftAt(it.start), end = shiftAt(it.end)) })
}
