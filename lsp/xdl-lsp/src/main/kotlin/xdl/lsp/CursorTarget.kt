package xdl.lsp

import org.eclipse.lsp4j.Range
import xdl.eval.EffectiveProperty
import xdl.eval.ExtensibleScope
import xdl.eval.QName
import xdl.eval.ResolvedExtension
import xdl.eval.ResolvedRecord
import xdl.eval.ResolvedRoot
import xdl.eval.ResolvedType
import xdl.eval.ScopeKey
import xdl.eval.SchemaRegistry
import xdl.schema.ast.SchemaFile
import xdl.schema.ast.TypeRef
import xdl.text.SourceMap

/**
 * What a cursor resolves to for find-references and rename: a declaration, a property of its owner, or a `[default]`
 * rule. A preset is not a case, since a configuration names it and no schema declares it
 * (`docs/specs/presets-spec.md` §6.1). The coordinator resolves it as a [PresetSupport.CursorHit] before it calls
 * [FindReferences] or [Rename].
 */
internal sealed interface RefTarget {
    data class Decl(val qname: QName, val kind: DeclKind) : RefTarget
    data class Property(val ownerQName: QName, val ownerKind: DeclKind, val name: String) : RefTarget

    /**
     * A `[default]` rule, keyed by the [ScopeKey] of its scope, which the `Provenance.UserDefault.source` of each ghost
     * that it places carries. [property] is null for a cursor on the head of the rule, which covers all its defaults.
     * Otherwise it is the name of a property of its body. Only find-references gives it. Rename resolves a rule head to
     * the [Decl] of its scope instead (see `ruleRenameHitAt` in [Rename]).
     */
    data class DefaultsEntry(val source: ScopeKey, val property: String?) : RefTarget
}

internal fun RuleHeads.RuleHeadMatch.declTarget(): RefTarget.Decl = when (this) {
    is RuleHeads.RuleHeadMatch.Root -> RefTarget.Decl(t.qname, DeclKind.Root)
    is RuleHeads.RuleHeadMatch.Ext -> RefTarget.Decl(e.qname, DeclKind.Extension)
    is RuleHeads.RuleHeadMatch.Trt -> RefTarget.Decl(t.qname, DeclKind.Trait)
    is RuleHeads.RuleHeadMatch.Rec -> RefTarget.Decl(r.qname, DeclKind.Record)
}

/**
 * The qname and the kind of the declaration that owns the target, which the fan-out and the read-only check key on.
 *
 * @throws IllegalStateException when the target is a [RefTarget.DefaultsEntry], which has no single owning declaration
 * and fans out by [SchemaContext].
 */
internal fun RefTarget.declOwner(): Pair<QName, DeclKind> = when (this) {
    is RefTarget.Decl -> qname to kind
    is RefTarget.Property -> ownerQName to ownerKind
    is RefTarget.DefaultsEntry -> error("a defaults-entry target has no single owning decl")
}

/**
 * The name of a declaration that a cursor is on, for [Rename]. A root and an extension have two names, the declared
 * name and the block name, and a rename of one does not rewrite the other.
 *
 * - [DeclName]: the declared name, and each type reference that spells it, in a `with` clause, a property type or a
 *   `for` clause. A `for` clause names a root or an extension by its declared name
 *   (`docs/specs/extension-targets.md` §2.1), as a doc reference such as `[Server]` does. In a configuration, it is
 *   also a rule head that spells the declared name, as a qualified rule head always does.
 * - [BlockName]: the block name of a root or an extension, and each use of it in a configuration, a rule head
 *   included.
 *
 * A rule head takes the name that it spells ([AstWalk.ruleHeadFacet]). A property, a record, a trait and a type
 * alias have only one name, and take [DeclName].
 */
internal enum class RenameFacet { DeclName, BlockName }

/**
 * The resolution of a cursor to a [Hit], which [FindReferences.targetAt] and [Rename.prepareAt] both call. It has
 * one function for each kind of position: a schema element, a configuration element read on the text, and a node of
 * the effective tree. It does not resolve a rule head, of either slot, or a preset; see [RefTarget.DefaultsEntry] and
 * [PresetSupport.CursorHit].
 */
internal object CursorTarget {

    /** A cursor resolved for find-references and rename. Find-references reads only [target]. */
    data class Hit(
        val target: RefTarget,
        /** The span that a rename replaces. */
        val range: Range,
        /** The name that a rename replaces in [range]. */
        val currentText: String,
        /** The name of the declaration that a rename renames. */
        val facet: RenameFacet = RenameFacet.DeclName,
    )

    /**
     * The hit of a schema element. Only a [SchemaNamedElement.DocReference] reads [cursor], since its hit is the
     * segment under the cursor and not the whole reference ([DocReferenceRefs.hitAt]).
     */
    fun schemaHit(
        element: SchemaNamedElement,
        file: SchemaFile,
        index: SchemaIndex,
        cursor: Int,
        sm: SourceMap,
    ): Hit? {
        // A declaration keyword or the indentation of a property line hovers, and starts no rename and no
        // find-references (`docs/specs/xdls-doc-references.md` §5).
        if (element.hoverOnly) return null
        return when (element) {
            is SchemaNamedElement.DeclName -> Hit(
                RefTarget.Decl(SchemaDecls.qnameFor(file, element.name), element.kind),
                element.range, element.name, RenameFacet.DeclName,
            )
            // `SchemaNamedElementFinder` builds a `BodyBlockName` only for a root or an extension.
            is SchemaNamedElement.BodyBlockName -> Hit(
                RefTarget.Decl(SchemaDecls.qnameFor(file, element.ownerName), element.ownerKind),
                element.range, element.name, RenameFacet.BlockName,
            )
            // A type reference spells the declared name, also of a root or an extension, which a `for` clause names
            // by that name (`docs/specs/extension-targets.md` §2.1). A reference at a position that the registry
            // rejects, such as `x: E` for an extension `E`, is still a reference to `E`, as the fan-out reads it.
            is SchemaNamedElement.TypeRefName -> {
                val indexed = AstWalk.resolveWrittenName(element.qname, file, index) ?: return null
                Hit(
                    RefTarget.Decl(indexed.qname, SchemaDecls.kindOf(indexed.decl)),
                    // The last segment, and not the whole `a.Server`, since a rename edits only that segment. A client
                    // fills its rename box from this range and highlights it.
                    element.qname.parts.last().rangeIn(sm), indexed.qname.last, RenameFacet.DeclName,
                )
            }
            // A branch that names a declaration is a reference to it, as `AstWalk.typeRefsIn` reads it. A primitive or
            // structural branch starts nothing.
            is SchemaNamedElement.UnionBranch -> (element.type as? TypeRef)?.let {
                schemaHit(SchemaNamedElement.TypeRefName(it.name, element.range), file, index, cursor, sm)
            }
            is SchemaNamedElement.PropertyDeclName -> Hit(
                RefTarget.Property(SchemaDecls.qnameFor(file, element.ownerName), element.ownerKind, element.name),
                element.range, element.name,
            )
            // A resolved doc reference is a reference to its target, by the segment under the cursor
            // (`docs/specs/xdls-doc-references.md` §5). `[Decl.prop]` gives the declaration from one segment and the
            // property from the other, and the display text of `[text][Name]` gives nothing.
            is SchemaNamedElement.DocReference -> DocReferenceRefs.hitAt(element.reference, cursor, sm)
        }
    }

    fun xdlHit(element: NamedElement, registry: SchemaRegistry, index: SchemaIndex): Hit? = when (element) {
        // A qualified head, such as `a.app`, spells the block name in its last segment, the range of the element.
        is NamedElement.BodyName -> {
            val tmpl = registry.rootAtTopLevel(element.name) ?: return null
            Hit(RefTarget.Decl(tmpl.qname, DeclKind.Root), element.range, tmpl.blockName, RenameFacet.BlockName)
        }
        is NamedElement.TypedRecordName -> {
            val rec = index.findRecordByWrittenName(element.name) ?: return null
            Hit(RefTarget.Decl(rec.qname, DeclKind.Record), element.range, rec.qname.last)
        }
        // Each caller resolves a rule head with a function of its own before it calls this one
        // (`ruleRenameHitAt` in `Rename`, `ruleTargetAt` in `FindReferences`). A head that the function declines
        // gives no hit here either.
        is NamedElement.RuleHeadName -> null
        // An extension activation comes before a property of the same name; see
        // `OwnerResolver.resolveActivationOrProperty`.
        is NamedElement.AmbiguousActivationOrProperty ->
            when (val r = OwnerResolver.resolveActivationOrProperty(element.name, element.parent, registry, index)) {
                is OwnerResolver.ActivationOrProperty.Activation -> Hit(
                    RefTarget.Decl(r.extension.qname, DeclKind.Extension), element.range, element.name, RenameFacet.BlockName,
                )
                is OwnerResolver.ActivationOrProperty.Property -> propertyHit(r.resolution, element.name, element.range)
                null -> null
            }
        is NamedElement.PropertyName -> {
            val resolution = OwnerResolver.resolve(element.name, element.owner, registry, index) ?: return null
            propertyHit(resolution, element.name, element.range)
        }
    }

    /**
     * The hit of a node of the effective tree. With [includeComposedOpening], a cursor on the opening bracket of a
     * composed value is a hit on its property. Find-references keeps that default, and rename passes false, so that it
     * offers no rename from the bracket.
     */
    fun foundHit(found: FoundNode, sm: SourceMap, includeComposedOpening: Boolean = true): Hit? = when (found) {
        // Each caller resolves a rule head with a function of its own, as in `xdlHit`.
        is FoundNode.DefaultsEntryHead -> null
        is FoundNode.ExtensionName -> {
            val ext = found.extension.record.type as? ResolvedExtension ?: return null
            Hit(
                RefTarget.Decl(ext.qname, DeclKind.Extension),
                Positions.rangeFor(found.loc, found.endLoc, sm),
                found.extension.blockName,
                RenameFacet.BlockName,
            )
        }
        // The text is the name that the facet renames, as in `xdlHit`. The head of a root or an extension spells its
        // block name, and not the declared name.
        is FoundNode.RecordName -> {
            val range = Positions.rangeFor(found.loc, found.endLoc, sm)
            when (val type = found.record.type) {
                is ResolvedRoot ->
                    Hit(RefTarget.Decl(type.qname, DeclKind.Root), range, type.blockName, RenameFacet.BlockName)
                is ResolvedRecord ->
                    Hit(RefTarget.Decl(type.qname, DeclKind.Record), range, type.qname.last, RenameFacet.DeclName)
                is ResolvedExtension ->
                    Hit(RefTarget.Decl(type.qname, DeclKind.Extension), range, type.blockName, RenameFacet.BlockName)
                else -> null
            }
        }
        is FoundNode.Property -> propertyHit(found.property, found.owner, sm)
        // A cursor on the opening bracket of a composed value gives its property, as a cursor on the name does.
        is FoundNode.ComposedListOpening -> if (includeComposedOpening) propertyHit(found.property, found.owner, sm) else null
        is FoundNode.ComposedMapOpening -> if (includeComposedOpening) propertyHit(found.property, found.owner, sm) else null
        is FoundNode.RecordOpening,
        is FoundNode.ListOpening,
        is FoundNode.MapOpening,
        is FoundNode.PrimitiveBody,
        is FoundNode.CompositionElement,
        is FoundNode.CompositionEntry,
        is FoundNode.PoisonEntry,
        is FoundNode.PoisonValue -> null
    }

    /**
     * The hit of [property], keyed to its owner by [SchemaDecls.propertyOwner]. It is null when [property] or [owner]
     * is absent, as at the opening of a nested composition, or when [owner] is not a scope.
     */
    private fun propertyHit(property: EffectiveProperty?, owner: ResolvedType?, sm: SourceMap): Hit? {
        val scope = owner as? ExtensibleScope ?: return null
        val prop = property ?: return null
        val (qname, kind) = SchemaDecls.propertyOwner(scope, prop.name)
        return Hit(
            RefTarget.Property(qname, kind, prop.name),
            Positions.rangeFor(prop.nameLoc, prop.nameEndLoc, sm),
            prop.name,
        )
    }

    /** The hit of a resolved property, keyed to its owner by [SchemaDecls.propertyOwner], or null with no scope. */
    private fun propertyHit(resolution: OwnerResolver.Resolution, name: String, range: Range): Hit? {
        val scope = resolution.scope ?: return null
        val (qname, kind) = SchemaDecls.propertyOwner(scope, name)
        return Hit(RefTarget.Property(qname, kind, name), range, name)
    }
}
