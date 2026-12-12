package xdl.lsp.json

import xdl.eval.*
import xdl.json.Json
import xdl.lsp.SchemaAliases
import xdl.lsp.Universe

/**
 * The `xdl.catalogJson` export: the declarations of a [Universe] or of a registry as JSON, its roots, extensions,
 * traits, records, unions and refinements, with their relationships resolved. A reader finds the extensions that apply
 * to a root, or the document that declares an extension, with no work of its own over the traits. The relationships
 * are those of the registry, such as the extensions of a scope ([SchemaRegistry.extensionsFor]).
 *
 * Every root, extension, trait and record carries `closed`, written also when false. The flag shows a reader that a
 * closed body takes no extension, and that a closed trait is not an extension target. A field written only when
 * true would read as missing.
 *
 * A relationship array, `appliesTo`, `applicableExtensions`, `traits`, `targetTraits` or `bodyTraits`, names each
 * declaration by its dotted qname, as that declaration's node spells its `qname`. A reader then joins an entry to its
 * node in the sections. The section of the node is its kind. Its `name` is the block name of a root or an
 * extension, and the simple name of a record or a trait. A qname is unique in a registry, since declarations of every
 * kind share one namespace in a package (`docs/specs/schema-registry.md` §4.1).
 *
 * The type of a property, the branches of a union and the base of a refinement are not joins. They are the names of
 * [renderTypeName], which the text renderings write too.
 *
 * The node of every root, extension and record carries the extensions that apply to its body
 * ([applicableExtensionsNode]).
 *
 * The unions and the refinements are the aliases that [SchemaAliases] derives from the registry, [Universe.aliases]
 * for a universe and [SchemaAliases.of] for a registry with no universe.
 *
 * Deliberate: the serializer of a universe takes the [Universe] whole, and not its registry and its aliases apart, so
 * that both come from one build.
 */
object CatalogJson {

    /**
     * The catalog of [universe], with [context], a label of the universe that the caller derives from the document,
     * such as `"settings"`, written as it is.
     */
    internal fun serialize(universe: Universe, context: String? = null): String =
        catalogNode(universe.registry, universe.aliases, context).render() + "\n"

    /**
     * The catalog of [registry], with the aliases of [SchemaAliases.of]. It is public for a module that builds a
     * registry with no server, and so has no [Universe].
     */
    fun serialize(registry: SchemaRegistry, context: String? = null): String =
        catalogNode(registry, SchemaAliases.of(registry), context).render() + "\n"

    private fun catalogNode(registry: SchemaRegistry, aliases: SchemaAliases, context: String?): Json {
        // Each list is built once here, since each `all*` accessor builds and sorts a new list and three of the lists
        // are read twice.
        val roots = registry.allRoots()
        val extensions = registry.allExtensions()
        val records = registry.allRecords()
        val traits = registry.allTraits()

        // The qnames of the scopes that each extension applies to, inverted once from
        // `SchemaRegistry.extensionsFor`, which the evaluation reads too. A scope is a root, a record or an
        // extension, and its qname names it.
        val scopes: List<ExtensibleScope> = roots + records + extensions
        val appliesTo = HashMap<ResolvedExtension, MutableList<String>>()
        for (scope in scopes) {
            for (ext in registry.extensionsFor(scope)) {
                appliesTo.getOrPut(ext) { mutableListOf() }.add(scope.qname.toString())
            }
        }

        return exportObj(
            "context" to context?.let(::jstr),
            "roots" to jarr(roots.map { rootNode(it, registry) }),
            "extensions" to jarr(extensions.map { extensionNode(it, appliesTo[it].orEmpty(), registry) }),
            "traits" to jarr(traits.map(::traitNode)),
            "records" to jarr(records.map { recordNode(it, registry) }),
            "unions" to jarr(aliases.unions.map(::unionNode)),
            "refinements" to jarr(aliases.refinements.map(::refinementNode)),
        )
    }

    /**
     * A relationship array of the dotted [qnames], sorted as strings. The order is total, and does not depend on the
     * order of the registry, since a qname is unique in a registry. Every relationship array is written here, so that
     * all have one spelling and one order.
     */
    private fun qnameArray(qnames: List<String>): Json = jarr(qnames.sorted().map(::jstr))

    private fun traitsNode(traits: Collection<ResolvedTrait>): Json =
        qnameArray(traits.map { it.qname.toString() })

    /**
     * The extensions that apply to the body of [scope], by qname, for the node of a root, a record or an extension.
     * The join to an extension's node gives its block name, which a `.xdl` writes to activate it.
     */
    private fun applicableExtensionsNode(scope: ExtensibleScope, registry: SchemaRegistry): Json =
        qnameArray(registry.extensionsFor(scope).map { it.qname.toString() })

    private fun rootNode(t: ResolvedRoot, registry: SchemaRegistry): Json = jobj(
        "name" to jstr(t.blockName),
        "qname" to jstr(t.qname.toString()),
        "closed" to jbool(t.closed),
        "traits" to traitsNode(t.traits),
        "applicableExtensions" to applicableExtensionsNode(t, registry),
        "properties" to jarr(t.rootProperties.map(::propertyDeclNode)),
    )

    private fun extensionNode(
        e: ResolvedExtension,
        appliesTo: List<String>,
        registry: SchemaRegistry,
    ): Json = jobj(
        "name" to jstr(e.blockName),
        "qname" to jstr(e.qname.toString()),
        "closed" to jbool(e.closed),
        "targetTraits" to traitsNode(e.targetTraits),
        "bodyTraits" to traitsNode(e.traits),
        "declaredIn" to jstr(e.declaredIn),
        "appliesTo" to qnameArray(appliesTo),
        "applicableExtensions" to applicableExtensionsNode(e, registry),
        "properties" to jarr(e.rootProperties.map(::propertyDeclNode)),
    )

    private fun traitNode(t: ResolvedTrait): Json = jobj(
        "name" to jstr(t.qname.last),
        "qname" to jstr(t.qname.toString()),
        "closed" to jbool(t.closed),
        "properties" to jarr(t.properties.map(::propertyDeclNode)),
    )

    private fun recordNode(r: ResolvedRecord, registry: SchemaRegistry): Json = jobj(
        "name" to jstr(r.qname.last),
        "qname" to jstr(r.qname.toString()),
        "closed" to jbool(r.closed),
        "traits" to traitsNode(r.traits),
        "applicableExtensions" to applicableExtensionsNode(r, registry),
        "properties" to jarr(r.properties.map(::propertyDeclNode)),
    )

    private fun unionNode(u: ResolvedUnion): Json = jobj(
        "name" to jstr(u.aliasName.last),
        "qname" to jstr(u.aliasName.toString()),
        "branches" to jarr(u.branches.map { jstr(renderTypeName(it)) }),
    )

    private fun refinementNode(r: ResolvedRefinement): Json = jobj(
        "name" to jstr(r.aliasName.last),
        "qname" to jstr(r.aliasName.toString()),
        "base" to jstr(renderTypeName(r.base)),
        "predicate" to jstr(renderRefinementInlayLabel(r.predicate)),
    )

    private fun propertyDeclNode(p: ResolvedProperty): Json = jobj(
        "name" to jstr(p.name),
        "type" to jstr(renderTypeName(p.type)),
        "optional" to jbool(p.optional),
        "hasDefault" to jbool(p.default != null),
    )
}
