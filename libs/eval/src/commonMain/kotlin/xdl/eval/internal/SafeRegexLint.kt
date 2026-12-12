package xdl.eval.internal

/**
 * A structural lint of the pattern of a `matches` refinement, against a pattern whose backtracking grows exponentially
 * with the input (`docs/specs/schema-registry.md` §6.2). It runs at the registry build, and rejects the three shapes of
 * that section, as far as [Parser] reads the pattern. It errs toward rejection where [Parser] models the pattern. It
 * accepts a pattern whose match takes polynomial time, such as `a*a*a*b` (§6.5).
 *
 * The checks read a small AST that [Parser] builds. [Parser] takes the pattern as valid, since the caller compiles it
 * first. A construct that it does not model reads as one or more ordinary atoms. For example, it reads an escape that
 * it does not model as its letter, and it ignores an inline flag such as `(?i)`. A cap on the depth of groups keeps the
 * recursion of the parser from overflowing the stack on a deep pattern. The lint rejects a deeper pattern and does not
 * accept it, since it has not checked it.
 *
 * It gives the same result on the JVM and on JS, since it scans the string with Kotlin collections only.
 *
 * TODO: Keep the match of an accepted pattern from overflowing the stack below [MAX_MATCH_INPUT_LENGTH] (§6.4). Today
 * `(a|b|c)*` passes, and on JDK 17 its match against 4,000 `a`, in a thread of the default stack size, throws
 * `StackOverflowError`. The evaluator does not catch that `Error`, which then reaches its caller.
 */
internal object SafeRegexLint {

    const val NESTED_QUANTIFIER = "nested unbounded quantifier"
    const val OVERLAPPING_ALTERNATION = "quantified alternation with overlapping branches"
    const val NULLABLE_QUANTIFIED = "unbounded quantifier over a possibly-empty group"
    const val TOO_DEEP = "pattern too deeply nested to verify"

    /**
     * The depth of nested groups that [Parser] reads, past which it throws [TooDeep]. A pattern that an author writes
     * by hand nests far less.
     */
    private const val MAX_GROUP_DEPTH = 100

    /**
     * The reason the lint rejects [pattern], or null when it accepts it, by the shapes of
     * `docs/specs/schema-registry.md` §6.2. The caller passes a [pattern] that compiles. The reason is
     * [NESTED_QUANTIFIER], [OVERLAPPING_ALTERNATION], [NULLABLE_QUANTIFIED] or [TOO_DEEP].
     */
    fun problem(pattern: String): String? {
        val alt = try {
            Parser(pattern).parse()
        } catch (_: TooDeep) {
            return TOO_DEEP
        }
        return danger(alt)
    }

    // region Structural AST
    /** An alternation, the top of the AST of a pattern. */
    private class Alt(val branches: List<Seq>)
    private class Seq(val pieces: List<Piece>)
    private class Piece(val atom: Atom, val quant: Quant)

    private sealed interface Atom
    /** A group; a lookahead or a lookbehind has [zeroWidth]. */
    private class Group(val body: Alt, val zeroWidth: Boolean) : Atom
    /**
     * A unit, which consumes one character or matches with zero width: a literal, a class, `.`, an escape or an
     * anchor.
     */
    private class Unit(val first: FirstSet, val consuming: Boolean) : Atom

    /**
     * The shape of a quantifier. [unbounded] holds for `*`, `+` and `{n,}`, and [minZero] for `*`, `?` and `{0,…}`.
     */
    private class Quant(val unbounded: Boolean, val minZero: Boolean)

    /**
     * The characters a match can start with, a superset of them where [Parser] models the pattern: any character
     * ([wildcard]), or the set [chars].
     */
    private class FirstSet(val wildcard: Boolean, val chars: Set<Char>) {
        val isEmpty: Boolean get() = !wildcard && chars.isEmpty()

        fun overlaps(other: FirstSet): Boolean {
            if (isEmpty || other.isEmpty) return false
            if (wildcard || other.wildcard) return true
            return chars.any { it in other.chars }
        }

        companion object {
            val EMPTY = FirstSet(wildcard = false, chars = emptySet())
            val WILDCARD = FirstSet(wildcard = true, chars = emptySet())
            fun of(vararg cs: Char) = FirstSet(wildcard = false, chars = cs.toSet())
            fun of(cs: Set<Char>) = FirstSet(wildcard = false, chars = cs)
        }
    }
    // endregion

    // region Danger analysis
    private fun danger(alt: Alt): String? {
        for (branch in alt.branches) {
            for (piece in branch.pieces) {
                val atom = piece.atom
                if (atom is Group) {
                    // Only a group under an unbounded quantifier can have one of the shapes.
                    if (piece.quant.unbounded) {
                        if (containsUnbounded(atom.body)) return NESTED_QUANTIFIER
                        overlapReason(atom.body)?.let { return it }
                    }
                    // This function tests the body whatever the quantifier of the group, since a shape can be deeper,
                    // as in `x(y(a+)+z)?`.
                    danger(atom.body)?.let { return it }
                }
            }
        }
        return null
    }

    private fun containsUnbounded(alt: Alt): Boolean =
        alt.branches.any { branch ->
            branch.pieces.any { piece ->
                piece.quant.unbounded || (piece.atom is Group && containsUnbounded(piece.atom.body))
            }
        }

    /**
     * The reason the lint rejects [body], the body of a group under an unbounded quantifier, or null. A body that can
     * match the empty string loops on it, and two branches that can start with the same character make each repetition
     * ambiguous.
     */
    private fun overlapReason(body: Alt): String? {
        if (nullable(body)) return NULLABLE_QUANTIFIED
        val firsts = body.branches.map { firstSet(it) }
        for (i in firsts.indices) {
            for (j in i + 1 until firsts.size) {
                if (firsts[i].overlaps(firsts[j])) return OVERLAPPING_ALTERNATION
            }
        }
        return null
    }

    private fun nullable(alt: Alt): Boolean = alt.branches.any { nullable(it) }

    private fun nullable(seq: Seq): Boolean = seq.pieces.all { nullable(it) }

    private fun nullable(piece: Piece): Boolean = piece.quant.minZero || nullable(piece.atom)

    private fun nullable(atom: Atom): Boolean = when (atom) {
        is Group -> atom.zeroWidth || nullable(atom.body)
        is Unit -> !atom.consuming
    }

    private fun firstSet(alt: Alt): FirstSet =
        alt.branches.fold(FirstSet.EMPTY) { acc, seq -> union(acc, firstSet(seq)) }

    private fun firstSet(seq: Seq): FirstSet {
        var acc = FirstSet.EMPTY
        for (piece in seq.pieces) {
            acc = union(acc, firstSet(piece.atom))
            if (!nullable(piece)) break
        }
        return acc
    }

    private fun firstSet(atom: Atom): FirstSet = when (atom) {
        is Group -> if (atom.zeroWidth) FirstSet.EMPTY else firstSet(atom.body)
        is Unit -> atom.first
    }

    private fun union(a: FirstSet, b: FirstSet): FirstSet = when {
        a.wildcard || b.wildcard -> FirstSet.WILDCARD
        else -> FirstSet.of(a.chars + b.chars)
    }
    // endregion

    // region Best-effort regex parser
    /** The failure of [Parser] at a group deeper than [MAX_GROUP_DEPTH], which [problem] reports as [TOO_DEEP]. */
    private class TooDeep : RuntimeException()

    /**
     * The parser of [src] into the AST, which throws only [TooDeep]. It reads [src] as the class doc says, and ignores
     * any input left after the top alternation.
     */
    private class Parser(private val src: String) {
        private var pos = 0
        private var depth = 0

        fun parse(): Alt = parseAlt()

        private fun parseAlt(): Alt {
            val branches = ArrayList<Seq>()
            branches += parseSeq()
            while (pos < src.length && src[pos] == '|') {
                pos++
                branches += parseSeq()
            }
            return Alt(branches)
        }

        private fun parseSeq(): Seq {
            val pieces = ArrayList<Piece>()
            while (pos < src.length && src[pos] != '|' && src[pos] != ')') {
                pieces += parsePiece()
            }
            return Seq(pieces)
        }

        private fun parsePiece(): Piece {
            val atom = parseAtom()
            val quant = parseQuant()
            return Piece(atom, quant)
        }

        private fun parseAtom(): Atom = when (val c = src[pos]) {
            '(' -> parseGroup()
            '[' -> Unit(parseClass(), consuming = true)
            '\\' -> parseEscape()
            '.' -> { pos++; Unit(FirstSet.WILDCARD, consuming = true) }
            '^', '$' -> { pos++; Unit(FirstSet.EMPTY, consuming = false) }
            else -> { pos++; Unit(FirstSet.of(c), consuming = true) }
        }

        /** The group `(…)` at the position. */
        private fun parseGroup(): Group {
            if (++depth > MAX_GROUP_DEPTH) throw TooDeep()
            pos++
            var zeroWidth = false
            if (pos < src.length && src[pos] == '?') {
                when (val n = if (pos + 1 < src.length) src[pos + 1] else ' ') {
                    '=', '!' -> { zeroWidth = true; pos += 2 }
                    '<' -> {
                        val after = if (pos + 2 < src.length) src[pos + 2] else ' '
                        if (after == '=' || after == '!') { zeroWidth = true; pos += 3 } // a lookbehind
                        else { pos += 1; skipUntilGroupBodyStart() } // a named group, `(?<name>…)`
                    }
                    ':' -> pos += 2
                    // TODO: Model an inline flag such as `(?i)` in the first sets, or reject a pattern that has one.
                    // Today the parser skips it, so `(?i)(a|A)+` passes.
                    else -> { pos += 1; if (n != ' ') skipUntilGroupBodyStart() } // inline flags, or `(?P<name>…)`
                }
            }
            val body = parseAlt()
            if (pos < src.length && src[pos] == ')') pos++
            depth--
            return Group(body, zeroWidth)
        }

        /** Skips the prologue of a group, its flags or the name in `(?<name>` or `(?P<name>`. */
        private fun skipUntilGroupBodyStart() {
            while (pos < src.length) {
                when (src[pos]) {
                    '>' -> { pos++; return }              // the end of the name of a group
                    ':' -> { pos++; return }              // the start of the body after inline flags
                    ')' -> return                         // a group of flags only, such as `(?i)`
                    else -> pos++
                }
            }
        }

        /** The escape `\…` at the position. */
        private fun parseEscape(): Atom {
            pos++
            if (pos >= src.length) return Unit(FirstSet.EMPTY, consuming = false)
            val e = src[pos]; pos++
            return when (e) {
                'd' -> Unit(FirstSet.of(DIGITS), consuming = true)
                'w' -> Unit(FirstSet.of(WORD), consuming = true)
                's' -> Unit(FirstSet.of(SPACE), consuming = true)
                'D', 'W', 'S' -> Unit(FirstSet.WILDCARD, consuming = true)
                'b', 'B', 'A', 'Z', 'z', 'G' -> Unit(FirstSet.EMPTY, consuming = false)
                // TODO: Give an escape that the parser does not model, such as `\p{L}`, `\x61` or `\n`, the characters
                // it matches, or any character. Today it reads as its letter, so `(\p{L}|a)+` and `(\x61|a)+` pass, and
                // `(\p{L}|a)+` is exponential on V8.
                else -> Unit(FirstSet.of(e), consuming = true)
            }
        }

        /** The first set of the class `[…]` at the position. */
        private fun parseClass(): FirstSet {
            pos++
            var negated = false
            if (pos < src.length && src[pos] == '^') { negated = true; pos++ }
            val chars = HashSet<Char>()
            // A `]` right after `[` or `[^` is a member, not the end of the class.
            if (pos < src.length && src[pos] == ']') { chars += ']'; pos++ }
            var pendingRangeStart: Char? = null
            while (pos < src.length && src[pos] != ']') {
                val c = src[pos]
                if (c == '\\' && pos + 1 < src.length) {
                    val e = src[pos + 1]; pos += 2
                    when (e) {
                        'd' -> chars += DIGITS
                        'w' -> chars += WORD
                        's' -> chars += SPACE
                        'D', 'W', 'S' -> return consumeToClassEndThen(FirstSet.WILDCARD)
                        // TODO: Add the characters of an escape that the parser does not model, or give any
                        // character. Today it adds its letter.
                        else -> chars += e
                    }
                    pendingRangeStart = null
                    continue
                }
                if (c == '-' && pendingRangeStart != null && pos + 1 < src.length && src[pos + 1] != ']') {
                    val lo = pendingRangeStart
                    val hi = src[pos + 1]
                    pos += 2
                    if (hi >= lo && hi - lo <= RANGE_CAP) {
                        for (r in lo..hi) chars += r
                    } else {
                        return consumeToClassEndThen(FirstSet.WILDCARD)
                    }
                    pendingRangeStart = null
                    continue
                }
                chars += c
                pendingRangeStart = c
                pos++
            }
            if (pos < src.length && src[pos] == ']') pos++
            return if (negated) FirstSet.WILDCARD else FirstSet.of(chars)
        }

        private fun consumeToClassEndThen(result: FirstSet): FirstSet {
            while (pos < src.length && src[pos] != ']') {
                if (src[pos] == '\\' && pos + 1 < src.length) pos += 2 else pos++
            }
            if (pos < src.length && src[pos] == ']') pos++
            return result
        }

        private fun parseQuant(): Quant {
            if (pos >= src.length) return NONE
            val q = when (src[pos]) {
                '*' -> { pos++; Quant(unbounded = true, minZero = true) }
                '+' -> { pos++; Quant(unbounded = true, minZero = false) }
                '?' -> { pos++; Quant(unbounded = false, minZero = true) }
                '{' -> parseBraceQuant() ?: return NONE
                else -> return NONE
            }
            // A lazy `?` or a possessive `+` after a quantifier changes nothing that the checks read.
            if (pos < src.length && (src[pos] == '?' || src[pos] == '+')) pos++
            return q
        }

        /**
         * The quantifier `{n}`, `{n,}` or `{n,m}` at the position, or null, with the position unchanged, when the brace
         * is not one of them. The `{` is then a literal.
         */
        private fun parseBraceQuant(): Quant? {
            val start = pos
            pos++
            val min = readInt()
            if (min == null) { pos = start; return null }
            var unbounded = false
            if (pos < src.length && src[pos] == ',') {
                pos++
                if (readInt() == null) unbounded = true
            }
            if (pos < src.length && src[pos] == '}') {
                pos++
                return Quant(unbounded = unbounded, minZero = min == 0)
            }
            pos = start
            return null
        }

        private fun readInt(): Int? {
            val begin = pos
            while (pos < src.length && src[pos].isDigit()) pos++
            if (pos == begin) return null
            // Only whether the count is 0 matters. The parse reads `MAX_PARSED_COUNT_DIGITS` digits at most, so that a
            // long count does not overflow an `Int`.
            return src.substring(begin, minOf(pos, begin + MAX_PARSED_COUNT_DIGITS)).toInt()
        }

        private companion object {
            val NONE = Quant(unbounded = false, minZero = false)
        }
    }

    /** The largest range of a class whose characters [Parser] lists. A larger range gives any character. */
    private const val RANGE_CAP = 256
    private const val MAX_PARSED_COUNT_DIGITS = 9
    private val DIGITS: Set<Char> = ('0'..'9').toSet()
    private val WORD: Set<Char> = (('a'..'z') + ('A'..'Z') + ('0'..'9') + '_').toSet()
    // The characters of Java's `\s`, `[ \t\n\x0B\f\r]`.
    private val SPACE: Set<Char> = setOf(' ', '\t', '\n', '\u000B', '\u000C', '\r')
    // endregion
}
