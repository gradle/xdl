package xdl.lsp

import org.eclipse.lsp4j.Hover
import xdl.eval.DefaultsEnvironment
import xdl.eval.SchemaRegistry

/** The hover of a name of a configuration read on the text ([NamedElement]), or null where it has nothing to show. */
internal object HoverProvider {

    fun compute(
        element: NamedElement,
        registry: SchemaRegistry,
        index: SchemaIndex,
        defaults: DefaultsEnvironment = DefaultsEnvironment.EMPTY,
    ): Hover? {
        val markdown = when (element) {
            is NamedElement.BodyName -> hoverForRoot(element.name, registry, index, defaults)
            is NamedElement.TypedRecordName -> hoverForRecord(element.name, index, registry)
            // A rule head renders as on the effective tree, so that the two hovers agree.
            is NamedElement.RuleHeadName -> element.indexedDecl(registry, index)
                ?.let { SchemaDecls.formatScopeHover(it, registry, DocLinks.of(it, registry, index)) }
            is NamedElement.AmbiguousActivationOrProperty ->
                hoverForExtensionActivationOrProperty(element, registry, index)
            is NamedElement.PropertyName -> hoverForProperty(element, registry, index)
        }
        return markdownHover(markdown, element.range)
    }

    /**
     * The hover of a top-level head, with a section "Defaults in effect" ([withDefaultsSection]) that names the user
     * defaults that apply to the scope of the root.
     *
     * Deliberate: it reads [DefaultsEnvironment.forScope], by type, and not [DefaultsPosition.cellsReaching], by
     * position. A top-level body starts a chain, whose path is `(root, [])`, so the two reads are the same
     * (`docs/specs/composable-defaults-spec.md` §7.2). The text has no effective tree to take a position from, and
     * this hover reads only the root head.
     */
    private fun hoverForRoot(
        head: String,
        registry: SchemaRegistry,
        index: SchemaIndex,
        defaults: DefaultsEnvironment,
    ): String? {
        val root = registry.rootAtTopLevel(head) ?: return null
        val indexed = index.findRoot(root.qname)
        val body = formatHover(
            "**${root.qname}** (${SchemaDecls.kindDisplay(root)})",
            indexed?.decl?.docs.orEmpty(),
            DocLinks.of(indexed, registry, index),
        )
        return withDefaultsSection(body, defaults.forScope(root))
    }

    private fun hoverForRecord(writtenName: String, index: SchemaIndex, registry: SchemaRegistry): String? {
        val record = index.findRecordByWrittenName(writtenName) ?: return null
        return formatHover(
            "**${record.qname}** (${SchemaDecls.kindDisplay(record.decl)})",
            record.decl.docs,
            DocLinks.of(record, registry, index),
        )
    }

    private fun hoverForExtensionActivationOrProperty(
        element: NamedElement.AmbiguousActivationOrProperty,
        registry: SchemaRegistry,
        index: SchemaIndex,
    ): String? =
        when (val r = OwnerResolver.resolveActivationOrProperty(element.name, element.parent, registry, index)) {
            is OwnerResolver.ActivationOrProperty.Activation -> {
                val indexed = index.findExtension(r.extension.qname)
                // The indexed declaration carries the `for` clause that the hover of an extension renders. It takes the
                // rendering that the effective tree and the schema share. An extension that the universe holds and
                // the index does not keeps a bare header.
                if (indexed != null) {
                    SchemaDecls.formatScopeHover(indexed, registry, DocLinks.of(indexed, registry, index))
                } else {
                    formatHover("**${r.extension.qname}** (${SchemaDecls.kindDisplay(r.extension)})", emptyList())
                }
            }
            is OwnerResolver.ActivationOrProperty.Property -> propertyHover(r.resolution, index, registry)
            null -> null
        }

    private fun hoverForProperty(
        element: NamedElement.PropertyName,
        registry: SchemaRegistry,
        index: SchemaIndex,
    ): String? {
        val resolution = OwnerResolver.resolve(element.name, element.owner, registry, index)
            ?: return null
        return propertyHover(resolution, index, registry)
    }

    /**
     * The hover of a resolved property, by [SchemaDecls.formatPropertyHover], which the hover on the effective tree
     * uses too.
     */
    private fun propertyHover(
        resolution: OwnerResolver.Resolution,
        index: SchemaIndex,
        registry: SchemaRegistry,
    ): String =
        SchemaDecls.formatPropertyHover(
            resolution.scope,
            resolution.property.name,
            resolution.property.type,
            index,
            links = DocLinks.forProperty(resolution.property.name, resolution.scope, registry, index),
        )
}
