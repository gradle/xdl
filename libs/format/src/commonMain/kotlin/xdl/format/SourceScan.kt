package xdl.format

// The scans of the source text between the offsets of AST nodes, which both printers share. They find what the AST does
// not hold, such as an empty line between two items or a trailing `,`.

/**
 * Whether the text from [from] up to [to] holds an empty line before its first character that is not whitespace. A
 * comment or a `,` stops the scan. For a comment, see the `TODO` of [CommentTracker.flushUntil].
 *
 * TODO: Read past a `,`, so that the scan finds an empty line after it. Today the scan stops at the `,`, and the
 * formatter drops an empty line after the `,` of a property, in both languages.
 */
internal fun blankLineBetween(source: String, from: Int, to: Int): Boolean {
    var newlines = 0
    var i = from
    while (i < to) {
        when (source[i]) {
            '\n' -> {
                newlines++
                if (newlines >= 2) return true
                i++
            }
            ' ', '\t', '\r' -> i++
            else -> return false
        }
    }
    return false
}

/**
 * Whether the source holds an empty line right before [target], back to the first character that is not whitespace.
 *
 * Deliberate: it scans backward from the first item of a block, and not forward from the head of the block. A forward
 * scan would stop at the `{`.
 */
internal fun blankLineBefore(source: String, target: Int): Boolean {
    var newlines = 0
    var i = target - 1
    while (i >= 0) {
        when (source[i]) {
            '\n' -> {
                newlines++
                if (newlines >= 2) return true
                i--
            }
            ' ', '\t', '\r' -> i--
            else -> return false
        }
    }
    return false
}

internal fun hasNewlineBetween(source: String, from: Int, to: Int): Boolean {
    var i = from.coerceAtLeast(0)
    val end = to.coerceAtMost(source.length)
    while (i < end) {
        if (source[i] == '\n') return true
        i++
    }
    return false
}

/**
 * Whether a newline stands between the `{` of a block and its first item, at [firstItemLoc]. It takes no offset of the
 * `{`, since the scan runs backward and stops at the first newline or `{`.
 */
internal fun newlineBeforeFirstItem(source: String, firstItemLoc: Int): Boolean {
    var i = (firstItemLoc - 1).coerceAtMost(source.length - 1)
    while (i >= 0) {
        when (source[i]) {
            '{' -> return false
            '\n' -> return true
            else -> i--
        }
    }
    return false
}

/**
 * Whether [marker] is the character that [nextNonTrivialChar] finds from [from] up to [limit]. The marker is a trailing
 * `,` or `|` after the last item, which marks a multi-line form.
 */
internal fun hasTrailingMarker(source: String, from: Int, limit: Int, marker: Char): Boolean =
    nextNonTrivialChar(source, from, limit) == marker

/**
 * The first character from [from] up to [limit] that is neither whitespace nor in a `//` comment, or null when there is
 * none.
 */
private fun nextNonTrivialChar(source: String, from: Int, limit: Int): Char? {
    val end = limit.coerceAtMost(source.length)
    var i = from
    while (i < end) {
        when (val c = source[i]) {
            ' ', '\t', '\r', '\n' -> i++
            '/' -> {
                if (i + 1 < end && source[i + 1] == '/') {
                    while (i < end && source[i] != '\n') i++
                } else return c
            }
            else -> return c
        }
    }
    return null
}
