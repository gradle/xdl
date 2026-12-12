package xdl.playground.app

import xdl.lsp.protocol.*

// The text and caret arithmetic of the completion popup, the snippets and the formatting of the page.

private val IDENT = Regex("[A-Za-z0-9_\\-]")

/**
 * The start of the word before [cursor], which an item with no `textEdit` replaces ([replaceStart]). A word is a run of
 * letters, digits, `_` and `-`. It starts at the `:` before the run when no such character stands before that `:`, as
 * at the start of a symbol.
 *
 * A word takes `-` in both panes. An identifier of the configuration language holds it, and so do the labels of the
 * snippets of the schema pane, such as `root-with`.
 */
fun wordStart(text: String, cursor: Int): Int {
    var s = cursor
    while (s > 0 && IDENT.matches(text[s - 1].toString())) s--
    if (s > 0 && text[s - 1] == ':' && (s < 2 || !IDENT.matches(text[s - 2].toString()))) s--
    return s
}

/**
 * The offset where accepting [item] starts to replace text: the start of the item's `textEdit`, else [wordStart]. The
 * popup filters [item] against the text from there to [cursor] ([filterAndSort]). [item] comes from a completion at
 * [cursor] in [text].
 *
 * The completion engine sends a `textEdit` in a symbol literal ([xdl.lsp.CompletionContext.SymbolPartial]), where
 * the word of [wordStart] would start after the last `.`. It sends one in a dotted name too
 * ([xdl.lsp.CompletionContext.QualifiedPartial]).
 */
fun replaceStart(text: String, cursor: Int, item: CompletionItem): Int {
    val edit = item.textEdit ?: return wordStart(text, cursor)
    val start = edit.left.range.start
    return offsetOf(text, start.line, start.character)
}

/**
 * The offset where accepting [item] stops replacing text. The edit of a dotted name runs past a [cursor] in the middle
 * of a segment, to the end of the name ([xdl.lsp.CompletionContext.QualifiedPartial]).
 */
fun replaceEnd(text: String, cursor: Int, item: CompletionItem): Int {
    val edit = item.textEdit ?: return cursor
    val end = edit.left.range.end
    return maxOf(cursor, offsetOf(text, end.line, end.character))
}

/**
 * The offset in [text] of the LSP position at [line] and [character], at most the length of [text]. A line ends at a
 * `\n` only, as in the [xdl.text.SourceMap] that the completion engine computes its ranges with.
 */
private fun offsetOf(text: String, line: Int, character: Int): Int {
    var lineStart = 0
    repeat(line) {
        val newline = text.indexOf('\n', lineStart)
        if (newline < 0) return text.length
        lineStart = newline + 1
    }
    return (lineStart + character).coerceAtMost(text.length)
}

/** Whether [needle] is a subsequence of [haystack], ignoring case. */
fun subsequence(needle: String, haystack: String): Boolean {
    if (needle.isEmpty()) return true
    var ni = 0
    val n = needle.lowercase()
    for (ch in haystack.lowercase()) {
        if (ch == n[ni]) {
            ni++
            if (ni == n.length) return true
        }
    }
    return false
}

/**
 * The items of [items] that the popup shows, in the order that it shows them. An item stays when the text that it
 * replaces up to [cursor] is a [subsequence] of its `filterText`. This function filters an item with no `filterText`
 * on its label, and sorts one with no `sortText` by its label. LSP 3.17 defines these defaults of the two fields.
 */
fun filterAndSort(
    items: List<CompletionItem>,
    text: String,
    cursor: Int,
): List<CompletionItem> {
    return items
        .filter { subsequence(text.substring(replaceStart(text, cursor, it), cursor), it.filterText ?: it.label) }
        .sortedBy { it.sortText ?: it.label }
}

/** The splice of [spliceCaret]: the lengths of the common [prefix] and [suffix] of two texts, and [newCaret]. */
data class Splice(val prefix: Int, val suffix: Int, val newCaret: Int)

/**
 * The splice that turns [before] into [after] by replacing only the text between their common prefix and their common
 * suffix, as a reformat does. [caret] keeps its place in the prefix or the suffix. A caret inside the replaced text
 * moves to the end of the text that replaces it.
 */
fun spliceCaret(before: String, after: String, caret: Int): Splice {
    var p = 0
    val minLen = minOf(before.length, after.length)
    while (p < minLen && before[p] == after[p]) p++
    var s = 0
    while (s < minLen - p && before[before.length - 1 - s] == after[after.length - 1 - s]) s++
    val newCaret = when {
        caret <= p -> caret
        caret >= before.length - s -> caret + (after.length - before.length)
        else -> after.length - s
    }
    return Splice(p, s, newCaret)
}

/** The leading whitespace of the line of [at], up to [at], the indent that a snippet expands at ([expandSnippet]). */
fun indentAt(text: String, at: Int): String {
    val lineStart = text.lastIndexOf('\n', at - 1) + 1
    var end = lineStart
    while (end < at && (text[end] == ' ' || text[end] == '\t')) end++
    return text.substring(lineStart, end)
}
