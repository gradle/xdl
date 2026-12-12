package xdl.lsp

import xdl.eval.DocResolution
import xdl.eval.DocScope
import xdl.eval.DocTarget
import xdl.eval.QName
import xdl.eval.SchemaRegistry
import xdl.eval.XdlsDocResolver
import xdl.lsp.protocol.*
import xdl.schema.ast.ListType
import xdl.schema.ast.MapType
import xdl.schema.ast.PrimitiveType
import xdl.schema.ast.RecordDecl
import xdl.schema.ast.RefinedType
import xdl.schema.ast.SchemaFile
import xdl.schema.ast.TopLevelDecl
import xdl.schema.ast.TypeAliasDecl
import xdl.schema.ast.TypeExpr
import xdl.schema.ast.TypeRef
import xdl.schema.ast.UnionBranch
import xdl.schema.ast.UnionType
import xdl.text.DocReferenceScanner

/**
 * The language features of a resolved `///` doc reference (`docs/specs/xdls-doc-references.md` §5): where the
 * reference navigates, and its hover. [XdlsDocResolver] in `:xdl-eval` resolves a reference against the registry. This
 * object finds the target's declaration in a [SchemaIndex], which holds the URI and the source map that a registry
 * does not.
 */
object DocReferences {

    /**
     * The location to which a reference to [target] navigates (`docs/specs/xdls-doc-references.md` §5), or null when
     * the index has no parse of the target's declaration.
     */
    fun targetLocation(target: DocTarget, index: SchemaIndex): Location? = when (target) {
        is DocTarget.Decl -> index.findAnyByQName(target.qname)?.let { SchemaDecls.locationOfDecl(it) }
        is DocTarget.Property -> declaringDecl(target, index)?.let { owner ->
            SchemaDecls.ownPropertyDecl(owner.decl, target.name)
                ?.let { Location(owner.uri, it.name.rangeIn(owner.sourceMap)) }
        }
        is DocTarget.Branch -> branchOf(target, index)?.let { (declaring, branch) ->
            Location(declaring.uri, branch.type.rangeIn(declaring.sourceMap))
        }
    }

    /**
     * The hover of a reference whose resolution is [resolution]: the hover of its target. The target's docs link in the
     * scope of the target's document. Null when the index has no parse of the target.
     *
     * Deliberate: the hover of an unresolved or ambiguous reference is its diagnostic message, and not empty. The
     * reference shows as prose (`docs/specs/xdls-doc-references.md` §3), and the message says why it is not a link,
     * with a did-you-mean where there is one.
     */
    fun hoverMarkdown(resolution: DocResolution, index: SchemaIndex, registry: SchemaRegistry?): String? =
        when (resolution) {
            is DocResolution.Problem -> resolution.message
            is DocResolution.Resolved -> targetHover(resolution.target, index, registry)
        }

    private fun targetHover(target: DocTarget, index: SchemaIndex, registry: SchemaRegistry?): String? =
        when (target) {
            is DocTarget.Decl -> index.findAnyByQName(target.qname)?.let {
                SchemaDecls.formatScopeHover(it, registry, DocLinks.of(it, registry, index))
            }
            is DocTarget.Property -> {
                val owner = declaringDecl(target, index)
                val decl = owner?.let { SchemaDecls.ownPropertyDecl(it.decl, target.name) }
                // The title names the property by the declaration through which the reference reaches it, then names
                // the trait that supplies it.
                if (owner == null || decl == null) null
                else SchemaDecls.formatPropertyDeclHover(
                    target.ownerQName, decl, target.declaringTrait, DocLinks.of(owner, registry, index),
                )
            }
            // The title names the union written in the reference. The docs and their links are those of the
            // alias that declares the branch, since the branch's `///` resolves in the document of that alias.
            is DocTarget.Branch -> branchOf(target, index)?.let { (declaring, branch) ->
                SchemaDecls.formatBranchHover(
                    branch, target.unionQName, DocLinks.of(declaring, registry, index),
                )
            }
        }

    private fun declaringDecl(target: DocTarget.Property, index: SchemaIndex): IndexedDecl<TopLevelDecl>? =
        index.findAnyByQName(target.declaringTrait ?: target.ownerQName)

    /**
     * The branch that [target] addresses, with the alias declaration in which it is written. That alias holds the
     * branch's `///` and its type expression. When the addressed union composes another union, it can be the alias of
     * that other union. Null when no declared branch has the label, rather than a neighboring branch
     * (`docs/specs/xdls-doc-references.md` §5).
     *
     * It finds the branch by its label ([XdlsDocResolver.branchName]), the address by which the reference resolved,
     * which is unique in a union (`docs/specs/union-branches.md` §2).
     *
     * Deliberate: it does not read [DocTarget.Branch.index], a position in the resolved list of the union's branches.
     * The declared list and the resolved list of a union that composes another differ
     * (`docs/specs/union-branches.md` §1). For `type A = Int | String; type B = A | Bool`, the declared list of `B` is
     * `[A, Bool]` and its resolved list is `[Int, String, Bool]`.
     */
    internal fun branchOf(target: DocTarget.Branch, index: SchemaIndex): BranchSite? {
        val label = XdlsDocResolver.branchName(target.branchType) ?: return null
        val alias = index.findTypeAlias(target.unionQName) ?: return null
        return branchIn(alias, label, index, emptySet())
    }

    /**
     * The branch with the label [label] among the branches that [alias] declares. It looks in a union alias that
     * [alias] names or holds as a branch too, in the document of that union alias.
     *
     * [seen] holds the aliases walked so far. The registry rejects a cycle of aliases, but the index can hold one, such
     * as `type A = B; type B = A` in a text being edited. The walk then ends here.
     */
    private fun branchIn(
        alias: IndexedDecl<TypeAliasDecl>,
        label: String,
        index: SchemaIndex,
        seen: Set<QName>,
    ): BranchSite? {
        if (alias.qname in seen) return null
        val chain = seen + alias.qname
        return when (val rhs = alias.decl.type) {
            is UnionType -> rhs.branches.firstNotNullOfOrNull { branch ->
                branchAt(branch.type, alias.file, BranchSite(alias, branch), null, label, index, chain)
            }
            // An alias that names a union, such as `type C = B`, declares no branches, and those of `C` are the
            // branches of `B`.
            is TypeRef -> aliasAt(rhs, alias.file, index)?.let { branchIn(it, label, index, chain) }
            else -> null
        }
    }

    /**
     * [site] when the branch written as [type] has the label [label], else null. It reads the label from the AST by the
     * rule of the registry (`docs/specs/union-branches.md` §2 and §4). The labels:
     *
     * - a primitive has its kind as its label, and a list or a map its shape, whatever name is written in the branch;
     * - a record has its simple name, through any alias;
     * - a refinement has the name of the outermost alias written in the branch ([spelledAs]), as in `type AP = Port`,
     *   whose label is `AP`;
     * - the branch of a nested union alias is one of the branches that it declares (§1.1);
     * - any other alias is followed in the scope of its document, with the written name carried along. The result is
     *   still [site], the branch written in the union, which holds the `///` and the type expression.
     */
    private fun branchAt(
        type: TypeExpr,
        scope: SchemaFile,
        site: BranchSite,
        spelledAs: String?,
        label: String,
        index: SchemaIndex,
        seen: Set<QName>,
    ): BranchSite? = when (type) {
        is PrimitiveType -> site.takeIf { label == type.kind.name }
        is ListType -> site.takeIf { label == DocReferenceScanner.LIST_SHAPE }
        is MapType -> site.takeIf { label == DocReferenceScanner.MAP_SHAPE }
        is TypeRef -> {
            val spelled = spelledAs ?: type.name.parts.last().name
            val referent = index.resolveFromFile(type.name.parts.map { it.name }, scope)
            val aliased = referent?.let { index.findTypeAlias(it.qname) }
            when {
                aliased != null -> when (val rhs = aliased.decl.type) {
                    is UnionType -> branchIn(aliased, label, index, seen)
                    is RefinedType -> site.takeIf { label == spelled }
                    else ->
                        if (aliased.qname in seen) null
                        else branchAt(rhs, aliased.file, site, spelled, label, index, seen + aliased.qname)
                }
                referent?.decl is RecordDecl -> site.takeIf { label == referent.qname.last }
                // A reference that does not resolve, as in a text being edited, can have only the written name as its
                // label. So can a reference to a declaration that no branch admits.
                else -> site.takeIf { label == spelled }
            }
        }
        // A branch reaches a union or a refinement only through the `TypeRef` arm, since either is written only as an
        // alias's type (see `TypeExpr`).
        is UnionType, is RefinedType -> null
    }

    private fun aliasAt(ref: TypeRef, scope: SchemaFile, index: SchemaIndex): IndexedDecl<TypeAliasDecl>? =
        index.resolveFromFile(ref.name.parts.map { it.name }, scope)?.let { index.findTypeAlias(it.qname) }

    /**
     * The [DocScope] in which the `///` run that holds [cursor] resolves, or null when no run holds it. It reads the
     * runs of [XdlsDocResolver.docPositions], for a position with no reference to resolve yet, such as a half-typed
     * `[Fo`. [XdlsDocResolver.resolveDocument] and [XdlsDocResolver.resolveAt] resolve a written reference from the
     * same list.
     */
    fun scopeAt(file: SchemaFile, cursor: Int): DocScope? =
        XdlsDocResolver.docPositions(file)
            .firstOrNull { (doc, _) -> cursor >= doc.loc && cursor <= doc.endLoc }
            ?.second
}

/**
 * A union branch as it is written in the schema: the [branch] node and the alias declaration [declaring] in which it
 * is written.
 * [declaring] holds the document and the source map of that alias. A reference addresses one union. A branch that
 * the union composes from another alias is declared there, maybe in another document. The range of the branch, its
 * `///` and the scope of the references in it then belong to [declaring], not to the addressed alias.
 */
internal data class BranchSite(
    val declaring: IndexedDecl<TypeAliasDecl>,
    val branch: UnionBranch,
)

/**
 * The Markdown links of the resolved doc references in the rendered `///` docs of one declaration, in the form
 * `[Name](file:///…#L<line>:<character>)` (`docs/specs/xdls-doc-references.md` §5). An unresolved reference stays
 * text.
 *
 * An instance holds the scope in which the references of one declaration's `///` resolve (§3). One text can then link
 * differently in the docs of two documents. [of] gives no instance for a null registry,
 * and the docs then show with no links.
 */
class DocLinks private constructor(
    private val scope: DocScope,
    private val resolver: XdlsDocResolver,
    private val index: SchemaIndex,
) {
    /**
     * [text] with each reference that resolves, and whose target the index locates, replaced by a Markdown link. A
     * shortcut reference with a kind prefix shows without the prefix, which is syntax and not prose
     * (`docs/specs/xdls-doc-references.md` §2). A two-part reference keeps the author's display text as written.
     *
     * [text] is a text that [sanitizeDocMarkdown] returned, as [joinDocs] gives it. The sanitizer's policy then covers
     * its `<`, its `>` and its inline links, and the `file:` links that this function adds come after that pass.
     */
    fun linkify(text: String): String {
        val sites = DocReferenceScanner.scan(text)
        if (sites.isEmpty()) return text
        val out = StringBuilder(text.length + 32)
        var pos = 0
        for (site in sites) {
            val target = (resolver.resolve(site, scope) as? DocResolution.Resolved)?.target ?: continue
            val location = DocReferences.targetLocation(target, index) ?: continue
            out.append(text, pos, site.start)
            // Deliberate: the display text of a two-part reference is the author's prose, and this function escapes its
            // link punctuation. Unescaped, a bracket or a parenthesis in it could end the text of the new link, or form
            // a link inside it, such as `[go](javascript:…)`.
            //
            // Deliberate: the function does not escape the display text of a shortcut reference. That text is the
            // reference's path, identifier segments and maybe a shape such as `[]`, which link text admits. An escape
            // would change the shape.
            val display = site.displayIn(text).let { if (site.isTwoPart) escapeLinkText(it) else it }
            // The fragment `#L<line>:<character>` holds the target's `Position`, with its line 1-based. How LSP4IJ and
            // VS Code read it is in `docs/specs/xdls-doc-references.md` §5.
            val start = location.range.start
            out.append('[').append(display).append("](")
                .append(location.uri).append("#L").append(start.line + 1)
                .append(':').append(start.character).append(')')
            pos = site.end
        }
        if (pos == 0) return text
        out.append(text, pos, text.length)
        return out.toString()
    }

    private fun escapeLinkText(s: String): String {
        if (s.none { it in LINK_TEXT_PUNCTUATION }) return s
        val sb = StringBuilder(s.length + 8)
        for (ch in s) {
            if (ch in LINK_TEXT_PUNCTUATION) sb.append('\\')
            sb.append(ch)
        }
        return sb.toString()
    }

    companion object {
        private const val LINK_TEXT_PUNCTUATION = "[]()\\"

        fun of(
            file: SchemaFile,
            enclosingDecl: QName?,
            registry: SchemaRegistry?,
            index: SchemaIndex,
        ): DocLinks? {
            if (registry == null) return null
            return DocLinks(DocScope.of(file, enclosingDecl), XdlsDocResolver(registry), index)
        }

        fun forProperty(
            propName: String,
            scope: xdl.eval.ExtensibleScope?,
            registry: SchemaRegistry?,
            index: SchemaIndex,
        ): DocLinks? = of(SchemaDecls.docOwnerOf(propName, scope, index), registry, index)

        fun of(owner: IndexedDecl<*>?, registry: SchemaRegistry?, index: SchemaIndex): DocLinks? =
            if (owner == null) null else of(owner.file, owner.qname, registry, index)
    }
}

