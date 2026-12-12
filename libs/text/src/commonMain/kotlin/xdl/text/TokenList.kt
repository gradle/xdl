package xdl.text

/**
 * The tokens of one document as a struct of arrays: the output of a lexer of either language, which its parser reads
 * through [TokenCursor]. A lexer allocates no object per token; a reader indexes a field.
 *
 * Deliberate: this type stores the kind as an ordinal and not as an enum, so that it depends on no language's
 * `TokenKind`. A lexer module maps the ordinal back to its `TokenKind` with an array indexed by the ordinal. That
 * also spares the parser a generic checkcast on each kind read.
 *
 * A length has [LENGTH_BITS] bits, so [pack] truncates the stored length of a token of 2^24 UTF-16 units or more.
 * Only its reported range is wrong then, not the scan position or the parse. A token that long is outside the design
 * of the lexers. The kinds with no bound are the literals, the names, the `///` runs and the runs of newlines of the
 * configuration language.
 */
class TokenList internal constructor(
    /** A `Long` per token, with its kind's ordinal, its [loc] and its [length] in the fields of [pack]. */
    private val packed: LongArray,
    /** The reference of each token, if it has one: an identifier's text, a literal's boxed value, an error message. */
    private val payloads: Array<Any?>,
    /** The number of tokens. The arrays can be longer, since [TokenListBuilder] does not trim them. */
    val size: Int,
) {
    fun kindOrdinal(i: Int): Int = (packed[i] ushr KIND_SHIFT).toInt() and KIND_MASK
    fun loc(i: Int): Int = ((packed[i] ushr LOC_SHIFT) and LOC_MASK).toInt()
    fun length(i: Int): Int = (packed[i] and LENGTH_MASK).toInt()
    fun end(i: Int): Int = loc(i) + length(i)
    fun payload(i: Int): Any? = payloads[i]

    companion object {
        private const val LENGTH_BITS = 24
        private const val LOC_BITS = 32
        private const val KIND_BITS = 8

        private const val LOC_SHIFT = LENGTH_BITS
        private const val KIND_SHIFT = LOC_SHIFT + LOC_BITS
        private const val LENGTH_MASK = (1L shl LENGTH_BITS) - 1
        private const val LOC_MASK = (1L shl LOC_BITS) - 1
        private const val KIND_MASK = (1 shl KIND_BITS) - 1

        /**
         * One token as a `Long`, in three fields. From the low bits up, they are the length in [LENGTH_BITS] bits,
         * the location in [LOC_BITS] bits and the kind's ordinal in [KIND_BITS] bits.
         */
        internal fun pack(ordinal: Int, loc: Int, length: Int): Long =
            (ordinal.toLong() shl KIND_SHIFT) or
                ((loc.toLong() and LOC_MASK) shl LOC_SHIFT) or
                (length.toLong() and LENGTH_MASK)
    }
}

/** The builder a lexer appends its tokens to, one [add] per token. */
class TokenListBuilder(initialCapacity: Int) {
    private var packed = LongArray(initialCapacity.coerceAtLeast(MIN_CAPACITY))
    private var payloads = arrayOfNulls<Any?>(initialCapacity.coerceAtLeast(MIN_CAPACITY))
    private var n = 0

    /** Appends a token. [ordinal] is the ordinal of a lexer's `TokenKind`. */
    fun add(ordinal: Int, loc: Int, length: Int, payload: Any? = null) {
        if (n == packed.size) {
            packed = packed.copyOf(n * 2)
            payloads = payloads.copyOf(n * 2)
        }
        packed[n] = TokenList.pack(ordinal, loc, length)
        payloads[n] = payload
        n++
    }

    fun build(): TokenList = TokenList(packed, payloads, n)
}

/** The smallest backing array of a [TokenListBuilder], so that a small estimate does not start a run of doublings. */
private const val MIN_CAPACITY = 16
