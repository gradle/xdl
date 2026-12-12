package xdl.text

/**
 * The exception [TokenCursor.fail] and [TokenCursor.failTok] throw to end a recursive-descent parse at its
 * first error, with the located message. A parser built on [TokenCursor] catches it and reports the same error as a
 * [ParseError].
 */
class ParseException(
    val loc: Int,
    /** The exclusive end of the range of the error. */
    val endLoc: Int,
    override val message: String,
) : RuntimeException(message)

/**
 * The base of a recursive-descent parser of either language. It holds a position in a [TokenList], reads one field
 * of the token at an index, and fails with a located [ParseException]. [peek] and [advance] return a token index,
 * never a token object, and each field has an accessor; the layout is [TokenList]'s. The kind reads stay in the
 * subclass with the grammar, since they name that language's `TokenKind`.
 */
abstract class TokenCursor(
    protected val source: String,
    protected val tokens: TokenList,
) {
    protected var pos = 0

    protected fun peek(): Int = pos

    protected fun advance(): Int = pos++

    protected fun locOf(i: Int): Int = tokens.loc(i)
    protected fun endOf(i: Int): Int = tokens.end(i)
    protected fun lengthOf(i: Int): Int = tokens.length(i)
    protected fun payloadOf(i: Int): Any? = tokens.payload(i)

    protected fun previousEnd(): Int = if (pos == 0) 0 else tokens.end(pos - 1)

    protected fun tokenText(i: Int): String =
        if (lengthOf(i) == 0) "" else source.substring(locOf(i), locOf(i) + lengthOf(i))

    /**
     * Fails with [message] at [loc].
     *
     * @throws ParseException at every call.
     */
    protected fun fail(loc: Int, message: String): Nothing = fail(loc, loc, message)

    /**
     * Fails with [message] over the range from [loc] to [endLoc].
     *
     * @throws ParseException at every call.
     */
    protected fun fail(loc: Int, endLoc: Int, message: String): Nothing =
        throw ParseException(loc, endLoc, message)

    /**
     * Fails with [message] over the token at index [token].
     *
     * @throws ParseException at every call.
     */
    protected fun failTok(token: Int, message: String): Nothing =
        throw ParseException(locOf(token), endOf(token), message)
}
