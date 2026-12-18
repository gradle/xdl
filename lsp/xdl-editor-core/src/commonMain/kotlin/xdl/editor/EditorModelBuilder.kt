package xdl.editor

import xdl.data.ast.Block
import xdl.data.ast.BoolValue
import xdl.data.ast.ConfigFile
import xdl.data.ast.FloatValue
import xdl.data.ast.IdentifierValue
import xdl.data.ast.IntValue
import xdl.data.ast.ListValue
import xdl.data.ast.MapEntry
import xdl.data.ast.NamedBlock
import xdl.data.ast.AnonymousBlock
import xdl.data.ast.headText
import xdl.data.ast.MapValue
import xdl.data.ast.PropertyAssignment
import xdl.data.ast.StringValue
import xdl.data.ast.SymbolValue
import xdl.data.ast.Value
import xdl.conventions.UnionBranchLabels
import xdl.editor.model.BranchShape
import xdl.editor.model.ClassRef
import xdl.editor.model.ContainerShape
import xdl.editor.model.Control
import xdl.editor.model.HeadKind
import xdl.editor.model.RuleInfo
import xdl.editor.model.EditorModel
import xdl.editor.model.Location
import xdl.editor.model.ModelState
import xdl.editor.model.Node
import xdl.editor.model.NodeKind
import xdl.editor.model.NodeState
import xdl.editor.model.Plane
import xdl.editor.model.PresetChoice
import xdl.editor.model.PresetHeadKind
import xdl.editor.model.Range
import xdl.editor.model.RootChoice
import xdl.editor.model.Source
import xdl.editor.model.SourceKind
import xdl.editor.model.TypeInfo
import xdl.eval.CleanMapEntry
import xdl.eval.CompositionOp
import xdl.eval.CompositionOrigin
import xdl.eval.DiagnosticCodes
import xdl.eval.DiagnosticData
import xdl.eval.EffectiveComposedList
import xdl.eval.EffectiveDefaultsEntry
import xdl.eval.ResolvedTrait
import xdl.eval.recordBranchNamed
import xdl.defaults.PresetTable
import xdl.eval.EffectiveComposedMap
import xdl.eval.EffectiveList
import xdl.eval.EffectiveMap
import xdl.eval.EffectivePoison
import xdl.eval.EffectivePrimitive
import xdl.eval.EffectiveProperty
import xdl.eval.EffectiveRecord
import xdl.eval.EvalError
import xdl.eval.DefaultsCell
import xdl.eval.EffectiveExtension
import xdl.eval.EffectiveValue
import xdl.eval.PathNode
import xdl.eval.MapComposedCell
import xdl.eval.ListComposedCell
import xdl.eval.EffectiveContainerContribution
import xdl.eval.ContainerContribution
import xdl.eval.ScopeKey
import xdl.eval.RecordPresenceCell
import xdl.eval.ResolvedDefault
import xdl.eval.EvaluationResult
import xdl.eval.Evaluator
import xdl.eval.ExtensibleScope
import xdl.eval.PoisonedMapEntry
import xdl.eval.PrimitiveKind
import xdl.eval.PrimitiveValue
import xdl.eval.QName
import xdl.eval.RegistryWarning
import xdl.eval.Provenance
import xdl.eval.ResolvedComparison
import xdl.eval.ResolvedComparisonOp
import xdl.eval.ResolvedDefaultRule
import xdl.eval.ResolvedExtension
import xdl.eval.ResolvedFloatLiteral
import xdl.eval.ResolvedIntLiteral
import xdl.eval.ResolvedList
import xdl.eval.ResolvedLiteral
import xdl.eval.ResolvedMap
import xdl.eval.ResolvedMatches
import xdl.eval.ResolvedPredicateSubject
import xdl.eval.ResolvedPrimitive
import xdl.eval.ResolvedProperty
import xdl.eval.ResolvedRangeMembership
import xdl.eval.ResolvedRecord
import xdl.eval.ResolvedRefinement
import xdl.eval.ResolvedRoot
import xdl.eval.ResolvedSetMembership
import xdl.eval.ResolvedType
import xdl.eval.ResolvedUnion
import xdl.eval.SchemaRegistry
import xdl.eval.WindowClip
import xdl.eval.declaredProperties
import xdl.eval.renderPrimitiveLiteral
import xdl.eval.renderResolvedLiteral
import xdl.eval.renderTypeName
import xdl.defaults.Contribution
import xdl.defaults.PresetLayer
import xdl.lsp.PresetItems
import xdl.lsp.SchemaDecls
import xdl.lsp.SchemaIndex
import xdl.lsp.joinDocs
import xdl.schema.ast.BoolLiteral
import xdl.schema.ast.DocComment
import xdl.schema.ast.FloatLiteral
import xdl.schema.ast.IntLiteral
import xdl.schema.ast.LiteralValue
import xdl.schema.ast.StringLiteral
import xdl.schema.ast.SymbolLiteral
import xdl.text.SourceMap

/**
 * The builder of the visual editor's model of one document (`docs/specs/visual-editor-model.md` §1). It joins the
 * schema scope, the written AST, the effective tree and the diagnostics into the model.
 */
object EditorModelBuilder {

    /**
     * The offsets of a value that the builder makes from the cells of a preset's layer, which has no range in this
     * document. As the name offsets of a property, they mark a ghost ([EffectiveProperty.nameLoc]).
     */
    private const val UNLOCATED = -1

    // region Model of a document

    /**
     * The model of [file].
     *
     * [index] supplies the docs of the schemas' declarations. Without it, the model has none of their docs or display
     * names. It keeps the `///` docs of a union's branches, of the rules and of the presets. [presets] is the preset
     * table that the document is evaluated against (`docs/specs/visual-editor-model.md` §9). Without it, the model
     * offers no presets. [defaultsErrors] and [defaultsWarnings] are the errors and the W-class warnings of the
     * defaults composition that are located in this document. The warnings of the evaluation come with [result]
     * (§11). [classRefs] gives the symbol slots that name a JVM class ([ClassRefSlots]). [presetSources] are the
     * contributions that [presets] was composed from. The builder reads in their rules which preset an inherited value
     * invokes where it is defined (§9). Without them, it reads only the rules of this document.
     *
     * TODO: Give the source `PRESET` to a composed container whose contributions are all of one preset (§6). Today
     * its source is `USER_DEFAULT`, with the preset's name in `preset`, so the dump labels it `(<layer> default)`
     * over elements labelled with the preset.
     *
     * TODO: Read an activation in a rule body as the builder reads one in a configuration (§8.3). There, a written
     * property that the scope declares is never an activation. Today the builder reads a written property whose name
     * is also a live ([PresetItems.liveTarget]) extension-headed preset as that extension's activation as well.
     *
     * TODO: Give a required leaf of a record not written in this document only the missing-property error about
     * that leaf (§3). Today such a leaf, in a record that a rule projects, shows each missing-property error anywhere
     * in the document about a property of that name.
     */
    fun build(
        registry: SchemaRegistry,
        file: ConfigFile,
        sourceMap: SourceMap,
        result: EvaluationResult,
        index: SchemaIndex? = null,
        defaultsErrors: List<EvalError> = emptyList(),
        presets: PresetTable = PresetTable.EMPTY,
        defaultsWarnings: List<RegistryWarning> = emptyList(),
        classRefs: ClassRefSlots = ClassRefSlots.NONE,
        presetSources: List<Contribution> = emptyList(),
    ): EditorModel = buildIndexed(registry, file, sourceMap, result, index, defaultsErrors, presets, defaultsWarnings, classRefs, presetSources).model

    /**
     * The model, with the [anchors] from which the edit planner edits each node, by node id.
     *
     * [inactive] maps the id of every node under an `AVAILABLE` extension to the id of that extension. The model
     * shows the schema there, read-only until the extension is activated (`docs/specs/visual-editor-model.md` §10).
     * [unset] maps the id of every node under an unset record to the id of that record's property (§13). The record
     * is unset when it is not written in this document and it has no value. Such a node is read-only until the record
     * is added.
     */
    internal class Indexed(val model: EditorModel, val anchors: Map<String, Anchor>, val inactive: Map<String, String> = emptyMap(), val unset: Map<String, String> = emptyMap())

    internal fun buildIndexed(
        registry: SchemaRegistry,
        file: ConfigFile,
        sourceMap: SourceMap,
        result: EvaluationResult,
        index: SchemaIndex? = null,
        defaultsErrors: List<EvalError> = emptyList(),
        presets: PresetTable = PresetTable.EMPTY,
        defaultsWarnings: List<RegistryWarning> = emptyList(),
        classRefs: ClassRefSlots = ClassRefSlots.NONE,
        presetSources: List<Contribution> = emptyList(),
    ): Indexed {
        val definition = result.definition ?: return Indexed(noDefinition(registry, file, sourceMap, index, presets, classRefs), anchors = emptyMap())
        val body = file.bodies.single()
        val warnings = result.warnings.map { Located(it.loc, it.endLoc, it.message) } +
            defaultsWarnings.map { Located(it.loc, it.endLoc, it.message) }
        val rootPreset = body.simpleName?.name?.takeIf { name ->
            registry.rootsWithBlockName(name).isEmpty() && PresetItems.liveTarget(presets, name) === definition.root
        }
        val walk = Walk(registry, sourceMap.text, result.errors + defaultsErrors, warnings, index, presets, classRefs, rootPreset, file, presetSources)
        val docs = walk.declDocs(definition.root)
        val built = Node(
            id = Node.ROOT_ID,
            kind = NodeKind.ROOT,
            name = definition.blockName,
            displayName = docs.displayName,
            docs = docs.description,
            summary = docs.summary,
            state = NodeState.ACTIVE,
            type = TypeInfo(definition.root.qname.last, Control.Record),
            written = Range(body.loc, body.endLoc),
            declaredAt = declaration(definition.root),
            children = walk.body(definition.root, definition.record, body, prefix = "", editable = true),
            presetApplied = rootPreset,
        )
        val root = withWarnings(built, warnings)
        val rootPresets = if (hostsRules(body, definition.root)) emptyList() else PresetItems.rootLayers(presets).map(::presetChoice)
        return Indexed(EditorModel(ModelState.CURRENT, root, roots = rootChoices(registry, walk), rootPresets = rootPresets), walk.anchors, walk.inactive, walk.unset)
    }

    /**
     * Whether a quotation slot of [root] is written in [body], such as `presets [ … ]` or `defaults [ … ]`, and so
     * the body hosts rules. Such a document applies no root preset, since its head resolves only against roots
     * (`docs/specs/presets-spec.md` §6.2). A root that only declares such a slot applies a root preset as any other
     * root does.
     */
    private fun hostsRules(body: NamedBlock, root: ResolvedRoot): Boolean = body.properties.any { a ->
        root.declaredProperties.firstOrNull { it.name == a.name.name }?.let { ruleSlotKind(it.type) != null } == true
    }

    /** A warning's range in the document and its message. */
    private class Located(val loc: Int, val endLoc: Int, val message: String)

    private fun Range.holds(loc: Int, endLoc: Int): Boolean = loc >= start && endLoc <= end

    /**
     * [root] with each of [warnings] on the innermost node whose written range holds it, else on [root]
     * (`docs/specs/visual-editor-model.md` §11).
     */
    private fun withWarnings(root: Node, warnings: List<Located>): Node {
        if (warnings.isEmpty()) return root
        val byNode = HashMap<Node, MutableList<String>>()
        for (w in warnings) {
            var at = root
            while (true) {
                at = at.children.firstOrNull { c -> c.written?.holds(w.loc, w.endLoc) == true } ?: break
            }
            byNode.getOrPut(at) { mutableListOf() } += w.message
        }
        fun place(node: Node): Node {
            val own = byNode[node]
            val children = if (node.children.isEmpty()) node.children else node.children.map(::place)
            return if (own == null && children == node.children) node else node.copy(warnings = node.warnings + own.orEmpty(), children = children)
        }
        return place(root)
    }

    /**
     * [layer] as a choice of the model (`docs/specs/visual-editor-model.md` §9), with its docs split by [SplitDocs].
     */
    internal fun presetChoice(layer: PresetLayer): PresetChoice {
        val docs = SplitDocs.ofText(layer.doc)
        val kind = when (layer.scope) {
            is ResolvedRoot -> PresetHeadKind.ROOT
            is ResolvedExtension -> PresetHeadKind.EXTENSION
            is ResolvedRecord -> PresetHeadKind.RECORD
        }
        return PresetChoice(layer.name, docs.displayName, docs.summary, PresetItems.targetName(layer.scope), kind)
    }

    /**
     * The model of a document with no definition. Only an empty document, one with no top-level body, offers the roots
     * and root presets that it can start with (`docs/specs/visual-editor-edits.md` §6.2). Any other, such as a
     * document with several bodies or an unknown or shared block name, offers none until its text is fixed.
     */
    private fun noDefinition(registry: SchemaRegistry, file: ConfigFile, sourceMap: SourceMap, index: SchemaIndex?, presets: PresetTable, classRefs: ClassRefSlots): EditorModel {
        if (file.bodies.isNotEmpty()) return EditorModel(ModelState.NO_DEFINITION, null)
        val walk = Walk(registry, sourceMap.text, errors = emptyList(), warnings = emptyList(), index, presets, classRefs, rootPreset = null)
        return EditorModel(ModelState.NO_DEFINITION, null, roots = rootChoices(registry, walk), rootPresets = PresetItems.rootLayers(presets).map(::presetChoice))
    }

    /** The roots that `switchRoot` offers, each with its spelling (`docs/specs/visual-editor-edits.md` §6.1). */
    private fun rootChoices(registry: SchemaRegistry, walk: Walk): List<RootChoice> = registry.allRoots().mapNotNull { r ->
        val spelling = if (registry.resolveRoot(r.blockName) === r) r.blockName else registry.qualifiedBlockNameOf(r) ?: return@mapNotNull null
        val docs = walk.declDocs(r)
        RootChoice(r.blockName, spelling, docs.displayName, docs.summary)
    }

    // endregion

    /**
     * The walk over a document that builds the nodes of its model, and fills [anchors], [inactive] and [unset] on the
     * way. [errors] and [warnings] are those of the evaluation and of the defaults composition that are located in
     * this document.
     */
    private class Walk(
        val registry: SchemaRegistry,
        val text: String,
        val errors: List<EvalError>,
        val warnings: List<Located>,
        val index: SchemaIndex?,
        val presets: PresetTable,
        val classRefs: ClassRefSlots,
        /**
         * The root preset that the top-level head applies, if any. Its bundle keeps an activation that is written over
         * in this document, so [activatedBy] reads its layer.
         */
        val rootPreset: String?,
        /** The document, in which [inheritedValuePreset] reads an assignment that no contribution holds. */
        val file: ConfigFile? = null,
        /** The contributions that [presets] was composed from; see [build]. */
        val presetSources: List<Contribution> = emptyList(),
    ) {

        val anchors = mutableMapOf<String, Anchor>()

        /** The [Indexed.inactive] map that the walk fills. */
        val inactive = mutableMapOf<String, String>()

        /** The id of the `AVAILABLE` extension whose schema the walk shows, while it builds its children. */
        private var inactiveOwner: String? = null

        /** The [Indexed.unset] map that the walk fills. */
        val unset = mutableMapOf<String, String>()

        /** The id of the unset record property whose schema the walk shows, while it builds its children. */
        private var unsetOwner: String? = null

        /** Whether the walk shows a schema with nothing written, under an available extension or an unset record. */
        private val showingSchema: Boolean get() = inactiveOwner != null || unsetOwner != null

        /**
         * The key of the preset whose body the walk builds, or null in a `[default]` rule. The body offers every preset
         * except this preset, since invoking it would be a cycle of one preset (`docs/specs/presets-spec.md` §14).
         */
        private var ruleOwnKey: String? = null

        /** The base preset that a head refinement inherits, while the walk builds the top-level body of the rule. */
        private var ruleInherited: BasePreset? = null

        /** The preset [name] that a refined head names as its base, and the [scope] that the head resolves to. */
        private class BasePreset(val name: String, val scope: ExtensibleScope)

        /** An activation that the base preset [preset] makes, with its [layer] and the [node] of its cells there. */
        private class InheritedActivation(val preset: String, val layer: PresetLayer, val node: PathNode)

        // region Configuration body

        fun declDocs(scope: ExtensibleScope): SplitDocs = declDocs(scope.qname)

        private fun declDocs(qname: QName): SplitDocs = SplitDocs.of(index?.let { SchemaDecls.docsForQName(it, qname) }.orEmpty())

        fun propertyDocs(rp: ResolvedProperty, scope: ExtensibleScope): SplitDocs =
            SplitDocs.of(index?.let { SchemaDecls.docsForProperty(rp.name, it.findScope(scope)?.decl, scope, it) }.orEmpty())

        /**
         * The property and extension nodes of [scope].
         *
         * [editable] is false where nothing is removable or restorable (`docs/specs/visual-editor-edits.md` §7.1).
         * That is under a list element or a map entry not written in this document, and in a schema shown with
         * nothing written. [foreign] is the source of the inherited element or entry that the body belongs to. The
         * leaves of such an element have `Config` provenance, since the evaluator evaluates a default's value in a
         * container as written. With [foreign], this function gives them the element's source, and not this document's.
         */
        fun body(scope: ExtensibleScope, record: EffectiveRecord?, written: Block?, prefix: String, editable: Boolean, foreign: Source? = null): List<Node> {
            val writtenProps = written?.properties.orEmpty()
            val properties = scope.declaredProperties.map { rp ->
                val effective = record?.properties?.firstOrNull { it.name == rp.name }
                val assignment = writtenProps.firstOrNull { it.name.name == rp.name }
                anchors[prefix + rp.name] = Anchor.Slot(scope, written, prefix, rp, extension = null, effective, assignment)
                inactiveOwner?.let { inactive[prefix + rp.name] = it }
                unsetOwner?.let { unset[prefix + rp.name] = it }
                property(rp, scope, effective, assignment, written, prefix, editable, foreign)
            }
            val extensions = registry.extensionsFor(scope).map { ext ->
                // An activation written as the invocation of an extension-headed preset is this extension's
                // (`docs/specs/visual-editor-model.md` §9).
                val assignment = writtenProps.firstOrNull { it.name.name == ext.blockName }
                    ?: writtenProps.firstOrNull { a ->
                        scope.declaredProperties.none { it.name == a.name.name } && PresetItems.liveTarget(presets, a.name.name) === ext
                    }
                anchors[prefix + ext.blockName] = Anchor.Slot(scope, written, prefix, property = null, ext, effective = null, assignment)
                inactiveOwner?.let { inactive[prefix + ext.blockName] = it }
                unsetOwner?.let { unset[prefix + ext.blockName] = it }
                extension(ext, scope, record, assignment, prefix, editable, foreign)
            }
            return properties + extensions
        }

        private fun property(rp: ResolvedProperty, scope: ExtensibleScope, effective: EffectiveProperty?, written: PropertyAssignment?, block: Block?, prefix: String, editable: Boolean, foreign: Source?): Node {
            val id = prefix + rp.name
            val writtenRange = written?.let { Range(it.name.loc, it.value.endLoc) }
            val diagnostics = when {
                // Nothing is written under an available extension or an unset record, and no error can be about it.
                showingSchema -> emptyList()
                writtenRange != null -> messagesWithin(writtenRange)
                effective == null && !rp.optional -> missingMessages(rp.name, block)
                else -> emptyList()
            }
            val foreignConfig = foreign != null && effective?.provenance == Provenance.Config
            val state = when {
                foreignConfig -> NodeState.INHERITED
                effective != null && effective.provenance == Provenance.Config -> NodeState.SET_HERE
                effective != null && effective.provenance == Provenance.Composed && written != null -> NodeState.SET_HERE
                effective != null -> NodeState.INHERITED
                written != null -> NodeState.INVALID
                // A record value inside a composed map holds only the leaves that a contributor wrote, and a schema
                // shown with nothing written holds none. The effective tree leaves the schema default implicit there,
                // as the last fallback.
                rp.default != null -> NodeState.INHERITED
                rp.optional -> NodeState.NOT_SET
                else -> NodeState.MISSING
            }
            val value = when {
                effective != null -> (effective.value as? EffectivePrimitive)?.let { renderPrimitiveLiteral(it.value) }
                written != null -> text.substring(written.value.loc, written.value.endLoc)
                else -> rp.default?.let(::renderDefault)
            }
            val nested = effective?.value as? EffectiveRecord
            val nestedScope = nested?.type as? ExtensibleScope
            val docs = propertyDocs(rp, scope)
            val branch = if (rp.type is ResolvedUnion) effective?.value?.let { branchLabel(it.type) } else null
            val effectiveSource = effective?.let {
                if (foreignConfig) foreign
                else if (it.provenance == Provenance.Composed && written != null && onlyConfig(it.value)) Source(SourceKind.CONFIG)
                // The evaluator marks a value `Composed` by the structure of its contributions, and not by their layers
                // (`docs/specs/composable-defaults-spec.md` §8). When every contribution comes from one layer, that
                // layer is the source (`docs/specs/visual-editor-model.md` §6).
                else if (it.provenance == Provenance.Composed) oneLayerSource(it.value) ?: source(it.provenance, rp)
                else source(it.provenance, rp)
            }
            val propertySource = effectiveSource
                ?: if (written == null && rp.default != null) source(Provenance.SchemaDefault, rp) else null
            val slot = ruleSlotKind(rp.type)
            val unsetRecord = rp.type as? ResolvedRecord
            val children = when {
                slot != null -> rules(id, slot, written?.value, effective?.value)
                nestedScope != null -> body(nestedScope, nested, written?.value as? Block, "$id.", editable, foreign)
                effective != null && effectiveSource != null ->
                    containerChildren(filledType(rp.type, effective.value), effective.value, id, Owner(config = effective.provenance == Provenance.Config && !foreignConfig, effectiveSource), written?.value, editable)
                // An unset record shows its schema, read-only and only one level deep
                // (`docs/specs/visual-editor-model.md` §10 and §13).
                effective == null && written == null && unsetRecord != null && !showingSchema -> {
                    unsetOwner = id
                    try {
                        body(unsetRecord, record = null, written = null, "$id.", editable = false, foreign)
                    } finally {
                        unsetOwner = null
                    }
                }
                else -> emptyList()
            }
            val filled = filledType(rp.type, effective?.value)
            val recordBranches = recordBranches(rp.type)
            return Node(
                id = id,
                kind = NodeKind.PROPERTY,
                name = rp.name,
                displayName = docs.displayName,
                docs = docs.description,
                summary = docs.summary,
                state = state,
                type = TypeInfo(renderTypeName(rp.type), control(rp.type, index), optional = rp.optional),
                value = value,
                branch = branch,
                source = propertySource,
                restriction = restrictionOf(effective?.value),
                container = ContainerShape.VALUE.takeIf { slot == null && (filled is ResolvedList || filled is ResolvedMap) },
                written = writtenRange,
                writtenValue = written?.let { Range(it.value.loc, it.value.endLoc) },
                declaredAt = declaration(rp),
                diagnostics = diagnostics,
                children = children,
                presets = if (showingSchema) emptyList() else PresetItems.valueLayers(presets, recordBranches).map(::presetChoice),
                presetApplied = appliedValuePreset(recordBranches, written?.value),
                invokedPreset = if (written == null) inheritedValuePreset(rp.name, effective, recordBranches)?.let(::presetChoiceOf) else null,
                ruleSlot = slot != null,
                heads = slot?.let { RuleHeadResolution.choices(registry, preset = it == SlotKind.PRESETS, presets, index) }.orEmpty(),
            ).withClassRef(classRefOf(scope, rp))
        }

        /**
         * The class reference that [rp] holds; see [ClassRefSlots] for the properties that this function passes to
         * [classRefs].
         */
        private fun classRefOf(scope: ExtensibleScope?, rp: ResolvedProperty): ClassRef? {
            val symbols = when (val t = rp.type) {
                is ResolvedPrimitive -> t.kind == PrimitiveKind.Symbol
                is ResolvedList -> (t.element as? ResolvedPrimitive)?.kind == PrimitiveKind.Symbol
                else -> false
            }
            return if (symbols) classRefs.classRefOf(scope, rp) else null
        }

        // endregion

        // region Rules and presets

        /**
         * The rule nodes of the quotation slot [slotId], read from the text [written], since [effective] leaves out a
         * rule that the evaluator does not resolve (`docs/specs/visual-editor-model.md` §8.1).
         */
        private fun rules(slotId: String, kind: SlotKind, written: Value?, effective: EffectiveValue?): List<Node> {
            val heads = RuleHeadResolution.sameDocumentHeads(written as? MapValue)
            val entries = when (effective) {
                is EffectiveList -> effective.elements
                is EffectiveMap -> effective.entries.map { it.value }
                else -> emptyList()
            }.filterIsInstance<EffectiveDefaultsEntry>()
            fun effectiveOf(rule: NamedBlock) = entries.firstOrNull { it.loc == rule.loc && it.endLoc == rule.endLoc }
            return when {
                kind == SlotKind.DEFAULTS && written is ListValue -> written.elements.mapIndexedNotNull { i, v ->
                    val rule = v as? NamedBlock ?: return@mapIndexedNotNull null
                    rule(slotId, "[$i]", rule, entry = null, key = null, effectiveOf(rule), Range(rule.loc, rule.endLoc), rule.docComment?.text, heads)
                }
                kind == SlotKind.PRESETS && written is MapValue -> written.entries.mapNotNull { e ->
                    val rule = e.value as? NamedBlock ?: return@mapNotNull null
                    val key = RuleHeadResolution.presetKeyOf(e.key) ?: return@mapNotNull null
                    val literal = renderPrimitiveLiteral(PrimitiveValue.Str(key))
                    rule(slotId, "[$literal]", rule, e, key, effectiveOf(rule), Range(e.key.loc, e.value.endLoc), e.docComment?.text, heads)
                }
                else -> emptyList()
            }
        }

        private fun rule(slotId: String, name: String, rule: NamedBlock, entry: MapEntry?, key: String?, effective: EffectiveDefaultsEntry?, range: Range, doc: String?, heads: Map<String, String>): Node {
            val id = slotId + name
            val headRange = Range(rule.head.first().loc, rule.head.last().endLoc)
            val outcome = RuleHeadResolution.resolve(registry, rule.head.map { it.text }, preset = key != null, key, presets, heads)
            val resolved = (outcome as? RuleHeadResolution.Outcome.Ok)?.resolved
            // The problem of a head is the first error at the head. Without one, it is the composer's warning at the
            // key of the preset, else the message of the resolution.
            //
            // Deliberate: the warning comes before the message of the resolution. A reference cycle gives such a
            // warning, since the composition poisons every member of the cycle (`docs/specs/presets-spec.md` §14). The
            // base then resolves to nothing, and the message "unknown target" would hide the reason.
            val problem = when (outcome) {
                is RuleHeadResolution.Outcome.Ok -> null
                is RuleHeadResolution.Outcome.Problem -> messagesWithin(headRange).firstOrNull()
                    ?: entry?.let { warningsWithin(Range(it.key.loc, it.key.endLoc)).firstOrNull() } ?: outcome.message
            }
            anchors[id] = Anchor.Rule(slotId, rule, entry, key, resolved)
            val docs = SplitDocs.ofText(doc)
            val headDocs = resolved?.takeIf { it.target.kind != HeadKind.TRAITS }?.let { declDocs(QName(it.target.qname.split('.'))) }
            return Node(
                id = id,
                kind = NodeKind.RULE,
                name = name,
                displayName = docs.displayName,
                docs = docs.description,
                summary = docs.summary,
                state = NodeState.SET_HERE,
                type = TypeInfo(renderTypeName(ResolvedDefaultRule), Control.Record),
                source = Source(SourceKind.CONFIG),
                written = range,
                diagnostics = messagesWithin(range),
                children = resolved?.let {
                    val saved = ruleOwnKey
                    ruleOwnKey = key
                    // The body of a head refinement inherits the leaves of its base preset
                    // (`docs/specs/presets-spec.md` §17.3). The walk reads them from the base's layer, since the
                    // rule's display tree has only the rule's own leaves.
                    val own = effective?.properties.orEmpty()
                    val base = it.target.via?.let { via -> it.scope?.let { sc -> BasePreset(via, sc) } }
                    val inherited = base?.let { b -> presetLeaves(b.name, b.scope, rule) }.orEmpty().filter { l -> own.none { o -> o.name == l.name } }
                    val savedInherited = ruleInherited
                    ruleInherited = base
                    try { ruleBody(it.scope, it.properties, it.traits, own + inherited, rule, "$id.") } finally { ruleOwnKey = saved; ruleInherited = savedInherited }
                }.orEmpty(),
                rule = RuleInfo(
                    head = rule.head.headText(),
                    headRange = headRange,
                    preset = key,
                    headDisplayName = headDocs?.displayName,
                    target = resolved?.target,
                    problem = problem,
                ),
            )
        }

        /**
         * The nodes of a rule body, or of a record or extension body inside one, written as [written], by the rules of
         * `docs/specs/visual-editor-model.md` §8.3. [effective] is the rule's display tree at this body, with the
         * leaves that an invoked preset or the base preset of a refined head contributes.
         */
        private fun ruleBody(
            scope: ExtensibleScope?,
            properties: List<ResolvedProperty>,
            traits: List<ResolvedTrait>,
            effective: List<EffectiveProperty>,
            written: Block?,
            prefix: String,
        ): List<Node> {
            val writtenProps = written?.properties.orEmpty()
            val props = properties.filter { ruleSlotKind(it.type) == null }.map { rp ->
                val assignment = writtenProps.firstOrNull { it.name.name == rp.name }
                val eff = effective.firstOrNull { it.name == rp.name }
                anchors[prefix + rp.name] = Anchor.Slot(scope, written, prefix, rp, extension = null, eff, assignment)
                ruleProperty(rp, scope, traits, eff, assignment, prefix)
            }
            val extensions = scope?.let { registry.extensionsFor(it) }.orEmpty().map { ext ->
                // The activation is written by the extension's block name, or by the name of a preset that activates
                // it (`docs/specs/presets-spec.md` §14). Today this lookup also reads the assignment of a property
                // that the scope declares as the activation; see the `TODO` in `build`.
                val assignment = writtenProps.firstOrNull { it.name.name == ext.blockName }
                    ?: writtenProps.firstOrNull { PresetItems.liveTarget(presets, it.name.name) === ext }
                anchors[prefix + ext.blockName] = Anchor.Slot(scope, written, prefix, property = null, ext, effective = null, assignment)
                val id = prefix + ext.blockName
                val docs = declDocs(ext)
                // An activation that the base preset of a refined head makes (`docs/specs/presets-spec.md` §17.3). It
                // is active and inherited, and its leaves are the cells of the base layer under the activation. It
                // may be written over in the refining body.
                val inherited = ruleInherited?.takeIf { assignment == null && it.scope === scope }?.let { base ->
                    (presets[base.name] as? PresetLayer)?.let { layer ->
                        layer.environment.root(base.scope)?.child(ext.blockName, ext)?.takeIf { it.activationOrigins.isNotEmpty() }?.let { node -> InheritedActivation(base.name, layer, node) }
                    }
                }
                val savedInherited = ruleInherited
                ruleInherited = null
                val children = when {
                    assignment != null -> ruleBody(ext, ext.declaredProperties, traits = emptyList(), presetLeaves(assignment.name.name, ext, assignment.value as? Block), assignment.value as? Block, "$id.")
                    inherited != null -> ruleBody(ext, ext.declaredProperties, traits = emptyList(), layerLeaves(inherited.preset, inherited.layer, ext, inherited.node.cells, written = null), written = null, "$id.")
                    else -> emptyList()
                }
                ruleInherited = savedInherited
                Node(
                    id = id,
                    kind = NodeKind.EXTENSION,
                    name = ext.blockName,
                    displayName = docs.displayName,
                    docs = docs.description,
                    summary = docs.summary,
                    state = if (assignment != null || inherited != null) NodeState.ACTIVE else NodeState.AVAILABLE,
                    type = TypeInfo(ext.qname.last, Control.Extension),
                    source = inherited?.let { Source(SourceKind.PRESET, layer = it.layer.layer, preset = it.preset, at = Location(it.layer.documentName, Range(it.layer.loc, it.layer.endLoc))) },
                    written = assignment?.let { Range(it.name.loc, it.value.endLoc) },
                    declaredAt = declaration(ext),
                    diagnostics = assignment?.let { messagesWithin(Range(it.name.loc, it.value.endLoc)) }.orEmpty(),
                    children = children,
                    presets = scope?.let { PresetItems.activationLayers(presets, it, registry) }.orEmpty().filter { it.scope === ext && it.name != ruleOwnKey }.map(::presetChoice),
                    presetApplied = assignment?.name?.name?.takeIf { it != ext.blockName },
                )
            }
            return props + extensions
        }

        /**
         * The leaves that the preset [name] contributes at [ext] as an activation or as the base of a refined head
         * (`docs/specs/presets-spec.md` §17.2 and §17.3). They are the cells of its layer at [ext]
         * ([layerLeaves]), since the display tree of a rule has no activation and no base.
         */
        private fun presetLeaves(name: String, ext: ExtensibleScope, written: Block?): List<EffectiveProperty> {
            val layer = presets[name] as? PresetLayer ?: return emptyList()
            if (layer.scope !== ext) return emptyList()
            return layerLeaves(name, layer, ext, layer.environment.forScope(ext), written)
        }

        /**
         * The [cells] of [layer] at the scope [ext], as the properties that they fill, with the provenance of the
         * preset [name]. It leaves out a property that the [written] body assigns. A cell in a shape that the tree
         * cannot show is an [EffectivePoison], which `clearPreset` reads as a leaf that it cannot write.
         */
        private fun layerLeaves(name: String, layer: PresetLayer, ext: ExtensibleScope, cells: Map<String, DefaultsCell>, written: Block?): List<EffectiveProperty> {
            return cells.mapNotNull { (property, cell) ->
                val rp = ext.declaredProperties.firstOrNull { it.name == property } ?: return@mapNotNull null
                // The body's own assignment wins over the preset's leaf, as it does in the fold.
                if (written?.properties.orEmpty().any { it.name.name == property }) return@mapNotNull null
                val value = when (cell) {
                    is ResolvedDefault -> cell.value
                    is ListComposedCell -> (rp.type as? ResolvedList)?.let { EffectiveContainerContribution(ContributionLiterals.contributionOf(cell, it), UNLOCATED, UNLOCATED) }
                    is MapComposedCell -> (rp.type as? ResolvedMap)?.let { EffectiveContainerContribution(ContributionLiterals.contributionOf(cell, it), UNLOCATED, UNLOCATED) }
                    is RecordPresenceCell -> (rp.type as? ResolvedRecord)?.let { nested ->
                        layer.environment.root(ext)?.child(property, nested)?.cells?.let { cells ->
                            EffectiveRecord(
                                cells.mapNotNull { (leaf, c) ->
                                    val lp = nested.declaredProperties.firstOrNull { it.name == leaf } ?: return@mapNotNull null
                                    val d = c as? ResolvedDefault ?: return@mapNotNull null
                                    EffectiveProperty(leaf, lp.type, d.value, presetProvenance(name, d), UNLOCATED, UNLOCATED)
                                },
                                emptyList(), nested, UNLOCATED, UNLOCATED, UNLOCATED, UNLOCATED,
                            )
                        }
                    }
                    else -> null
                } ?: EffectivePoison(emptyList(), "contributed in a shape the editor does not show", rp.type, UNLOCATED, UNLOCATED)
                val at = when (cell) {
                    is ResolvedDefault -> presetProvenance(name, cell)
                    is RecordPresenceCell -> presetProvenance(name, cell)
                    else -> Provenance.Preset(name, scopeKeyOf(ext), layer.documentName, layer.loc, layer.endLoc, layer.layer)
                }
                EffectiveProperty(property, rp.type, value, at, UNLOCATED, UNLOCATED)
            }
        }

        /** The provenance of a leaf that the [cell] of the preset [name] gives, at the rule site of the cell. */
        private fun presetProvenance(name: String, cell: ResolvedDefault): Provenance.Preset =
            Provenance.Preset(name, cell.source, cell.documentName, cell.loc, cell.endLoc, cell.layer)

        private fun presetProvenance(name: String, cell: RecordPresenceCell): Provenance.Preset =
            Provenance.Preset(name, cell.source, cell.documentName, cell.loc, cell.endLoc, cell.layer)

        private fun scopeKeyOf(scope: ExtensibleScope): ScopeKey = when (scope) {
            is ResolvedRoot -> ScopeKey.Root(scope.blockName)
            is ResolvedExtension -> ScopeKey.Extension(scope.blockName)
            is ResolvedRecord -> ScopeKey.Record(scope.qname)
        }

        private fun ruleProperty(rp: ResolvedProperty, scope: ExtensibleScope?, traits: List<ResolvedTrait>, effective: EffectiveProperty?, written: PropertyAssignment?, prefix: String): Node {
            val id = prefix + rp.name
            val range = written?.let { Range(it.name.loc, it.value.endLoc) }
            val diagnostics = range?.let(::messagesWithin).orEmpty()
            // A leaf not written in the rule can come from a preset invoked in the body. It is then inherited
            // from that preset, as a leaf of the config is (`docs/specs/presets-spec.md` §14 and §17.5). A leaf in a
            // shape that the tree cannot show is inherited with no value (see `layerLeaves`).
            val fromPreset = written == null && effective != null && effective.provenance is Provenance.Preset
            val state = when {
                fromPreset -> NodeState.INHERITED
                written == null -> NodeState.NOT_SET
                effective == null && diagnostics.isNotEmpty() -> NodeState.INVALID
                else -> NodeState.SET_HERE
            }
            val docs = if (scope != null) propertyDocs(rp, scope)
                else SplitDocs.of(index?.let { idx ->
                    val owner = traits.lastOrNull { t -> t.properties.any { it === rp } } ?: traits.lastOrNull()
                    owner?.let { SchemaDecls.docsForProperty(rp.name, idx.findTrait(it.qname)?.decl, null, idx) }
                }.orEmpty())
            val value = when {
                fromPreset -> (effective.value as? EffectivePrimitive)?.let { renderPrimitiveLiteral(it.value) }
                else -> written?.value?.let { v -> (effective?.value as? EffectivePrimitive)?.let { renderPrimitiveLiteral(it.value) } ?: writtenKeyLiteral(v) }
            }
            val record = effective?.value as? EffectiveRecord
            val recordScope = (record?.type as? ExtensibleScope) ?: (rp.type as? ResolvedRecord)
            val contribution = if (fromPreset) (effective.value as? EffectiveContainerContribution)?.contribution else null
            val children = when {
                fromPreset && record != null && recordScope != null ->
                    ruleBody(recordScope, recordScope.declaredProperties, traits = emptyList(), record.properties, written = null, "$id.")
                contribution != null && effective != null -> contributedOps(rp.type, contribution, id, effective.provenance, source(effective.provenance, rp))
                written == null -> emptyList()
                recordScope != null && written.value is Block ->
                    ruleBody(recordScope, recordScope.declaredProperties, traits = emptyList(), record?.properties.orEmpty(), written.value as Block, "$id.")
                rp.type is ResolvedList || rp.type is ResolvedMap -> ops(rp.type, written.value, id)
                else -> emptyList()
            }
            // A record value whose head names a preset is a bundle at value position (`docs/specs/presets-spec.md`
            // §17.5). The walk reads it as it reads a property of the config. The node offers every preset of the type
            // except the preset whose body the walk builds.
            val recordBranches = recordBranches(rp.type)
            return Node(
                id = id,
                kind = NodeKind.PROPERTY,
                name = rp.name,
                displayName = docs.displayName,
                docs = docs.description,
                summary = docs.summary,
                state = state,
                type = TypeInfo(renderTypeName(rp.type), control(rp.type, index), optional = rp.optional),
                value = value,
                branch = if (rp.type is ResolvedUnion) effective?.value?.let { branchLabel(it.type) } else null,
                source = if (fromPreset) source(effective.provenance, rp) else written?.let { Source(SourceKind.CONFIG) },
                written = range,
                writtenValue = written?.let { Range(it.value.loc, it.value.endLoc) },
                declaredAt = declaration(rp),
                diagnostics = diagnostics,
                children = children,
                ops = if (recordScope == null) availableOps(rp.type, written?.value) else emptyList(),
                container = ContainerShape.OPS.takeIf { recordScope == null && (rp.type is ResolvedList || rp.type is ResolvedMap) },
                presets = PresetItems.valueLayers(presets, recordBranches).filter { it.name != ruleOwnKey }.map(::presetChoice),
                presetApplied = appliedValuePreset(recordBranches, written?.value),
                invokedPreset = if (fromPreset) inheritedValuePreset(rp.name, effective, recordBranches)?.let(::presetChoiceOf) else null,
            ).withClassRef(classRefOf(scope, rp))
        }

        /**
         * The preset that the inherited value of the property [name] invokes
         * (`docs/specs/visual-editor-model.md` §9). A preset or a default gives such a value, and its definition
         * writes it as a preset's name, as `hotAndOften` writes `thermals hot { … }`.
         *
         * The provenance of [effective] gives the document and the span of the assignment that defines the value, and
         * the head written there names the preset. This function reads the assignment in the rules of
         * [presetSources] when the document is one of theirs, else in this document. Null when the value invokes no
         * preset, or when neither holds an assignment of [name] at that span.
         *
         * Deliberate: it reads the head that the definition writes, and not the sources of the value's leaves. No
         * leaf names the preset when the definition overrides each leaf that the preset gives.
         */
        private fun inheritedValuePreset(name: String, effective: EffectiveProperty?, recordBranches: List<ResolvedRecord>): String? {
            val (document, loc, endLoc) = when (val p = effective?.provenance) {
                is Provenance.Preset -> Triple(p.documentName, p.loc, p.endLoc)
                is Provenance.UserDefault -> Triple(p.documentName, p.loc, p.endLoc)
                else -> return null
            }
            if (loc < 0) return null
            val assignments = sourceAssignments[document] ?: ownAssignments
            val assignment = assignments[Range(loc, endLoc)]?.takeIf { it.name.name == name } ?: return null
            return appliedValuePreset(recordBranches, assignment.value)
        }

        /** The picker's choice for the live preset [name]. */
        private fun presetChoiceOf(name: String): PresetChoice? = (presets[name] as? PresetLayer)?.let(::presetChoice)

        /** The property assignments in the rules of [presetSources], by document and by span ([assignmentsBySpan]). */
        private val sourceAssignments: Map<String, Map<Range, PropertyAssignment>> by lazy {
            presetSources.groupBy { it.documentName }.mapValues { (_, contributions) ->
                assignmentsBySpan(contributions.flatMap { c -> c.rules + c.presetRules.map { it.rule } })
            }
        }

        /** The property assignments that this document writes, by span ([assignmentsBySpan]). */
        private val ownAssignments: Map<Range, PropertyAssignment> by lazy { assignmentsBySpan(file?.bodies.orEmpty()) }

        /**
         * The property assignments of the blocks in [values], nested blocks included. The key of an assignment is
         * its span, from the start of its name to the end of its value.
         */
        private fun assignmentsBySpan(values: List<Value>): Map<Range, PropertyAssignment> {
            val out = HashMap<Range, PropertyAssignment>()
            fun walk(value: Value) {
                when (value) {
                    is Block -> value.properties.forEach { a ->
                        out[Range(a.name.loc, a.value.endLoc)] = a
                        walk(a.value)
                    }
                    is ListValue -> value.elements.forEach(::walk)
                    is MapValue -> value.entries.forEach { walk(it.value) }
                    else -> {}
                }
            }
            values.forEach(::walk)
            return out
        }

        private fun recordBranches(type: ResolvedType): List<ResolvedRecord> = when (type) {
            is ResolvedRecord -> listOf(type)
            is ResolvedUnion -> type.branches.filterIsInstance<ResolvedRecord>()
            else -> emptyList()
        }

        /** The preset that the record value [written] applies (`docs/specs/visual-editor-model.md` §9). */
        private fun appliedValuePreset(recordBranches: List<ResolvedRecord>, written: Value?): String? =
            (written as? NamedBlock)?.simpleName?.name?.takeIf { name ->
                recordBranches.none { it.qname.last == name } &&
                    (PresetItems.liveTarget(presets, name) as? ResolvedRecord)?.let { target -> recordBranches.any { it === target } } == true
            }

        /**
         * The op nodes of a preset's container [contribution] under a reference in a rule body, inherited from
         * [source] (`docs/specs/visual-editor-edits.md` §8.3c). Empty when a payload has no literal that the editor
         * can write, which `clearPreset` then refuses.
         */
        private fun contributedOps(type: ResolvedType, contribution: ContainerContribution, id: String, provenance: Provenance, source: Source): List<Node> {
            val ops = ContributionLiterals.ops(contribution, registry) ?: return emptyList()
            return ops.mapIndexed { k, op ->
                val opId = "$id{$k}"
                Node(
                    id = opId, kind = NodeKind.OP, name = op.name, state = NodeState.INHERITED, type = TypeInfo(renderTypeName(type), control(type, index)), source = source,
                    children = op.items.mapIndexed { i, item ->
                        // An item with a key is of a map payload, and an item without a key is of a list payload.
                        // A map's `remove` lists keys.
                        val itemType = payloadItemType(type, mapPayload = item.key != null)
                        val itemId = opId + (item.key?.let { "[$it]" } ?: "[$i]")
                        val record = item.effective as? EffectiveRecord
                        val scope = record?.type as? ExtensibleScope
                        Node(
                            id = itemId, kind = if (item.key != null) NodeKind.ENTRY else NodeKind.ELEMENT,
                            name = item.key?.let { "[$it]" } ?: "[$i]", state = NodeState.INHERITED, type = TypeInfo(renderTypeName(itemType), control(itemType, index)),
                            // A record element has no name, so the display name of its record heads it, as for an
                            // element of the config.
                            displayName = if (item.key == null) scope?.let { declDocs(it).displayName } else null,
                            // A record item has no value, and its leaves are under it. The walk builds it as it builds
                            // every record of a rule body, with the preset's provenance on the leaves written in the
                            // preset.
                            value = if (record != null) null else item.effective?.let { (it as? EffectivePrimitive)?.let { p -> renderPrimitiveLiteral(p.value) } } ?: item.value,
                            branch = if (itemType is ResolvedUnion) item.effective?.let { branchLabel(it.type) } else null, source = source,
                            children = if (record != null && scope != null) ruleBody(
                                scope, scope.declaredProperties, traits = emptyList(),
                                record.properties.filter { it.provenance != Provenance.SchemaDefault }.map { it.copy(provenance = provenance) },
                                written = null, "$itemId.",
                            ) else emptyList(),
                        )
                    },
                )
            }
        }

        /**
         * The op nodes of a container of [type] written as [written] in a rule body
         * (`docs/specs/visual-editor-model.md` §8.3).
         */
        private fun ops(type: ResolvedType, written: Value, id: String): List<Node> =
            writtenOps(written).orEmpty().mapIndexed { k, op ->
                val opId = "$id{$k}"
                val range = Range(op.loc, op.endLoc)
                Node(
                    id = opId,
                    kind = NodeKind.OP,
                    name = op.name,
                    state = NodeState.SET_HERE,
                    type = TypeInfo(renderTypeName(type), control(type, index)),
                    written = range,
                    writtenValue = Range(op.payload.loc, op.payload.endLoc),
                    source = Source(SourceKind.CONFIG),
                    diagnostics = messagesWithin(range),
                    // An op is an item of its container, removed and moved as one item
                    // (`docs/specs/visual-editor-edits.md` §8.3b).
                    removable = true,
                    children = payloadNodes(type, op.payload, opId),
                )
            }

        /**
         * The ops that `addOp` can add to a container of [type] written as [written] in a rule body
         * (`docs/specs/visual-editor-model.md` §8.3). They are [LIST_OPS] or [MAP_OPS], without the [SEED_OPS] when
         * the container has one. Empty when [written] is a value that is neither a literal nor an op record.
         */
        private fun availableOps(type: ResolvedType, written: Value?): List<String> {
            val all = when (type) {
                is ResolvedList -> LIST_OPS
                is ResolvedMap -> MAP_OPS
                else -> return emptyList()
            }
            val present = if (written == null) emptySet() else writtenOps(written)?.mapTo(HashSet()) { it.name } ?: return emptyList()
            val seeded = present.any { it in SEED_OPS }
            return all.filter { !(seeded && it in SEED_OPS) }
        }

        private fun payloadNodes(type: ResolvedType, payload: Value, opId: String): List<Node> = when (payload) {
            is ListValue -> {
                val elementType = payloadItemType(type, mapPayload = false)
                payload.elements.mapIndexed { i, v -> payloadNode(NodeKind.ELEMENT, "[$i]", elementType, v, Range(v.loc, v.endLoc), opId) }
            }
            is MapValue -> {
                val valueType = payloadItemType(type, mapPayload = true)
                payload.entries.map { e ->
                    payloadNode(NodeKind.ENTRY, "[${writtenKeyLiteral(e.key) ?: "?"}]", valueType, e.value, Range(e.key.loc, e.value.endLoc), opId)
                }
            }
            else -> emptyList()
        }

        private fun payloadNode(kind: NodeKind, name: String, type: ResolvedType, value: Value, range: Range, opId: String): Node {
            val id = opId + name
            // The branch of a union-typed item is the branch that its written value evaluates to
            // (`docs/specs/visual-editor-model.md` §8.3). The value has one also when it has errors, such as a record
            // scaffold without a required property. The walk drops the errors of this evaluation, since they are the
            // document's, and the defaults composition reports them (§8.5).
            val evaluated = (type as? ResolvedUnion)?.let { u ->
                val evaluator = Evaluator.bodyEvaluator(registry)
                evaluator.evaluateStandalone(value, u).also { evaluator.takeErrors() }
            }
            // A payload item written as a preset's name names that preset (`docs/specs/visual-editor-model.md` §9). An
            // item with an error names none. The language refuses a preset at some payload items, such as a
            // `[K: Union]` entry (`docs/specs/presets-spec.md` §11).
            val invoked = appliedValuePreset(recordBranches(type), value)?.takeIf { messagesWithin(range).isEmpty() }
            val record = (type as? ResolvedRecord) ?: (evaluated?.type as? ResolvedRecord) ?: (type as? ResolvedUnion)?.let { u ->
                (value as? NamedBlock)?.head?.singleOrNull()?.let { u.recordBranchNamed(it) }
            } ?: invoked?.let { PresetItems.liveTarget(presets, it) as? ResolvedRecord }
            return Node(
                id = id,
                kind = kind,
                name = name,
                state = NodeState.SET_HERE,
                type = TypeInfo(renderTypeName(type), control(type, index)),
                value = writtenKeyLiteral(value),
                branch = evaluated?.let { branchLabel(it.type) },
                source = Source(SourceKind.CONFIG),
                written = range,
                writtenValue = Range(value.loc, value.endLoc),
                diagnostics = messagesWithin(range),
                // A payload item is text of this document, which the planner removes and moves by the item rules of
                // `docs/specs/visual-editor-edits.md` §7.3.
                removable = true,
                children = if (record != null && value is Block) ruleBody(record, record.declaredProperties, traits = emptyList(), effective = emptyList(), value, "$id.") else emptyList(),
                invokedPreset = invoked?.let(::presetChoiceOf),
            )
        }

        // endregion

        // region Containers

        /**
         * The element or entry nodes of a container [value] of the declared [type], in effective order, then the
         * elements and entries that a `remove` dropped.
         *
         * [owner] is the origin of the container, which the elements of a plain container take, since they have none.
         * [written] is the container as it is written in this document, a literal or an op record. The walk searches it
         * only for the elements that have the config origin, and for the entries of a composed map that have no single
         * origin. A contributed element keeps the offsets of its origin document, which do not index this document
         * (see `configOriginOnly` of [EffectiveValue.children]).
         */
        private fun containerChildren(type: ResolvedType, value: EffectiveValue, id: String, owner: Owner, written: Value?, editable: Boolean): List<Node> = when (value) {
            is EffectiveList -> {
                val elementType = (type as? ResolvedList)?.element ?: return emptyList()
                val removable = removableElements(value.elements.map { it to owner.config }, elementType, editable) { v ->
                    if (owner.config) writtenElement(written, v) else null
                }
                value.elements.mapIndexed { i, v ->
                    element(elementType, v, id, i, owner, if (owner.config) writtenElement(written, v) else null, Plane.SEED, removable[i], editable)
                }
            }
            is EffectiveComposedList -> {
                val elementType = (type as? ResolvedList)?.element ?: return emptyList()
                val removable = removableElements(
                    value.elements.map { it.value to (it.provenance.origin == CompositionOrigin.Config) }, elementType, editable,
                ) { v -> writtenElement(written, v) }
                val live = value.elements.mapIndexed { i, e ->
                    val config = e.provenance.origin == CompositionOrigin.Config
                    element(
                        elementType, e.value, id, i, Owner(config, originSource(e.provenance.origin)),
                        if (config) writtenElement(written, e.value) else null, plane(e.provenance.op), removable[i], editable,
                    )
                }
                val removed = value.removed.mapIndexed { k, r ->
                    val removedId = "$id[removed:$k]"
                    val byConfig = r.removedBy == CompositionOrigin.Config
                    anchors[removedId] = Anchor.Removed(id, r.value, byConfig)
                    Node(
                        id = removedId,
                        kind = NodeKind.ELEMENT,
                        name = "[removed]",
                        state = NodeState.REMOVED,
                        type = TypeInfo(renderTypeName(elementType), control(elementType, index)),
                        value = (r.value as? EffectivePrimitive)?.let { renderPrimitiveLiteral(it.value) },
                        source = originSource(r.addedBy),
                        restorable = editable && byConfig,
                    )
                }
                live + removed
            }
            is EffectiveMap -> {
                val valueType = (type as? ResolvedMap)?.value ?: return emptyList()
                value.entries.map { e ->
                    val ast = if (owner.config) writtenEntry(written, e.key) else null
                    entry(valueType, e.key, e.value, id, owner, ast, removable = editable && (!owner.config || ast != null), shadows = false, editable)
                }
            }
            is EffectiveComposedMap -> {
                val valueType = (type as? ResolvedMap)?.value ?: return emptyList()
                val live = value.entries.map { e ->
                    when (e) {
                        is CleanMapEntry -> {
                            val origin = e.provenance?.origin
                            // A nested fold has no single origin. It is this document's when the key is written in
                            // the document.
                            val ast = if (origin == null || origin == CompositionOrigin.Config) writtenEntry(written, e.key) else null
                            val entryOwner = if (origin == null) Owner(config = ast != null, Source(SourceKind.COMPOSED)) else Owner(config = origin == CompositionOrigin.Config, originSource(origin))
                            // An own entry shadows a lower one when it overrides it or merges with it.
                            val shadows = e.overrides.isNotEmpty() || !onlyConfig(e.value)
                            val removable = editable && e.value !is EffectivePoison && (!entryOwner.config || ast != null)
                            entry(valueType, e.key, e.value, id, entryOwner, ast, removable, shadows, editable)
                        }
                        is PoisonedMapEntry -> entry(valueType, e.key, value = null, id, owner, written = null, removable = false, shadows = false, editable)
                    }
                }
                val removed = value.removed.map { r ->
                    val key = keyLiteral(r.key)
                    val removedId = "$id[removed:$key]"
                    val byConfig = r.removedBy == CompositionOrigin.Config
                    anchors[removedId] = Anchor.Removed(id, r.key, byConfig)
                    Node(
                        id = removedId,
                        kind = NodeKind.ENTRY,
                        name = key,
                        state = NodeState.REMOVED,
                        type = TypeInfo(renderTypeName(valueType), control(valueType, index)),
                        source = originSource(r.addedBy),
                        restorable = editable && byConfig,
                    )
                }
                live + removed
            }
            else -> emptyList()
        }

        /**
         * Which of a list's [elements], each paired with whether it is this document's, `removeElement` can remove, by
         * the rule of `docs/specs/visual-editor-edits.md` §7.1. [writtenOf] gives the written value of an own element.
         */
        private fun removableElements(
            elements: List<Pair<EffectiveValue, Boolean>>,
            elementType: ResolvedType,
            editable: Boolean,
            writtenOf: (EffectiveValue) -> Value?,
        ): List<Boolean> {
            if (!editable) return elements.map { false }
            val literals = elements.map { (v, config) -> if (config) null else valueLiteral(v, elementType, registry) }
            val counts = literals.filterNotNull().groupingBy { it }.eachCount()
            return elements.mapIndexed { i, (v, config) ->
                if (config) writtenOf(v) != null
                else v !is EffectivePoison && literals[i]?.let { counts[it] == 1 } == true
            }
        }

        private fun plane(op: CompositionOp): Plane? = when (op) {
            CompositionOp.SEED -> Plane.SEED
            CompositionOp.PREPEND -> Plane.PREPEND
            CompositionOp.APPEND -> Plane.APPEND
            CompositionOp.PUT -> null
        }

        /**
         * [EditorModelBuilder.filledType], else [type], so that the walk builds a union whose value is in no container
         * branch as the union.
         */
        private fun filledType(type: ResolvedType, value: EffectiveValue?): ResolvedType = EditorModelBuilder.filledType(type, value) ?: type

        private fun element(type: ResolvedType, value: EffectiveValue, prefix: String, index: Int, owner: Owner, written: Value?, plane: Plane?, removable: Boolean, editable: Boolean): Node =
            member(NodeKind.ELEMENT, "[$index]", type, value, prefix, owner, written?.let { Range(it.loc, it.endLoc) }, written, plane, removable, key = null, shadows = false, editable)

        /** A [value] of `null` is a poisoned entry, on which incomparable contributions disagree. */
        private fun entry(type: ResolvedType, key: EffectiveValue, value: EffectiveValue?, prefix: String, owner: Owner, written: MapEntry?, removable: Boolean, shadows: Boolean, editable: Boolean): Node =
            member(NodeKind.ENTRY, "[${keyLiteral(key)}]", type, value, prefix, owner, written?.let { Range(it.key.loc, it.value.endLoc) }, written?.value, plane = null, removable, keyLiteral(key), shadows, editable)

        private fun member(
            kind: NodeKind,
            name: String,
            type: ResolvedType,
            value: EffectiveValue?,
            prefix: String,
            owner: Owner,
            written: Range?,
            writtenValue: Value?,
            plane: Plane?,
            removable: Boolean,
            key: String?,
            shadows: Boolean,
            editable: Boolean,
        ): Node {
            val id = prefix + name
            anchors[id] = Anchor.Member(type, value, writtenValue, prefix, key, shadows, owner.config)
            val conflict = value == null || value is EffectivePoison
            val record = value as? EffectiveRecord
            val scope = record?.type as? ExtensibleScope
            val inner = editable && writtenValue != null
            return Node(
                id = id,
                kind = kind,
                name = name,
                state = when {
                    conflict -> NodeState.CONFLICT
                    owner.config -> NodeState.SET_HERE
                    else -> NodeState.INHERITED
                },
                // A record element has no name, so the display name of its record heads it.
                displayName = if (kind == NodeKind.ELEMENT) scope?.let { declDocs(it).displayName } else null,
                type = TypeInfo(renderTypeName(type), control(type, index)),
                value = (value as? EffectivePrimitive)?.let { renderPrimitiveLiteral(it.value) },
                branch = if (type is ResolvedUnion && !conflict) branchLabel(value.type) else null,
                source = if (conflict) null else owner.source,
                written = written,
                writtenValue = writtenValue?.let { Range(it.loc, it.endLoc) },
                diagnostics = written?.let(::messagesWithin).orEmpty(),
                children = when {
                    scope != null -> body(scope, record, writtenValue as? Block, "$id.", inner, if (owner.config) null else owner.source)
                    value != null && !conflict -> containerChildren(filledType(type, value), value, id, owner, writtenValue, inner)
                    else -> emptyList()
                },
                plane = plane,
                removable = removable,
                restriction = restrictionOf(value),
                container = ContainerShape.VALUE.takeIf { filledType(type, value).let { it is ResolvedList || it is ResolvedMap } },
                // No preset op takes an element or an entry (`docs/specs/visual-editor-model.md` §9). The model still
                // names the preset of an element or an entry that is written as a preset's name.
                invokedPreset = appliedValuePreset(recordBranches(type), writtenValue)?.let(::presetChoiceOf),
            )
        }

        /** The written element at [value]'s offset, among the list literals of [written] (or of its op record). */
        private fun writtenElement(written: Value?, value: EffectiveValue): Value? =
            directLists(written).flatMap { it.elements }.firstOrNull { it.loc == value.loc && it.endLoc == value.endLoc }

        /** The written entry for [key], by key value, among the map literals of [written] (or of its op record). */
        private fun writtenEntry(written: Value?, key: EffectiveValue): MapEntry? {
            val literal = keyLiteral(key)
            return directMaps(written).flatMap { it.entries }.lastOrNull { writtenKeyLiteral(it.key) == literal }
        }

        private fun directLists(written: Value?): List<ListValue> = when (written) {
            is ListValue -> listOf(written)
            is Block -> written.properties.mapNotNull { it.value as? ListValue }
            else -> emptyList()
        }

        private fun directMaps(written: Value?): List<MapValue> = when (written) {
            is MapValue -> listOf(written)
            is Block -> written.properties.mapNotNull { it.value as? MapValue }
            else -> emptyList()
        }

        /** Where a container's elements come from when they carry no origin of their own. */
        private class Owner(val config: Boolean, val source: Source)

        // endregion

        // region Extensions

        /**
         * The source of the activation [active] of [ext] that this document does not make, by the rule of
         * `docs/specs/visual-editor-model.md` §6. Null when only this document activates the extension.
         *
         * [invokedHere] is whether this document activates the extension by the invocation of a preset. The origins
         * that the evaluator reports for such an activation are those of the rules that activate the extension around
         * the invocation ([EffectiveExtension.activationOrigins], `docs/specs/presets-spec.md` §6.4), and none of them
         * is the activation. The function then reads none of them, and returns null when no applied root preset's
         * bundle activates the extension, though a default may.
         */
        private fun activatedBy(ext: ResolvedExtension, carrier: ExtensibleScope, active: EffectiveExtension?, invokedHere: Boolean): Source? {
            if (active == null) return null
            // The preset that the cells of the activation name, which is the nested preset that a root preset's bundle
            // invokes (`docs/specs/visual-editor-model.md` §6). A scalar cell names it. A container cell names it only
            // in the origins of its points, which `presetOf` does not read. `presetOf` reads the evaluated record of
            // the activation instead, whose composed elements name the preset. When neither names a preset, it is the
            // name of the layer.
            fun presetOf(layer: PresetLayer, node: PathNode?): String =
                node?.cells?.values?.firstNotNullOfOrNull { (it as? ResolvedDefault)?.preset } ?: presetNamedIn(active.record) ?: layer.name
            val origins = active.activationOrigins
            if (invokedHere || origins.isEmpty()) {
                // The walk reads whether the bundle of the applied root preset activates the extension, since that
                // activation stays when this document's block is removed.
                val root = rootPreset?.let { presets[it] as? PresetLayer } ?: return null
                val node = root.environment.root(carrier)?.child(ext.blockName, ext)
                val origin = node?.activationOrigins?.firstOrNull() ?: return null
                return Source(SourceKind.PRESET, layer = origin.layer, preset = presetOf(root, node), at = Location(origin.documentName, Range(origin.loc, origin.endLoc)))
            }
            val layers = presets.entries().values.filterIsInstance<PresetLayer>()
            for (origin in origins) {
                for (layer in layers) {
                    val node = layer.environment.root(carrier)?.child(ext.blockName, ext) ?: continue
                    if (node.activationOrigins.none { it == origin }) continue
                    return Source(SourceKind.PRESET, layer = origin.layer, preset = presetOf(layer, node), at = Location(origin.documentName, Range(origin.loc, origin.endLoc)))
                }
            }
            val first = origins.first()
            return Source(SourceKind.USER_DEFAULT, layer = first.layer, at = Location(first.documentName, Range(first.loc, first.endLoc)))
        }

        /**
         * The first preset that the values of [record] name. A leaf names it in its provenance, a composed container in
         * the source of [oneLayerSource], and a nested record in its values.
         */
        private fun presetNamedIn(record: EffectiveRecord): String? = record.properties.firstNotNullOfOrNull { p ->
            (p.provenance as? Provenance.Preset)?.name ?: oneLayerSource(p.value)?.preset ?: (p.value as? EffectiveRecord)?.let(::presetNamedIn)
        }

        private fun extension(ext: ResolvedExtension, carrier: ExtensibleScope, record: EffectiveRecord?, written: PropertyAssignment?, prefix: String, editable: Boolean, foreign: Source?): Node {
            val active = record?.activeExtensions?.firstOrNull { it.blockName == ext.blockName }
            val invokedHere = written != null && written.name.name != ext.blockName
            val activatedBy = activatedBy(ext, carrier, active, invokedHere)
            val id = prefix + ext.blockName
            val docs = declDocs(ext)
            val shown = !showingSchema
            val children = when {
                active != null -> body(ext, active.record, written?.value as? Block, "$id.", editable, foreign)
                // An available extension shows its schema, read-only and only one level deep
                // (`docs/specs/visual-editor-model.md` §10 and §13).
                shown -> {
                    inactiveOwner = id
                    try {
                        body(ext, record = null, written = null, "$id.", editable = false, foreign)
                    } finally {
                        inactiveOwner = null
                    }
                }
                else -> emptyList()
            }
            return Node(
                id = id,
                kind = NodeKind.EXTENSION,
                name = ext.blockName,
                displayName = docs.displayName,
                docs = docs.description,
                summary = docs.summary,
                state = if (active != null) NodeState.ACTIVE else NodeState.AVAILABLE,
                type = TypeInfo(ext.qname.last, Control.Extension),
                written = written?.let { Range(it.name.loc, it.value.endLoc) },
                declaredAt = declaration(ext),
                children = children,
                // The presets of an activation position, by the rules of `docs/specs/visual-editor-model.md` §9 and
                // §10.
                presets = if (!shown || active != null && written == null && activatedBy?.preset != null) emptyList()
                else PresetItems.activationLayers(presets, carrier, registry).filter { it.scope === ext && it.name != activatedBy?.preset }.map(::presetChoice),
                presetApplied = written?.name?.name?.takeIf { it != ext.blockName },
                activatedBy = activatedBy,
                activatedByPreset = activatedBy?.preset?.let { presets[it] as? PresetLayer }?.let(::presetChoice),
            )
        }

        // endregion

        // region Sources

        private fun originSource(origin: CompositionOrigin): Source = when (origin) {
            CompositionOrigin.Config -> Source(SourceKind.CONFIG)
            is CompositionOrigin.Contribution -> Source(
                if (origin.preset != null) SourceKind.PRESET else SourceKind.USER_DEFAULT,
                layer = origin.layer,
                preset = origin.preset,
                at = origin.loc.takeIf { it >= 0 }?.let { Location(origin.documentName, Range(it, origin.endLoc)) },
            )
        }

        /**
         * The source of the only layer that every contribution to a composed [value] comes from. The contributions are
         * those of its elements or entries, of each removal and what it removed, and of the `restrict` that seals it.
         * Null when there are none, when one of them is this document's, or when they come from more than one layer.
         *
         * Its kind is `USER_DEFAULT` also when the contributions are a preset's; see the `TODO` in
         * [EditorModelBuilder.build]. It then carries the preset's name in `preset`, from the first contribution.
         */
        private fun oneLayerSource(value: EffectiveValue): Source? {
            val origins: List<CompositionOrigin> = when (value) {
                is EffectiveComposedList -> value.elements.map { it.provenance.origin } + value.removed.flatMap { listOf(it.removedBy, it.addedBy) } + listOfNotNull(value.sealedBy)
                is EffectiveComposedMap -> value.entries.mapNotNull { (it as? CleanMapEntry)?.provenance?.origin } + value.removed.flatMap { listOf(it.removedBy, it.addedBy) } + listOfNotNull(value.sealedBy)
                else -> return null
            }
            if (origins.isEmpty()) return null
            val contributions = origins.map { it as? CompositionOrigin.Contribution ?: return null }
            val first = contributions.first()
            if (contributions.any { it.layer != first.layer }) return null
            return Source(SourceKind.USER_DEFAULT, layer = first.layer, preset = first.preset, at = Location(first.documentName, Range(first.loc, first.endLoc)))
        }

        /**
         * The source of the `restrict` below this document that seals a composed [value]
         * ([EffectiveComposedList.sealedBy]). Its kind is `USER_DEFAULT` also when the `restrict` is a preset's, whose
         * name it carries in `preset`.
         */
        private fun restrictionOf(value: EffectiveValue?): Source? {
            val sealed = when (value) {
                is EffectiveComposedList -> value.sealedBy
                is EffectiveComposedMap -> value.sealedBy
                else -> null
            }
            val lock = sealed as? CompositionOrigin.Contribution ?: return null
            return Source(SourceKind.USER_DEFAULT, layer = lock.layer, preset = lock.preset, at = Location(lock.documentName, Range(lock.loc, lock.endLoc)))
        }

        private fun source(provenance: Provenance, rp: ResolvedProperty): Source = when (provenance) {
            Provenance.Config -> Source(SourceKind.CONFIG)
            Provenance.Composed -> Source(SourceKind.COMPOSED)
            Provenance.SchemaDefault -> Source(SourceKind.SCHEMA_DEFAULT, at = declaration(rp))
            is Provenance.UserDefault -> Source(
                SourceKind.USER_DEFAULT,
                layer = provenance.layer,
                at = Location(provenance.documentName, Range(provenance.loc, provenance.endLoc)),
            )
            is Provenance.Preset -> Source(
                SourceKind.PRESET,
                layer = provenance.layer,
                preset = provenance.name,
                at = Location(provenance.documentName, Range(provenance.loc, provenance.endLoc)),
            )
        }

        /**
         * Whether everything that the model shows of a composed [value] comes from this document, by the conditions of
         * `docs/specs/visual-editor-model.md` §6. In the window, a `reset` of this document that floored the lower
         * contributions counts, and a lower `restrict` that clipped this document's contributions does not.
         */
        private fun onlyConfig(value: EffectiveValue): Boolean = when (value) {
            is EffectiveComposedList -> value.removed.isEmpty() && configWindow(value.windowClip) &&
                value.elements.all { it.provenance.origin == CompositionOrigin.Config && onlyConfig(it.value) }
            is EffectiveComposedMap -> value.removed.isEmpty() && configWindow(value.windowClip) &&
                value.entries.all { e ->
                    e is CleanMapEntry && (e.provenance == null || e.provenance?.origin == CompositionOrigin.Config) && onlyConfig(e.value)
                }
            is EffectiveRecord -> value.properties.all { p ->
                when (p.provenance) {
                    Provenance.Config, Provenance.SchemaDefault, Provenance.Composed -> onlyConfig(p.value)
                    else -> false
                }
            } && value.activeExtensions.all { onlyConfig(it.record) }
            is EffectivePoison -> false
            else -> true
        }

        private fun configWindow(clip: WindowClip?): Boolean =
            clip == null || (clip.unobservedAbove == 0 && (clip.unobservedBelow == 0 || clip.floorOrigin == CompositionOrigin.Config))

        // endregion

        // region Diagnostics

        private fun messagesWithin(range: Range): List<String> =
            errors.filter { range.holds(it.loc, it.endLoc) }.map { it.message }

        private fun warningsWithin(range: Range): List<String> =
            warnings.filter { range.holds(it.loc, it.endLoc) }.map { it.message }

        /**
         * The errors that the property [name] is missing in [block], matched by their payload, since such an error
         * covers the whole block. Without a [block], each such error of the document matches; see the `TODO` in
         * [EditorModelBuilder.build].
         */
        private fun missingMessages(name: String, block: Block?): List<String> =
            errors.filter { error ->
                error.code == DiagnosticCodes.C_MISSING_PROPERTY &&
                    (error.data as? DiagnosticData.MissingProperty)?.property == name &&
                    (block == null || (error.loc >= block.loc && error.endLoc <= block.endLoc))
            }.map { it.message }

        // endregion
    }

    // region Class references

    /**
     * This property node with [ref] on its symbol field, and on the fields of its elements and ops
     * (`docs/specs/visual-editor-model.md` §5.1). For a list, [ref] goes on the element field, where a class is typed.
     */
    private fun Node.withClassRef(ref: ClassRef?): Node {
        if (ref == null) return this
        val control = type.control.withClassRef(ref) ?: return this
        return copy(
            type = type.copy(control = control),
            children = children.map { if (it.kind == NodeKind.ELEMENT || it.kind == NodeKind.OP) it.withClassRef(ref) else it },
        )
    }

    private fun Control.withClassRef(ref: ClassRef): Control? = when (this) {
        is Control.Text -> if (symbol) copy(classRef = ref) else null
        is Control.ListOf -> element.withClassRef(ref)?.let(Control::ListOf)
        else -> null
    }

    // endregion

    // region Declared types

    /**
     * The type that [value] fills of its declared [type]. For a union and a list or map value, it is the union's list
     * or map branch. A union has at most one of each (`docs/specs/union-branches.md` §2.1). The editor builds and
     * edits the items of that branch as a plain container's (`docs/specs/visual-editor-edits.md` §6.1). Null for a
     * union whose value is in no container branch.
     */
    internal fun filledType(type: ResolvedType, value: EffectiveValue?): ResolvedType? {
        if (type !is ResolvedUnion) return type
        return when (value) {
            is EffectiveList, is EffectiveComposedList -> type.branches.firstOrNull { it is ResolvedList }
            is EffectiveMap, is EffectiveComposedMap -> type.branches.firstOrNull { it is ResolvedMap }
            else -> null
        }
    }

    /** The kind of quotation slot that [type] is, or null when it is none. */
    internal fun ruleSlotKind(type: ResolvedType): SlotKind? = when {
        type is ResolvedList && type.element == ResolvedDefaultRule -> SlotKind.DEFAULTS
        type is ResolvedMap && type.value == ResolvedDefaultRule -> SlotKind.PRESETS
        else -> null
    }

    /**
     * The two kinds of quotation slot (`docs/specs/visual-editor-model.md` §8): a `[default]` list of rules, and a
     * `[String: default]` map of presets.
     */
    internal enum class SlotKind { DEFAULTS, PRESETS }

    // endregion

    // region Literals

    private fun renderDefault(literal: LiteralValue): String = renderPrimitiveLiteral(
        when (literal) {
            is BoolLiteral -> PrimitiveValue.Bool(literal.value)
            is IntLiteral -> PrimitiveValue.Int(literal.value)
            is FloatLiteral -> PrimitiveValue.Float(literal.value)
            is StringLiteral -> PrimitiveValue.Str(literal.value)
            is SymbolLiteral -> PrimitiveValue.Sym(literal.value)
        },
    )

    /** A map key as `.xdl` text, such as `"k"`, `:k` or `1`. */
    private fun keyLiteral(key: EffectiveValue): String =
        (key as? EffectivePrimitive)?.let { renderPrimitiveLiteral(it.value) } ?: "?"

    /** A written map key in the form of [keyLiteral], where a bare identifier key is a `String` key. */
    private fun writtenKeyLiteral(key: Value): String? = when (key) {
        is StringValue -> renderPrimitiveLiteral(PrimitiveValue.Str(key.value))
        is IdentifierValue -> renderPrimitiveLiteral(PrimitiveValue.Str(key.name))
        is SymbolValue -> renderPrimitiveLiteral(PrimitiveValue.Sym(key.value))
        is IntValue -> renderPrimitiveLiteral(PrimitiveValue.Int(key.value))
        is BoolValue -> renderPrimitiveLiteral(PrimitiveValue.Bool(key.value))
        is FloatValue -> renderPrimitiveLiteral(PrimitiveValue.Float(key.value))
        else -> null
    }

    // endregion

    // region Controls

    /**
     * The largest span `hi - lo` of an `Int` range refinement whose field has a slider
     * (`docs/specs/visual-editor-model.md` §5).
     */
    const val SLIDER_MAX_SPAN = 200L

    /**
     * The control that edits a value of [type] (`docs/specs/visual-editor-model.md` §5). [index] supplies the
     * declaration docs of a union branch that has no docs of its own.
     */
    fun control(type: ResolvedType, index: SchemaIndex? = null): Control = when (type) {
        is ResolvedPrimitive -> primitive(type.kind)
        is ResolvedRefinement -> refinement(type)
        is ResolvedUnion -> Control.Union(
            type.branches.mapIndexed { i, b ->
                val docs = SplitDocs.of(
                    type.branchDocs.getOrNull(i).orEmpty()
                        .ifEmpty { declQName(b)?.let { q -> index?.let { SchemaDecls.docsForQName(it, q) } }.orEmpty() },
                )
                Control.Union.Branch(branchLabel(b), docs.displayName, docs.summary, shapeOf(b), if (b is ResolvedList || b is ResolvedMap) control(b, index) else null)
            },
        )
        is ResolvedRecord, is ResolvedRoot -> Control.Record
        is ResolvedExtension -> Control.Extension
        is ResolvedList -> Control.ListOf(control(type.element, index))
        is ResolvedMap -> Control.MapOf(control(type.key, index), control(type.value, index))
        ResolvedDefaultRule -> Control.Record
    }

    /** The label of [type] as the branch of a union (`docs/specs/union-branches.md` §2). */
    internal fun branchLabel(type: ResolvedType): String = when (type) {
        is ResolvedRecord -> type.qname.last
        is ResolvedPrimitive -> type.kind.name
        is ResolvedList -> UnionBranchLabels.LIST
        is ResolvedMap -> UnionBranchLabels.MAP
        else -> renderTypeName(type)
    }

    internal fun shapeOf(type: ResolvedType): BranchShape = when (type) {
        is ResolvedRecord -> BranchShape.RECORD
        is ResolvedList -> BranchShape.LIST
        is ResolvedMap -> BranchShape.MAP
        else -> BranchShape.SCALAR
    }

    private fun declQName(type: ResolvedType): QName? = when (type) {
        is ResolvedRecord -> type.qname
        is ResolvedRefinement -> type.aliasName
        else -> null
    }

    private fun primitive(kind: PrimitiveKind): Control = when (kind) {
        PrimitiveKind.Bool -> Control.Bool
        PrimitiveKind.Int -> Control.Number(integral = true)
        PrimitiveKind.Float -> Control.Number(integral = false)
        PrimitiveKind.String -> Control.Text(symbol = false)
        PrimitiveKind.Symbol -> Control.Text(symbol = true)
    }

    private fun refinement(type: ResolvedRefinement): Control {
        val base = primitive(type.base.kind)
        return when (val p = type.predicate) {
            is ResolvedSetMembership -> Control.Choice(p.values.map(::renderResolvedLiteral))
            is ResolvedMatches -> (base as? Control.Text)?.copy(pattern = p.pattern) ?: base
            is ResolvedRangeMembership -> {
                val lo = number(p.lo)
                val hi = number(p.hi)
                when {
                    p.subject == ResolvedPredicateSubject.Length && base is Control.Text ->
                        base.copy(minLength = lo?.toInt(), maxLength = hi?.toInt())
                    base is Control.Number -> base.copy(
                        min = lo,
                        max = hi,
                        slider = base.integral && lo != null && hi != null && (hi - lo) <= SLIDER_MAX_SPAN,
                    )
                    else -> base
                }
            }
            is ResolvedComparison -> comparison(base, p)
        }
    }

    private fun comparison(base: Control, p: ResolvedComparison): Control {
        if (p.op == ResolvedComparisonOp.EQ) return Control.Choice(listOf(renderResolvedLiteral(p.value)))
        val bound = number(p.value) ?: return base
        if (p.subject == ResolvedPredicateSubject.Length && base is Control.Text) {
            val n = bound.toInt()
            return when (p.op) {
                ResolvedComparisonOp.GE -> base.copy(minLength = n)
                ResolvedComparisonOp.GT -> base.copy(minLength = n + 1)
                ResolvedComparisonOp.LE -> base.copy(maxLength = n)
                ResolvedComparisonOp.LT -> base.copy(maxLength = n - 1)
                else -> base
            }
        }
        if (base !is Control.Number) return base
        return when (p.op) {
            ResolvedComparisonOp.GE -> base.copy(min = bound)
            ResolvedComparisonOp.GT -> base.copy(min = bound, minInclusive = false)
            ResolvedComparisonOp.LE -> base.copy(max = bound)
            ResolvedComparisonOp.LT -> base.copy(max = bound, maxInclusive = false)
            else -> base
        }
    }

    private fun number(literal: ResolvedLiteral): Double? = when (literal) {
        is ResolvedIntLiteral -> literal.value.toDouble()
        is ResolvedFloatLiteral -> literal.value
        else -> null
    }

    // endregion
}

// region Ops of a rule body

/**
 * The ops of a list, as `LIST_OPS` in `EvaluatorImpl.kt` of `:xdl-eval` spells them
 * (`docs/specs/visual-editor-edits.md` §8.3b).
 */
internal val LIST_OPS: List<String> = listOf("seed", "prepend", "append", "remove", "reset", "restrict")

/**
 * The ops of a map, as `MAP_OPS` in `EvaluatorImpl.kt` of `:xdl-eval` spells them, without `sort`
 * (`docs/specs/visual-editor-edits.md` §8.3b).
 */
internal val MAP_OPS: List<String> = listOf("seed", "put", "remove", "reset", "restrict")

/** The seed-setting ops, of which an op record takes at most one (`docs/specs/composable-defaults-spec.md` §0). */
internal val SEED_OPS: Set<String> = setOf("seed", "reset", "restrict")

/**
 * One op of a container as it is written in a rule body (`docs/specs/visual-editor-model.md` §8.3). Its range is that
 * of the assignment in an op record, or of the literal.
 */
internal class WrittenOp(val name: String, val payload: Value, val loc: Int, val endLoc: Int)

/**
 * The ops of a rule-body container written as [written], in written order (`docs/specs/visual-editor-model.md`
 * §8.3). Null when [written] is null, or is a value that the editor does not edit as a container.
 */
internal fun writtenOps(written: Value?): List<WrittenOp>? = when (written) {
    is ListValue, is MapValue -> listOf(WrittenOp("seed", written, written.loc, written.endLoc))
    is AnonymousBlock -> written.properties.map { WrittenOp(it.name.name, it.value, it.name.loc, it.value.endLoc) }
    else -> null
}

/**
 * The type of an item of an op payload in a container of [type]. The items of a list payload are the elements of a
 * list, or the keys that a map's `remove` lists. The entries of a map payload ([mapPayload]) hold the values of the
 * map. It is [type] when [type] is not a container.
 */
internal fun payloadItemType(type: ResolvedType, mapPayload: Boolean): ResolvedType = when {
    mapPayload -> (type as? ResolvedMap)?.value ?: type
    type is ResolvedList -> type.element
    type is ResolvedMap -> type.key
    else -> type
}

// endregion

/** What the edit planner reads about a node besides its row in the model (`docs/specs/visual-editor-edits.md`). */
internal sealed interface Anchor {
    /** A property ([property]) or an extension ([extension]) of [scope]. */
    class Slot(
        /** The scope, or null in a rule body headed by traits. */
        val scope: ExtensibleScope?,
        /** The enclosing block as it is written in this document, or null when it is not written in the document. */
        val block: Block?,
        /** The id prefix of its siblings. */
        val prefix: String,
        val property: ResolvedProperty?,
        val extension: ResolvedExtension?,
        val effective: EffectiveProperty?,
        /** Its assignment in [block]. */
        val written: PropertyAssignment?,
    ) : Anchor {
        val name: String get() = property?.name ?: extension!!.blockName
    }

    /** A list element or a map entry of the declared [type]. */
    class Member(
        val type: ResolvedType,
        val value: EffectiveValue?,
        /** Its value as it is written in this document, or null when it is not written in the document. */
        val written: Value?,
        /** The id of its container. */
        val prefix: String,
        /** The literal of an entry's key. */
        val key: String?,
        /** Whether an own entry overrides a lower contribution to its key, or merges with it. */
        val shadows: Boolean,
        /** Whether it is this document's. */
        val own: Boolean,
    ) : Anchor

    /**
     * An element or an entry that a `remove` dropped from the container [container]. [value] is the element, or the
     * key of the entry. [byConfig] is whether this document's `remove` dropped it.
     */
    class Removed(val container: String, val value: EffectiveValue, val byConfig: Boolean) : Anchor

    /** A rule in the quotation slot whose id is [slot] (`docs/specs/visual-editor-model.md` §8.2). */
    class Rule(
        val slot: String,
        val block: NamedBlock,
        /** The map entry of a preset, or null in a `[default]` slot. */
        val entry: MapEntry?,
        /** The name of a preset, or null in a `[default]` slot. */
        val key: String?,
        /** What its head resolves to, or null when the head does not resolve. */
        val resolved: RuleHeadResolution.Resolved?,
    ) : Anchor
}

/**
 * Docs split into the display name, the text of a leading `# heading` line, and the rest
 * (`docs/specs/visual-editor-model.md` §3).
 *
 * TODO: Move this split to `:xdl-text`, with a spec of its own. Today only this module reads a leading `# heading` as a
 * display name.
 */
internal data class SplitDocs(val displayName: String?, val description: String?) {

    /** The first paragraph of [description] on one line; see [Node.summary]. */
    val summary: String? get() {
        val lines = description?.lines() ?: return null
        return lines.takeWhile { it.isNotBlank() && !BLOCK_START.containsMatchIn(it) }
            .joinToString(" ") { it.trim() }
            .ifEmpty { null }
    }

    companion object {
        private val HEADING = Regex("""^#\s+(.+?)\s*#*\s*$""")
        private val BLOCK_START = Regex("""^\s*(```|~~~|#|[-*+]\s|\d+[.)]\s|>)""")

        fun of(docs: List<DocComment>): SplitDocs = if (docs.isEmpty()) SplitDocs(null, null) else ofText(joinDocs(docs))

        /** [of] for docs already joined into one text (a configuration document's `///`). */
        fun ofText(text: String?): SplitDocs {
            if (text.isNullOrBlank()) return SplitDocs(null, null)
            val lines = text.lines()
            val first = lines.indexOfFirst { it.isNotBlank() }
            val heading = lines.getOrNull(first)?.let { HEADING.matchEntire(it.trim()) }
            val rest = if (heading != null) lines.drop(first + 1) else lines
            return SplitDocs(heading?.groupValues?.get(1), rest.joinToString("\n").trim().ifEmpty { null })
        }
    }
}

// region Declaration sites

/**
 * The location of the name of the property [rp] in the document that declares it, a trait's when a trait supplies
 * the property (`docs/specs/visual-editor-model.md` §3). Null for a property that the registry synthesized.
 */
private fun declaration(rp: ResolvedProperty): Location? =
    rp.declaredAt.takeIf { it >= 0 && rp.declaredIn.isNotEmpty() }?.let { Location(rp.declaredIn, Range(it, it + rp.name.length)) }

/**
 * The location of the declared type name of the extension [ext] ([ResolvedExtension.declaredNameAt]), not of the
 * keyword that its `declaredAt` points at.
 */
private fun declaration(ext: ResolvedExtension): Location? =
    ext.declaredNameAt.takeIf { it >= 0 && ext.declaredIn.isNotEmpty() }?.let { Location(ext.declaredIn, Range(it, it + ext.qname.last.length)) }

/** The location of the block name of [root] in its declaration, which a top-level head spells. */
private fun declaration(root: ResolvedRoot): Location? =
    root.declaredAt.takeIf { it >= 0 && root.declaredIn.isNotEmpty() }?.let { Location(root.declaredIn, Range(it, it + root.blockName.length)) }

// endregion
