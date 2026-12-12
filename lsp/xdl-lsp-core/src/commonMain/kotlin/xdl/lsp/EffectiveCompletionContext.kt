package xdl.lsp

import xdl.eval.EffectiveDefinition
import xdl.eval.EffectiveDefaultsEntry
import xdl.eval.EffectiveExtension
import xdl.eval.EffectiveRecord
import xdl.eval.EffectiveValue
import xdl.eval.Provenance
import xdl.eval.ResolvedExtension
import xdl.eval.ResolvedRecord
import xdl.eval.ResolvedRoot
import xdl.eval.children

/**
 * The [CompletionContext] of a cursor, read from the effective tree of the last evaluation of the document. A caller
 * consults it where [CompletionContext.probe] gives [CompletionContext.NotInBody]. The tree holds the scope of each
 * record and extension, and the branch of each union that structural inference chose.
 */
object EffectiveCompletionContext {

    /**
     * The context of [cursor] in the tree of [definition]: the body of the smallest record or extension that holds it.
     * It is [CompletionContext.NotInBody] at a value position, such as in a literal or a gap of a list, and outside
     * the top-level body.
     *
     * The probe gives a context of its own at every dotted name outside a comment or a string
     * ([CompletionContext.TopLevel]). A caller then consults this function at a dotted name only in a comment or a
     * string.
     *
     * TODO: Offer no completion in a `//` or `///` comment. Today the probe gives [CompletionContext.NotInBody] there.
     * For a comment written directly in a body, this function then gives that body, whose names completion offers.
     * For example, with `// na|me` on a line of its own in the body of `app { port 1 }`, completion offers `name`.
     */
    fun from(definition: EffectiveDefinition, cursor: Int): CompletionContext {
        val top = definition.record
        if (cursor !in top.loc..<top.endLoc) return CompletionContext.NotInBody
        return scopeIn(top, cursor, top, definition.blockName)
    }

    private fun scopeIn(
        record: EffectiveRecord,
        cursor: Int,
        topLevel: EffectiveRecord,
        topBlockName: String,
    ): CompletionContext =
        descendInto(record, cursor, topLevel, topBlockName) ?: recordContext(record, topLevel, topBlockName)

    /**
     * The context of the child scope of [record] that holds [cursor], the value of a property or the body of an
     * activation. It is null when the cursor is in the body of [record].
     *
     * TODO: Skip a ghost property (`docs/specs/effective-view.md` §8.2), and an activation that only defaults made,
     * whose `nameLoc` is `-1` too. Today a record that only defaults made present spans the enclosing block (§8.1).
     * It holds a cursor anywhere in the body of [record] that no property listed before it holds, in the string of a
     * later property too. A value that a rule placed keeps the offsets of the rule's document, and can hold the cursor
     * too.
     */
    private fun descendInto(
        record: EffectiveRecord,
        cursor: Int,
        topLevel: EffectiveRecord,
        topBlockName: String,
    ): CompletionContext? {
        for (prop in record.properties) {
            if (cursor in prop.value.loc..<prop.value.endLoc) {
                return scopeInValue(prop.value, cursor, topLevel, topBlockName)
            }
        }
        for (ext in record.activeExtensions) {
            if (cursor in ext.record.loc..<ext.record.endLoc) {
                return scopeInExtension(ext, cursor, topLevel, topBlockName)
            }
        }
        return null
    }

    /**
     * The context of [cursor] in [value]. A list or a map of any kind gives the context of its child that holds the
     * cursor. It gives [CompletionContext.NotInBody] in a gap, as a primitive and a poison do. The search leaves out
     * the keys of a map, since a key is never a body (`docs/specs/map-key-types.md` §1).
     */
    private fun scopeInValue(
        value: EffectiveValue,
        cursor: Int,
        topLevel: EffectiveRecord,
        topBlockName: String,
    ): CompletionContext = when (value) {
        is EffectiveRecord -> scopeIn(value, cursor, topLevel, topBlockName)
        // The body of a rule gives the context of a body of its `EffectiveDefaultsEntry.ownerScope`.
        //
        // TODO: Offer only the properties of the trait in the body of a rule that a trait heads. Today `ownerScope`
        // is a carrier of the trait, and completion offers the properties of the carrier, which hold more.
        is EffectiveDefaultsEntry -> {
            val supplied = value.properties.map { it.name }.toSet()
            when (val owner = value.ownerScope) {
                is ResolvedRoot -> CompletionContext.TopLevelBody(owner.blockName, supplied)
                is ResolvedExtension -> CompletionContext.ExtensionBody(owner.blockName, supplied)
                is ResolvedRecord -> CompletionContext.TypedRecordValue(owner.qname.last, supplied)
                null -> CompletionContext.NotInBody
            }
        }
        // `configOriginOnly` leaves out an element that a rule contributed, whose offsets are in the rule's document
        // (`docs/specs/effective-view.md` §8.2).
        else -> value.children(descendMapKeys = false, configOriginOnly = true)
            .firstOrNull { cursor in it.loc..<it.endLoc }
            ?.let { scopeInValue(it, cursor, topLevel, topBlockName) }
            ?: CompletionContext.NotInBody
    }

    private fun scopeInExtension(
        ext: EffectiveExtension,
        cursor: Int,
        topLevel: EffectiveRecord,
        topBlockName: String,
    ): CompletionContext =
        descendInto(ext.record, cursor, topLevel, topBlockName)
            ?: CompletionContext.ExtensionBody(ext.blockName, ext.record.suppliedNames())

    private fun recordContext(
        record: EffectiveRecord,
        topLevel: EffectiveRecord,
        topBlockName: String,
    ): CompletionContext {
        val supplied = record.suppliedNames()
        if (record === topLevel) return CompletionContext.TopLevelBody(topBlockName, supplied)
        val recordType = record.type as? ResolvedRecord ?: return CompletionContext.NotInBody
        return CompletionContext.TypedRecordValue(recordType.qname.last, supplied)
    }

    /**
     * The supplied names of the record ([CompletionContext]): each property of [Provenance.Config], and each
     * activation, also one that only defaults made. A property that a default filled is not supplied, so that
     * completion offers it and the author can override the default.
     *
     * TODO: Supply a container property written in the configuration and whose value composed ([Provenance.Composed]).
     * Today it is not supplied, and `items { append [...] }` offers `items` again.
     */
    private fun EffectiveRecord.suppliedNames(): Set<String> =
        (properties.filter { it.provenance == Provenance.Config }.map { it.name } +
            activeExtensions.map { it.blockName }).toSet()
}
