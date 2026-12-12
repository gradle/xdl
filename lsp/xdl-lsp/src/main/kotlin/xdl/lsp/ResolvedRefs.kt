package xdl.lsp

import org.eclipse.lsp4j.Location
import xdl.eval.EffectiveDefaultsEntry
import xdl.eval.EffectiveDefinition
import xdl.eval.EffectiveExtension
import xdl.eval.EffectiveRecord
import xdl.eval.EffectiveValue
import xdl.eval.ExtensibleScope
import xdl.eval.QName
import xdl.eval.ResolvedExtension
import xdl.eval.ResolvedRecord
import xdl.eval.ResolvedRoot
import xdl.eval.ResolvedType
import xdl.eval.children

/** What a walk of the occurrences in a configuration looks for: a declaration, or a property of its owner. */
internal sealed interface ConfigRefQuery {
    data class Decl(val qname: QName, val kind: DeclKind) : ConfigRefQuery
    data class Property(val ownerQName: QName, val name: String) : ConfigRefQuery
}

/**
 * The occurrences of a declaration or a property in configurations, read from the effective tree of each document
 * ([EffectiveDefinition]) and not from its AST. The evaluator has resolved every type there: the branches of the
 * unions, the activations, the types of the nested records and the bodies of the rules. The walk reads the type of
 * each node and the range of its name.
 *
 * A document that does not evaluate has no tree and gives nothing. A document with a partial tree gives the
 * occurrences that resolved, since a name is in the tree even where its value has an error.
 *
 * The walk finds a top-level head, the heads of typed records, the extension activations and the property names. It
 * finds them at every depth, in the bodies of `[default]` rules too. It does not find a rule head, whose components
 * [AstWalk.collectRuleHeadLocations] reads from the AST. Nor does it find the head of a preset invocation, which
 * resolves to the type of a declaration but spells the preset ([PresetSupport.headSpellsScope]). The references of the
 * preset hold that head.
 */
internal object ResolvedRefs {

    /**
     * The locations of the occurrences of [query] in [configs], read from their trees in [defs], keyed by URI. A
     * document with no tree there gives nothing.
     *
     * TODO: Report the name of a property, and not its value (`docs/specs/effective-view.md` §8.2). Today a scalar
     * leaf of a record value of a composed `[K: Record]` map can carry the range of its value as its name range
     * ([xdl.eval.EffectiveProperty.nameLoc]). The walk then reports that value as an occurrence of the property, in the
     * rule's document and in the configuration. A rename of `v` to `vv` then writes `put ["a": { v vv }]`.
     */
    fun collect(
        query: ConfigRefQuery,
        configs: List<ParsedXdl>,
        defs: Map<String, EffectiveDefinition>,
    ): List<Location> {
        val out = mutableListOf<Location>()
        for (c in configs) {
            val def = defs[c.uri] ?: continue
            walkRecord(query, def.record, c, out)
        }
        return out
    }

    private fun walkRecord(query: ConfigRefQuery, record: EffectiveRecord, doc: ParsedXdl, out: MutableList<Location>) {
        // The head of a top-level body, such as `javaLib`, or of a typed record, such as `Library`. A preset
        // invocation, such as `fast { }`, resolves to the same type under the name of the preset, so the head must
        // spell the declaration. A rename that rewrote `fast` would make the head resolve before the table of presets,
        // and drop the preset.
        if (record.hasWrittenName && query is ConfigRefQuery.Decl && declMatches(query, record.type) &&
            spellsDecl(record.nameLoc, record.nameEndLoc, record.type, doc)
        ) {
            emit(record.nameLoc, record.nameEndLoc, doc, out)
        }
        for (prop in record.properties) {
            // The walk skips a ghost and its value, whose ranges are in another document
            // (`docs/specs/effective-view.md` §8.2). `Positions.rangeFor` clamps such an offset into this document,
            // and does not fail.
            if (prop.isGhost) continue
            if (query is ConfigRefQuery.Property && prop.name == query.name &&
                scopeOwns(record.type, query.ownerQName)
            ) {
                emit(prop.nameLoc, prop.nameEndLoc, doc, out)
            }
            walkValue(query, prop.value, doc, out)
        }
        for (ext in record.activeExtensions) {
            if (ext.hasWrittenName && query is ConfigRefQuery.Decl && query.kind == DeclKind.Extension) {
                val type = ext.record.type
                // A preset that activates an extension spells the preset and not the block name, as for a record above.
                if (type is ResolvedExtension && type.qname == query.qname &&
                    spellsDecl(ext.nameLoc, ext.nameEndLoc, type, doc)
                ) {
                    emit(ext.nameLoc, ext.nameEndLoc, doc, out)
                }
            }
            walkRecord(query, ext.record, doc, out)
        }
    }

    /**
     * Adds to [out] the occurrences of [query] in [value]. A record and a rule body take walks of their own. These read
     * the owning property or the `ownerScope` of the rule, which [EffectiveValue.children] does not give. Every other
     * value descends by [EffectiveValue.children], to the values of a map and not to its keys, since a key is not an
     * occurrence.
     *
     * The container property of a rule is read through its projection (`docs/specs/composable-defaults-spec.md` §8),
     * so the walk finds an occurrence in the value of an op. A composed container gives only the elements written in
     * [doc] (`docs/specs/effective-view.md` §8.2), since an element from a rule keeps its document's offsets. The
     * walk finds that occurrence in the tree of the rule's document, where the rule is an [EffectiveDefaultsEntry].
     */
    private fun walkValue(query: ConfigRefQuery, value: EffectiveValue, doc: ParsedXdl, out: MutableList<Location>) {
        when (value) {
            is EffectiveRecord -> walkRecord(query, value, doc, out)
            is EffectiveDefaultsEntry -> walkDefaultsBody(query, value, doc, out)
            else -> value.children(descendMapKeys = false, configOriginOnly = true)
                .forEach { walkValue(query, it, doc, out) }
        }
    }

    /**
     * Adds to [out] the occurrences in the body of a `[default]` rule, whose properties the scope of the rule owns. An
     * intersection `A & B` that no scope carries has no [EffectiveDefaultsEntry.ownerScope], and its properties give
     * no occurrence, since such a rule has no effect.
     */
    private fun walkDefaultsBody(
        query: ConfigRefQuery,
        entry: EffectiveDefaultsEntry,
        doc: ParsedXdl,
        out: MutableList<Location>,
    ) {
        val owner = entry.ownerScope
        for (prop in entry.properties) {
            // A ghost is skipped as in `walkRecord`.
            if (prop.isGhost) continue
            if (query is ConfigRefQuery.Property && prop.name == query.name &&
                owner != null && ownsProperty(owner, query.ownerQName)
            ) {
                emit(prop.nameLoc, prop.nameEndLoc, doc, out)
            }
            walkValue(query, prop.value, doc, out)
        }
    }

    private fun declMatches(query: ConfigRefQuery.Decl, type: ResolvedType): Boolean = when (query.kind) {
        DeclKind.Root -> type is ResolvedRoot && type.qname == query.qname
        DeclKind.Record -> type is ResolvedRecord && type.qname == query.qname
        // An extension is an activation, which `walkRecord` reads, and a trait or an alias is the type of no record.
        else -> false
    }

    private fun spellsDecl(loc: Int, endLoc: Int, type: ResolvedType, doc: ParsedXdl): Boolean =
        type is ExtensibleScope && PresetSupport.headSpellsScope(doc.sourceMap.text, loc, endLoc, type)

    private fun scopeOwns(type: ResolvedType, ownerQName: QName): Boolean =
        type is ExtensibleScope && ownsProperty(type, ownerQName)

    private fun ownsProperty(scope: ExtensibleScope, ownerQName: QName): Boolean =
        scope.qname == ownerQName || scope.traits.any { it.qname == ownerQName }

    private fun emit(loc: Int, endLoc: Int, doc: ParsedXdl, out: MutableList<Location>) {
        out += Location(doc.uri, Positions.rangeFor(loc, endLoc, doc.sourceMap))
    }
}
