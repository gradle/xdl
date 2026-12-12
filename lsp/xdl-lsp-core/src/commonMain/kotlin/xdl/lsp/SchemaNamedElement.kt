package xdl.lsp

import xdl.eval.DocResolution
import xdl.eval.ResolvedDocReference
import xdl.lsp.protocol.*
import xdl.schema.ast.QualifiedName
import xdl.schema.ast.TypeExpr

/**
 * The named element of a `.xdls` document at a cursor, for the language features of a schema. A [BodyBlockName] is
 * the block name of a root's or an extension's body.
 */
sealed interface SchemaNamedElement {
    val range: Range

    /**
     * Whether the cursor is before the name, on a declaration's keyword or on a property line's indentation. The
     * element has a hover there, and is not the origin of a rename or of find-references, since no identifier is under
     * the cursor. [range] is the range of the name either way.
     *
     * Such a position has a hover for a client that reads only the line of a hover's link to a name,
     * `…#L<line>:<character>`. That client opens the line at its start (`docs/specs/xdls-doc-references.md` §5).
     */
    val hoverOnly: Boolean get() = false

    data class DeclName(
        val name: String,
        val kind: DeclKind,
        override val range: Range,
        override val hoverOnly: Boolean = false,
    ) : SchemaNamedElement

    data class BodyBlockName(
        val name: String,
        val ownerName: String,
        val ownerKind: DeclKind,
        override val range: Range,
    ) : SchemaNamedElement

    data class PropertyDeclName(
        val name: String,
        val ownerName: String,
        val ownerKind: DeclKind,
        override val range: Range,
        override val hoverOnly: Boolean = false,
    ) : SchemaNamedElement

    /**
     * A name of a type reference ([xdl.schema.ast.TypeRef]). It is a property's type, an alias's type, a `with` trait,
     * a `for` target, or a name in a list, map or union.
     */
    data class TypeRefName(
        val qname: QualifiedName,
        override val range: Range,
    ) : SchemaNamedElement

    /**
     * A branch of a union alias, such as `Small` in `type U = A | String | Small`, whose hover shows the branch's
     * `///` docs. [aliasName] and [index] address the branch in the document, [index] in the list of the
     * branches that the alias declares. [type] and [range] are those of the branch's type expression, which starts
     * after the branch's `///` run, where [xdl.schema.ast.UnionBranch] starts at the run.
     *
     * The declared list and the resolved list of a union's branches differ when the union composes another
     * (`docs/specs/union-branches.md` §1). A `[U.Branch]` doc reference carries an index in the resolved list, and
     * [DocReferences.branchOf] finds its branch by its label.
     *
     * The element stands for a branch written as a type reference too. A feature that acts on a reference acts on the
     * reference written in the branch. A name inside a list or a map branch, such as `A` in `[A]`, stays a
     * [TypeRefName].
     *
     * Deliberate: a branch written as a type reference is this element, and not a [TypeRefName], since the branch's
     * `///` documents the branch.
     */
    data class UnionBranch(
        val aliasName: String,
        val index: Int,
        val type: TypeExpr,
        override val range: Range,
    ) : SchemaNamedElement

    /**
     * A `///` doc reference, `[Name]` or `[text][Name]` (`docs/specs/xdls-doc-references.md` §2), whose [range] covers
     * the whole form. [reference] is resolved already, since a doc reference resolves against the registry, which no
     * other case here reads.
     *
     * Deliberate: it holds the whole [ResolvedDocReference], and not only its [resolution], since a rename acts on the
     * segment under the cursor (§5). Two names are written in `[Decl.prop]`, and only [ResolvedDocReference.segments]
     * gives where each starts.
     */
    data class DocReference(
        val reference: ResolvedDocReference,
        override val range: Range,
    ) : SchemaNamedElement {
        val resolution: DocResolution get() = reference.resolution
    }
}

/**
 * The kind of a top-level declaration of a schema.
 *
 * Deliberate: `closed` is not a kind here, since it applies to a root, a record, a trait and an extension alike.
 * [SchemaDecls.kindDisplay] writes it before the kind.
 */
enum class DeclKind {
    Root, Record, Trait, Extension, TypeAlias;

    /** The word of the kind in the text of a hover or of a completion item. */
    val display: String get() = when (this) {
        Root -> "root"
        Record -> "record"
        Trait -> "trait"
        Extension -> "extension"
        TypeAlias -> "type alias"
    }
}
