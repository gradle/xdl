package xdl.lsp

import xdl.eval.ActivationPath
import xdl.eval.CleanMapEntry
import xdl.eval.CompositionOrigin
import xdl.eval.EffectiveComposedList
import xdl.eval.EffectiveComposedMap
import xdl.eval.EffectiveContainerContribution
import xdl.eval.project
import xdl.eval.EffectiveDefinition
import xdl.eval.EffectiveExtension
import xdl.eval.EffectiveList
import xdl.eval.EffectiveMap
import xdl.eval.EffectiveMapEntry
import xdl.eval.EffectivePoison
import xdl.eval.EffectivePrimitive
import xdl.eval.EffectiveProperty
import xdl.eval.EffectiveDefaultsEntry
import xdl.eval.EffectiveRecord
import xdl.eval.EffectiveValue
import xdl.eval.MapCompositionEntry
import xdl.eval.PoisonedMapEntry
import xdl.eval.ResolvedType

/**
 * The node of a cached [EffectiveDefinition] at a cursor, the smallest that holds it ([xdl.eval.EffectiveNode]), as a
 * [FoundNode] that [EffectiveValueHover] reads.
 *
 * The walk carries the position of each body on the rule path ([DefaultsPosition],
 * `docs/specs/composable-defaults-spec.md` §7.2). It gives the position to each [FoundNode] through which
 * [EffectiveValueHover] reads a cell of defaults. The position is defined over the same descent: a step for each record
 * property, union branch and activation, started again at each element of a container. The type of a body gives only
 * what a rule headed by that type wrote, which is not what reaches a nested body.
 */
internal object EffectiveValueFinder {

    /**
     * The node at [cursor], or null at a position that no node classifies, such as the space between two elements.
     * The caller then reads the text with [NamedElementFinder].
     *
     * TODO: Give no node whose range is in another document. Today [findInCleanMapEntry] and [classifyValue] classify
     * a nested composition at the offset of the key of its entry, which a rule can write
     * (`docs/specs/effective-view.md` §8.2). A cursor in the configuration can then give a node whose range is in the
     * rule's document.
     *
     * TODO: Give no node for the key of a poisoned entry in another document (`docs/specs/effective-view.md` §8.2).
     * Today [findInPoisonedMapEntry] tests only that the key has a range, since the entry has no origin. A key in a
     * rule's document can then hold the cursor's offset.
     *
     * TODO: Keep find-references and rename from reading the value of a merged leaf as the name of its property. Today
     * a scalar leaf of a record value of a composed `[K: Record]` map can carry the range of its value as its name
     * range ([xdl.eval.EffectiveProperty.nameLoc]). [findInProperty] then gives a cursor on that value the property,
     * as `docs/specs/effective-view.md` §8.1 states for a hover. Find-references and rename from there read the value
     * as the name (the `TODO` of [ResolvedRefs.collect]).
     */
    fun find(definition: EffectiveDefinition, cursor: Int): FoundNode? =
        // A top-level body starts the chain at the scope of its root.
        findInValue(definition.record, cursor, enclosing = null, stepName = null)

    /** The node in [record], whose body is at [position], where its properties have their cells. */
    private fun findInRecord(record: EffectiveRecord, cursor: Int, position: ActivationPath?): FoundNode? {
        for (prop in record.properties) {
            val r = findInProperty(prop, record.type, position, cursor)
            if (r != null) return r
        }
        for (ext in record.activeExtensions) {
            val r = findInExtension(ext, cursor, position)
            if (r != null) return r
        }
        return null
    }

    private fun findInProperty(
        prop: EffectiveProperty,
        owner: ResolvedType,
        ownerPosition: ActivationPath?,
        cursor: Int,
    ): FoundNode? {
        // The value of a ghost does not always have a range in this document (`docs/specs/effective-view.md` §8.1). A
        // value from a rule has the range of the rule's document, which can hold the offset of the cursor. See the
        // third `TODO` of `find` for the name range of a merged leaf.
        if (prop.isGhost) return null
        if (cursor !in prop.loc..<prop.endLoc) return null
        // The name of the property is the step into its value when the value is a record, that of a union branch
        // included.
        findInValue(prop.value, cursor, ownerPosition, prop.name)?.let { return attachOwner(it, prop, owner, ownerPosition) }
        return if (cursor in prop.nameLoc..<prop.nameEndLoc) FoundNode.Property(prop, owner, ownerPosition) else null
    }

    /**
     * [found], with [prop] and [owner] attached when it is the opening of the composed value of [prop]. A cursor on
     * that bracket then gives the property, as a cursor on its name does. The test compares the composed value with
     * the value of [prop] by identity, since [findInValue] passes that reference down unchanged. A composition nested
     * in the value, such as the fold of one key of a `[K: [T]]` map, is the value of no property, and keeps no owner.
     */
    private fun attachOwner(
        found: FoundNode,
        prop: EffectiveProperty,
        owner: ResolvedType,
        ownerPosition: ActivationPath?,
    ): FoundNode = when {
        found is FoundNode.ComposedListOpening && found.list === prop.value ->
            found.copy(property = prop, owner = owner, ownerPosition = ownerPosition)
        found is FoundNode.ComposedMapOpening && found.map === prop.value ->
            found.copy(property = prop, owner = owner, ownerPosition = ownerPosition)
        else -> found
    }

    /**
     * The node in the activation [ext], a step `(blockName, ext)` from the activating body at [enclosing], which does
     * not start a new chain (`docs/specs/composable-defaults-spec.md` §7.2).
     */
    private fun findInExtension(ext: EffectiveExtension, cursor: Int, enclosing: ActivationPath?): FoundNode? {
        if (cursor !in ext.loc..<ext.endLoc) return null
        findInValue(ext.record, cursor, enclosing, ext.blockName)?.let { return it }
        return if (cursor in ext.nameLoc..<ext.nameEndLoc) {
            FoundNode.ExtensionName(ext, DefaultsPosition.bodyAt(enclosing, ext))
        } else null
    }

    /**
     * The node in [value], whose position is the step [stepName] from the body at [enclosing]. Both are null where a
     * path starts again (`docs/specs/composable-defaults-spec.md` §7.2), at the top-level body and at each element or
     * entry of a container. A record there has only the position of its type, and a rule anchored above the
     * container does not reach into it.
     */
    private fun findInValue(
        value: EffectiveValue,
        cursor: Int,
        enclosing: ActivationPath?,
        stepName: String?,
    ): FoundNode? {
        if (cursor !in value.loc..<value.endLoc) return null
        val position = if (value is EffectiveRecord) DefaultsPosition.bodyAt(enclosing, stepName, value.type) else null
        when (value) {
            is EffectiveRecord -> findInRecord(value, cursor, position)
            is EffectiveList -> value.elements.firstNotNullOfOrNull { findInElement(it, cursor) }
            is EffectiveMap -> value.entries.firstNotNullOfOrNull { findInMapEntry(it, cursor) }
            // A primitive and a poison hold no node, and `classifyValue` reads them.
            is EffectivePrimitive -> null
            is EffectivePoison -> null
            is EffectiveDefaultsEntry -> findInDefaultsEntry(value, cursor)
            // The walk descends into the projection of a container property written in a rule
            // (`docs/specs/composable-defaults-spec.md` §8). The projection has the range of the property, which the
            // test above holds, so it runs only for a cursor inside.
            is EffectiveContainerContribution -> findInValue(value.project(), cursor, enclosing, stepName)
            is EffectiveComposedList -> value.elements.indices.firstNotNullOfOrNull { i -> findInCompositionElement(value, i, cursor) }
            is EffectiveComposedMap -> value.entries.firstNotNullOfOrNull { findInMapCompositionEntry(value, it, cursor) }
        }?.let { return it }
        return classifyValue(value, cursor, position)
    }

    private fun findInElement(value: EffectiveValue, cursor: Int): FoundNode? =
        findInValue(value, cursor, enclosing = null, stepName = null)

    private fun findInMapEntry(entry: EffectiveMapEntry, cursor: Int): FoundNode? {
        if (cursor !in entry.loc..<entry.endLoc) return null
        return findInElement(entry.key, cursor) ?: findInElement(entry.value, cursor)
    }

    /**
     * The node in the element [index] of [list]. The walk reaches only an element written in the configuration
     * (`docs/specs/effective-view.md` §8.2), since an element from a rule has the range of the rule's document. The
     * hover of the property shows such an element in its table.
     *
     * A structured value gives what [findInValue] gives, null included. Only a primitive gives a
     * [FoundNode.CompositionElement], and not a [FoundNode.PrimitiveBody], since the element carries the
     * [xdl.eval.ElementProvenance] that the primitive does not.
     */
    private fun findInCompositionElement(list: EffectiveComposedList, index: Int, cursor: Int): FoundNode? {
        val element = list.elements[index]
        if (element.provenance.origin != CompositionOrigin.Config) return null
        val v = element.value
        if (cursor !in v.loc..<v.endLoc) return null
        if (v is EffectivePrimitive) return FoundNode.CompositionElement(list, index)
        return findInElement(v, cursor)
    }

    private fun findInMapCompositionEntry(map: EffectiveComposedMap, entry: MapCompositionEntry, cursor: Int): FoundNode? =
        when (entry) {
            is CleanMapEntry -> findInCleanMapEntry(map, entry, cursor)
            is PoisonedMapEntry -> findInPoisonedMapEntry(map, entry, cursor)
        }

    /**
     * The node in a clean entry of [map], by the rule of [findInCompositionElement], applied to its key and its value
     * as [findInMapEntry] reads a plain entry. An entry with no provenance holds a nested composition
     * (`docs/specs/composable-defaults-spec.md` §6.5), which has no single origin to test or to name a
     * [FoundNode.CompositionEntry] with. The walk descends into its value, whose elements and entries it tests in turn.
     * The nested composition spans the key of its entry; see the first `TODO` of [find].
     */
    private fun findInCleanMapEntry(map: EffectiveComposedMap, entry: CleanMapEntry, cursor: Int): FoundNode? {
        val provenance = entry.provenance ?: return findInElement(entry.value, cursor)
        if (provenance.origin != CompositionOrigin.Config) return null
        if (cursor in entry.key.loc..<entry.key.endLoc) return FoundNode.CompositionEntry(map, entry)
        val v = entry.value
        if (cursor !in v.loc..<v.endLoc) return null
        if (v is EffectivePrimitive) return FoundNode.CompositionEntry(map, entry)
        return findInElement(v, cursor)
    }

    /**
     * The node at the key of a poisoned entry of [map]. Such an entry has no [xdl.eval.ElementProvenance], since the
     * value of its key did not resolve (`docs/specs/composable-defaults-spec.md` §6.4). The only test is whether the
     * key has a range, which a synthesized key, such as the key of a nested poison, does not. See the second `TODO` of
     * [find].
     */
    private fun findInPoisonedMapEntry(map: EffectiveComposedMap, entry: PoisonedMapEntry, cursor: Int): FoundNode? =
        if (entry.key.loc >= 0 && cursor in entry.key.loc..<entry.key.endLoc) FoundNode.PoisonEntry(map, entry) else null

    /**
     * The node in a `[default]` rule. A cursor on a component of its head, such as either side of
     * `Component & Testable`, a package qualifier included, gives that component. A cursor between two components
     * gives nothing. A cursor in the body gives what [findInProperty] gives in the scope of the rule, since the
     * properties of the body are written, and not ghosts.
     */
    private fun findInDefaultsEntry(entry: EffectiveDefaultsEntry, cursor: Int): FoundNode? {
        if (cursor in entry.headLoc..<entry.headEndLoc) {
            val component = entry.head.indexOfFirst { cursor in it.loc..<it.endLoc }
            return if (component < 0) null else FoundNode.DefaultsEntryHead(entry, component)
        }
        // Each scope, a root, a record or an extension, is also a `ResolvedType`, though the two interfaces are not
        // related.
        val scope = entry.ownerScope ?: return null
        val owner = scope as? ResolvedType ?: return null
        // The body of a rule is written source and not a projected instance, so its path starts at the scope of the
        // rule (`docs/specs/composable-defaults-spec.md` §7.2).
        val position = DefaultsPosition.rootAt(scope)
        for (prop in entry.properties) findInProperty(prop, owner, position, cursor)?.let { return it }
        return null
    }

    /** The node at [cursor] that is [value] and not a node inside it, with [position], its position as a record. */
    private fun classifyValue(value: EffectiveValue, cursor: Int, position: ActivationPath?): FoundNode? = when (value) {
        is EffectiveRecord -> when {
            // A named block starts at its head, and `nameLoc` is its last segment, so `loc ..< nameEndLoc` is the
            // written head, a package qualifier included. The range of the node is the last segment.
            value.hasWrittenName && cursor in value.loc..<value.nameEndLoc -> FoundNode.RecordName(value, position)
            !value.hasWrittenName && cursor == value.loc -> FoundNode.RecordOpening(value, position)
            else -> null
        }
        is EffectiveList -> if (cursor == value.loc) FoundNode.ListOpening(value) else null
        is EffectiveMap -> if (cursor == value.loc) FoundNode.MapOpening(value) else null
        is EffectivePrimitive -> if (cursor in value.loc..<value.endLoc) FoundNode.PrimitiveBody(value) else null
        // A poison that is the value of a property, the whole cell poisoned. The poison of a merged leaf has the range
        // `-1`, which the range test of `findInValue` rejects before this function runs.
        is EffectivePoison -> if (cursor in value.loc..<value.endLoc) FoundNode.PoisonValue(value) else null
        // `findInDefaultsEntry` reads the head of a rule.
        is EffectiveDefaultsEntry -> null
        // The projection is classified in place of the rule's property. A lone `seed`, a bare literal, projects as a
        // plain container with the range of the property, so its opening gives a `ListOpening` or a `MapOpening`. An
        // op record projects as a composed container.
        is EffectiveContainerContribution -> classifyValue(value.project(), cursor, position)
        // A composed value spans the value written in the configuration, and has `-1` when none is written there. A
        // composition nested in a map entry spans the key of the entry, which can be in a rule's document
        // (`docs/specs/effective-view.md` §8.1). This test then matches the first offset of that key (the first `TODO`
        // of `find`).
        is EffectiveComposedList -> if (cursor == value.loc) FoundNode.ComposedListOpening(value) else null
        is EffectiveComposedMap -> if (cursor == value.loc) FoundNode.ComposedMapOpening(value) else null
    }
}

/** A node of the effective tree at a cursor, as [EffectiveValueFinder] classifies it, with its range. */
internal sealed interface FoundNode {
    val loc: Int
    val endLoc: Int

    /**
     * A cursor on the name of a property. It is also a cursor on the value of a scalar leaf of a merged `[K: Record]`
     * value, whose name range is its value ([xdl.eval.EffectiveProperty.nameLoc]). [owner] is the type of the enclosing
     * record.
     */
    data class Property(
        val property: EffectiveProperty,
        val owner: ResolvedType,
        /**
         * The position of the enclosing body on the rule path (`docs/specs/composable-defaults-spec.md` §7.2). The
         * hover reads the cell of the property there, since a cell is keyed by its position and not by the type
         * [owner]. It is null only for a node built outside the walk of [EffectiveValueFinder], which
         * [DefaultsPosition.cellsReaching] reads by type.
         */
        val ownerPosition: ActivationPath? = null,
    ) : FoundNode {
        override val loc: Int get() = property.nameLoc
        override val endLoc: Int get() = property.nameEndLoc
    }

    /**
     * A cursor on the head of a typed record or of a top-level body. [position] is the position of its body; see
     * [Property.ownerPosition].
     */
    data class RecordName(val record: EffectiveRecord, val position: ActivationPath? = null) : FoundNode {
        override val loc: Int get() = record.nameLoc
        override val endLoc: Int get() = record.nameEndLoc
    }

    /**
     * A cursor on the block name of an extension activation. [position] is the position of the activation's body,
     * whose last step is `(blockName, ext)`; see [Property.ownerPosition].
     */
    data class ExtensionName(val extension: EffectiveExtension, val position: ActivationPath? = null) : FoundNode {
        override val loc: Int get() = extension.nameLoc
        override val endLoc: Int get() = extension.nameEndLoc
    }

    /** A cursor on the opening `[` of a list. */
    data class ListOpening(val list: EffectiveList) : FoundNode {
        override val loc: Int get() = list.loc
        override val endLoc: Int get() = list.loc + 1
    }

    /** A cursor on the opening `[` of a map. */
    data class MapOpening(val map: EffectiveMap) : FoundNode {
        override val loc: Int get() = map.loc
        override val endLoc: Int get() = map.loc + 1
    }

    /**
     * A cursor on the opening `{` of an anonymous block, the body of a record or of an extension activation.
     * [position] is the position of the body; see [Property.ownerPosition].
     */
    data class RecordOpening(val record: EffectiveRecord, val position: ActivationPath? = null) : FoundNode {
        override val loc: Int get() = record.loc
        override val endLoc: Int get() = record.loc + 1
    }

    /** A cursor on the literal of a primitive value. */
    data class PrimitiveBody(val primitive: EffectivePrimitive) : FoundNode {
        override val loc: Int get() = primitive.loc
        override val endLoc: Int get() = primitive.endLoc
    }

    /**
     * A cursor on the component [component] of the head of a `[default]` rule, such as either side of
     * `Component & Testable`. The range is the last segment of the component, which spells the declaration and which a
     * prepared rename reports. A typed record and a top-level body take the same range.
     */
    data class DefaultsEntryHead(val entry: EffectiveDefaultsEntry, val component: Int) : FoundNode {
        override val loc: Int get() = entry.head[component].last.loc
        override val endLoc: Int get() = entry.head[component].last.endLoc
    }

    /**
     * A cursor on the opening `[` of a composed list. It is at the value written in the configuration, or at the first
     * offset of the entry key of a nested composition (`classifyValue` in [EffectiveValueFinder]).
     *
     * [property] and [owner] are the property whose value the list is, which a cursor on its name gives too
     * ([EffectiveValueFinder.attachOwner]). Both are null for a nested composition, such as the fold of one key of a
     * `[K: [T]]` map, which is the value of no property.
     */
    data class ComposedListOpening(
        val list: EffectiveComposedList,
        val property: EffectiveProperty? = null,
        val owner: ResolvedType? = null,
        /**
         * The position of the enclosing body, as in [Property.ownerPosition]. It is null when [owner] is, or for a node
         * built outside the walk.
         */
        val ownerPosition: ActivationPath? = null,
    ) : FoundNode {
        override val loc: Int get() = list.loc
        override val endLoc: Int get() = list.loc + 1
    }

    /** A cursor on the opening `[` of a composed map, with the other properties as in [ComposedListOpening]. */
    data class ComposedMapOpening(
        val map: EffectiveComposedMap,
        val property: EffectiveProperty? = null,
        val owner: ResolvedType? = null,
        val ownerPosition: ActivationPath? = null,
    ) : FoundNode {
        override val loc: Int get() = map.loc
        override val endLoc: Int get() = map.loc + 1
    }

    /**
     * A cursor on the primitive value of the element [index] of a composed list, an element written in the
     * configuration ([EffectiveValueFinder.findInCompositionElement]).
     */
    data class CompositionElement(val list: EffectiveComposedList, val index: Int) : FoundNode {
        override val loc: Int get() = list.elements[index].value.loc
        override val endLoc: Int get() = list.elements[index].value.endLoc
    }

    /**
     * A cursor on the key, or on the primitive value, of a clean entry of a composed map written in the configuration
     * ([EffectiveValueFinder.findInCleanMapEntry]). The `provenance` of the entry is not null. The range spans the
     * whole entry, as the range of an [xdl.eval.EffectiveMapEntry] does, whichever half the cursor is on.
     */
    data class CompositionEntry(val map: EffectiveComposedMap, val entry: CleanMapEntry) : FoundNode {
        override val loc: Int get() = entry.key.loc
        override val endLoc: Int get() = entry.value.endLoc
    }

    /** A cursor on the key of a poisoned entry of a composed map ([EffectiveValueFinder.findInPoisonedMapEntry]). */
    data class PoisonEntry(val map: EffectiveComposedMap, val entry: PoisonedMapEntry) : FoundNode {
        override val loc: Int get() = entry.key.loc
        override val endLoc: Int get() = entry.key.endLoc
    }

    /** A cursor on a poison that is the value of a property, the whole cell poisoned. */
    data class PoisonValue(val poison: EffectivePoison) : FoundNode {
        override val loc: Int get() = poison.loc
        override val endLoc: Int get() = poison.endLoc
    }
}

// region The name of a node in the document
/**
 * Whether [this] property is a ghost (`docs/specs/effective-view.md` §8.1), with no name in the document
 * ([EffectiveProperty.nameLoc]), such as a property that a schema default or a rule supplied.
 */
internal val EffectiveProperty.isGhost: Boolean get() = nameLoc == NO_NAME

/** Whether [this] record has a name in the document ([EffectiveRecord.nameLoc]). An anonymous block has none. */
internal val EffectiveRecord.hasWrittenName: Boolean get() = nameLoc != NO_NAME

/**
 * Whether [this] activation has a name in the document ([EffectiveExtension.nameLoc]), which it lacks when only
 * defaults activated the extension.
 */
internal val EffectiveExtension.hasWrittenName: Boolean get() = nameLoc != NO_NAME

/** The `nameLoc` of a node with no name in the document. */
private const val NO_NAME = -1
// endregion
