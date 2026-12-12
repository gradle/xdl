package xdl.lsp

import org.eclipse.lsp4j.Location
import xdl.eval.SchemaRegistry
import xdl.text.SourceMap
import xdl.schema.ast.Identifier as SchemaIdentifier

/**
 * The goto-definition of a name of a configuration read on the text: the location of the name of its declaration in
 * a schema. It resolves a name through [OwnerResolver], as [HoverProvider] does.
 */
internal object DefinitionProvider {

    fun compute(
        element: NamedElement,
        registry: SchemaRegistry,
        index: SchemaIndex,
    ): Location? = when (element) {
        is NamedElement.BodyName -> definitionForRoot(element.name, registry, index)
        is NamedElement.TypedRecordName -> index.findRecordByWrittenName(element.name)?.let { SchemaDecls.locationOfDecl(it) }
        is NamedElement.RuleHeadName -> element.indexedDecl(registry, index)?.let { SchemaDecls.locationOfDecl(it) }
        is NamedElement.AmbiguousActivationOrProperty ->
            definitionForExtensionActivationOrProperty(element, registry, index)
        is NamedElement.PropertyName -> definitionForProperty(element, registry, index)
    }

    private fun definitionForRoot(head: String, registry: SchemaRegistry, index: SchemaIndex): Location? {
        val root = registry.rootAtTopLevel(head) ?: return null
        val indexed = index.findRoot(root.qname) ?: return null
        return SchemaDecls.locationOfDecl(indexed)
    }

    private fun definitionForExtensionActivationOrProperty(
        element: NamedElement.AmbiguousActivationOrProperty,
        registry: SchemaRegistry,
        index: SchemaIndex,
    ): Location? =
        when (val r = OwnerResolver.resolveActivationOrProperty(element.name, element.parent, registry, index)) {
            is OwnerResolver.ActivationOrProperty.Activation ->
                index.findExtension(r.extension.qname)?.let { SchemaDecls.locationOfDecl(it) }
            is OwnerResolver.ActivationOrProperty.Property -> locationForProperty(r.resolution, element.name, index)
            null -> null
        }

    private fun definitionForProperty(
        element: NamedElement.PropertyName,
        registry: SchemaRegistry,
        index: SchemaIndex,
    ): Location? {
        val resolution = OwnerResolver.resolve(element.name, element.owner, registry, index) ?: return null
        return locationForProperty(resolution, element.name, index)
    }

    /**
     * The location of the declaration of the property [name], in the body of its scope or in a trait of its `with`
     * clause ([SchemaDecls.locationOfProperty]). With no scope, or no location there, it reads the body of the owner.
     */
    private fun locationForProperty(resolution: OwnerResolver.Resolution, name: String, index: SchemaIndex): Location? {
        resolution.scope?.let { SchemaDecls.locationOfProperty(it, name, index) }?.let { return it }
        val owner = resolution.owner ?: return null
        val propDecl = AstWalk.ownPropertyDecl(owner.decl, name) ?: return null
        return locationOf(owner.uri, propDecl.name, owner.sourceMap)
    }

    private fun locationOf(uri: String, ident: SchemaIdentifier, sm: SourceMap): Location =
        Location(uri, ident.rangeIn(sm))
}
