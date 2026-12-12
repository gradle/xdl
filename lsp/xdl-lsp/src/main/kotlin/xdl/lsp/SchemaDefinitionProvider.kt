package xdl.lsp

import org.eclipse.lsp4j.Location
import xdl.eval.DocResolution
import xdl.schema.ast.QualifiedName
import xdl.schema.ast.SchemaFile
import xdl.schema.ast.TypeRef

/**
 * The goto-definition of a schema element: the location of the name of the declaration that it names. A type
 * reference resolves as in [SchemaHoverProvider]. A declaration name, a block name and a property name are the
 * declaration already, and give null.
 */
internal object SchemaDefinitionProvider {

    fun compute(element: SchemaNamedElement, file: SchemaFile, index: SchemaIndex): Location? = when (element) {
        is SchemaNamedElement.TypeRefName -> locationFor(element.qname, file, index)
        // A union branch hovers as the branch, and navigates to the declaration that it names. A primitive or
        // structural branch names none.
        is SchemaNamedElement.UnionBranch ->
            (element.type as? TypeRef)?.let { locationFor(it.name, file, index) }
        // A resolved doc reference navigates to its target, and an unresolved or ambiguous one is prose
        // (`docs/specs/xdls-doc-references.md` §5).
        is SchemaNamedElement.DocReference ->
            (element.resolution as? DocResolution.Resolved)
                ?.let { DocReferences.targetLocation(it.target, index) }
        is SchemaNamedElement.DeclName -> null
        is SchemaNamedElement.BodyBlockName -> null
        is SchemaNamedElement.PropertyDeclName -> null
    }

    private fun locationFor(ref: QualifiedName, file: SchemaFile, index: SchemaIndex): Location? {
        val resolved = AstWalk.resolveWrittenName(ref, file, index) ?: return null
        return SchemaDecls.locationOfDecl(resolved)
    }
}
