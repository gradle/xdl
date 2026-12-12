package xdl.json

import xdl.annotations.StableContract

/**
 * The JSON codec of the repository: a value, its reader [parse] and its writer [render]. The modules that
 * depend on this one write and read their JSON files with it, and write their JSON exports and results.
 *
 * Deliberate: the module has no production dependency but a compile-only annotation; see `libs/json/build.gradle.kts`.
 *
 * **Byte determinism**
 *
 * The text of [render] depends only on the value:
 *
 * - [render] writes the fields of an [Obj] in the order of its entries;
 * - [render] indents each nesting level by [INDENT];
 * - [render] writes an empty container inline;
 * - [render] escapes a string as little as RFC 8259 §7 requires:
 *   - `"` and `\` by their short escapes;
 *   - `\n`, `\r` and `\t` by theirs, the other control characters (U+0000 to U+001F) as `\u00xx`, lowercase hex;
 *   - every other character raw, U+007F and non-ASCII included.
 *
 * The text is stable. A consumer may address a file by a hash of its bytes, and a change to the text would change
 * every stored address. The JVM and Kotlin/JS write the same text, except for one spelling that depends on the
 * platform. [render] writes a [Real] that is not whole-valued with `Double.toString`.
 * The JVM and Kotlin/JS differ wherever either uses exponent notation.
 *
 * **Two number types**
 *
 * [Num] holds a `Long` and [Real] a `Double`. [parse] classifies a literal and does not coerce it. An
 * integral literal, one with no `.` and no exponent, is a [Num] when it fits a `Long`. Any other literal is
 * a [Real]: fractional, with an exponent, or outside `Long`'s range. The accessors are strict in the same
 * way. [longOrNull] and [intOrNull] read a [Num] only, so they read a fractional literal as absent and do not
 * truncate it. [doubleOrNull] reads both. An accessor reads a value of another kind as null, except [arrayItems],
 * which reads it as an empty list. [render] writes a whole-valued [Real] within
 * `Long`'s range as an integer, `1` and not `1.0`, which parses back as a [Num].
 */
@StableContract
sealed interface Json {

    /**
     * An object, with its entries in the order of the document or of the producer.
     *
     * Deliberate: the entries are a `List` and not a `Map`. [render] writes them in this order; see [Json].
     * [parse] keeps a duplicate key, so that a parsed value holds what the document holds. RFC 8259 §4 calls
     * the reading of a duplicate key unpredictable; [get] takes the first entry, and no writer here produces
     * one.
     */
    data class Obj(val entries: List<Pair<String, Json>>) : Json {
        /**
         * The value of the first entry with [key], or null. The lookup is a linear scan, since the objects that the
         * modules of this repository read have few fields.
         */
        operator fun get(key: String): Json? = entries.firstOrNull { it.first == key }?.second
    }

    /** An array, with its items in the order of the document or of the producer. */
    data class Arr(val items: List<Json>) : Json

    /** A string, with its escapes decoded. */
    data class Str(val value: String) : Json

    /** An integral number; see [Json] for when [parse] constructs one. */
    data class Num(val value: Long) : Json

    /**
     * A number held as a `Double`; see [Json] for when [parse] constructs one. It is finite, since JSON has
     * no literal for `NaN` or an infinity and [render] would have no spelling for one. Before this check runs, the
     * parser rejects a literal that overflows; see [JsonParser.parseNumber].
     *
     * @throws IllegalArgumentException when [value] is not finite.
     */
    data class Real(val value: Double) : Json {
        init { require(value.isFinite()) { "JSON has no literal for a non-finite number: $value" } }
    }

    data class Bool(val value: Boolean) : Json

    data object Null : Json

    /** This value as JSON text; see [Json] for what is fixed in it. */
    fun render(): String = buildString { renderInto(this, "") }

    fun stringOrNull(): String? = (this as? Str)?.value

    fun boolOrNull(): Boolean? = (this as? Bool)?.value

    /** See [Json] for the strictness of the accessors. */
    fun longOrNull(): Long? = (this as? Num)?.value

    /** [longOrNull] as an `Int`, or null; `toInt` cuts a [Num] outside `Int`'s range to its low 32 bits. */
    fun intOrNull(): Int? = longOrNull()?.toInt()

    fun doubleOrNull(): Double? = when (this) {
        is Num -> value.toDouble()
        is Real -> value
        else -> null
    }

    fun objOrNull(): Obj? = this as? Obj

    fun arrayItems(): List<Json> = (this as? Arr)?.items ?: emptyList()

    companion object {
        /**
         * The value of the JSON text [text].
         *
         * Deliberate: the grammar is RFC 8259's with no extension, though its §9 lets a parser accept one.
         * [render] writes no leading zero, no number with a digit missing, no raw control character in a
         * string, and no whitespace but `\n` and space. Accepting such a form would give a value to text
         * that no writer here wrote.
         *
         * Malformed input fails with [JsonParseException] and no other exception; see the `\u` check in
         * [JsonParser.parseString] and [MAX_DEPTH]. The message names an offset; see [JsonParseException]. A
         * consumer skips a document that does not parse, and a file on disk can be truncated or corrupt
         * whoever wrote it.
         *
         * @throws JsonParseException when [text] is not a JSON text, is nested deeper than [MAX_DEPTH]
         * levels, or holds a number that overflows a `Double`.
         */
        fun parse(text: String): Json = JsonParser(text).parseDocument()
    }
}

/**
 * The failure of [Json.parse]. The message names the offset in the text at which the parser found the failure. A
 * consumer that reports the failure has no other location to give.
 */
class JsonParseException(message: String) : RuntimeException(message)

/** The indentation of one nesting level in [Json.render]; see [Json]. */
private const val INDENT = "  "

private fun Json.renderInto(sb: StringBuilder, indent: String) {
    when (this) {
        is Json.Str -> sb.append('"').append(escape(value)).append('"')
        is Json.Num -> sb.append(value)
        is Json.Real -> sb.append(formatReal(value))
        is Json.Bool -> sb.append(value)
        Json.Null -> sb.append("null")
        is Json.Arr -> if (items.isEmpty()) {
            sb.append("[]")
        } else {
            sb.append("[\n")
            items.forEachIndexed { i, item ->
                sb.append(indent).append(INDENT)
                item.renderInto(sb, indent + INDENT)
                sb.append(if (i < items.lastIndex) ",\n" else "\n")
            }
            sb.append(indent).append(']')
        }
        is Json.Obj -> if (entries.isEmpty()) {
            sb.append("{}")
        } else {
            sb.append("{\n")
            entries.forEachIndexed { i, (key, value) ->
                sb.append(indent).append(INDENT).append('"').append(escape(key)).append("\": ")
                value.renderInto(sb, indent + INDENT)
                sb.append(if (i < entries.lastIndex) ",\n" else "\n")
            }
            sb.append(indent).append('}')
        }
    }
}

/**
 * The text of a [Json.Real], in the two spellings [Json] states.
 *
 * Deliberate: it tests whether a value is whole on raw bits and not with `==`. `-0.0.toLong()` is `0` and
 * `0.0 == -0.0`, so a value test would write `-0.0` as `0` and lose its sign in the round-trip.
 *
 * TODO: Write a whole-valued value outside `Long`'s range with `Double.toString`. Today, at 2^63, `toLong()`
 * saturates to `Long.MAX_VALUE`, whose `toDouble()` rounds up to 2^63. This function then writes
 * `9223372036854775807`, an integer one below the value, which parses back as a [Json.Num].
 */
private fun formatReal(value: Double): String {
    val long = value.toLong()
    return if (long.toDouble().toRawBits() == value.toRawBits()) long.toString() else value.toString()
}

/** The characters of [s] as the body of a JSON string, with the escapes [Json] states. */
private fun escape(s: String): String = buildString {
    for (c in s) when (c) {
        '\\' -> append("\\\\")
        '"' -> append("\\\"")
        '\n' -> append("\\n")
        '\r' -> append("\\r")
        '\t' -> append("\\t")
        else -> if (c.isControl()) append("\\u").append(c.code.toString(16).padStart(4, '0')) else append(c)
    }
}

/**
 * Whether this character is a control character in the sense of RFC 8259 §7, U+0000 to U+001F. Those are
 * the characters a string must escape besides `"` and `\`. The writer and the reader of this codec both use
 * this test.
 *
 * Deliberate: not `Char.isISOControl()`, which also counts U+007F and U+0080 to U+009F. Those are raw in this
 * codec, on both sides.
 */
private fun Char.isControl(): Boolean = this < ' '

/**
 * The nesting depth [JsonParser.enterContainer] accepts. RFC 8259 §9 permits a limit on nesting depth.
 *
 * Deliberate: the parser rejects a deeper document with a [JsonParseException] and not with a
 * `StackOverflowError`. The failure contract is at [Json.parse]. A value that [Json.render] writes parses back
 * only when it is nested at most this deep.
 */
private const val MAX_DEPTH = 512

private fun Char.isHexDigit(): Boolean = this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'

/**
 * The reader behind [Json.parse], one instance per document. It recurses through [parseValue] once per
 * nesting level, which [enterContainer] bounds. The grammar is RFC 8259's; the comments of [parseNumber],
 * [parseString] and [skipWs] say where it is stricter than the conversions of the platform.
 */
private class JsonParser(private val s: String) {
    private var i = 0

    /**
     * The number of containers open at the current position. [enterContainer] increments it, and
     * [parseObject] and [parseArray] decrement it in a `finally`, so an early return keeps it exact. A
     * failed parse abandons the instance, so nothing resets the count.
     */
    private var depth = 0

    fun parseDocument(): Json {
        skipWs()
        val value = parseValue()
        skipWs()
        if (i != s.length) fail("trailing content")
        return value
    }

    private fun parseValue(): Json {
        skipWs()
        if (i >= s.length) fail("unexpected end of input")
        return when (val c = s[i]) {
            '{' -> parseObject()
            '[' -> parseArray()
            '"' -> Json.Str(parseString())
            't', 'f' -> parseBool()
            'n' -> parseNull()
            else -> if (c == '-' || c in '0'..'9') parseNumber() else fail("unexpected character ${describe(c)}")
        }
    }

    private fun parseObject(): Json.Obj {
        enterContainer()
        try {
            expect('{')
            val entries = mutableListOf<Pair<String, Json>>()
            skipWs()
            if (peek() == '}') { i++; return Json.Obj(entries) }
            while (true) {
                skipWs()
                if (peek() != '"') fail("expected object key")
                val key = parseString()
                skipWs()
                expect(':')
                entries += key to parseValue()
                skipWs()
                when (peek()) {
                    ',' -> i++
                    '}' -> { i++; return Json.Obj(entries) }
                    else -> fail("expected ',' or '}' in object")
                }
            }
        } finally {
            depth--
        }
    }

    private fun parseArray(): Json.Arr {
        enterContainer()
        try {
            expect('[')
            val items = ArrayList<Json>()
            skipWs()
            if (peek() == ']') { i++; return Json.Arr(items) }
            while (true) {
                items += parseValue()
                skipWs()
                when (peek()) {
                    ',' -> i++
                    ']' -> { i++; return Json.Arr(items) }
                    else -> fail("expected ',' or ']' in array")
                }
            }
        } finally {
            depth--
        }
    }

    /** Counts the container that opens at the current position. The decrement is in the callers; see [depth]. */
    private fun enterContainer() {
        depth++
        if (depth > MAX_DEPTH) fail("nesting depth exceeds $MAX_DEPTH")
    }

    private fun parseString(): String {
        expect('"')
        val sb = StringBuilder()
        while (true) {
            if (i >= s.length) fail("unterminated string")
            when (val c = s[i++]) {
                '"' -> return sb.toString()
                '\\' -> {
                    if (i >= s.length) fail("unterminated escape")
                    when (val e = s[i++]) {
                        '"' -> sb.append('"')
                        '\\' -> sb.append('\\')
                        '/' -> sb.append('/')
                        'b' -> sb.append('\b')
                        'f' -> sb.append('\u000C')
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        'u' -> {
                            if (i + 4 > s.length) fail("truncated \\u escape")
                            val hex = s.substring(i, i + 4)
                            // Deliberate: `toInt(16)` accepts a leading sign, so `"+123"` would be 0x123; a
                            // `\u` escape is four hex digits.
                            if (!hex.all { it.isHexDigit() }) fail("invalid \\u escape '\\u$hex'")
                            sb.append(hex.toInt(16).toChar())
                            i += 4
                        }
                        else -> fail("invalid escape '\\$e'")
                    }
                }
                // A writer must escape a control character (RFC 8259 §7); see `isControl`. `escape` writes none
                // raw, so this fails only on text from another writer or a hand edit.
                else -> {
                    if (c.isControl()) fail("unescaped control character ${codepoint(c)} in string", at = i - 1)
                    sb.append(c)
                }
            }
        }
    }

    /**
     * The number at the current position, by the grammar of RFC 8259 §6, with the classification [Json]
     * describes.
     *
     * Deliberate: it checks the grammar while it scans, not with `toDouble` on a run of number characters.
     * `toDouble` accepts `01`, `1.`, `1.e5` and `-.5`. A failure after the run could name only the token, where
     * a caller reports the offset of the character that broke the rule. A malformed literal therefore ends
     * where the grammar ends, and the caller reports what follows; for example, `1.2.3` is `1.2` with
     * trailing content.
     *
     * Deliberate: the finiteness check is here and not in the `require` of [Json.Real], so that the
     * failure carries an offset. `toDouble` yields no `NaN` from a literal of this grammar, so an overflow to
     * an infinity is the only non-finite case.
     */
    private fun parseNumber(): Json {
        val start = i
        if (peek() == '-') i++
        // `parseValue` enters here at a `-` or a digit, so only a `-` can have no digit after it, and the
        // message names the sign.
        if (i >= s.length || s[i] !in '0'..'9') fail("expected a digit after '-'")
        // No digit may follow a leading `0` (RFC 8259 §6), so `01` is a leading zero and not `1`.
        if (s[i] == '0') i++ else while (i < s.length && s[i] in '0'..'9') i++
        if (i < s.length && s[i] in '0'..'9') fail("leading zero in number", at = i - 1)
        var integral = true
        if (i < s.length && s[i] == '.') {
            i++
            if (i >= s.length || s[i] !in '0'..'9') fail("expected a digit after '.' in number")
            while (i < s.length && s[i] in '0'..'9') i++
            integral = false
        }
        if (i < s.length && (s[i] == 'e' || s[i] == 'E')) {
            i++
            if (i < s.length && (s[i] == '+' || s[i] == '-')) i++
            if (i >= s.length || s[i] !in '0'..'9') fail("expected a digit in the exponent of a number")
            while (i < s.length && s[i] in '0'..'9') i++
            integral = false
        }
        val token = s.substring(start, i)
        if (integral) token.toLongOrNull()?.let { return Json.Num(it) }
        // `toDoubleOrNull` accepts every literal of the grammar above; the null branch keeps a conversion
        // failure a `JsonParseException`.
        val value = token.toDoubleOrNull() ?: fail("invalid number '$token'")
        if (!value.isFinite()) fail("number '$token' overflows to $value; JSON has no non-finite literal")
        return Json.Real(value)
    }

    private fun parseBool(): Json.Bool = when {
        s.startsWith("true", i) -> { i += 4; Json.Bool(true) }
        s.startsWith("false", i) -> { i += 5; Json.Bool(false) }
        else -> fail("invalid literal")
    }

    private fun parseNull(): Json {
        if (!s.startsWith("null", i)) fail("invalid literal")
        i += 4
        return Json.Null
    }

    private fun peek(): Char = if (i < s.length) s[i] else fail("unexpected end of input")
    private fun expect(c: Char) { if (peek() != c) fail("expected '$c'"); i++ }

    /**
     * Skips the whitespace of RFC 8259 §2.
     *
     * Deliberate: not `Char.isWhitespace()`, which also accepts form feed, vertical tab, the separators
     * U+001C to U+001F and the Unicode spaces such as U+00A0 and U+2028. Accepting them would admit between
     * tokens the raw control characters that [parseString] rejects inside a string. [Json.render] separates
     * tokens with `\n` and space only.
     */
    private fun skipWs() { while (i < s.length && (s[i] == ' ' || s[i] == '\t' || s[i] == '\n' || s[i] == '\r')) i++ }

    /**
     * Throws a [JsonParseException] for [message] at the offset [at], the current position unless the
     * caller has moved past the character.
     */
    private fun fail(message: String, at: Int = i): Nothing =
        throw JsonParseException("JSON at offset $at: $message")
}

/** `U+000C` for a control character and `'x'` for any other, so that [JsonParser.parseValue]'s message has none raw. */
private fun describe(c: Char): String = if (c.isControl()) codepoint(c) else "'$c'"

private fun codepoint(c: Char): String = "U+" + c.code.toString(16).uppercase().padStart(4, '0')
