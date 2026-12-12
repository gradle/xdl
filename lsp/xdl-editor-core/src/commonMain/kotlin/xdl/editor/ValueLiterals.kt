package xdl.editor

// The one-line `.xdl` literals of effective values and of map keys that an edit writes
// (`docs/specs/visual-editor-edits.md` §7.3). A record value in a union can take a typed head there (§6.2).

import xdl.eval.CleanMapEntry
import xdl.eval.EffectiveComposedList
import xdl.eval.EffectiveComposedMap
import xdl.eval.EffectiveList
import xdl.eval.EffectiveMap
import xdl.eval.EffectivePrimitive
import xdl.eval.EffectiveRecord
import xdl.eval.EffectiveValue
import xdl.eval.ExtensibleScope
import xdl.eval.Provenance
import xdl.eval.ResolvedList
import xdl.eval.ResolvedMap
import xdl.eval.ResolvedRecord
import xdl.eval.ResolvedType
import xdl.eval.ResolvedUnion
import xdl.eval.SchemaRegistry
import xdl.eval.declaredProperties
import xdl.eval.PrimitiveValue
import xdl.eval.renderPrimitiveLiteral

/**
 * [value] as one line of `.xdl` text, in the form in which an edit writes it (`docs/specs/visual-editor-edits.md`
 * §7.3). Its grammar is that of `configSourceLiteral`, with records and composed lists and maps added. Null when a
 * part has no literal, such as a poisoned leaf or entry.
 *
 * It writes a record as `{ name value, … }`, with its active extensions, under the typed head of [typedHead] for
 * [declared]. It leaves out the schema-default leaves, since a `remove` matches records with those leaves ignored,
 * and a `reset` payload requires only the others.
 */
internal fun valueLiteral(value: EffectiveValue, declared: ResolvedType?, registry: SchemaRegistry): String? = when (value) {
    is EffectivePrimitive -> renderPrimitiveLiteral(value.value)
    is EffectiveRecord -> recordLiteral(value, declared, registry)
    is EffectiveList -> listLiteral(value.elements, (declared as? ResolvedList)?.element, registry)
    is EffectiveComposedList -> listLiteral(value.elements.map { it.value }, (declared as? ResolvedList)?.element, registry)
    is EffectiveMap -> mapLiteral(value.entries.map { it.key to it.value }, declared as? ResolvedMap, registry)
    is EffectiveComposedMap -> {
        val entries = value.entries.map { e -> (e as? CleanMapEntry ?: return null).let { it.key to it.value } }
        mapLiteral(entries, declared as? ResolvedMap, registry)
    }
    else -> null
}

private fun listLiteral(elements: List<EffectiveValue>, element: ResolvedType?, registry: SchemaRegistry): String? {
    val parts = elements.map { valueLiteral(it, element, registry) ?: return null }
    return parts.joinToString(", ", "[", "]")
}

private fun mapLiteral(entries: List<Pair<EffectiveValue, EffectiveValue>>, type: ResolvedMap?, registry: SchemaRegistry): String? {
    if (entries.isEmpty()) return "[:]"
    val parts = entries.map { (k, v) ->
        val key = valueLiteral(k, type?.key, registry) ?: return null
        "$key: ${valueLiteral(v, type?.value, registry) ?: return null}"
    }
    return parts.joinToString(", ", "[", "]")
}

private fun recordLiteral(record: EffectiveRecord, declared: ResolvedType?, registry: SchemaRegistry): String? {
    // The literal lists the leaves in declaration order, since a merged record lists them in the order of its
    // contributions.
    val order = (record.type as? ExtensibleScope)?.declaredProperties?.map { it.name }.orEmpty()
    val written = record.properties.filter { it.provenance != Provenance.SchemaDefault }
        .sortedBy { p -> order.indexOf(p.name).let { if (it < 0) Int.MAX_VALUE else it } }
    val items = written.map { p ->
        "${p.name} ${valueLiteral(p.value, p.type, registry) ?: return null}"
    } + record.activeExtensions.map { e -> "${e.blockName} ${recordLiteral(e.record, declared = null, registry) ?: return null}" }
    val keys = written.map { it.name }.toSet() +
        record.activeExtensions.map { it.blockName }
    val head = typedHead(declared, record.type as? ResolvedRecord, keys, registry)
    return head + if (items.isEmpty()) "{}" else items.joinToString(", ", "{ ", " }")
}

/**
 * The typed head `Name ` that a record value of type [record] with the keys [keys] takes in [declared], by the rule of
 * `docs/specs/visual-editor-edits.md` §6.2. It is `""` when the value takes none.
 */
internal fun typedHead(declared: ResolvedType?, record: ResolvedRecord?, keys: Set<String>, registry: SchemaRegistry): String {
    if (declared !is ResolvedUnion || record == null) return ""
    val ambiguous = declared.branches.any { it is ResolvedRecord && it !== record && registry.recordBranchAcceptsKeys(keys, it) }
    return if (ambiguous) "${record.qname.last} " else ""
}

/**
 * The text of a map key that the planner writes anew, by the rule of `docs/specs/visual-editor-edits.md` §7.3.
 * [sent] is the client's literal of the key, and [key] is the key that [sent] evaluates to.
 */
internal fun keySpelling(sent: String, key: EffectiveValue): String {
    val text = ((key as? EffectivePrimitive)?.value as? PrimitiveValue.Str)?.v ?: return sent
    return if (isBareKey(text)) text else sent
}

/**
 * Whether [text] reads as itself when written as a bare map key: an identifier of the configuration language
 * (`README.md`, "Names And Keywords") other than `true` and `false`.
 */
internal fun isBareKey(text: String): Boolean =
    text.isNotEmpty() && text != "true" && text != "false" && isKeyStart(text[0]) && text.all { isKeyStart(it) || it in '0'..'9' || it == '-' }

private fun isKeyStart(c: Char): Boolean = c in 'a'..'z' || c in 'A'..'Z' || c == '_'
