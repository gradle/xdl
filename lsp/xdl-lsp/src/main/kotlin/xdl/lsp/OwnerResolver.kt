package xdl.lsp

import xdl.eval.ExtensibleScope
import xdl.eval.QName
import xdl.eval.ResolvedExtension
import xdl.eval.ResolvedList
import xdl.eval.ResolvedMap
import xdl.eval.ResolvedProperty
import xdl.eval.ResolvedRecord
import xdl.eval.ResolvedTrait
import xdl.eval.ResolvedType
import xdl.eval.SchemaRegistry
import xdl.eval.declaredProperties
import xdl.schema.ast.TopLevelDecl

/**
 * The resolution of a name of a configuration to the property or the extension that it names, and to the declaration
 * that owns it. [NamedElementFinder] describes the position of the name by an [OwnerContext]. The navigation features
 * read the names of the text through it where they have no effective tree.
 */
internal object OwnerResolver {

    /** The property that a name resolves to, with its scope and the declaration of that scope. */
    data class Resolution(
        val property: ResolvedProperty,
        /**
         * The declaration of [scope], a root, a record or an extension, or null when the index does not hold it. It
         * carries the URI and the source map from which goto builds a location.
         */
        val owner: IndexedDecl<TopLevelDecl>?,
        /** The scope that holds the property, from which hover names the trait that supplies it. */
        val scope: ExtensibleScope?,
    )

    /** What a name at a [NamedElement.AmbiguousActivationOrProperty] position resolves to. */
    sealed interface ActivationOrProperty {
        data class Activation(val extension: ResolvedExtension) : ActivationOrProperty
        data class Property(val resolution: Resolution) : ActivationOrProperty
    }

    /**
     * What [name] names at a [NamedElement.AmbiguousActivationOrProperty] position under [parent]. An extension that
     * [name] activates in the containing scope comes first, and then a property ([resolve]). It is null when neither
     * resolves.
     */
    fun resolveActivationOrProperty(
        name: String,
        parent: OwnerContext,
        registry: SchemaRegistry,
        index: SchemaIndex,
    ): ActivationOrProperty? {
        val parentScope = resolveContainingScope(parent, registry, index)
        if (parentScope != null) {
            val ext = activationIn(parentScope, name, registry)
            if (ext != null) return ActivationOrProperty.Activation(ext)
        }
        val resolution = resolve(name, parent, registry, index) ?: return null
        return ActivationOrProperty.Property(resolution)
    }

    /**
     * The property that [name] names in the body that [owner] describes. It looks [name] up in the scope of that body
     * ([resolveContainingScope]), and gives null when that scope does not declare it. Only when no scope resolves does
     * it look for a record that declares [name] in the type of the enclosing property
     * ([AnonymousRecordResolver.findContainerRecord]). An example is a body in a value of
     * `libraries: [String: LibraryNotation]?`, where `type LibraryNotation = String | Library`.
     */
    fun resolve(
        name: String,
        owner: OwnerContext,
        registry: SchemaRegistry,
        index: SchemaIndex,
    ): Resolution? {
        val scope = resolveContainingScope(owner, registry, index)
            ?: return resolveByStructuralInference(name, owner, registry, index)
        val prop = scope.declaredProperties.firstOrNull { it.name == name } ?: return null
        return Resolution(prop, index.findScope(scope), scope)
    }

    private fun resolveByStructuralInference(
        name: String,
        owner: OwnerContext,
        registry: SchemaRegistry,
        index: SchemaIndex,
    ): Resolution? = when (owner) {
        is OwnerContext.ExtensionOrAnon -> {
            val tmpl = registry.rootAtTopLevel(owner.parentRootHead) ?: return null
            val parentProp = tmpl.rootProperties.firstOrNull { it.name == owner.propertyName }
                ?: return null
            recordCarrying(parentProp.type, name, index)
        }
        is OwnerContext.AnonRecord -> {
            val parentResolution = resolve(owner.propertyName, owner.parent, registry, index)
                ?: return null
            recordCarrying(parentResolution.property.type, name, index)
        }
        else -> null
    }

    private fun recordCarrying(type: ResolvedType, name: String, index: SchemaIndex): Resolution? {
        val record = AnonymousRecordResolver.findContainerRecord(type, name) ?: return null
        val prop = record.properties.firstOrNull { it.name == name } ?: return null
        return Resolution(prop, index.findRecord(record.qname), record)
    }

    /**
     * The scope whose body [owner] describes. It resolves each step of the chain from the top-level body as an
     * extension activation or a property. It is null when a step does not resolve, such as an unknown property, or a
     * property of a union type, which structural inference reads.
     *
     * TODO: Resolve a chain that starts at a preset invocation. Today such a chain gives null, since this function
     * reads no table of presets. A property or an activation in the body of the invocation then does not resolve on
     * the text, and [AstWalk.collectPresetInvocationSites] misses an invocation nested there at a
     * [NamedElement.AmbiguousActivationOrProperty] position.
     */
    fun resolveContainingScope(
        owner: OwnerContext,
        registry: SchemaRegistry,
        index: SchemaIndex,
    ): ExtensibleScope? = when (owner) {
        // A block name that several roots share gives null, since the evaluator picks none of them
        // (`docs/specs/root-block-names.md` §4.2).
        is OwnerContext.Root -> registry.rootAtTopLevel(owner.head)
        is OwnerContext.Record -> {
            // `recordName` is the written head, dotted when qualified. `NamedElementFinder` gives this owner to a
            // typed record, whose head names a record, and also to the body of a quoted rule. The head of a rule may
            // also name a root, an extension (`docs/specs/presets-spec.md` §4) or a trait.
            val qname = RuleHeads.absoluteQNameOf(owner.recordName)
            if (qname != null) {
                scopeOfQualifiedHead(qname, registry)
            } else {
                scopeOfBareHead(owner.recordName, registry, index)
            }
        }
        is OwnerContext.ExtensionOrAnon -> {
            val root = registry.rootAtTopLevel(owner.parentRootHead) ?: return null
            resolveActivationOrPropertyInScope(owner.propertyName, root, registry)
        }
        is OwnerContext.AnonRecord -> {
            val parentScope = resolveContainingScope(owner.parent, registry, index) ?: return null
            resolveActivationOrPropertyInScope(owner.propertyName, parentScope, registry)
        }
    }

    /**
     * The scope that the qualified head [qname] names: the record, root or extension declared as [qname], or a carrier
     * of the trait declared as [qname] ([carrierOf]). A qualified rule head names a declared qname and never a block
     * name (`docs/specs/root-block-names.md` §6.1).
     */
    private fun scopeOfQualifiedHead(qname: QName, registry: SchemaRegistry): ExtensibleScope? =
        registry.resolveRecord(qname)
            ?: registry.resolveRootByQName(qname)
            ?: registry.resolveExtensionByQName(qname)
            ?: registry.resolveTrait(qname)?.let { carrierOf(it, registry) }

    /**
     * The scope that the bare head [name] names. A record of that simple name comes first, as the head of a typed
     * record names one. Otherwise [name] resolves only where the matcher of a rule head,
     * [RuleHeads.ruleHeadMatchesFor], finds one scope, as `:xdl-defaults` resolves it. A block name that several roots
     * share then resolves to none of them, and not to an extension or a trait of that name
     * (`docs/specs/root-block-names.md` §6.1).
     */
    private fun scopeOfBareHead(name: String, registry: SchemaRegistry, index: SchemaIndex): ExtensibleScope? {
        val rec = index.findRecordBySimpleName(name)
        if (rec != null) return registry.resolveRecord(rec.qname)
        return when (val match = RuleHeads.ruleHeadMatchesFor(name, registry).singleOrNull()) {
            is RuleHeads.RuleHeadMatch.Root -> match.t
            is RuleHeads.RuleHeadMatch.Ext -> match.e
            is RuleHeads.RuleHeadMatch.Rec -> match.r
            is RuleHeads.RuleHeadMatch.Trt -> carrierOf(match.t, registry)
            null -> null
        }
    }

    /**
     * A carrier of [trait], the first that [SchemaRegistry.scopesWithTrait] gives, or null when no scope carries it.
     * [xdl.eval.EffectiveDefaultsEntry.ownerScope] reads a trait-headed rule the same way.
     *
     * Deliberate: it gives any carrier, and does not refuse to answer. A trait-headed rule applies to every carrier.
     * The registry merges a property of the trait into each carrier alike, so each carrier gives the same property.
     */
    private fun carrierOf(trait: ResolvedTrait, registry: SchemaRegistry): ExtensibleScope? =
        registry.scopesWithTrait(trait).firstOrNull()

    private fun resolveActivationOrPropertyInScope(
        name: String,
        scope: ExtensibleScope,
        registry: SchemaRegistry,
    ): ExtensibleScope? {
        val ext = activationIn(scope, name, registry)
        if (ext != null) return ext
        val prop = scope.declaredProperties.firstOrNull { it.name == name } ?: return null
        return propertyTypeAsScope(prop.type)
    }

    fun activationIn(scope: ExtensibleScope, name: String, registry: SchemaRegistry): ResolvedExtension? =
        registry.extensionsFor(scope).firstOrNull { it.blockName == name }

    private fun propertyTypeAsScope(type: ResolvedType): ExtensibleScope? = when (type) {
        is ResolvedRecord -> type
        is ResolvedList -> propertyTypeAsScope(type.element)
        is ResolvedMap -> propertyTypeAsScope(type.value)
        else -> null
    }

}
