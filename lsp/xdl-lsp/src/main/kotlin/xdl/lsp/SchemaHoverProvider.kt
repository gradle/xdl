package xdl.lsp

import org.eclipse.lsp4j.Hover
import xdl.eval.SchemaRegistry
import xdl.schema.ast.SchemaFile
import xdl.schema.ast.TopLevelDecl
import xdl.schema.ast.TypeAliasDecl
import xdl.schema.ast.TypeRef
import xdl.schema.ast.UnionType

/**
 * The hover of a schema element, in markdown. A type reference resolves as [SchemaIndex.resolveFromFile] resolves it.
 *
 * With the registry that [compute] takes, the resolved `///` doc references of a rendered doc become links
 * (`docs/specs/xdls-doc-references.md` §5), and with null they stay text. Every caller passes a registry, which is
 * empty for a universe whose build failed.
 */
internal object SchemaHoverProvider {

    fun compute(
        element: SchemaNamedElement,
        currentFile: SchemaFile,
        index: SchemaIndex,
        registry: SchemaRegistry?,
    ): Hover? {
        val markdown = when (element) {
            is SchemaNamedElement.DeclName -> hoverForDeclName(element, currentFile, index, registry)
            is SchemaNamedElement.BodyBlockName -> hoverForBodyBlockName(element, currentFile, index, registry)
            is SchemaNamedElement.PropertyDeclName -> hoverForPropertyDecl(element, currentFile, index, registry)
            is SchemaNamedElement.TypeRefName -> hoverForTypeRef(element, currentFile, index, registry)
            is SchemaNamedElement.UnionBranch -> hoverForUnionBranch(element, currentFile, index, registry)
            is SchemaNamedElement.DocReference ->
                DocReferences.hoverMarkdown(element.resolution, index, registry)
        }
        return markdownHover(markdown, element.range)
    }

    private fun hoverForDeclName(
        el: SchemaNamedElement.DeclName,
        file: SchemaFile,
        index: SchemaIndex,
        registry: SchemaRegistry?,
    ): String? {
        val decl = findDeclByName(el.name, el.kind, file) ?: return null
        val qname = SchemaDecls.qnameFor(file, el.name)
        // The declaration of the buffer, and not the index's copy, since the hover is of the text being edited. The
        // shared rendering gives an extension its `for` and `applies to` lines, as at every reference to it
        // (`docs/specs/extension-targets.md` §6).
        return SchemaDecls.formatDeclHover(qname, decl, registry, DocLinks.of(file, qname, registry, index))
    }

    private fun hoverForBodyBlockName(
        el: SchemaNamedElement.BodyBlockName,
        file: SchemaFile,
        index: SchemaIndex,
        registry: SchemaRegistry?,
    ): String? {
        val decl = findDeclByName(el.ownerName, el.ownerKind, file) ?: return null
        val ownerQname = SchemaDecls.qnameFor(file, el.ownerName)
        return formatHover(
            "**${el.name}** (blockName of ${SchemaDecls.kindDisplay(decl)} $ownerQname)",
            decl.docs,
            DocLinks.of(file, ownerQname, registry, index),
        )
    }

    private fun hoverForPropertyDecl(
        el: SchemaNamedElement.PropertyDeclName,
        file: SchemaFile,
        index: SchemaIndex,
        registry: SchemaRegistry?,
    ): String? {
        val owner = findDeclByName(el.ownerName, el.ownerKind, file) ?: return null
        val propDecl = AstWalk.ownPropertyDecl(owner, el.name) ?: return null
        val ownerQname = SchemaDecls.qnameFor(file, el.ownerName)
        return SchemaDecls.formatPropertyDeclHover(
            ownerQname, propDecl, links = DocLinks.of(file, ownerQname, registry, index),
        )
    }

    /**
     * The hover of a union branch. It shows the branch, since the `///` of a branch is written only on the right side
     * of the alias. [SchemaDecls.formatBranchHover] renders it, as it renders the hover of a `[U.Branch]` doc
     * reference. Below it, a `TypeRef` branch adds the hover of the declaration that it names. It adds it also when
     * the branch has no `///`, so that the shape of the hover does not depend on one.
     */
    private fun hoverForUnionBranch(
        el: SchemaNamedElement.UnionBranch,
        file: SchemaFile,
        index: SchemaIndex,
        registry: SchemaRegistry?,
    ): String? {
        val alias = findDeclByName(el.aliasName, DeclKind.TypeAlias, file) as? TypeAliasDecl ?: return null
        val branch = (alias.type as? UnionType)?.branches?.getOrNull(el.index) ?: return null
        val qname = SchemaDecls.qnameFor(file, el.aliasName)
        val branchSection =
            SchemaDecls.formatBranchHover(branch, qname, DocLinks.of(file, qname, registry, index))
        val referenced = (el.type as? TypeRef)?.let {
            hoverForTypeRef(SchemaNamedElement.TypeRefName(it.name, el.range), file, index, registry)
        }
        return if (referenced == null) branchSection else "$branchSection\n\n---\n$referenced"
    }

    private fun hoverForTypeRef(
        el: SchemaNamedElement.TypeRefName,
        file: SchemaFile,
        index: SchemaIndex,
        registry: SchemaRegistry?,
    ): String? {
        val resolved = AstWalk.resolveWrittenName(el.qname, file, index) ?: return null
        return SchemaDecls.formatScopeHover(resolved, registry, DocLinks.of(resolved, registry, index))
    }

    private fun findDeclByName(name: String, kind: DeclKind, file: SchemaFile): TopLevelDecl? =
        file.decls.firstOrNull { SchemaDecls.kindOf(it) == kind && it.name.name == name }
}
