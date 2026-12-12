package xdl.lsp.client

/**
 * The JSON writer of the client, for the `validate` diagnostics array, and the only probe of an export
 * payload, [formatOf].
 *
 * Deliberate: it is not `:xdl-json`, the codec of the repository. The client depends on no module of this
 * repository (see `lsp/xdl-lsp-client/build.gradle.kts`). Its output contract is one object per line
 * ([obj]), so that `grep` can search a diagnostics array. The writer stays this small; a value model, a
 * reader or nested containers belong in `:xdl-json`.
 *
 * Deliberate: [formatOf] is a prefix scan over the first key of an object; it builds no value,
 * descends into nothing and decodes no string. The payload it reads may come from a server of another
 * version, so its shape is not yet trusted. A parser must not run over it before the gate, and
 * whatever reads the content of a payload belongs after the gate.
 */
object Json {

    /**
     * The version of the export payload shape this client reads, a mirror of
     * `ExplainCommands.EXPORT_FORMAT` in `:xdl-lsp`, the authority. It is a mirrored value and not a
     * shared symbol; see `lsp/xdl-lsp-client/build.gradle.kts`. `EXECUTE_COMMANDS` in `Main.kt` mirrors
     * the server's command names the same way. At test time, a test runs this client against the real
     * server, and fails when one value changes without the other.
     */
    const val EXPORT_FORMAT = 3

    /** [s] as a JSON string literal, with the escapes of RFC 8259 §7. */
    fun string(s: String): String {
        val sb = StringBuilder(s.length + 2)
        sb.append('"')
        for (c in s) {
            when (c) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                else -> if (c < ' ') sb.append("\\u%04x".format(c.code)) else sb.append(c)
            }
        }
        sb.append('"')
        return sb.toString()
    }

    fun array(objects: List<String>): String =
        if (objects.isEmpty()) "[]"
        else objects.joinToString(",\n  ", prefix = "[\n  ", postfix = "\n]")

    fun obj(vararg fields: Pair<String, String?>): String =
        fields.filter { it.second != null }
            .joinToString(", ", prefix = "{", postfix = "}") { "${string(it.first)}: ${it.second}" }

    /**
     * The N of the `"format": N` the export payload [json] leads with, or null when it has none. A
     * marker that is absent, not the first key, or not opening with a digit reads as null. Reads the
     * digits as the marker, and nothing after them. Skips whitespace before and inside the prefix, since
     * the server renders a payload over several lines.
     *
     * Deliberate: only a marker that is the first key counts. A gate that took a marker from anywhere
     * else could let a payload of another format through.
     */
    fun formatOf(json: String): Int? {
        var i = skipWhitespace(json, 0)
        if (i >= json.length || json[i] != '{') return null
        i = skipWhitespace(json, i + 1)
        if (!json.startsWith(FORMAT_KEY, i)) return null
        i = skipWhitespace(json, i + FORMAT_KEY.length)
        if (i >= json.length || json[i] != ':') return null
        i = skipWhitespace(json, i + 1)
        val start = i
        // Deliberate: ASCII digits only, since JSON has no other numeral. `Char.isDigit` and `toInt`
        // would accept Unicode digits, a marker no writer produces.
        while (i < json.length && json[i] in '0'..'9') i++
        return if (i > start) json.substring(start, i).toIntOrNull() else null
    }

    private const val FORMAT_KEY = "\"format\""

    private fun skipWhitespace(json: String, from: Int): Int {
        var i = from
        while (i < json.length && json[i].isWhitespace()) i++
        return i
    }
}
