package xdl.eval

/**
 * The text of [value] in the configuration language, as the value of a property, or null when no one-line expression
 * writes it. It is the text that sets the value explicitly in a configuration, such as
 * [PoisonContributor.valueLiteral].
 *
 * It writes a map as `["k": "v"]`, and the empty map as `[:]` (`README.md`, "Map Types"). The dump of
 * [CompositionRendering] writes braces, which do not parse as a map. [renderPrimitiveLiteral] writes a primitive, and
 * its text of a `Symbol` is the `:name` of the language.
 *
 * A child with no text makes the whole result null, since the value then has no one-line expression. A record, a
 * poison and a composed value have no one-line text. A record is written in a configuration as a body of properties,
 * and a poison or a composition is never written in one.
 */
fun configSourceLiteral(value: EffectiveValue): String? = when (value) {
    is EffectivePrimitive -> renderPrimitiveLiteral(value.value)
    is EffectiveList -> {
        val parts = ArrayList<String>(value.elements.size)
        var ok = true
        for (e in value.elements) {
            val rendered = configSourceLiteral(e)
            if (rendered == null) { ok = false; break }
            parts += rendered
        }
        if (ok) "[" + parts.joinToString(", ") + "]" else null
    }
    is EffectiveMap -> {
        if (value.entries.isEmpty()) {
            "[:]"
        } else {
            val parts = ArrayList<String>(value.entries.size)
            var ok = true
            for (entry in value.entries) {
                val k = configSourceLiteral(entry.key)
                val v = if (k != null) configSourceLiteral(entry.value) else null
                if (k == null || v == null) { ok = false; break }
                parts += "$k: $v"
            }
            if (ok) "[" + parts.joinToString(", ") + "]" else null
        }
    }
    is EffectiveRecord, is EffectivePoison, is EffectiveDefaultsEntry, is EffectiveContainerContribution,
    is EffectiveComposedList, is EffectiveComposedMap -> null
}

/**
 * The text of the elements of the composed list [value], as the payload of a `reset [ … ]`, or null when an element has
 * no text. A configuration in which it is written owns a value whose cell is in conflict. The overload for an
 * [EffectiveValue] gives null for a composed list, which is never written in a configuration. No element of a composed
 * list is poisoned, since a conflict of a list poisons the whole cell (`docs/specs/composable-defaults-spec.md` §5.4).
 *
 * Deliberate: it is in this file, and not beside the fix that writes it. It writes an effective value as configuration
 * text, as the overload for an [EffectiveValue] does, and reuses its cases.
 */
fun configSourceLiteral(value: EffectiveComposedList): String? {
    val parts = ArrayList<String>(value.elements.size)
    for (element in value.elements) parts += configSourceLiteral(element.value) ?: return null
    return "[" + parts.joinToString(", ") + "]"
}

/**
 * The entries of the composed map [value], as the overload for a composed list writes its elements. An entry can be
 * poisoned (`docs/specs/composable-defaults-spec.md` §6.4), and the result leaves out a [PoisonedMapEntry]. Any
 * other entry with no text makes the result null.
 */
fun configSourceLiteral(value: EffectiveComposedMap): String? {
    val parts = ArrayList<String>(value.entries.size)
    for (entry in value.entries) {
        if (entry is PoisonedMapEntry) continue
        val clean = entry as? CleanMapEntry ?: return null
        val k = configSourceLiteral(clean.key) ?: return null
        val v = configSourceLiteral(clean.value) ?: return null
        parts += "$k: $v"
    }
    return if (parts.isEmpty()) "[:]" else "[" + parts.joinToString(", ") + "]"
}
