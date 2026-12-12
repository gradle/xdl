package xdl.lsp

import org.eclipse.lsp4j.Range
import xdl.text.SourceMap
import xdl.data.ast.AnonymousBlock
import xdl.data.ast.ConfigFile
import xdl.data.ast.ListValue
import xdl.data.ast.MapValue
import xdl.data.ast.NamedBlock
import xdl.data.ast.PropertyAssignment
import xdl.data.ast.QualifiedName
import xdl.data.ast.Value
import xdl.eval.SchemaRegistry
import xdl.schema.ast.TopLevelDecl

/**
 * The named element of a configuration at a cursor, or every named element of it. The walk records the owner of each
 * name as it descends ([OwnerContext]), so that [OwnerResolver] reads a property name in the scope of its owner.
 *
 * [RuleSlots] marks the blocks that are quoted rules, a fact of the types that the AST does not show. A rule head then
 * gives a [NamedElement.RuleHeadName] with its slot, and never a [NamedElement.TypedRecordName].
 *
 * Deliberate: the slots have no default value, so that no caller leaves them out by mistake. Each caller builds them
 * from the document it walks. With no slots, a rule head would give a [NamedElement.TypedRecordName].
 */
internal object NamedElementFinder {

    fun find(file: ConfigFile, cursor: Int, sourceMap: SourceMap, slots: RuleSlots): NamedElement? {
        for (body in file.bodies) {
            val result = visitTopLevelBody(body, cursor, sourceMap, slots)
            if (result != null) return result
        }
        return null
    }

    /**
     * Every named element of [file], by the descent of [find], which gives only the element at a cursor. It serves a
     * caller that resolves every head of a document, such as [AstWalk.collectPresetInvocationSites]. A compound head
     * gives an element for each component, and its body gives none, as in [find].
     */
    fun findAll(file: ConfigFile, sourceMap: SourceMap, slots: RuleSlots): List<NamedElement> {
        val out = mutableListOf<NamedElement>()
        for (body in file.bodies) collectTopLevelBody(body, sourceMap, slots, out)
        return out
    }

    private fun headElement(block: NamedBlock, component: QualifiedName, sm: SourceMap, slots: RuleSlots): NamedElement {
        val range = component.last.rangeIn(sm)
        val slot = slots.slotOf(block) ?: return NamedElement.TypedRecordName(component.text, range)
        return NamedElement.RuleHeadName(component.text, range, slot, compound = block.head.size > 1)
    }

    private fun collectTopLevelBody(body: NamedBlock, sm: SourceMap, slots: RuleSlots, out: MutableList<NamedElement>) {
        for (c in body.head) out += NamedElement.BodyName(c.text, c.last.rangeIn(sm))
        val sole = body.soleName ?: return
        for (prop in body.properties) collectProperty(prop, OwnerContext.Root(sole.text), sm, slots, out)
    }

    /**
     * The element of the name of [prop]. When its value is an anonymous block, the name may be an extension
     * activation or a property, which [OwnerResolver.resolveActivationOrProperty] resolves in the scope of [owner].
     */
    private fun propertyNameElement(prop: PropertyAssignment, owner: OwnerContext, sm: SourceMap): NamedElement =
        if (prop.value is AnonymousBlock) {
            NamedElement.AmbiguousActivationOrProperty(
                name = prop.name.name,
                range = prop.name.rangeIn(sm),
                parent = owner,
            )
        } else {
            NamedElement.PropertyName(name = prop.name.name, range = prop.name.rangeIn(sm), owner = owner)
        }

    /**
     * The owner of the properties of an anonymous block, the value of [propertyName] under [owner]. The block is the
     * body of a record or of an extension activation, and only the registry resolves which ([OwnerResolver]).
     */
    private fun anonymousBlockOwner(propertyName: String, owner: OwnerContext): OwnerContext = when (owner) {
        is OwnerContext.Root -> OwnerContext.ExtensionOrAnon(propertyName, owner.head)
        else -> OwnerContext.AnonRecord(propertyName, owner)
    }

    private fun collectProperty(
        prop: PropertyAssignment,
        owner: OwnerContext,
        sm: SourceMap,
        slots: RuleSlots,
        out: MutableList<NamedElement>,
    ) {
        out += propertyNameElement(prop, owner, sm)
        collectValue(prop.value, prop.name.name, owner, sm, slots, out)
    }

    private fun collectValue(
        value: Value,
        propertyName: String,
        owner: OwnerContext,
        sm: SourceMap,
        slots: RuleSlots,
        out: MutableList<NamedElement>,
    ) {
        when (value) {
            is NamedBlock -> {
                for (c in value.head) out += headElement(value, c, sm, slots)
                val sole = value.soleName ?: return
                val recordOwner = OwnerContext.Record(sole.text)
                for (p in value.properties) collectProperty(p, recordOwner, sm, slots, out)
            }
            is AnonymousBlock -> {
                val nestedOwner = anonymousBlockOwner(propertyName, owner)
                for (p in value.properties) collectProperty(p, nestedOwner, sm, slots, out)
            }
            is ListValue -> for (e in value.elements) collectValue(e, propertyName, owner, sm, slots, out)
            // Deliberate: the walk does not descend into the key of an entry. The grammar admits a block as a key. The
            // key does not have the type of the map's values, and reading its body against that type would give a
            // wrong target. Such a key is a type error (`docs/specs/map-key-types.md` §5), and a key that evaluates is
            // an identifier or a literal, which holds no named element.
            is MapValue -> for (entry in value.entries) collectValue(entry.value, propertyName, owner, sm, slots, out)
            else -> {}  // a literal holds no named element
        }
    }

    private fun visitTopLevelBody(body: NamedBlock, cursor: Int, sm: SourceMap, slots: RuleSlots): NamedElement? {
        if (cursor !in body.loc..body.endLoc) return null
        body.head.firstOrNull { cursor in it.loc..<it.endLoc }?.let {
            return NamedElement.BodyName(it.text, it.last.rangeIn(sm))
        }
        // The owner carries the head as written, bare or qualified, and `OwnerResolver` reads it as the top level of
        // the evaluator does.
        //
        // Deliberate: the body of a compound head, which names no root, gives no element. Reading it as the body of
        // its first component would read `A & B` as `A`.
        val sole = body.soleName ?: return null
        for (prop in body.properties) {
            val r = visitProperty(prop, OwnerContext.Root(sole.text), cursor, sm, slots)
            if (r != null) return r
        }
        return null
    }

    private fun visitProperty(
        prop: PropertyAssignment,
        owner: OwnerContext,
        cursor: Int,
        sm: SourceMap,
        slots: RuleSlots,
    ): NamedElement? {
        if (cursor !in prop.loc..prop.endLoc) return null
        if (cursor in prop.name.loc..<prop.name.endLoc) return propertyNameElement(prop, owner, sm)
        return visitValue(prop.value, prop.name.name, owner, cursor, sm, slots)
    }

    private fun visitValue(
        value: Value,
        propertyName: String,
        owner: OwnerContext,
        cursor: Int,
        sm: SourceMap,
        slots: RuleSlots,
    ): NamedElement? {
        if (cursor !in value.loc..value.endLoc) return null
        return when (value) {
            is NamedBlock -> {
                val headHit = value.head.firstOrNull { cursor in it.loc..<it.endLoc }
                if (headHit != null) {
                    headElement(value, headHit, sm, slots)
                } else {
                    // A compound head is a trait intersection, which is not one scope, so its body gives no element.
                    val sole = value.soleName ?: return null
                    val recordOwner = OwnerContext.Record(sole.text)
                    value.properties.firstNotNullOfOrNull { visitProperty(it, recordOwner, cursor, sm, slots) }
                }
            }
            is AnonymousBlock -> {
                val nestedOwner = anonymousBlockOwner(propertyName, owner)
                value.properties.firstNotNullOfOrNull { visitProperty(it, nestedOwner, cursor, sm, slots) }
            }
            is ListValue -> value.elements.firstNotNullOfOrNull {
                visitValue(it, propertyName, owner, cursor, sm, slots)
            }
            // The key is skipped; see the map arm of `collectValue`.
            is MapValue -> value.entries.firstNotNullOfOrNull { entry ->
                visitValue(entry.value, propertyName, owner, cursor, sm, slots)
            }
            else -> null
        }
    }

}

/**
 * A name of a configuration that [NamedElementFinder] finds: a head component, a property name, or a name that is an
 * extension activation or a property. [range] is the range of the name in the document.
 */
internal sealed interface NamedElement {
    val range: Range

    /**
     * A component of the head of a top-level body. [name] is the component as written, dotted when qualified, which a
     * resolver reads as a qualified block name. [range] is the range of its last segment, which spells the
     * declaration and which a rename rewrites.
     */
    data class BodyName(val name: String, override val range: Range) : NamedElement
    data class PropertyName(
        val name: String,
        override val range: Range,
        val owner: OwnerContext,
    ) : NamedElement

    /** A component of the head of a typed record at a value position, with [name] and [range] as in [BodyName]. */
    data class TypedRecordName(val name: String, override val range: Range) : NamedElement

    /**
     * A component of the head of a quoted rule in the slot [slot], with [name] and [range] as in [BodyName]. It names
     * a declaration as its slot reads it, and never a typed record. [compound] is whether the head has more than one
     * component.
     */
    data class RuleHeadName(
        val name: String,
        override val range: Range,
        val slot: RuleSlot,
        val compound: Boolean,
    ) : NamedElement {
        /**
         * The indexed declaration that this head names in its slot ([RuleSlot.resolve]), or null when it names none.
         * The hover and goto of a rule head on the effective tree read the same declaration.
         */
        fun indexedDecl(registry: SchemaRegistry, index: SchemaIndex): IndexedDecl<TopLevelDecl>? =
            when (val match = slot.resolve(name, compound, registry)) {
                is RuleHeads.RuleHeadMatch.Root -> index.findRoot(match.t.qname)
                is RuleHeads.RuleHeadMatch.Ext -> index.findExtension(match.e.qname)
                is RuleHeads.RuleHeadMatch.Trt -> index.findTrait(match.t.qname)
                is RuleHeads.RuleHeadMatch.Rec -> index.findRecord(match.r.qname)
                null -> null
            }
    }

    /**
     * A property name whose value is an anonymous block, at any depth. It names an extension activation, such as
     * `dependencies { api ... }`, or a property whose value is a record. [OwnerResolver.resolveActivationOrProperty]
     * resolves which, in the scope that [parent] describes.
     */
    data class AmbiguousActivationOrProperty(
        val name: String,
        override val range: Range,
        val parent: OwnerContext,
    ) : NamedElement
}

/**
 * The owner of a name of a configuration, a chain of bodies from the top-level body, which [OwnerResolver] resolves to
 * a scope.
 */
internal sealed interface OwnerContext {
    /**
     * A top-level body, by its [head] as written, a block name bare or qualified (`a.app`). [OwnerResolver] reads it
     * with [xdl.eval.SchemaRegistry.rootAtTopLevel], as the top level of the evaluator does.
     */
    data class Root(val head: String) : OwnerContext

    /** The body of a typed record or of a quoted rule, by its head as written. */
    data class Record(val recordName: String) : OwnerContext

    /**
     * The anonymous block of a property of a top-level body, an extension activation or a record-typed property.
     * [parentRootHead] is the head of that body, as written.
     */
    data class ExtensionOrAnon(val propertyName: String, val parentRootHead: String) : OwnerContext

    /** The anonymous block of a property of another owner, an extension activation or a record-typed property. */
    data class AnonRecord(val propertyName: String, val parent: OwnerContext) : OwnerContext
}
