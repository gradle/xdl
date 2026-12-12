package xdl.text

/**
 * The float-literal spelling of [value]: decimal digits with at least one fractional digit, such as `2.0`,
 * `0.0001` or `10000000.5`. It is never a bare integer and never an exponent. That is the grammar
 * [LiteralScanners.scanNumber] reads a float with, so the result re-parses to [value]. A float literal in output
 * to the author, such as a dump or a message, has this spelling. `Double.toString` has neither property. The JVM
 * writes an exponent at a magnitude of 1e7 or more, or below 1e-3. JS drops the fraction of an integral value
 * (`2.0` is `2`).
 *
 * The two platforms give the same string when both give the shortest digits, since only the form of the
 * digits changes. Takes `toString` for its shortest round-trip digits, then expands the exponent, places the point
 * and restores the fractional digit. JS gives the shortest digits. Java 17's `Double.toString` gives more digits
 * than the shortest for some values (JDK-4511638, fixed in Java 19). The 63 distinct float literals of the
 * `.xdl`, `.xdls` and `.yaml` files tracked in the repository render the same under Java 17.0.20.1 and 25.0.5.
 *
 * Returns `NaN` and the infinities as the platform spells them, and `-0.0` keeps its sign on JS too, whose
 * `toString` drops it. No source literal spells `NaN` or `-0.0`, the grammar having no sign and no
 * exponent. A float literal whose digits overflow a `Double` evaluates to an infinity.
 */
fun renderDouble(value: Double): String {
    if (value.isNaN() || value.isInfinite()) return value.toString()
    if (value == 0.0) return if (1.0 / value < 0) "-0.0" else "0.0"
    val raw = value.toString()
    val negative = raw.startsWith('-')
    val s = if (negative) raw.substring(1) else raw
    val eIdx = s.indexOfFirst { it == 'e' || it == 'E' }
    val mantissa = if (eIdx >= 0) s.substring(0, eIdx) else s
    val exponent = if (eIdx >= 0) s.substring(eIdx + 1).removePrefix("+").toInt() else 0
    val dot = mantissa.indexOf('.')
    val allDigits = if (dot >= 0) mantissa.substring(0, dot) + mantissa.substring(dot + 1) else mantissa
    // A trailing zero carries nothing, whether it is an integer zero or the platform's fractional filler, since
    // `point` holds the position of the point. This line drops them all, and the placement below restores the
    // integer ones.
    val digits = allDigits.trimEnd('0').ifEmpty { "0" }
    val point = (if (dot >= 0) dot else mantissa.length) + exponent
    val body = when {
        point <= 0 -> "0." + "0".repeat(-point) + digits
        point >= digits.length -> digits + "0".repeat(point - digits.length) + ".0"
        else -> digits.substring(0, point) + "." + digits.substring(point)
    }
    return if (negative) "-$body" else body
}
