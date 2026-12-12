package xdl.lsp

import com.google.gson.JsonElement

/**
 * The readers of the arguments of a `workspace/executeCommand`, which the parsers of command arguments call, so that
 * they decode an argument alike. An argument is a gson `JsonElement` when it comes over the wire, and a
 * string or a boxed number when a client in the same process passes it. Each reader returns null for a value of
 * another shape.
 */
internal object JsonArgs {

    fun readString(v: Any?): String? = when (v) {
        is String -> v
        is JsonElement -> if (v.isJsonPrimitive && v.asJsonPrimitive.isString) v.asString else null
        else -> null
    }

    fun readInt(v: Any?): Int? = when (v) {
        is Number -> v.toInt()
        is JsonElement -> if (v.isJsonPrimitive && v.asJsonPrimitive.isNumber) v.asInt else null
        else -> null
    }

    /**
     * The field [name] of [v], or null when [v] is not an object or has no such field. A `data` payload that the
     * server wrote comes back as a `Map` from a client in the same process, and as a gson object over the wire. An
     * example is the `data` of a `TypeHierarchyItem`.
     */
    fun readObjectField(v: Any?, name: String): Any? = when (v) {
        is Map<*, *> -> v[name]
        is JsonElement -> if (v.isJsonObject) v.asJsonObject.get(name) else null
        else -> null
    }
}
