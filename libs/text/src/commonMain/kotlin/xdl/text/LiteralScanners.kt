package xdl.text

/**
 * The scanners of the literal forms the lexers of both languages share: string literals, regular and raw,
 * numeric literals and `///` doc-comment runs. Each walks `source` from a start offset, reports the outcome
 * through callbacks and returns the offset to resume lexing at. The callbacks let each lexer build a token of
 * that lexer's `TokenKind`. This object holds the escape table, the error positions and messages, the digit runs
 * and the doc-comment coalescing, which neither lexer repeats.
 *
 * The functions are `inline`, so a call with lambdas allocates nothing, and the escape-free paths allocate
 * nothing beyond the token the lexer builds.
 */
object LiteralScanners {

    /**
     * The offset to resume lexing at after the regular string literal opening with the `"` at [start]. Reports
     * the literal to [onString] with its decoded body, or a message to [onInvalid] when it is unterminated. The
     * `length` of either runs from [start] to the token's end.
     *
     * The escapes are `\\ \" \n \r \t`; any other `\x` decodes to `x`. A newline with no `\` before it ends
     * the literal, which is then invalid. Does not consume the newline, so that the following tokens still lex.
     */
    inline fun scanString(
        source: String,
        start: Int,
        onString: (length: Int, value: String) -> Unit,
        onInvalid: (length: Int, message: String) -> Unit,
    ): Int {
        val n = source.length
        // Deliberate: the body of a literal with no escape is one substring, with no `StringBuilder`. A backslash
        // switches to the decoding path below.
        var i = start + 1
        while (i < n) {
            when (source[i]) {
                '"' -> {
                    onString((i + 1) - start, source.substring(start + 1, i))
                    return i + 1
                }
                '\n' -> {
                    onInvalid(i - start, "unterminated string literal")
                    return i
                }
                '\\' -> break
                else -> i++
            }
        }
        if (i >= n) {
            onInvalid(i - start, "unterminated string literal")
            return i
        }
        // The decoding path. `source[i]` is the first backslash.
        val decoded = StringBuilder()
        decoded.append(source, start + 1, i)
        while (i < n) {
            val c = source[i]
            when {
                c == '"' -> {
                    onString((i + 1) - start, decoded.toString())
                    return i + 1
                }
                c == '\n' -> {
                    onInvalid(i - start, "unterminated string literal")
                    return i
                }
                c == '\\' && i + 1 < n -> {
                    when (val e = source[i + 1]) {
                        '\\' -> decoded.append('\\')
                        '"' -> decoded.append('"')
                        'n' -> decoded.append('\n')
                        'r' -> decoded.append('\r')
                        't' -> decoded.append('\t')
                        else -> decoded.append(e)
                    }
                    i += 2
                }
                else -> {
                    decoded.append(c)
                    i++
                }
            }
        }
        onInvalid(i - start, "unterminated string literal")
        return i
    }

    /**
     * The offset to resume lexing at after the raw string literal `r"…"` at [start] (`source[start]` is the `r`
     * and `source[start + 1]` the `"`). Reports the body to [onString] as written, or a message to [onInvalid]
     * when the literal is unterminated. There is no escape (`README.md`, "Raw Strings"). A backslash is a
     * character of the body, and so is a newline. The first `"` after the opener ends the literal, so `r"a\"b"`
     * is the body `a\` followed by the tokens of `b"`.
     */
    inline fun scanRawString(
        source: String,
        start: Int,
        onString: (length: Int, value: String) -> Unit,
        onInvalid: (length: Int, message: String) -> Unit,
    ): Int {
        val n = source.length
        var i = start + 2  // past the `r"`
        while (i < n && source[i] != '"') i++
        if (i >= n) {
            onInvalid(i - start, "unterminated raw string literal")
            return i
        }
        onString((i + 1) - start, source.substring(start + 2, i))
        return i + 1
    }

    /**
     * The offset to resume lexing at after the numeric literal at [start] (`source[start]` is an ASCII digit).
     * When a `.` and a digit follow its digits, reports a float to [onFloat]. Otherwise reports the integer to
     * [onInt], or a message to [onInvalid] when its digits overflow a `Long`.
     */
    inline fun scanNumber(
        source: String,
        start: Int,
        onInt: (length: Int, value: Long) -> Unit,
        onFloat: (length: Int, value: Double) -> Unit,
        onInvalid: (length: Int, message: String) -> Unit,
    ): Int {
        val n = source.length
        var i = start
        while (i < n && source[i] in '0'..'9') i++
        if (i < n && source[i] == '.' && i + 1 < n && source[i + 1] in '0'..'9') {
            i++
            while (i < n && source[i] in '0'..'9') i++
            onFloat(i - start, source.substring(start, i).toDouble())
        } else {
            // Deliberate: a lexer runs before the `try` of its parser, so a `NumberFormatException` from `toLong`
            // would escape the parse. An out-of-range literal is a located invalid token instead.
            val value = source.substring(start, i).toLongOrNull()
            if (value != null) onInt(i - start, value) else onInvalid(i - start, "integer literal out of range")
        }
        return i
    }

    /**
     * The offset to resume lexing at after the run of `///` lines at [start] (`source[start]` opens one).
     * Reports the run to [onDoc] as one text with the token length. Each line contributes what follows its `///`
     * and one optional space. Joins the lines with `\n`. An author may indent a continuation line with
     * spaces or tabs. A line that is not a `///` line ends the run, a blank line included.
     * The token length ends at the last content character, so it excludes the newline the scan consumed, and
     * the resume offset is past that newline. [DocTextMap] walks the same rule from the text back to the source.
     */
    inline fun scanDocComment(
        source: String,
        start: Int,
        onDoc: (length: Int, text: String) -> Unit,
    ): Int {
        val n = source.length
        val pieces = ArrayList<String>()
        var i = start
        var endOfLast = start
        while (true) {
            if (!(i + 2 < n && source[i] == '/' && source[i + 1] == '/' && source[i + 2] == '/')) break
            i += 3
            if (i < n && source[i] == ' ') i++
            val contentStart = i
            while (i < n && source[i] != '\n') i++
            pieces += source.substring(contentStart, i)
            endOfLast = i
            if (i < n && source[i] == '\n') i++
            var look = i
            while (look < n && (source[look] == ' ' || source[look] == '\t')) look++
            if (look + 2 < n && source[look] == '/' && source[look + 1] == '/' && source[look + 2] == '/') {
                i = look
                continue
            }
            break
        }
        onDoc(endOfLast - start, pieces.joinToString("\n"))
        return i
    }
}
