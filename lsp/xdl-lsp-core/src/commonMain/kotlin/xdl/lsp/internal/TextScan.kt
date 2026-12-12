package xdl.lsp.internal

// The completion probes' own scans of raw text: the end of a `//` comment, and whether a cursor is inside a string
// literal. `skipStringLiteral` in `:xdl-text` gives where a literal ends. Whether a cursor is inside it is a question
// of editing, not of tokenization.

fun skipLineComment(text: String, start: Int): Int {
    var pos = start
    while (pos < text.length && text[pos] != '\n') pos++
    return pos
}

/**
 * Whether [cursor] is inside the string literal whose `"` is at [quoteIndex], when [xdl.text.skipStringLiteral] ends it
 * at [skipEnd]. A cursor just past the closing quote is outside the literal. A cursor at the end of an unterminated
 * literal is inside it, since typing there extends the literal. For example, a cursor just after an opening quote
 * (`type X = "|`) is inside.
 *
 * The literal reads as closed when [skipEnd] follows a `"` other than the opening quote, since
 * [xdl.text.skipStringLiteral] gives only the end. A literal that ends in an escaped quote at a line break or at the
 * end of input (`"a\"`) then reads as closed. A cursor at its end is outside the literal, and completion offers items
 * there.
 */
fun cursorInStringLiteral(text: String, quoteIndex: Int, skipEnd: Int, cursor: Int): Boolean {
    val closed = skipEnd > quoteIndex + 1 && text[skipEnd - 1] == '"'
    return if (closed) cursor in quoteIndex..<skipEnd else cursor in quoteIndex..skipEnd
}
