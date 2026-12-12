package xdl.lsp

import xdl.lsp.protocol.*
import xdl.data.ast.Identifier
import xdl.data.ast.QualifiedName as ConfigQualifiedName
import xdl.defaults.PresetTable
import xdl.eval.DocDeclKind
import xdl.eval.DocScope
import xdl.eval.DocTarget
import xdl.eval.ExtensibleScope
import xdl.eval.PrimitiveKind
import xdl.eval.QName
import xdl.eval.ResolvedDefaultRule
import xdl.eval.ResolvedExtension
import xdl.eval.ResolvedList
import xdl.eval.ResolvedMap
import xdl.eval.ResolvedProperty
import xdl.eval.ResolvedRecord
import xdl.eval.ResolvedRoot
import xdl.eval.ResolvedType
import xdl.eval.ResolvedUnion
import xdl.eval.SchemaRegistry
import xdl.eval.containsDefaultRule
import xdl.eval.XdlsDocResolver
import xdl.eval.declaredProperties
import xdl.eval.recordBranchNamed
import xdl.eval.renderTypeName
import xdl.schema.ast.BoolLiteral
import xdl.schema.ast.DocComment
import xdl.schema.ast.FloatLiteral
import xdl.schema.ast.IntLiteral
import xdl.schema.ast.LiteralValue
import xdl.schema.ast.PropertyDecl
import xdl.schema.ast.RecordDecl
import xdl.schema.ast.StringLiteral
import xdl.schema.ast.SymbolLiteral
import xdl.schema.ast.TopLevelDecl
import xdl.schema.ast.TypeRef
import xdl.text.DocKindPrefix
import xdl.text.SourceMap
import xdl.text.renderDouble

/**
 * The completion items of a position that a probe has classified ([CompletionContext.probe],
 * [SchemaCompletionContext.probe]), in the configuration language or in the schema language. Each item carries its
 * documentation in the first response.
 *
 * Deliberate: the server sends the documentation with the list, and not in its answer to `completionItem/resolve`.
 * LSP4IJ 0.21.0 resolves a listed item only when its `detail` is null
 * (`LSPCompletionProposal.needToResolveCompletionDetail`). These items set `detail`, and their documentation would
 * then arrive only after an item is accepted. A client declares which properties it can resolve
 * (`resolveSupport.properties`), and LSP has no field for when it resolves them. The cost is the documentation of
 * every item in each response.
 */
object Completions {

    /**
     * The completion items at the schema-language position [ctx].
     *
     * [editCtx] gives a type-position item the import of its package ([typeNameItem]).
     *
     * Deliberate: an item of a `for` or a `with` clause inserts the simple name, with no import and no qualified name.
     * A clause accepts a qualified name, and the author may be typing one.
     *
     * This function reads [docScope] and [registry] only at a [SchemaCompletionContext.DocReferencePosition]. There,
     * a reference resolves in the scope of its `///` run, which [DocReferences.scopeAt] reads from the parsed file and
     * the probe does not read. When either is null, that position offers nothing.
     */
    fun computeForSchema(
        ctx: SchemaCompletionContext,
        index: SchemaIndex,
        editCtx: SchemaEditContext?,
        docScope: DocScope?,
        registry: SchemaRegistry?,
    ): List<CompletionItem> = when (ctx) {
        SchemaCompletionContext.TopLevel -> SchemaSnippets.all
        is SchemaCompletionContext.TypePosition -> typePositionItems(index, ctx.partialName, editCtx)
        // The items are the declarations that a `for` target may name (`docs/specs/extension-targets.md` §2.1 and
        // §4.2), of the kinds that the registry suggests there (`docs/specs/schema-registry.md` §5.2). They come from
        // every package of the index, and not only from those in scope.
        is SchemaCompletionContext.ForClausePosition -> filterAndSort(
            traitItems(index, editCtx = null, excludeClosed = true) +
                rootItems(index, editCtx = null, excludeClosed = true) +
                extensionTypeItems(index, excludeClosed = true) +
                recordItems(index, editCtx = null, excludeClosed = true),
            ctx.partialName,
        )
        // A `with` clause offers a closed trait too, since a body may carry one (`docs/specs/schema-registry.md` §5.2).
        is SchemaCompletionContext.WithClausePosition ->
            filterAndSort(traitItems(index, editCtx = null), ctx.partialName)
        is SchemaCompletionContext.ImportPathPosition -> importPathItems(index, ctx.prefix, ctx.partialSegment)
        is SchemaCompletionContext.DocReferencePosition ->
            if (docScope == null || registry == null) emptyList()
            else docReferenceItems(ctx, index, docScope, registry)
        SchemaCompletionContext.NotInBody -> emptyList()
    }

    // region Doc references
    /**
     * The items inside a half-typed `///` reference, the names that would resolve at that position
     * (`docs/specs/xdls-doc-references.md` §3 and §5). [XdlsDocResolver] gives the candidates from the lookups that
     * it resolves with. Each candidate is then a name that it resolves, except after a kind prefix (the `TODO` of
     * [XdlsDocResolver.prefixedCandidates]). For example, a simple name that two imports declare is not a candidate.
     * This function reads the documentation and the type text of each candidate from the parsed declarations of
     * [SchemaIndex].
     *
     * - After `[root:` or `[extension:`, they are the declared names of that kind in scope, and the block names that
     *   one declaration of that kind declares. Only the prefix reaches a block name (§5 and §7).
     * - After `[Decl.`, they are the members of that declaration: its properties, those of its traits included, or the
     *   branches of a union.
     * - After `[`, they are the members of the enclosing declaration, then the declarations in scope. A member sorts
     *   first ([DocReferenceSort]).
     */
    private fun docReferenceItems(
        ctx: SchemaCompletionContext.DocReferencePosition,
        index: SchemaIndex,
        scope: DocScope,
        registry: SchemaRegistry,
    ): List<CompletionItem> {
        val resolver = XdlsDocResolver(registry)
        val prefix = ctx.kindPrefix
        val items = when {
            prefix != null -> prefixedDocReferenceItems(resolver, prefix, scope, index)
            ctx.qualifier != null ->
                resolver.declFor(ctx.qualifier.split('.'), scope)
                    ?.let { resolver.membersOf(it.qname) }
                    .orEmpty()
                    .mapNotNull { docReferenceItem(it, index) }
            else ->
                (scope.enclosingDecl?.let { resolver.membersOf(it) }.orEmpty() + resolver.declsInScope(scope))
                    .mapNotNull { docReferenceItem(it, index) }
        }
        return items.filter { subsequenceMatch(ctx.partial, it.label) }
            .distinctBy { it.label }
            .sortedWith(compareBy({ it.sortText.orEmpty() }, { it.label }))
    }

    /**
     * The items after the kind prefix [prefix], each labeled by the name that reaches its declaration: the declared
     * name, or a block name. A label is the declared name when it is the simple name of the declaration
     * ([XdlsDocResolver.prefixedCandidates]).
     */
    private fun prefixedDocReferenceItems(
        resolver: XdlsDocResolver,
        prefix: DocKindPrefix,
        scope: DocScope,
        index: SchemaIndex,
    ): List<CompletionItem> {
        val kind = when (prefix) {
            DocKindPrefix.Root -> DocDeclKind.Root
            DocKindPrefix.Extension -> DocDeclKind.Extension
        }
        return resolver.prefixedCandidates(kind, scope).mapNotNull { (label, decl) ->
            val indexed = index.findAnyByQName(decl.qname) ?: return@mapNotNull null
            if (label == decl.qname.last) declItem(indexed)
            else plainItem(
                label, CompletionItemKind.Class,
                "${prefix.spelling} blockName of ${decl.qname}", DocReferenceSort.DECL, indexed.decl.docs,
            )
        }
    }

    /**
     * The item of the candidate [target], or null when [index] does not hold its declaration
     * ([DocReferences.branchOf]).
     */
    private fun docReferenceItem(target: DocTarget, index: SchemaIndex): CompletionItem? = when (target) {
        is DocTarget.Decl -> index.findAnyByQName(target.qname)?.let { declItem(it) }
        is DocTarget.Property -> {
            // A property that a trait supplies is declared in that trait, with its `///`.
            val owner = index.findAnyByQName(target.declaringTrait ?: target.ownerQName)
            val prop = owner?.let { o -> SchemaDecls.propertiesOf(o.decl).firstOrNull { it.name.name == target.name } }
            prop?.let {
                val from = target.declaringTrait?.let { trait -> " (from ${trait.last})" }.orEmpty()
                plainItem(
                    target.name, CompletionItemKind.Property,
                    "${renderPropertyType(it)} — ${target.ownerQName}$from", DocReferenceSort.MEMBER, it.docs,
                )
            }
        }
        // The type text and the `///` are those of the alias that declares the branch. For a composed union, that
        // alias is not the alias of the reference. The detail names the union of the reference, which the author is
        // writing.
        is DocTarget.Branch -> DocReferences.branchOf(target, index)?.let { (_, branch) ->
            val label = XdlsDocResolver.branchName(target.branchType) ?: return@let null
            // The detail adds the type text when it differs from the label, as for the label of a shape, such as `[]`.
            val rendered = renderTypeExpr(branch.type)
            val detail =
                if (rendered == label) "branch of ${target.unionQName}"
                else "$rendered — branch of ${target.unionQName}"
            plainItem(label, CompletionItemKind.Field, detail, DocReferenceSort.MEMBER, branch.docs)
        }
    }

    private fun declItem(indexed: IndexedDecl<TopLevelDecl>): CompletionItem {
        val declKind = SchemaDecls.kindOf(indexed.decl)
        return plainItem(
            indexed.qname.last,
            SchemaDecls.completionKindOf(declKind),
            detailWithPackage(declKind.display, indexed.qname),
            DocReferenceSort.DECL,
            indexed.decl.docs,
        )
    }

    /** A doc reference item, which inserts its label as plain text, since a reference is only a name. */
    private fun plainItem(
        label: String,
        kind: CompletionItemKind,
        detail: String,
        sortGroup: String,
        docs: List<DocComment>,
    ): CompletionItem = CompletionItem(label).apply {
        this.kind = kind
        this.detail = detail
        insertText = label
        insertTextFormat = InsertTextFormat.PlainText
        sortText = sortGroup + label
        applyDocs(docs)
    }

    /**
     * The prefixes of a doc reference item's `sortText`. A member sorts before a declaration, since a bare name
     * resolves to a member first (`docs/specs/xdls-doc-references.md` §3).
     */
    private object DocReferenceSort {
        const val MEMBER = "0"
        const val DECL = "1"
    }
    // endregion

    // region Import, type and clause positions
    /**
     * The items after `import`: each package of [index] that starts with [prefix], and whose rest [partial] matches as
     * a subsequence. An item is labeled by the package's full name, and inserts only the part after [prefix]. For
     * example, `import org.|` becomes `import org.foo`, and not `import org.org.foo`.
     */
    private fun importPathItems(index: SchemaIndex, prefix: String, partial: String): List<CompletionItem> =
        index.allPackageNames()
            .filter { it.startsWith(prefix) && subsequenceMatch(partial, it.removePrefix(prefix)) }
            .sorted()
            .map { name ->
                CompletionItem(name).apply {
                    kind = CompletionItemKind.Module
                    insertText = name.removePrefix(prefix)
                    insertTextFormat = InsertTextFormat.PlainText
                    detail = "package"
                }
            }

    /**
     * The items at a type position that [partialName] matches as a subsequence ([subsequenceMatch]): the primitives,
     * and the records, type aliases and traits of [index]. The items include the traits, though the registry refuses a
     * trait at a type position (`'Tr' is a trait and cannot be used as a property type`).
     *
     * Deliberate: the server filters the items by [partialName], and does not return them all, so that the response
     * is smaller after a typed prefix. A client that filters the list it holds while the author deletes a character
     * lacks the names that the character filtered out. A new request gives them back.
     */
    private fun typePositionItems(
        index: SchemaIndex,
        partialName: String,
        editCtx: SchemaEditContext?,
    ): List<CompletionItem> = filterAndSort(
        PrimitiveKind.entries.map { typeNameItem(it.name, CompletionItemKind.Class, "primitive", null, index, editCtx) } +
            recordItems(index, editCtx) +
            index.allTypeAliases().map { typeNameItem(it.qname.last, CompletionItemKind.Enum, "type alias", it.qname, index, editCtx) } +
            traitItems(index, editCtx),
        partialName,
    )

    private fun traitItems(
        index: SchemaIndex,
        editCtx: SchemaEditContext?,
        excludeClosed: Boolean = false,
    ): List<CompletionItem> =
        index.allTraits()
            .filter { !excludeClosed || !SchemaDecls.isClosed(it.decl) }
            .map { typeNameItem(it.qname.last, CompletionItemKind.Interface, "trait", it.qname, index, editCtx) }

    private fun rootItems(
        index: SchemaIndex,
        editCtx: SchemaEditContext?,
        excludeClosed: Boolean = false,
    ): List<CompletionItem> =
        index.allRoots()
            .filter { !excludeClosed || !SchemaDecls.isClosed(it.decl) }
            .map { typeNameItem(it.qname.last, CompletionItemKind.Class, "root", it.qname, index, editCtx) }

    /**
     * The items of the record names. A type position and a `for` clause both offer them, with the same kind and detail.
     */
    private fun recordItems(
        index: SchemaIndex,
        editCtx: SchemaEditContext?,
        excludeClosed: Boolean = false,
    ): List<CompletionItem> =
        index.allRecords()
            .filter { !excludeClosed || !SchemaDecls.isClosed(it.decl) }
            .map { typeNameItem(it.qname.last, CompletionItemKind.Struct, "record", it.qname, index, editCtx) }

    /**
     * The items of the declared names of the extensions, which only a `for` clause offers. An extension is a target
     * and never a type, and the registry refuses one at a type position
     * (`'E' is an extension and cannot be used as a property type`). The activation items of the configuration
     * language are those of [extensionItems], by block name.
     */
    private fun extensionTypeItems(
        index: SchemaIndex,
        excludeClosed: Boolean = false,
    ): List<CompletionItem> =
        index.allExtensions()
            .filter { !excludeClosed || !SchemaDecls.isClosed(it.decl) }
            .map { typeNameItem(it.qname.last, CompletionItemKind.Class, "extension", it.qname, index, null) }

    private fun filterAndSort(items: List<CompletionItem>, partialName: String): List<CompletionItem> =
        items.filter { subsequenceMatch(partialName, it.label) }
            .sortedWith(compareBy({ it.label }, { it.detail.orEmpty() }))

    /** Whether the characters of [needle] appear in [haystack] in order, compared with no regard to case. */
    private fun subsequenceMatch(needle: String, haystack: String): Boolean {
        if (needle.isEmpty()) return true
        var ni = 0
        for (h in haystack) {
            if (h.equals(needle[ni], ignoreCase = true)) {
                ni++
                if (ni == needle.length) return true
            }
        }
        return false
    }

    /**
     * The item of the type name [label], the simple name of the declaration [qname], or a primitive when [qname] is
     * null. Its detail is [detail] and the package of [qname], when it has one, in parentheses. An author can then tell
     * apart two types of one simple name.
     *
     * With [editCtx], an item of a package other than the file's own resolves where it is inserted, except in the case
     * of the `TODO` below. When [SchemaIndex.findAnyBySimpleName] resolves the simple name, the item inserts it, with
     * an `import` of its package as an additional edit unless the file imports it. Otherwise the item inserts the
     * qualified name, which resolves with no import, also when the file imports the package.
     *
     * TODO: Insert the qualified name when declarations of several packages share the simple name, whatever their
     * kinds. Today [SchemaIndex.findAnyBySimpleName] also resolves a name that one kind declares once and another kind
     * in several packages. The item then inserts the simple name, which the registry can report as ambiguous.
     */
    private fun typeNameItem(
        label: String,
        kind: CompletionItemKind,
        detail: String,
        qname: QName?,
        index: SchemaIndex,
        editCtx: SchemaEditContext?,
    ): CompletionItem =
        CompletionItem(label).apply {
            this.kind = kind
            insertText = label
            insertTextFormat = InsertTextFormat.PlainText
            this.detail = detailWithPackage(detail, qname)
            val pkg = qname?.let { SchemaDecls.packageOf(it) }
            if (pkg != null && editCtx != null && editCtx.isForeign(pkg)) {
                if (index.findAnyBySimpleName(label) != null) {
                    if (!editCtx.isImported(pkg)) additionalTextEdits = listOf(editCtx.importEdit(pkg))
                } else {
                    insertText = "$pkg.$label"
                }
            }
            qname?.let { applyDocs(SchemaDecls.docsForQName(index, it)) }
        }

    private fun detailWithPackage(detail: String, qname: QName?): String {
        val pkg = qname?.let { SchemaDecls.packageOf(it) } ?: return detail
        return "$detail ($pkg)"
    }
    // endregion

    /**
     * The completion items at the configuration-language position [ctx].
     *
     * [presets] is the composed table of the named presets (`docs/specs/presets-spec.md` §5). A position offers the
     * live presets ([PresetItems.liveTarget]) that it can invoke (§6.2). The head of a named rule offers the live
     * presets, which the head may refine (§17.3).
     *
     * [sourceMap] is the line table of the probed text. A symbol literal's range ([replacingSymbol]) and a dotted
     * partial's ([QualifiedContinuation]) are converted through it. A null [sourceMap] leaves every item with no
     * `textEdit`.
     *
     * TODO: Offer in the body of a typed record the properties that the traits of the record supply, which the
     * evaluator accepts there. Today the items are only the record's own declarations.
     */
    fun computeFor(
        ctx: CompletionContext,
        registry: SchemaRegistry,
        index: SchemaIndex = SchemaIndex.EMPTY,
        presets: PresetTable,
        sourceMap: SourceMap? = null,
    ): List<CompletionItem> = when (ctx) {
        is CompletionContext.TopLevel -> ctx.qualifiedPartial
            ?.let { QualifiedContinuation.items(it, qualifiedTopLevelCandidates(registry, index), sourceMap) }
            ?: (topLevelRootItems(registry, index) + PresetItems.rootItems(presets)).sortedBy { it.label }
        CompletionContext.NoQualifiedName -> emptyList()
        is CompletionContext.TopLevelBody -> {
            val root = resolveTopLevelScope(ctx.blockName, registry, presets) ?: return emptyList()
            extensibleScopeItems(root, root.rootProperties, ctx.suppliedNames, registry, index, presets)
        }
        is CompletionContext.TypedRecordValue -> {
            if (isRuleEntry(ctx, registry, index, presets)) {
                ruleEntryBodyItems(ctx, registry, index, presets)
            } else {
                val indexed = resolveTypedRecordDecl(ctx.recordName, index, presets) ?: return emptyList()
                val resolvedRecord = registry.resolveRecord(indexed.qname)
                val propItems = indexed.decl.properties
                    .filter { it.name.name !in ctx.suppliedNames }
                    .map { decl ->
                        propertyDeclCompletionItem(
                            decl, index,
                            resolvedRecord?.properties?.find { it.name == decl.name.name },
                        )
                    }
                val activations = resolvedRecord
                    ?.let { activationItems(it, it.properties, ctx.suppliedNames, registry, index, presets) }
                    .orEmpty()
                (propItems + activations).sortedBy { it.label }
            }
        }
        is CompletionContext.ExtensionBody -> {
            val parent = ctx.parentBody
            val extension = resolveExtensionActivationScope(ctx.extensionBlockName, registry, presets)
            val records = if (extension == null) {
                recordCandidatesOf(parent, ctx.extensionBlockName, ctx.suppliedNames, registry, index, presets)
            } else emptyList()
            when {
                extension != null -> extensibleScopeItems(extension, extension.rootProperties, ctx.suppliedNames, registry, index, presets)
                records.isNotEmpty() -> mergedScopeItems(records, ctx.suppliedNames, registry, index, presets)
                else -> {
                    // Else the block can only be an op record (`docs/specs/composable-defaults-spec.md` §4).
                    // `bodyProperties` finds its property in a rule body as in a configuration body.
                    val containerType = containerTypedPropertyOf(parent, ctx.extensionBlockName, registry, index, presets)
                    if (containerType != null) OpRecordCompletions.forContainerType(containerType) else emptyList()
                }
            }
        }
        is CompletionContext.AnonymousElement -> {
            mergedScopeItems(
                anonChainCandidates(ctx.anchor, ctx.anonChain, registry, index, presets),
                ctx.suppliedNames, registry, index, presets,
            )
        }
        is CompletionContext.ValuePosition -> ctx.qualifiedPartial
            ?.let { QualifiedContinuation.items(it, qualifiedValueCandidates(ctx, registry, index, presets), sourceMap) }
            ?: valuePositionItems(ctx, registry, index, presets).replacingSymbol(ctx.symbolPartial, sourceMap)
        CompletionContext.NotInBody -> emptyList()
    }

    // region Top level
    private fun topLevelRootItems(registry: SchemaRegistry, index: SchemaIndex): List<CompletionItem> =
        registry.knownBlockNames()
            .mapNotNull { blockName ->
                val root = registry.resolveRoot(blockName) ?: return@mapNotNull null
                blockNameItem(root, index)
            }
            .sortedBy { it.label }

    /**
     * The candidates of a dotted partial ([CompletionContext.QualifiedPartial]) at the top level: each root whose
     * qualified block name names only that root ([SchemaRegistry.rootsAtTopLevel], `docs/specs/root-block-names.md`
     * §1.3). The candidates include a block name that roots of several packages share, since its qualified form is how
     * a top-level head reaches each root. A root in no package, or one whose package declares its block name twice, has
     * no qualified block name and is not a candidate. A declared qname is never a candidate, since a top-level head
     * names a block name (§2.1), and neither is a preset, whose name is bare.
     */
    private fun qualifiedTopLevelCandidates(registry: SchemaRegistry, index: SchemaIndex): List<QualifiedContinuation.Candidate> =
        registry.allRoots().mapNotNull { root ->
            val pkg = root.qname.parts.dropLast(1)
            val spelling = pkg + root.blockName
            if (pkg.isEmpty() || registry.rootsAtTopLevel(spelling).singleOrNull() !== root) return@mapNotNull null
            QualifiedContinuation.Candidate(spelling) { blockNameItem(root, index) }
        }
    // endregion

    // region Value positions
    /**
     * The slot that a value position completes. [property] is the property whose value the cursor is in, as
     * declared on the block that the cursor is in. [type] is the type of [property] taken through the
     * cursor's `[ … ]` path, such as the element type inside a list.
     */
    data class ValueSlot(val property: ResolvedProperty, val type: ResolvedType)

    /**
     * The [ValueSlot] of [ctx], or null when its block, its property or its `[ … ]` path does not resolve. It is the
     * slot of the items that [computeFor] returns at [ctx], since [computeFor] completes a value position from it.
     */
    fun valueSlotAt(
        ctx: CompletionContext.ValuePosition,
        registry: SchemaRegistry,
        index: SchemaIndex,
        presets: PresetTable,
    ): ValueSlot? {
        val property = cursorBlockProperties(ctx, registry, index, presets)?.find { it.name == ctx.propertyName } ?: return null
        return ValueSlot(property, walkBracketPath(property.type, ctx.bracketPath) ?: return null)
    }

    /**
     * Whether this slot, at a rule head, is the head of a named rule (`docs/specs/presets-spec.md` §4), and not of an
     * ambient rule (`docs/specs/defaults-as-typed-data.md` §3.1). Both slots walk down to [ResolvedDefaultRule], and
     * only the property's type, before the walk, separates a `[String: default]` map from a `[default]` list.
     */
    private val ValueSlot.isNamedRuleHead: Boolean get() = property.type is ResolvedMap

    /**
     * The items of [computeFor] at the value position [ctx] with no dotted partial
     * ([CompletionContext.ValuePosition.qualifiedPartial]), before [replacingSymbol].
     */
    private fun valuePositionItems(
        ctx: CompletionContext.ValuePosition,
        registry: SchemaRegistry,
        index: SchemaIndex,
        presets: PresetTable,
    ): List<CompletionItem> {
        val slot = valueSlotAt(ctx, registry, index, presets) ?: return emptyList()
        val type = slot.type
        val recordBranches = recordBranchesOf(type)
        return when (type) {
            // A rule head, an element of a `[default]` list or a value of a `[String: default]` map. The registry
            // accepts `default` at no other type position (`docs/specs/presets-spec.md` §2), so
            // `ValuePositionCompletions` never meets it.
            ResolvedDefaultRule -> when {
                // A compound head is a trait intersection, which the head of a named rule may not be
                // (`docs/specs/presets-spec.md` §4).
                slot.isNamedRuleHead && ctx.ruleHeadCompound -> emptyList()
                slot.isNamedRuleHead -> presetRuleHeadItems(registry, index, presets, ctx.ruleKeyName)
                ctx.ruleHeadCompound -> ruleHeadCompoundItems(registry, index, ctx.ruleHeadWritten)
                else -> ruleHeadItems(registry, index)
            }
            else -> {
                // The presets offered at the value depend on the rule body around it; see `RuleContext`.
                val ruleCtx = ruleContextOf(ctx.body, registry, index, presets)
                val presetItems = when (ruleCtx) {
                    RuleContext.Ambient -> emptyList()
                    is RuleContext.Named -> PresetItems.valueItems(presets, recordBranches)
                        .filter { it.label != ruleCtx.keyName }
                    RuleContext.None -> PresetItems.valueItems(presets, recordBranches)
                }
                (ValuePositionCompletions.forResolvedType(type, registry, index) + presetItems)
                    .sortedBy { it.label }
            }
        }
    }

    /**
     * These items, each with a `textEdit` that writes its insert text over the symbol literal [partial], from its `:`
     * to the cursor. The server gives the range, since only the probe reads a literal such as `:a.b` as one token. A
     * client splits it at the `:` or at the `.` by its rules for a word. For example, LSP4IJ turned `:a|` into `::a.b`
     * and `:a.b|` into `:a.:a.b`.
     *
     * Deliberate: every item gets the range, a symbol or not. A client filters an item against the text that its edit
     * covers. It filters an item with no edit against the word that its rules find, such as `a.`, `.` or nothing after
     * `:a.`. It would then offer a union's record scaffold, and insert it after the literal. With the same range on
     * every item, the client filters each item against `:a.`, and leaves out an item whose label is not a symbol.
     *
     * Deliberate: each item gets a [Range] of its own, and not one instance for all, since a [Range] is mutable.
     */
    private fun List<CompletionItem>.replacingSymbol(
        partial: CompletionContext.SymbolPartial?,
        sourceMap: SourceMap?,
    ): List<CompletionItem> {
        if (partial == null || sourceMap == null) return this
        for (item in this) {
            item.textEdit = eitherForLeft(TextEdit(partial.rangeIn(sourceMap), item.insertText ?: item.label))
        }
        return this
    }

    /**
     * The candidates of a dotted partial ([CompletionContext.QualifiedPartial]) at the value position [ctx]. Each is a
     * declaration that the resolver of the position resolves when it is written qualified. The candidates by position:
     *
     * - at the head of an ambient rule, those of [RuleHeads.qualifiedRuleHeadCandidates];
     * - at the continuation of its compound head, `A & b.|`, those of [RuleHeads.qualifiedCompoundCandidates];
     * - at the head of a named rule, those of [RuleHeads.qualifiedRuleHeadCandidates] that are not traits. A qualified
     *   head reads no preset, since a preset's name is bare (`docs/specs/presets-spec.md` §6.1);
     * - at a union, each record branch that its qualified typed head selects ([recordBranchNamed], the lookup of the
     *   evaluator), with the item of [ValuePositionCompletions.typedHeadItem].
     *
     * Deliberate: every other value has no candidate, since no qualified name is legal there, and a bare item would be
     * inserted after the dots. Such a value is a plain value, a value of a `Symbol` set, a map key, or a value of a
     * record type. A typed head selects a branch of a union (`README.md`, "Typed Record Definition"), and a
     * record-typed value refuses one. The anonymous scaffold that a bare partial is offered there has no name to
     * qualify.
     */
    private fun qualifiedValueCandidates(
        ctx: CompletionContext.ValuePosition,
        registry: SchemaRegistry,
        index: SchemaIndex,
        presets: PresetTable,
    ): List<QualifiedContinuation.Candidate> {
        val slot = valueSlotAt(ctx, registry, index, presets) ?: return emptyList()
        val type = slot.type
        return when {
            type == ResolvedDefaultRule -> when {
                slot.isNamedRuleHead && ctx.ruleHeadCompound -> emptyList()
                slot.isNamedRuleHead -> RuleHeads.qualifiedRuleHeadCandidates(registry)
                    .filterNot { it is RuleHeads.RuleHeadMatch.Trt }
                    .map { qualifiedRuleHeadCandidate(it, index) }
                ctx.ruleHeadCompound -> RuleHeads.qualifiedCompoundCandidates(registry, ctx.ruleHeadWritten)
                    .map { qualifiedRuleHeadCandidate(it, index) }
                else -> RuleHeads.qualifiedRuleHeadCandidates(registry).map { qualifiedRuleHeadCandidate(it, index) }
            }
            type is ResolvedUnion -> type.branches.filterIsInstance<ResolvedRecord>()
                .filter { it.qname.parts.size > 1 && type.recordBranchNamed(writtenHead(it.qname.parts)) === it }
                .map { QualifiedContinuation.Candidate(it.qname.parts) { ValuePositionCompletions.typedHeadItem(type, it, index) } }
            else -> emptyList()
        }
    }

    private fun qualifiedRuleHeadCandidate(match: RuleHeads.RuleHeadMatch, index: SchemaIndex) =
        QualifiedContinuation.Candidate(match.qname.parts) { ruleHeadCompletionItem(match.qname.last, match, index) }

    /**
     * [spelling] as the qualified name of a head written in a configuration, the form that [recordBranchNamed] reads.
     * Its offsets are [UNLOCATED], since [recordBranchNamed] compares it and nothing reports it.
     */
    private fun writtenHead(spelling: List<String>): ConfigQualifiedName =
        ConfigQualifiedName(spelling.map { Identifier(it, UNLOCATED, UNLOCATED) }, UNLOCATED, UNLOCATED)

    private const val UNLOCATED = -1

    /**
     * The records that a value of [type] can be: [type] itself when it is a record, or the record branches of a union.
     * They are the targets of the record-headed presets that the value can invoke (`docs/specs/presets-spec.md` §6.2).
     */
    private fun recordBranchesOf(type: ResolvedType): List<ResolvedRecord> = when (type) {
        is ResolvedRecord -> listOf(type)
        is ResolvedUnion -> type.branches.filterIsInstance<ResolvedRecord>()
        else -> emptyList()
    }
    // endregion

    // region Body items
    /**
     * The items of a body of [scope], whose properties are [properties]: each property that [suppliedNames] does not
     * hold, and the activations of [activationItems].
     */
    private fun extensibleScopeItems(
        scope: ExtensibleScope,
        properties: List<ResolvedProperty>,
        suppliedNames: Set<String>,
        registry: SchemaRegistry,
        index: SchemaIndex,
        presets: PresetTable,
    ): List<CompletionItem> {
        val ownerDecl = index.findScope(scope)?.decl
        val propItems = properties
            .filter { it.name !in suppliedNames }
            .map { propertyCompletionItem(it, scope, ownerDecl, index) }
        val activations = activationItems(scope, properties, suppliedNames, registry, index, presets)
        return (propItems + activations).sortedBy { it.label }
    }

    /**
     * The items of the block that the cursor is in, merged over every record of [candidates] that the block can still
     * be ([candidateRecords]). The evaluator reports a block that several branches accept as ambiguous
     * (`clarify with 'BranchName { ... }'`). With no item, the author would get no completion in the block where a key
     * must still separate the branches. The items say which branch each comes from.
     *
     * Each candidate gives its [extensibleScopeItems]. This function groups the items by label, and keeps the first of
     * each label. A name that two branches declare with different types keeps the snippet of the first branch.
     * `labelDetails.description` names each branch that offers the item, in the order of [candidates], which is branch
     * order. A value in such a block completes only where the branches agree ([agreedProperties]).
     *
     * A single candidate gives its [extensibleScopeItems] unmerged, and `description` keeps the trait that
     * [resolvedPropertyLabelDetails] writes there.
     */
    private fun mergedScopeItems(
        candidates: List<ResolvedRecord>,
        suppliedNames: Set<String>,
        registry: SchemaRegistry,
        index: SchemaIndex,
        presets: PresetTable,
    ): List<CompletionItem> {
        if (candidates.isEmpty()) return emptyList()
        candidates.singleOrNull()?.let {
            return extensibleScopeItems(it, it.properties, suppliedNames, registry, index, presets)
        }
        val byLabel = LinkedHashMap<String, CompletionItem>()
        val owners = LinkedHashMap<String, MutableList<String>>()
        for (candidate in candidates) {
            for (item in extensibleScopeItems(candidate, candidate.properties, suppliedNames, registry, index, presets)) {
                byLabel.getOrPut(item.label) { item }
                owners.getOrPut(item.label) { mutableListOf() } += candidate.qname.last
            }
        }
        for ((label, item) in byLabel) {
            val details = item.labelDetails ?: CompletionItemLabelDetails().also { item.labelDetails = it }
            details.description = owners.getValue(label).joinToString(", ")
        }
        return byLabel.values.sortedBy { it.label }
    }

    /**
     * The activations that a body of [scope] still offers: the extensions that apply to [scope], then the
     * extension-headed presets that apply to it. Both leave out the names of [activatedExtensionNames].
     */
    private fun activationItems(
        scope: ExtensibleScope,
        properties: List<ResolvedProperty>,
        suppliedNames: Set<String>,
        registry: SchemaRegistry,
        index: SchemaIndex,
        presets: PresetTable,
    ): List<CompletionItem> {
        val activated = activatedExtensionNames(suppliedNames, properties, scope, registry, presets)
        return extensionItems(scope, activated, registry, index) +
            PresetItems.activationItems(presets, scope, registry, activated)
    }

    private fun extensionItems(
        scope: ExtensibleScope,
        activated: Set<String>,
        registry: SchemaRegistry,
        index: SchemaIndex,
    ): List<CompletionItem> = registry.extensionsFor(scope)
        .filter { it.blockName !in activated }
        .map { extensionActivationItem(it, index) }

    /**
     * The names that no activation item in a body of [scope] offers: [suppliedNames], and the extensions that the
     * presets among them activate, by block name. Invoking a preset activates its target as writing the activation
     * does (`docs/specs/presets-spec.md` §6.2). An item for such an extension would lead to the evaluator's error of a
     * second activation.
     *
     * [suppliedNames] holds every name written in the body, also after the cursor. A name adds a block name when it is
     * a live preset ([PresetItems.liveTarget]) whose target is an extension that applies to [scope]. A name that
     * [properties] declares is an assignment and adds nothing. A preset of that name is live, since a property shadows
     * no preset (§5.1). A name that is the block name of an applicable extension is in the set already, and the
     * extension shadows a preset of that name. A root- or record-headed preset activates no extension.
     */
    private fun activatedExtensionNames(
        suppliedNames: Set<String>,
        properties: List<ResolvedProperty>,
        scope: ExtensibleScope,
        registry: SchemaRegistry,
        presets: PresetTable,
    ): Set<String> {
        if (presets.isEmpty || suppliedNames.isEmpty()) return suppliedNames
        val applicable = registry.extensionsFor(scope)
        if (applicable.isEmpty()) return suppliedNames
        val targets = mutableSetOf<String>()
        for (name in suppliedNames) {
            if (properties.any { it.name == name }) continue
            val ext = PresetItems.liveTarget(presets, name) as? ResolvedExtension ?: continue
            if (ext in applicable) targets += ext.blockName
        }
        return if (targets.isEmpty()) suppliedNames else suppliedNames + targets
    }
    // endregion

    // region Body properties
    /**
     * The properties of the scope that [body] is a body of, or null when its head does not resolve. The body of a rule
     * entry has the properties that its head targets ([ruleHeadProperties]).
     *
     * Each other arm that reads a head resolves it in the order of `docs/specs/presets-spec.md` §6.1. The schema names
     * of its position come first, and then the preset table. [resolveTopLevelScope], [resolveTypedRecordDecl] and
     * [resolveExtensionActivationScope] resolve them. The body that a preset heads then has the properties of its
     * target, as the body that a schema name heads does. A rule head reads no table (the `TODO` of
     * [ruleTargetPropertiesOf]), and the `ExtensionBody` arm reads a record-typed property after both (the `TODO` of
     * [resolveExtensionActivationScope]).
     */
    private fun bodyProperties(
        body: CompletionContext,
        registry: SchemaRegistry,
        index: SchemaIndex,
        presets: PresetTable,
    ): List<ResolvedProperty>? = when (body) {
        is CompletionContext.TopLevelBody -> resolveTopLevelScope(body.blockName, registry, presets)?.rootProperties
        is CompletionContext.TypedRecordValue ->
            if (isRuleEntry(body, registry, index, presets)) {
                ruleHeadProperties(body.compoundNames, registry)
            } else {
                resolveTypedRecordDecl(body.recordName, index, presets)
                    ?.let { registry.resolveRecord(it.qname) }
                    ?.properties
            }
        is CompletionContext.ExtensionBody -> {
            val parent = body.parentBody
            resolveExtensionActivationScope(body.extensionBlockName, registry, presets)?.rootProperties
                ?: recordTypedPropertyOf(parent, body.extensionBlockName, body.suppliedNames, registry, index, presets)
                    ?.properties
        }
        is CompletionContext.AnonymousElement -> resolveAnonChain(body.anchor, body.anonChain, registry, index, presets)?.properties
        else -> null
    }

    /**
     * The root that the top-level head [head] names, or else the target of the root-headed preset of that name
     * ([PresetItems.liveTarget], `docs/specs/presets-spec.md` §6.1). [head] is the head as written, which this function
     * reads as the evaluator does ([SchemaRegistry.rootAtTopLevel]). A qualified block name never reaches the table,
     * whose names are bare. A bare block name that several roots share selects no root, and still shadows a preset of
     * its name (`docs/specs/root-block-names.md` §2.2).
     *
     * TODO: Resolve the top-level head of a document that hosts the environment against roots only
     * (`docs/specs/presets-spec.md` §6.2). Today a root-headed preset of [presets] resolves at the top level of every
     * document, a settings document included, and its body completes.
     */
    private fun resolveTopLevelScope(head: String, registry: SchemaRegistry, presets: PresetTable): ResolvedRoot? =
        registry.rootAtTopLevel(head)
            ?: head.takeIf { '.' !in it && registry.rootsWithBlockName(it).isEmpty() }
                ?.let { PresetItems.liveTarget(presets, it) as? ResolvedRoot }

    /**
     * The extension that an `IDENT { … }` block named [blockName] activates. It is the only extension that declares
     * [blockName], whether it applies to the parent body or not. When no extension or several declare it, it is the
     * target of the extension-headed preset of that name ([PresetItems.liveTarget], `docs/specs/presets-spec.md` §6.1).
     * Each reader of such a block calls this function first.
     *
     * TODO: Read the block as the value of the parent body's property of that name, when there is one, as the
     * evaluator does. Today this function returns, even then, such an extension, which does not apply to the parent
     * body, or such a preset's target. The block then completes as the body of what it returns.
     */
    private fun resolveExtensionActivationScope(blockName: String, registry: SchemaRegistry, presets: PresetTable): ResolvedExtension? =
        registry.findExtensionsByBlockName(blockName).singleOrNull() ?: PresetItems.liveTarget(presets, blockName) as? ResolvedExtension

    /**
     * The declaration of the record that the typed head [recordName] names ([SchemaIndex.findRecordByWrittenName]), or
     * else of the target of the record-headed preset of that name ([PresetItems.liveTarget]). The order is that of
     * `docs/specs/presets-spec.md` §6.1. A qualified head names no preset, since the names of the table are bare. A
     * preset's name, such as `settingsDeps`, is not the name of its record, such as `Dependencies`. This function finds
     * the declaration by the qname of the record that the table gives ([SchemaIndex.findRecord]).
     *
     * Deliberate: it returns the declaration and not the [ResolvedRecord], since its callers read the parsed properties
     * of the declaration and resolve its qname.
     */
    private fun resolveTypedRecordDecl(
        recordName: String,
        index: SchemaIndex,
        presets: PresetTable,
    ): IndexedDecl<RecordDecl>? =
        index.findRecordByWrittenName(recordName)
            ?: (PresetItems.liveTarget(presets, recordName) as? ResolvedRecord)?.let { index.findRecord(it.qname) }

    /**
     * The record of the anonymous block at the end of [anonChain], walked from [body], or null when it does not resolve
     * to one record. It is the strict reading of [anonChainCandidates], which a parent body takes.
     */
    private fun resolveAnonChain(
        body: CompletionContext,
        anonChain: List<CompletionContext.AnonStep>,
        registry: SchemaRegistry,
        index: SchemaIndex,
        presets: PresetTable,
    ): ResolvedRecord? = anonChainCandidates(body, anonChain, registry, index, presets).singleOrNull()

    /**
     * Every record that the anonymous block at the end of [anonChain] can be, walked from [body]. Each step finds its
     * property in the properties reached so far, and walks the property's `[ … ]` path. It resolves the type there to
     * a record with the keys of the step ([CompletionContext.AnonStep]). A step before the last resolves strictly
     * ([resolveToRecord]), and the result is empty when it does not resolve. Only the last block is the block that the
     * cursor is in, and it may stay ambiguous ([candidateRecords]).
     */
    private fun anonChainCandidates(
        body: CompletionContext,
        anonChain: List<CompletionContext.AnonStep>,
        registry: SchemaRegistry,
        index: SchemaIndex,
        presets: PresetTable,
    ): List<ResolvedRecord> {
        if (anonChain.isEmpty()) return emptyList()
        var properties: List<ResolvedProperty>? = bodyProperties(body, registry, index, presets)
        for (i in 0 until anonChain.size - 1) {
            val step = anonChain[i]
            val outer = properties?.find { it.name == step.propertyName } ?: return emptyList()
            val leaf = walkBracketPath(outer.type, step.bracketPath) ?: return emptyList()
            properties = (resolveToRecord(leaf, step.suppliedKeys, registry) ?: return emptyList()).properties
        }
        val last = anonChain[anonChain.size - 1]
        val outer = properties?.find { it.name == last.propertyName } ?: return emptyList()
        return candidateRecords(walkBracketPath(outer.type, last.bracketPath), last.suppliedKeys, registry)
    }

    /**
     * The properties of the block that the cursor is in at the value position [ctx]. That block is at the end of
     * [CompletionContext.ValuePosition.anonChain] when the cursor came through a `[ … ]`, and is
     * [CompletionContext.ValuePosition.body] otherwise. It may stay ambiguous between the record branches of a union
     * when it is an anonymous block, or an `IDENT { … }` block that activates no extension. Its properties are then
     * those that its candidates agree on ([agreedProperties]). A top-level body, an extension's body and a typed record
     * each name one scope.
     *
     * Deliberate: this function wraps [bodyProperties] and does not change it. Every other block keeps the strict
     * reading of [bodyProperties], such as a parent body that a chain is walked from.
     */
    private fun cursorBlockProperties(
        ctx: CompletionContext.ValuePosition,
        registry: SchemaRegistry,
        index: SchemaIndex,
        presets: PresetTable,
    ): List<ResolvedProperty>? {
        if (ctx.anonChain.isNotEmpty()) {
            return agreedProperties(
                anonChainCandidates(ctx.body, ctx.anonChain, registry, index, presets),
                ctx.propertyName,
            )
        }
        val body = ctx.body
        if (body is CompletionContext.ExtensionBody &&
            resolveExtensionActivationScope(body.extensionBlockName, registry, presets) == null
        ) {
            return agreedProperties(
                recordCandidatesOf(body.parentBody, body.extensionBlockName, body.suppliedNames, registry, index, presets),
                ctx.propertyName,
            )
        }
        if (body is CompletionContext.AnonymousElement) {
            return agreedProperties(
                anonChainCandidates(body.anchor, body.anonChain, registry, index, presets),
                ctx.propertyName,
            )
        }
        return bodyProperties(body, registry, index, presets)
    }

    /**
     * The properties that [candidates] agree on at [propertyName]. One candidate gives all its properties. Several give
     * the property [propertyName] when each declares it with the same type, compared by [renderTypeName], and null
     * otherwise.
     *
     * Deliberate: unlike a property's name ([mergedScopeItems]), the property is not taken from one branch. A value
     * taken from one branch could be a literal that another branch rejects.
     */
    private fun agreedProperties(
        candidates: List<ResolvedRecord>,
        propertyName: String,
    ): List<ResolvedProperty>? {
        candidates.singleOrNull()?.let { return it.properties }
        if (candidates.isEmpty()) return null
        val declared = candidates.map { c -> c.properties.find { it.name == propertyName } ?: return null }
        val first = declared[0]
        val rendered = renderTypeName(first.type)
        return if (declared.all { renderTypeName(it.type) == rendered }) listOf(first) else null
    }
    // endregion

    // region Defaults rules
    /**
     * Whether the typed record [ctx] is a rule entry, in a `[default]` list or a `[String: default]` map
     * (`docs/specs/presets-spec.md` §4). It reads the type of the property that encloses [ctx]
     * ([CompletionContext.TypedRecordValue.enclosingPropertyName]), and no word of the text. Tooling derives a rule
     * from the type (`docs/specs/defaults-as-typed-data.md` §3.2). `defaults` and `presets` are ordinary names.
     */
    private fun isRuleEntry(
        ctx: CompletionContext.TypedRecordValue,
        registry: SchemaRegistry,
        index: SchemaIndex,
        presets: PresetTable,
    ): Boolean {
        val propName = ctx.enclosingPropertyName ?: return false
        val type = bodyProperties(ctx.parentBody, registry, index, presets)?.find { it.name == propName }?.type
        return (type is ResolvedList && type.element == ResolvedDefaultRule) ||
            (type is ResolvedMap && type.value == ResolvedDefaultRule)
    }

    /**
     * The kind of rule body that a completion position is in. The presets that the position offers depend on it. The
     * body of an ambient rule offers no preset, since a preset reference is legal only in the body of a named rule
     * (`docs/specs/presets-spec.md` §14). A body outside every rule offers the presets that it can invoke.
     */
    private sealed interface RuleContext {
        /** A position outside every rule body. */
        data object None : RuleContext

        /** A position in the body of an ambient rule, an element of a `[default]` list. */
        data object Ambient : RuleContext

        /**
         * A position in the body of a named rule, a value of a `[String: default]` map. [keyName] is the name of the
         * preset that the rule defines, or null when the probe did not read it, as for a quoted key. No item offers it,
         * since a reference to it would be a cycle of one name (`docs/specs/presets-spec.md` §14).
         */
        data class Named(val keyName: String?) : RuleContext
    }

    /**
     * The [RuleContext] of [body]. It walks the parent bodies up to the nearest rule entry, since a reference can be
     * nested at any depth in a rule body.
     */
    private fun ruleContextOf(
        body: CompletionContext,
        registry: SchemaRegistry,
        index: SchemaIndex,
        presets: PresetTable,
    ): RuleContext = when (body) {
        is CompletionContext.TypedRecordValue -> {
            val propName = body.enclosingPropertyName
            val type = propName?.let { bodyProperties(body.parentBody, registry, index, presets)?.find { p -> p.name == it }?.type }
            when {
                type is ResolvedList && type.element == ResolvedDefaultRule -> RuleContext.Ambient
                type is ResolvedMap && type.value == ResolvedDefaultRule -> RuleContext.Named(body.ruleKeyName)
                else -> ruleContextOf(body.parentBody, registry, index, presets)
            }
        }
        is CompletionContext.ExtensionBody -> ruleContextOf(body.parentBody, registry, index, presets)
        is CompletionContext.AnonymousElement -> ruleContextOf(body.anchor, registry, index, presets)
        else -> RuleContext.None
    }

    /**
     * The items in the body of the rule entry [ctx]: the properties that its head targets ([ruleTargetPropertiesOf]).
     * The items leave out a quotation-typed property, since a rule body may not assign one
     * (`docs/specs/presets-spec.md` §14). A head that [ruleTargetPropertiesOf] does not resolve offers nothing.
     *
     * The body of a named rule also offers the extension-headed presets that apply to the scope. A body references such
     * a preset with the syntax of an extension's activation (§14). These items leave out the names written in the body
     * and the rule's name ([RuleContext]).
     *
     * TODO: Offer the activations of the extensions that apply to the scope, which `DefaultsEntryResolver` in
     * `:xdl-defaults` accepts in a rule body. Today the body offers no extension.
     */
    private fun ruleEntryBodyItems(
        ctx: CompletionContext.TypedRecordValue,
        registry: SchemaRegistry,
        index: SchemaIndex,
        presets: PresetTable,
    ): List<CompletionItem> {
        val (scope, props) = ruleTargetPropertiesOf(ctx.compoundNames, registry) ?: return emptyList()
        val ownerDecl = scope?.let { index.findScope(it)?.decl }
        val propItems = props
            .filter { it.name !in ctx.suppliedNames && !it.type.containsDefaultRule() }
            .map { propertyCompletionItem(it, scope, ownerDecl, index) }
        val ruleCtx = ruleContextOf(ctx, registry, index, presets)
        val presetItems = if (scope != null && ruleCtx is RuleContext.Named) {
            PresetItems.activationItems(presets, scope, registry)
                .filter { it.label !in ctx.suppliedNames && it.label != ruleCtx.keyName }
        } else {
            emptyList()
        }
        return (propItems + presetItems).sortedBy { it.label }
    }

    private fun ruleHeadProperties(names: List<String>, registry: SchemaRegistry): List<ResolvedProperty>? =
        ruleTargetPropertiesOf(names, registry)?.second

    /**
     * The scope that a rule head targets, with its properties, or null when the head does not resolve. [names] holds
     * each component of the head as written. A solo head resolves by [RuleHeads.ruleHeadMatchesFor], and to null when
     * it matches several declarations. A compound head is a trait intersection, with the properties of its traits
     * ([RuleHeads.ruleHeadCompoundBodyProperties]). The scope of a trait head, solo or compound, is null, since a trait
     * is not an [ExtensibleScope].
     *
     * TODO: Resolve the head of a named rule that names another preset to the scope of that preset
     * (`docs/specs/presets-spec.md` §17.3), as `DefaultsEntryResolver.resolvePresetHead` in `:xdl-defaults` does. Today
     * this function reads no preset table, and the body of such a rule offers nothing.
     */
    private fun ruleTargetPropertiesOf(
        names: List<String>,
        registry: SchemaRegistry,
    ): Pair<ExtensibleScope?, List<ResolvedProperty>>? = if (names.size > 1) {
        RuleHeads.ruleHeadCompoundBodyProperties(names, registry)?.let { null to it }
    } else {
        RuleHeads.ruleHeadMatchesFor(names.single(), registry).singleOrNull()?.let { ruleHeadMatchTarget(it) }
    }

    private fun ruleHeadMatchTarget(match: RuleHeads.RuleHeadMatch): Pair<ExtensibleScope?, List<ResolvedProperty>> =
        when (match) {
            is RuleHeads.RuleHeadMatch.Root -> match.t to match.t.rootProperties
            is RuleHeads.RuleHeadMatch.Ext -> match.e to match.e.rootProperties
            is RuleHeads.RuleHeadMatch.Trt -> null to match.t.properties
            is RuleHeads.RuleHeadMatch.Rec -> match.r to match.r.declaredProperties
        }

    /**
     * The items at the head of an ambient rule, `defaults [ | ]`: the names that may be written in a solo head
     * ([SchemaRegistry.knownRuleHeadNames]). Each item is a snippet that opens the rule's body. A name that matches
     * more than one declaration gives no item, since its head would be ambiguous. The items keep a name already written
     * in the list, since a list may hold several rules for one scope.
     */
    private fun ruleHeadItems(registry: SchemaRegistry, index: SchemaIndex): List<CompletionItem> =
        registry.knownRuleHeadNames().mapNotNull { name ->
            RuleHeads.ruleHeadMatchesFor(name, registry).singleOrNull()?.let { ruleHeadCompletionItem(name, it, index) }
        }

    /**
     * The items at the head of a named rule, `presets [ k: | ]` (`docs/specs/presets-spec.md` §4):
     *
     * - each name of a root, an extension or a record that may be written in a head
     *   ([SchemaRegistry.knownConcreteRuleHeadNames]), when it matches one declaration;
     * - each live preset ([PresetItems.liveTarget]), which the head may refine (§17.3). [PresetItems.headItems] leaves
     *   out [ownName], the key of the rule.
     *
     * The head reads the schema names first and the preset table only when they match nothing
     * (`DefaultsEntryResolver.resolvePresetHead` in `:xdl-defaults`). The items are in label order, and not in that
     * order. A preset that a root, an extension or a record shadows is not live, and gives no item.
     *
     * Today [PresetItems.headItems] also offers a preset named after a trait, whose name at the head is an error (§4);
     * see its `TODO`.
     */
    private fun presetRuleHeadItems(
        registry: SchemaRegistry,
        index: SchemaIndex,
        presets: PresetTable,
        ownName: String?,
    ): List<CompletionItem> {
        val schemaItems = registry.knownConcreteRuleHeadNames().mapNotNull { name ->
            RuleHeads.ruleHeadMatchesFor(name, registry).singleOrNull()?.let { ruleHeadCompletionItem(name, it, index) }
        }
        if (presets.isEmpty) return schemaItems
        return (schemaItems + PresetItems.headItems(presets, ownName)).sortedBy { it.label }
    }

    /**
     * The items at the continuation of a compound head, `defaults [ A & | ]`: the traits of
     * [RuleHeads.ruleHeadCompoundCandidates], without those that the components [written] name.
     */
    private fun ruleHeadCompoundItems(registry: SchemaRegistry, index: SchemaIndex, written: List<String>): List<CompletionItem> =
        RuleHeads.ruleHeadCompoundCandidates(registry, written).map { ruleHeadCompletionItem(it.t.qname.last, it, index) }

    private fun ruleHeadCompletionItem(label: String, match: RuleHeads.RuleHeadMatch, index: SchemaIndex): CompletionItem {
        val (kind, detail, qname) = when (match) {
            is RuleHeads.RuleHeadMatch.Root -> Triple(CompletionItemKind.Class, "root ${match.t.qname.last}", match.t.qname)
            is RuleHeads.RuleHeadMatch.Ext -> Triple(CompletionItemKind.Module, "extension ${match.e.qname.last}", match.e.qname)
            is RuleHeads.RuleHeadMatch.Trt -> Triple(CompletionItemKind.Interface, "trait ${match.t.qname.last}", match.t.qname)
            is RuleHeads.RuleHeadMatch.Rec -> Triple(CompletionItemKind.Struct, "record ${match.r.qname.last}", match.r.qname)
        }
        return CompletionItem(label).apply {
            this.kind = kind
            insertTextFormat = InsertTextFormat.Snippet
            insertText = "$label " + ValueSnippets.OPEN_BLOCK
            this.detail = detail
            applyDocs(SchemaDecls.docsForQName(index, qname))
        }
    }
    // endregion

    // region Records and containers
    /**
     * The record of an `IDENT { … }` block that is the value of the property [blockName] of [parentBody]. This function
     * reads it strictly ([resolveToRecord]), with the keys [suppliedKeys] written in the block.
     */
    private fun recordTypedPropertyOf(
        parentBody: CompletionContext,
        blockName: String,
        suppliedKeys: Set<String>,
        registry: SchemaRegistry,
        index: SchemaIndex,
        presets: PresetTable,
    ): ResolvedRecord? {
        val parentProps = bodyProperties(parentBody, registry, index, presets) ?: return null
        return resolveToRecord(parentProps.find { it.name == blockName }?.type, suppliedKeys, registry)
    }

    /**
     * The type of the property [blockName] of [parentBody] when it is a list or a map. At such a type, an
     * `IDENT { … }` block is an op record (`docs/specs/composable-defaults-spec.md` §4).
     */
    private fun containerTypedPropertyOf(
        parentBody: CompletionContext,
        blockName: String,
        registry: SchemaRegistry,
        index: SchemaIndex,
        presets: PresetTable,
    ): ResolvedType? {
        val parentProps = bodyProperties(parentBody, registry, index, presets) ?: return null
        val type = parentProps.find { it.name == blockName }?.type ?: return null
        return type.takeIf { it is ResolvedList || it is ResolvedMap }
    }

    /**
     * Every record that a value of [type] can still be, given the keys [suppliedKeys] written in its block. For a
     * union, they are its record branches that accept every key, in branch order
     * ([SchemaRegistry.recordBranchAcceptsKeys]).
     *
     * [resolveToRecord] is the strict reading, whose record is the only element of this list when there is one
     * ([SchemaRegistry.selectUniqueBestRecordBranch]). Only the block that the cursor is in merges its candidates.
     *
     * Deliberate: a step of a chain before the last, and a parent body, take the strict reading. A branch guessed there
     * would give a nested body the wrong scope.
     *
     * A union with one record branch gives that branch only when it accepts [suppliedKeys], unlike the evaluator; see
     * [SchemaRegistry.selectUniqueBestRecordBranch].
     */
    private fun candidateRecords(
        type: ResolvedType?,
        suppliedKeys: Set<String>,
        registry: SchemaRegistry,
    ): List<ResolvedRecord> = when (type) {
        is ResolvedRecord -> listOf(type)
        is ResolvedUnion -> type.branches.filterIsInstance<ResolvedRecord>()
            .filter { registry.recordBranchAcceptsKeys(suppliedKeys, it) }
        else -> emptyList()
    }

    /**
     * The [candidateRecords] of an `IDENT { … }` block that is the value of the property [blockName] of [parentBody].
     * It is empty when that property is neither record- nor union-typed, as at an op record
     * ([containerTypedPropertyOf]).
     */
    private fun recordCandidatesOf(
        parentBody: CompletionContext,
        blockName: String,
        suppliedKeys: Set<String>,
        registry: SchemaRegistry,
        index: SchemaIndex,
        presets: PresetTable,
    ): List<ResolvedRecord> {
        val parentProps = bodyProperties(parentBody, registry, index, presets) ?: return emptyList()
        return candidateRecords(parentProps.find { it.name == blockName }?.type, suppliedKeys, registry)
    }

    /** The strict reading of [candidateRecords]: its only record, or null. */
    private fun resolveToRecord(
        type: ResolvedType?,
        suppliedKeys: Set<String>,
        registry: SchemaRegistry,
    ): ResolvedRecord? = when (type) {
        is ResolvedRecord -> type
        is ResolvedUnion -> registry.selectUniqueBestRecordBranch(type, suppliedKeys)
        else -> null
    }

    /**
     * The type that [bracketPath] reaches in [type] ([CompletionContext.ValuePosition.bracketPath]), or null when the
     * path does not fit [type].
     */
    private fun walkBracketPath(type: ResolvedType, bracketPath: List<Boolean>): ResolvedType? {
        var current: ResolvedType = type
        for (afterColon in bracketPath) {
            current = if (afterColon) {
                (current as? ResolvedMap)?.value ?: return null
            } else when (current) {
                is ResolvedList -> current.element
                is ResolvedMap -> current.key
                else -> return null
            }
        }
        return current
    }
    // endregion

    // region Item builders
    /**
     * Sets this item to insert the property name [name] and a space, and to ask the client to re-open the completion
     * popup ([ClientCommands.TRIGGER_SUGGEST]). The popup then offers the items of every branch of the property's union
     * type at the value position ([ValuePositionCompletions]). A client that does not run the command leaves the caret
     * at the value position.
     *
     * Deliberate: the item does not insert a value of the first branch, which [ValueSnippets.forResolvedType] gives. A
     * union has no single shape of value, and for a record branch that value is an anonymous block that the author
     * must then undo.
     *
     * Deliberate: the item is plain text, and not a `name $0` snippet. A client's template engine inserts a snippet.
     * In IntelliJ, that engine dropped the trailing space, and the popup re-opened at the property's name. VS Code kept
     * the space.
     */
    private fun CompletionItem.deferValue(name: String) {
        insertText = "$name "
        insertTextFormat = InsertTextFormat.PlainText
        command = ClientCommands.triggerSuggest()
    }

    private fun propertyCompletionItem(
        prop: ResolvedProperty,
        ownerScope: ExtensibleScope?,
        ownerDecl: TopLevelDecl?,
        index: SchemaIndex,
    ): CompletionItem =
        CompletionItem(prop.name).apply {
            kind = CompletionItemKind.Property
            insertTextFormat = InsertTextFormat.Snippet
            if (prop.type is ResolvedUnion) deferValue(prop.name)
            else insertText = prop.name + " " + ValueSnippets.forResolvedType(prop.type)
            detail = resolvedPropertyDetail(prop, ownerScope)
            labelDetails = resolvedPropertyLabelDetails(prop, ownerScope)
            sortText = propertySortText(prop.optional, prop.default != null, prop.name)
            applyDocs(SchemaDecls.docsForPropertyItem(prop.name, prop.type, ownerDecl, ownerScope, index))
        }

    private fun extensionActivationItem(extension: ResolvedExtension, index: SchemaIndex): CompletionItem =
        CompletionItem(extension.blockName).apply {
            kind = CompletionItemKind.Module
            insertTextFormat = InsertTextFormat.Snippet
            insertText = extension.blockName + " " + ValueSnippets.OPEN_BLOCK
            detail = "extension ${extension.qname.last}"
            sortText = SortTier.EXTENSION + extension.blockName
            applyDocs(SchemaDecls.docsForQName(index, extension.qname))
        }

    private fun blockNameItem(root: ResolvedRoot, index: SchemaIndex): CompletionItem =
        CompletionItem(root.blockName).apply {
            kind = CompletionItemKind.Class
            insertTextFormat = InsertTextFormat.Snippet
            insertText = root.blockName + " " + ValueSnippets.OPEN_BLOCK
            detail = "root ${root.qname.last}"
            applyDocs(SchemaDecls.docsForQName(index, root.qname))
        }

    /**
     * The item of the property declaration [decl] in a typed record's body, read from the parsed [RecordDecl]. Its
     * documentation is from steps 1 and 3 of [SchemaDecls.docsForPropertyItem], the property's own or else its declared
     * type's, since it reads no resolved type.
     *
     * [resolved] is the resolved property of [decl], or null when the record does not resolve, as while it is edited.
     * The item reads it only to defer the value of a union-typed property ([deferValue]). A surface [TypeRef] has the
     * same form for a union alias as for any other named type.
     */
    private fun propertyDeclCompletionItem(
        decl: PropertyDecl,
        index: SchemaIndex,
        resolved: ResolvedProperty? = null,
    ): CompletionItem =
        CompletionItem(decl.name.name).apply {
            kind = CompletionItemKind.Property
            insertTextFormat = InsertTextFormat.Snippet
            if (resolved?.type is ResolvedUnion) deferValue(decl.name.name)
            else insertText = decl.name.name + " " + ValueSnippets.forSurfaceTypeExpr(decl.type)
            detail = surfacePropertyDetail(decl)
            labelDetails = surfacePropertyLabelDetails(decl)
            sortText = propertySortText(decl.optional, decl.default != null, decl.name.name)
            applyDocs(SchemaDecls.docsForPropertyItem(decl, resolvedType = null, index = index))
        }

    /**
     * The tiers of a body item's `sortText`, in the order that a client lists them: required, defaulted and optional
     * properties, then extension activations. A client sorts the items by `sortText`, and not in the order of the
     * response, which is by label. Each tier is one character, so that the label after it orders the items of a tier.
     */
    private object SortTier {
        const val REQUIRED = "0"
        const val DEFAULTED = "1"
        const val OPTIONAL = "2"
        const val EXTENSION = "3"
    }

    private fun propertySortText(optional: Boolean, hasDefault: Boolean, label: String): String {
        val tier = when {
            optional -> SortTier.OPTIONAL
            hasDefault -> SortTier.DEFAULTED
            else -> SortTier.REQUIRED
        }
        return tier + label
    }

    internal fun resolvedPropertyDetail(prop: ResolvedProperty, scope: ExtensibleScope?): String {
        val type = renderTypeName(prop.type)
        val tail = detailTail(prop.optional, prop.default)
        val provenance = scope?.let { SchemaDecls.contributingTraitName(prop.name, it) }
            ?.let { " (from $it)" }.orEmpty()
        return truncate(type + tail + provenance, MAX_DETAIL_LENGTH)
    }

    /**
     * The `detail` of the item of the property declaration [decl], as [resolvedPropertyDetail] writes it, with no
     * trait. Today a typed record's body offers only the record's own declarations; see the `TODO` in [computeFor].
     */
    internal fun surfacePropertyDetail(decl: PropertyDecl): String {
        val type = renderTypeExpr(decl.type)
        val tail = detailTail(decl.optional, decl.default)
        return truncate(type + tail, MAX_DETAIL_LENGTH)
    }

    /**
     * The `labelDetails` of a resolved property item: its type as `detail`, and the trait that supplies it as
     * `description` ([SchemaDecls.contributingTraitName]). They are for a client that renders them beside the label.
     */
    private fun resolvedPropertyLabelDetails(
        prop: ResolvedProperty,
        scope: ExtensibleScope?,
    ): CompletionItemLabelDetails = CompletionItemLabelDetails().apply {
        detail = ": " + renderTypeName(prop.type) + detailTail(prop.optional, prop.default)
        scope?.let { SchemaDecls.contributingTraitName(prop.name, it) }?.let { description = "from $it" }
    }

    /** The same as [resolvedPropertyLabelDetails] for the property declaration [decl], with no trait. */
    private fun surfacePropertyLabelDetails(decl: PropertyDecl): CompletionItemLabelDetails =
        CompletionItemLabelDetails().apply {
            detail = ": " + renderTypeExpr(decl.type) + detailTail(decl.optional, decl.default)
        }

    /**
     * The text after a property's type in an item's `detail`. A property is optional or has a default, never both,
     * since the parser of the schema language rejects a default on an optional property.
     */
    private fun detailTail(optional: Boolean, default: LiteralValue?): String = when {
        optional -> "?"
        default != null -> " = ${renderParserLiteral(default)}"
        else -> ""
    }

    /**
     * The literal [lit] as it is written in a schema, a string escaped as [xdl.eval.renderResolvedLiteral] escapes one.
     */
    private fun renderParserLiteral(lit: LiteralValue): String = when (lit) {
        is BoolLiteral -> lit.value.toString()
        is IntLiteral -> lit.value.toString()
        is FloatLiteral -> renderDouble(lit.value)
        is StringLiteral -> renderEscapedString(lit.value)
        is SymbolLiteral -> ":${lit.value}"
    }

    private fun renderEscapedString(s: String): String {
        val out = StringBuilder(s.length + 2)
        out.append('"')
        for (c in s) when (c) {
            '\\' -> out.append("\\\\")
            '"' -> out.append("\\\"")
            '\n' -> out.append("\\n")
            '\r' -> out.append("\\r")
            '\t' -> out.append("\\t")
            else -> out.append(c)
        }
        out.append('"')
        return out.toString()
    }

    private const val MAX_DETAIL_LENGTH = 80

    private fun truncate(s: String, max: Int): String =
        if (s.length <= max) s else s.take(max - 1) + "…"
    // endregion
}
