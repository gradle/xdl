package xdl.lsp

import org.eclipse.lsp4j.Location
import xdl.eval.DocDeclKind
import xdl.eval.DocResolution
import xdl.eval.DocTarget
import xdl.eval.QName
import xdl.eval.ResolvedDocReference
import xdl.eval.ResolvedRecord
import xdl.eval.ResolvedType
import xdl.eval.SchemaRegistry
import xdl.eval.XdlsDocResolver
import xdl.text.DocSegment
import xdl.text.SourceMap

/**
 * The resolved `///` doc references of the schema documents of one request, through which [FindReferences] and
 * [Rename] read a doc reference (`docs/specs/xdls-doc-references.md` §5). Each document resolves against the registry
 * of its home universe, which the coordinator captures before the walk starts (`capturedHomeUniverses` in
 * `Coordinator`). A null registry gives no reference, and does not throw.
 *
 * Deliberate: the index lives for one request, on one thread, memoized by URI, and is not kept across requests. The
 * ranges of a reference come from the text of the buffer, which a cache of a [Universe] lacks for the document of the
 * cursor.
 */
internal class DocReferenceIndex(private val registryFor: (ParsedSchema) -> SchemaRegistry?) {

    private val byUri = HashMap<String, List<ResolvedDocReference>>()

    fun of(schema: ParsedSchema): List<ResolvedDocReference> =
        byUri.getOrPut(schema.uri) {
            val registry = registryFor(schema) ?: return@getOrPut emptyList()
            XdlsDocResolver(registry).resolveDocument(schema.uri, schema.file, schema.sourceMap)
        }

    companion object {
        /** An index that resolves every document against [registry], for documents that share one universe. */
        fun of(registry: SchemaRegistry): DocReferenceIndex = DocReferenceIndex { registry }
    }
}

/**
 * The doc references read as references: the name that each segment of a resolved reference spells, and the range of
 * the segment in the source (`docs/specs/xdls-doc-references.md` §5). [spelledBy] serves both directions, [hitAt] for
 * the segment under a cursor and [locations] for every segment of the fan-out. A position that a rename starts from is
 * then a position that it rewrites. The unit is the segment, and not the whole reference. Renaming `Foo` rewrites it in
 * `[a.b.Foo]` and in `[text][Foo]`, and leaves the package qualifier and the display text, the author's prose.
 */
internal object DocReferenceRefs {

    /**
     * The hit of a cursor in [ref]. It is null on a segment that spells no name ([spelledBy]), and in a reference that
     * did not resolve, which is prose (`docs/specs/xdls-doc-references.md` §3).
     */
    fun hitAt(ref: ResolvedDocReference, cursor: Int, sm: SourceMap): CursorTarget.Hit? {
        val segment = ref.segments.firstOrNull { cursor >= it.start && cursor < it.end } ?: return null
        val (target, facet) = spelledBy(ref, segment) ?: return null
        return CursorTarget.Hit(target, Positions.rangeFor(segment.start, segment.end, sm), segment.text, facet)
    }

    /**
     * The location of each segment of a doc reference in [schemas] that spells [target]. For a root or an extension,
     * [facet] keeps one of its two names, as [RenameFacet.BlockName] keeps `[root:javaLib]` and leaves
     * `[root:JavaLibrary]`. Null keeps both, for find-references. Every other kind has one name, and its facet is not
     * read.
     */
    fun locations(
        target: RefTarget,
        facet: RenameFacet?,
        schemas: List<ParsedSchema>,
        docRefs: DocReferenceIndex,
    ): List<Location> {
        if (target is RefTarget.DefaultsEntry) return emptyList() // a rule, which no doc reference names
        val out = mutableListOf<Location>()
        for (schema in schemas) {
            for (ref in docRefs.of(schema)) {
                for (segment in ref.segments) {
                    val (spelled, spelledFacet) = spelledBy(ref, segment) ?: continue
                    if (spelled != target) continue
                    if (facet != null && facetIsSignificant(target) && spelledFacet != facet) continue
                    out += Location(schema.uri, Positions.rangeFor(segment.start, segment.end, schema.sourceMap))
                }
            }
        }
        return out
    }

    private fun facetIsSignificant(target: RefTarget): Boolean =
        target is RefTarget.Decl && (target.kind == DeclKind.Root || target.kind == DeclKind.Extension)

    /**
     * The name that [segment] spells, given the target of the whole reference. A path is `[pkg.]*Decl[.member]`, so at
     * most two segments name something, the declaration, last or before a member, and the member. The others are
     * package qualifiers, which a rename leaves. When a prefixed reference resolved to a declaration and does not spell
     * its declared name, it spells its block name. The resolver reads the declared name first and the block names
     * after it (`docs/specs/xdls-doc-references.md` §3), so the two cases take no lookup.
     */
    private fun spelledBy(ref: ResolvedDocReference, segment: DocSegment): Pair<RefTarget, RenameFacet>? {
        val target = (ref.resolution as? DocResolution.Resolved)?.target ?: return null
        val last = ref.site.segments.size - 1
        return when (target) {
            is DocTarget.Decl -> {
                if (segment.index != last) return null
                if (segment.text == target.qname.last) {
                    RefTarget.Decl(target.qname, declKindOf(target.kind)) to RenameFacet.DeclName
                } else {
                    // Only a kind prefix reaches a block name (`docs/specs/xdls-doc-references.md` §2).
                    if (ref.site.kindPrefix == null) null
                    else RefTarget.Decl(target.qname, declKindOf(target.kind)) to RenameFacet.BlockName
                }
            }
            is DocTarget.Property -> when (segment.index) {
                // A property that a trait supplies is keyed to that trait, as `SchemaDecls.propertyOwner` keys it for a
                // cursor in a configuration.
                last -> if (segment.text != target.name) null else {
                    val owner = target.declaringTrait ?: target.ownerQName
                    val kind = if (target.declaringTrait != null) DeclKind.Trait else declKindOf(target.ownerKind)
                    RefTarget.Property(owner, kind, target.name) to RenameFacet.DeclName
                }
                last - 1 -> declSegment(segment, target.ownerQName, declKindOf(target.ownerKind))
                else -> null
            }
            is DocTarget.Branch -> when (segment.index) {
                // In `[Union.Rec]`, the text of the branch is the declared name of its record or alias.
                last -> branchDecl(target.branchType)?.let { (qname, kind) -> declSegment(segment, qname, kind) }
                last - 1 -> declSegment(segment, target.unionQName, DeclKind.TypeAlias)
                else -> null
            }
        }
    }

    /** The declaration [qname] when [segment] spells its simple name, or null for a package segment. */
    private fun declSegment(segment: DocSegment, qname: QName, kind: DeclKind): Pair<RefTarget, RenameFacet>? =
        if (segment.text != qname.last) null
        else RefTarget.Decl(qname, kind) to RenameFacet.DeclName

    /** The declaration of a named branch, or null for a primitive or structural branch, as in `[U.Int]` or `[U.[]]`. */
    private fun branchDecl(type: ResolvedType): Pair<QName, DeclKind>? {
        val qname = XdlsDocResolver.branchQName(type) ?: return null
        return qname to if (type is ResolvedRecord) DeclKind.Record else DeclKind.TypeAlias
    }

    /** The [DeclKind] of the kind of a doc reference's target. The index holds the three kinds of alias together. */
    fun declKindOf(kind: DocDeclKind): DeclKind = when (kind) {
        DocDeclKind.Root -> DeclKind.Root
        DocDeclKind.Record -> DeclKind.Record
        DocDeclKind.Extension -> DeclKind.Extension
        DocDeclKind.Trait -> DeclKind.Trait
        DocDeclKind.Union, DocDeclKind.Refinement, DocDeclKind.TransparentAlias -> DeclKind.TypeAlias
    }
}
