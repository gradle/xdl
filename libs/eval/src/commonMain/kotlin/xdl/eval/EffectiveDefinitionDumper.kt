package xdl.eval

import xdl.annotations.StableContract
import xdl.data.ast.headText

/**
 * The text of an [EffectiveDefinition], with a line indented two spaces for each level of depth. Its form is stable.
 * Its lines are:
 *
 * - the first line is `<block name> (root <Type>)`, then the root's properties one level deeper, then its activated
 *   extensions;
 * - a property is `<name>: <Type> = <literal> (<provenance>)`, or `<name>: <Type> (<provenance>)` with the children
 *   of its value one level deeper, the provenance as [CompositionRendering.provenanceLabel] writes it;
 * - an activated extension is `<block name> (extension <Type>)`, then its properties and its activated extensions one
 *   level deeper;
 * - a list element is its literal. A compound element, and every element when the element type is a union, is
 *   `[<index>]: <Type>`, then ` = <literal>` or its children one level deeper;
 * - a map entry is `<key>: <literal>`. A compound value, and every value when the value type is a union, gives
 *   `<key>: <Type>`, then ` = <literal>` or its children one level deeper;
 * - an empty list, map or record is `(empty)`. An empty body of the root has no line below the first, and an empty
 *   composed value with `removed:` rows has only those rows.
 *
 * Only the line of a property carries a provenance, and the line of a child of a composed value its origin. It writes a
 * composed value, and the branch that a union-typed value resolved to, as `docs/specs/composable-defaults-spec.md` §8
 * shows. It writes a `[default]` list and a `[String: default]` map as [appendDefaultsRules] and
 * [appendDefaultsRuleMap] say.
 */
@StableContract
object EffectiveDefinitionDumper {
    private const val INDENT_UNIT = "  "

    fun dump(definition: EffectiveDefinition): String {
        val sb = StringBuilder()
        sb.append(definition.blockName)
            .append(" (root ")
            .append(definition.root.qname.last)
            .append(")\n")
        for (property in definition.record.properties) {
            appendProperty(sb, property, depth = 1)
        }
        for (ext in definition.record.activeExtensions) {
            appendExtension(sb, ext, depth = 1)
        }
        return sb.toString()
    }

    /**
     * The text of [property] as [dump] writes it, but with the line of the property not indented, and its children one
     * level deep.
     */
    fun dumpProperty(property: EffectiveProperty): String {
        val sb = StringBuilder()
        appendProperty(sb, property, depth = 0)
        return sb.toString()
    }

    private fun appendExtension(sb: StringBuilder, ext: EffectiveExtension, depth: Int) {
        sb.append(INDENT_UNIT.repeat(depth))
        sb.append(ext.blockName)
        sb.append(" (extension ")
        sb.append((ext.record.type as ResolvedExtension).qname.last)
        sb.append(")\n")
        appendRecordChildren(sb, ext.record, depth + 1)
    }

    private fun appendProperty(sb: StringBuilder, property: EffectiveProperty, depth: Int) {
        appendPropertyHeader(sb, property, depth)
        when (val v = property.value) {
            is EffectivePrimitive -> {
                sb.append(" = ")
                val showTypeForPrimitive = property.type is ResolvedUnion
                if (showTypeForPrimitive) sb.append(renderTypeName(v.type)).append(' ')
                sb.append(renderPrimitiveLiteral(v.value))
                appendProvenance(sb, property.provenance)
            }
            is EffectivePoison -> sb.append(' ').append(CompositionRendering.inlinePoison(v.contributors)).append('\n')
            else -> {
                if (property.type is ResolvedUnion) sb.append(" = ").append(renderTypeName(v.type))
                appendProvenance(sb, property.provenance)
                appendCompoundChildren(sb, v, depth + 1)
            }
        }
    }

    private fun appendPropertyHeader(sb: StringBuilder, property: EffectiveProperty, depth: Int) {
        sb.append(INDENT_UNIT.repeat(depth))
        sb.append(property.name)
        sb.append(": ")
        sb.append(renderTypeName(property.type))
    }

    private fun appendProvenance(sb: StringBuilder, provenance: Provenance) {
        sb.append(" (").append(CompositionRendering.provenanceLabel(provenance)).append(")\n")
    }

    private fun appendCompoundChildren(sb: StringBuilder, value: EffectiveValue, depth: Int) {
        when (value) {
            is EffectiveList ->
                if ((value.type as? ResolvedList)?.element == ResolvedDefaultRule) {
                    appendDefaultsRules(sb, value, depth)
                } else {
                    appendListChildren(sb, value, depth)
                }
            is EffectiveMap ->
                if ((value.type as? ResolvedMap)?.value == ResolvedDefaultRule) {
                    appendDefaultsRuleMap(sb, value, depth)
                } else {
                    appendMapChildren(sb, value, depth)
                }
            is EffectiveRecord -> appendRecordChildren(sb, value, depth)
            is EffectiveContainerContribution -> appendCompoundChildren(sb, value.project(), depth)
            is EffectivePrimitive -> error("primitive should be rendered inline by appendProperty")
            is EffectivePoison -> error("a poison leaf renders inline (appendProperty/appendComposedValueTail), never via appendCompoundChildren")
            is EffectiveDefaultsEntry -> error("a rule only ever appears as a [default]-list element")
            is EffectiveComposedList -> appendComposedListChildren(sb, value, depth)
            is EffectiveComposedMap -> appendComposedMapChildren(sb, value, depth)
        }
    }

    private fun appendListChildren(sb: StringBuilder, list: EffectiveList, depth: Int) {
        if (list.elements.isEmpty()) {
            sb.append(INDENT_UNIT.repeat(depth)).append("(empty)\n")
            return
        }
        val showTypeForPrimitive = CompositionRendering.showsBranchForChildren(list.type)
        list.elements.forEachIndexed { index, element ->
            sb.append(INDENT_UNIT.repeat(depth))
            if (element is EffectivePrimitive && !showTypeForPrimitive) {
                sb.append(renderPrimitiveLiteral(element.value)).append('\n')
                return@forEachIndexed
            }
            sb.append("[").append(index).append("]: ").append(renderTypeName(element.type))
            appendValueAfterPrefix(sb, element, depth)
        }
    }

    /**
     * Writes a `[default]` list (`docs/specs/defaults-as-typed-data.md` §3.2). Each rule ([EffectiveDefaultsEntry]) is
     * a line `[<index>]: <head as written> (<scope>)`, the scope as [renderScopeLabel] writes it, then the properties
     * of its body one level deeper. Its `///` doc is above it ([appendRuleDoc]).
     *
     * Deliberate: the line of a rule shows its head and the scope it resolved to. It does not show the type `default`,
     * as the line of a compound element of another list shows its type. Two heads spelled differently can resolve to
     * one scope, and the dump shows that they do.
     *
     * Deliberate: it writes nothing for an empty list, not `(empty)`. An empty rule list is the usual state of an
     * optional `[default]?` slot, unlike an empty list of values.
     */
    private fun appendDefaultsRules(sb: StringBuilder, list: EffectiveList, depth: Int) {
        list.elements.forEachIndexed { index, element ->
            val entry = element as EffectiveDefaultsEntry
            appendRuleDoc(sb, entry.doc, depth)
            sb.append(INDENT_UNIT.repeat(depth))
            sb.append("[").append(index).append("]: ")
            sb.append(entry.head.headText())
            sb.append(" (").append(renderScopeLabel(entry.scope)).append(")\n")
            for (prop in entry.properties) appendProperty(sb, prop, depth + 1)
        }
    }

    /**
     * Writes the `///` doc of a rule (`docs/specs/presets-spec.md` §13) at the depth of the rule's line. An empty line
     * of the doc is a bare `///`, as `docComment` in `:xdl-format`'s `XdlPrinter.kt` writes it.
     */
    private fun appendRuleDoc(sb: StringBuilder, doc: String?, depth: Int) {
        if (doc == null) return
        for (line in doc.split('\n')) {
            sb.append(INDENT_UNIT.repeat(depth))
            sb.append(if (line.isEmpty()) "///" else "/// $line")
            sb.append('\n')
        }
    }

    /**
     * Writes a `[String: default]` map of presets as [appendDefaultsRules] writes a list, with the key, the preset's
     * name, in place of the index (`docs/specs/presets-spec.md` §7).
     */
    private fun appendDefaultsRuleMap(sb: StringBuilder, map: EffectiveMap, depth: Int) {
        for (entry in map.entries) {
            val rule = entry.value as EffectiveDefaultsEntry
            appendRuleDoc(sb, rule.doc, depth)
            sb.append(INDENT_UNIT.repeat(depth))
            sb.append(renderPrimitiveLiteral((entry.key as EffectivePrimitive).value)).append(": ")
            sb.append(rule.head.headText())
            sb.append(" (").append(renderScopeLabel(rule.scope)).append(")\n")
            for (prop in rule.properties) appendProperty(sb, prop, depth + 1)
        }
    }

    private fun appendMapChildren(sb: StringBuilder, map: EffectiveMap, depth: Int) {
        if (map.entries.isEmpty()) {
            sb.append(INDENT_UNIT.repeat(depth)).append("(empty)\n")
            return
        }
        val showTypeForPrimitive = CompositionRendering.showsBranchForChildren(map.type)
        for (entry in map.entries) {
            val keyStr = renderPrimitiveLiteral((entry.key as EffectivePrimitive).value)
            sb.append(INDENT_UNIT.repeat(depth)).append(keyStr).append(": ")
            val v = entry.value
            if (v is EffectivePrimitive && !showTypeForPrimitive) {
                sb.append(renderPrimitiveLiteral(v.value)).append('\n')
                continue
            }
            sb.append(renderTypeName(v.type))
            appendValueAfterPrefix(sb, v, depth)
        }
    }

    /** Writes the rest of an element or an entry after its type name. */
    private fun appendValueAfterPrefix(sb: StringBuilder, value: EffectiveValue, depth: Int) {
        if (value is EffectivePrimitive) {
            sb.append(" = ").append(renderPrimitiveLiteral(value.value)).append('\n')
        } else {
            sb.append('\n')
            appendCompoundChildren(sb, value, depth + 1)
        }
    }

    private fun appendRecordChildren(sb: StringBuilder, record: EffectiveRecord, depth: Int) {
        if (record.properties.isEmpty() && record.activeExtensions.isEmpty()) {
            sb.append(INDENT_UNIT.repeat(depth)).append("(empty)\n")
            return
        }
        for (property in record.properties) {
            appendProperty(sb, property, depth)
        }
        for (ext in record.activeExtensions) {
            appendExtension(sb, ext, depth)
        }
    }

    // region Composed values
    // See `docs/specs/composable-defaults-spec.md` §8.

    /**
     * Writes the rest of the line of [value], a child of a composed value, after its `<label>: `. The [suffix] is the
     * origin of a list element, or the origin of a map entry with its `overrides` and `; also` clauses.
     */
    private fun appendComposedValueTail(
        sb: StringBuilder,
        value: EffectiveValue,
        depth: Int,
        suffix: String?,
        showType: Boolean = false,
    ) {
        sb.append(CompositionRendering.composedValueTail(value, suffix, showType)).append('\n')
        when (value) {
            is EffectiveComposedList, is EffectiveComposedMap -> appendCompoundChildren(sb, value, depth + 1)
            is EffectiveRecord -> appendRecordChildren(sb, value, depth + 1)
            // `composedValueTail` writes any other value whole, with no line of children.
            else -> {}
        }
    }

    /** Writes the `removed:` rows of a composed value (`docs/specs/composable-defaults-spec.md` §8). */
    private fun appendRemovedSidecar(sb: StringBuilder, depth: Int, items: List<Triple<String, String, String>>) {
        if (items.isEmpty()) return
        val prefix = INDENT_UNIT.repeat(depth) + "removed: "
        val pad = " ".repeat(prefix.length)
        items.forEachIndexed { index, (value, removedBy, addedBy) ->
            sb.append(if (index == 0) prefix else pad)
            sb.append(value).append(" (removed by ").append(removedBy).append("; added by ").append(addedBy).append(")\n")
        }
    }

    /**
     * Writes the `unmatched remove:` rows of a composed value, after its `removed:` rows
     * (`docs/specs/composable-defaults-spec.md` §8).
     */
    private fun appendUnmatchedRemoves(sb: StringBuilder, depth: Int, items: List<Pair<String, CompositionOrigin>>) {
        if (items.isEmpty()) return
        val prefix = INDENT_UNIT.repeat(depth) + "unmatched remove: "
        val pad = " ".repeat(prefix.length)
        items.forEachIndexed { index, (value, by) ->
            sb.append(if (index == 0) prefix else pad)
            sb.append(value).append(" (").append(CompositionRendering.originSuffix(by)).append(")\n")
        }
    }

    private fun appendComposedListChildren(sb: StringBuilder, list: EffectiveComposedList, depth: Int) {
        if (list.elements.isEmpty() && list.removed.isEmpty() && list.unmatchedRemoves.isEmpty()) {
            sb.append(INDENT_UNIT.repeat(depth)).append("(empty)\n")
            return
        }
        val showTypeForPrimitive = CompositionRendering.showsBranchForChildren(list.type)
        list.elements.forEachIndexed { index, element ->
            sb.append(INDENT_UNIT.repeat(depth)).append("[").append(index).append("]: ")
            appendComposedValueTail(
                sb, element.value, depth,
                CompositionRendering.originSuffix(element.provenance.origin), showTypeForPrimitive,
            )
        }
        appendRemovedSidecar(
            sb, depth,
            list.removed.map {
                Triple(
                    CompositionRendering.compactValue(it.value),
                    CompositionRendering.originSuffix(it.removedBy),
                    CompositionRendering.originSuffix(it.addedBy),
                )
            },
        )
        appendUnmatchedRemoves(sb, depth, list.unmatchedRemoves.map { CompositionRendering.compactValue(it.value) to it.removedBy })
    }

    private fun appendComposedMapChildren(sb: StringBuilder, map: EffectiveComposedMap, depth: Int) {
        if (map.entries.isEmpty() && map.removed.isEmpty() && map.unmatchedRemoves.isEmpty()) {
            sb.append(INDENT_UNIT.repeat(depth)).append("(empty)\n")
            return
        }
        val showTypeForPrimitive = CompositionRendering.showsBranchForChildren(map.type)
        for (entry in map.entries) {
            sb.append(INDENT_UNIT.repeat(depth)).append(CompositionRendering.mapKeyLiteral(entry.key)).append(": ")
            when (entry) {
                is CleanMapEntry ->
                    appendComposedValueTail(sb, entry.value, depth, CompositionRendering.entrySuffix(entry), showTypeForPrimitive)
                is PoisonedMapEntry -> sb.append(CompositionRendering.inlinePoison(entry.contributors)).append('\n')
            }
        }
        appendRemovedSidecar(
            sb, depth,
            map.removed.map {
                Triple(
                    CompositionRendering.mapKeyLiteral(it.key),
                    CompositionRendering.originSuffix(it.removedBy),
                    CompositionRendering.originSuffix(it.addedBy),
                )
            },
        )
        appendUnmatchedRemoves(sb, depth, map.unmatchedRemoves.map { CompositionRendering.mapKeyLiteral(it.value) to it.removedBy })
    }
    // endregion
}
