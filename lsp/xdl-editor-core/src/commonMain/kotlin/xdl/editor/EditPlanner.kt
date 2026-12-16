package xdl.editor

import xdl.data.ParseResult
import xdl.data.Parser
import xdl.data.ast.Block
import xdl.data.ast.ConfigFile
import xdl.data.ast.ListValue
import xdl.data.ast.MapValue
import xdl.data.ast.NamedBlock
import xdl.data.ast.PropertyAssignment
import xdl.data.ast.Value
import xdl.editor.model.ContainerShape
import xdl.editor.model.EditOp
import xdl.editor.model.EditOpKind
import xdl.editor.model.EditPlan
import xdl.editor.model.Node
import xdl.editor.model.NodeKind
import xdl.editor.model.NodeState
import xdl.editor.model.RootChoice
import xdl.editor.model.Source
import xdl.editor.model.SourceKind
import xdl.defaults.Contribution
import xdl.defaults.PresetTable
import xdl.editor.model.TextEdit
import xdl.eval.EffectiveComposedList
import xdl.eval.EffectiveComposedMap
import xdl.eval.EffectiveDefinition
import xdl.eval.EffectivePrimitive
import xdl.eval.EffectiveRecord
import xdl.eval.EffectiveValue
import xdl.eval.EvaluationResult
import xdl.eval.Evaluator
import xdl.eval.ExtensibleScope
import xdl.eval.PrimitiveKind
import xdl.eval.PrimitiveValue
import xdl.eval.Provenance
import xdl.eval.ResolvedList
import xdl.eval.ResolvedMap
import xdl.eval.ResolvedPrimitive
import xdl.eval.ResolvedRecord
import xdl.eval.ResolvedRefinement
import xdl.eval.ResolvedRoot
import xdl.eval.ResolvedSetMembership
import xdl.eval.renderResolvedLiteral
import xdl.eval.ResolvedType
import xdl.eval.ResolvedUnion
import xdl.eval.SchemaRegistry
import xdl.eval.configSourceLiteral
import xdl.eval.declaredProperties
import xdl.eval.renderPrimitiveLiteral
import xdl.eval.renderTypeName
import xdl.lsp.PresetItems
import xdl.lsp.SchemaIndex
import xdl.lsp.ValueSnippets
import xdl.text.SourceMap

/**
 * The planner of the visual editor's operations (`docs/specs/visual-editor-edits.md`). It turns an operation on a node
 * of the model into text edits, placed and shaped by §3. It checks each plan by §4 before it returns it. It builds
 * the model of the text and of each planned result with [EditorModelBuilder]. A [Planning] holds the state of one
 * plan, and the classes that plan one kind of operation, such as [ContainerEdits], get it.
 */
object EditPlanner {

    /**
     * The plan of [op] against [text], or its refusal with the reason.
     *
     * [evaluate] evaluates a parsed document under the caller's universe and defaults. The planner calls it for
     * [text], for each text that it plans, and for the intermediate texts that some operations read
     * ([Planning.intermediateAnalysis]). The docs of [index] give the labels their display names. [presets] is the
     * preset table that the document is evaluated against (`docs/specs/visual-editor-edits.md` §9). [presetSources]
     * are the contributions of the other documents that [presets] was composed from; see [EditorModelBuilder.build].
     * The builder reads the rules of the edited document from each text that the planner analyses, so the caller
     * leaves them out.
     */
    fun plan(
        registry: SchemaRegistry,
        text: String,
        op: EditOp,
        evaluate: (ConfigFile, SourceMap) -> EvaluationResult,
        index: SchemaIndex? = null,
        presets: PresetTable = PresetTable.EMPTY,
        presetSources: List<Contribution> = emptyList(),
    ): EditPlan {
        val before = Analysis.of(registry, text, evaluate, index, presets, presetSources) ?: return EditPlan.Refused("the document does not parse")
        val root = before.indexed.model.root
            ?: return if (before.file.bodies.isEmpty()) start(registry, text, op, before, evaluate, index, presets, presetSources)
            else EditPlan.Refused("the document has no definition to edit")
        // `switchRoot` acts on the root whatever node it names. Of the other ops, only the preset ops take the root,
        // whose id is `Node.ROOT_ID` (`docs/specs/visual-editor-edits.md` §9.1).
        val onRoot = op.kind == EditOpKind.APPLY_PRESET || op.kind == EditOpKind.CLEAR_PRESET
        val node = if (op.kind == EditOpKind.SWITCH_ROOT) root
        else find(root, op.node)?.takeIf { it.kind != NodeKind.ROOT || onRoot }
            ?: return EditPlan.Refused("no node '${op.node}' in this document's model")
        // The model shows the schema of an available extension, and of an unset record, read-only
        // (`docs/specs/visual-editor-model.md` §10 and §13).
        before.indexed.inactive[node.id]?.let { return EditPlan.Refused("activate '$it' to edit '${node.id}'") }
        before.indexed.unset[node.id]?.let { return EditPlan.Refused("add '$it' to edit '${node.id}'") }
        val planning = Planning(registry, text, before, node, evaluate, index, presets, op.lineWidth ?: DEFAULT_LINE_WIDTH, presetSources)
        val step = try {
            planning.plan(op)
        } catch (r: Refusal) {
            return EditPlan.Refused(r.reason)
        }
        val select = if (op.kind in REMOVES) afterRemove(root, node) else step.select ?: node.id
        val planned = EditPlan.Planned(step.label ?: "${op.kind.verb} ${node.displayName ?: node.name}", step.edits, select, step.dropped, step.added, step.retyped)
        val slot = ruleSlotOf(root, node.id)
        val refusal = if (step.rootSwitch != null) checkRoot(registry, text, planned, before, step.rootSwitch, evaluate, index, presets, presetSources)
        else slot?.let { checkConfined(planning, it, planned) }
            ?: check(registry, text, planned, before, node, step.promise, step.chain, step.containerCheck, evaluate, index, presets, presetSources, slot)
        if (refusal == null && step.rootSwitch != null) {
            // A root switch writes no value for the new root's required properties
            // (`docs/specs/visual-editor-edits.md` §6.2). Its `added` names those still `MISSING` in the result.
            val missing = Analysis.of(registry, apply(text, planned), evaluate, index, presets, presetSources)?.indexed?.model?.root
                ?.children.orEmpty().filter { it.kind == NodeKind.PROPERTY && it.state == NodeState.MISSING }
            return planned.copy(added = missing.map { it.name }, addedLabels = missing.map { it.displayName ?: it.name }.ifEmpty { null })
        }
        // The display names of `added` come from the model of the result, since the client's model does not hold
        // what an edit adds.
        fun labelled(p: EditPlan.Planned): EditPlan.Planned {
            val added = p.added?.takeIf { it.isNotEmpty() } ?: return p
            val scope = Analysis.of(registry, apply(text, p), evaluate, index, presets, presetSources)?.indexed?.model?.root?.let { find(it, node.id) }
            return p.copy(addedLabels = added.map { name -> scope?.children?.firstOrNull { it.name == name }?.displayName ?: name })
        }
        if (refusal == null) {
            // The planner writes a typed head only where the keys are ambiguous (`docs/specs/visual-editor-edits.md`
            // §6.2). It also checks the plan without the typed heads of the enclosing union values, and returns that
            // plan when it passes the check.
            if (step.rootSwitch == null && slot == null) {
                val unpinned = unpinBranches(text, root, node.id, planned)
                if (unpinned != null && check(registry, text, unpinned, before, node, step.promise, step.chain, step.containerCheck, evaluate, index, presets, presetSources, null) == null) {
                    return labelled(unpinned)
                }
            }
            return labelled(planned)
        }
        // An edit inside an anonymous union value can leave keys that no longer select its branch. An example is an
        // edit that removes a key that only that branch has. The planner then checks the same edit with the branch
        // written as the value's typed head (`docs/specs/visual-editor-edits.md` §6.2). It returns that plan only
        // when it passes the check.
        if (step.rootSwitch == null && slot == null) {
            val pinned = pinBranches(text, root, node.id, planned)
            if (pinned != null && check(registry, text, pinned, before, node, step.promise, step.chain, step.containerCheck, evaluate, index, presets, presetSources, null) == null) {
                return labelled(pinned)
            }
        }
        return refusal
    }

    /**
     * The plan that starts an empty document, one with no top-level body, by `docs/specs/visual-editor-edits.md` §6.2.
     * It replaces a blank document. In a document that holds only comments, it writes the body after them, with one
     * blank line added to the text.
     *
     * TODO: Add no blank line after comments that already end in one. Today the planner adds one whatever the text
     * ends in, and the body then follows such comments after two blank lines or more.
     */
    private fun start(
        registry: SchemaRegistry,
        text: String,
        op: EditOp,
        before: Analysis,
        evaluate: (ConfigFile, SourceMap) -> EvaluationResult,
        index: SchemaIndex?,
        presets: PresetTable,
        presetSources: List<Contribution>,
    ): EditPlan {
        val model = before.indexed.model
        val head: String
        val label: String
        val preset: String?
        val target: ExtensibleScope?
        when {
            op.kind == EditOpKind.SWITCH_ROOT -> {
                head = op.root ?: return EditPlan.Refused("switchRoot needs a root")
                val choice = model.roots.firstOrNull { it.spelling == head }
                    ?: return EditPlan.Refused("unknown root '$head'; the roots are ${model.roots.joinToString(", ") { it.spelling }}")
                label = "Start with ${choice.displayName ?: choice.rootName}"
                preset = null
                target = registry.rootAtTopLevel(head)
            }
            op.kind == EditOpKind.APPLY_PRESET && op.node == Node.ROOT_ID -> {
                head = op.preset ?: return EditPlan.Refused("applyPreset needs a preset")
                val choice = model.rootPresets.firstOrNull { it.name == head }
                    ?: return EditPlan.Refused("unknown root preset '$head'; the root presets are ${model.rootPresets.joinToString(", ") { it.name }.ifEmpty { "none" }}")
                label = "Start with ${choice.displayName ?: choice.name}"
                preset = head
                target = PresetItems.liveTarget(presets, head)
            }
            else -> return EditPlan.Refused("the document is empty; start it with switchRoot or a root preset")
        }
        val edit = if (text.isBlank()) TextEdit(0, text.length, "$head {}\n")
        else TextEdit(text.length, text.length, (if (text.endsWith("\n")) "\n" else "\n\n") + "$head {}\n")
        val planned = EditPlan.Planned(label, listOf(edit), select = Node.ROOT_ID, dropped = emptyList())
        // The check of a start (`docs/specs/visual-editor-edits.md` §6.2). A document with no definition has no
        // nodes for the check of §4 to compare.
        val analysis = Analysis.of(registry, apply(text, planned), evaluate, index, presets, presetSources)
        val after = analysis?.indexed?.model?.root
        if (target == null || analysis?.definition?.root !== target || after == null || after.presetApplied != preset) {
            return EditPlan.Refused("the planned start does not evaluate to '$head'")
        }
        val missing = after.children.filter { it.kind == NodeKind.PROPERTY && it.state == NodeState.MISSING }
        return planned.copy(added = missing.map { it.name }, addedLabels = missing.map { it.displayName ?: it.name }.ifEmpty { null })
    }

    // region Pinned branches
    // The two variants of a plan that `plan` also checks, without and with the typed heads of the enclosing union
    // values (`docs/specs/visual-editor-edits.md` §6.2).

    /**
     * [plan] with the typed head deleted from each union value that encloses [targetId] and meets two conditions. The
     * value is written in this document with a head, and no edit of [plan] overlaps that head. It is null when there is
     * none to delete.
     */
    private fun unpinBranches(text: String, root: Node, targetId: String, plan: EditPlan.Planned): EditPlan.Planned? {
        val drops = mutableListOf<TextEdit>()
        for (child in enclosing(root, targetId)) {
            val written = child.writtenValue ?: continue
            if (child.branch == null) continue
            val brace = text.indexOf('{', written.start).takeIf { it in written.start until written.end } ?: continue
            val head = text.substring(written.start, brace)
            if (head.isBlank() || !HEAD.matches(head.trim())) continue
            // Only a head that spells the branch is a typed head. A preset's name at a union value
            // (`store bigDisk {}`) invokes the preset, and an edit inside the value must keep it
            // (`docs/specs/visual-editor-edits.md` §9.1).
            if (head.trim().substringAfterLast('.') != child.branch) continue
            if (plan.edits.any { it.start < brace && written.start < it.end }) continue
            drops += TextEdit(written.start, brace, "")
        }
        return if (drops.isEmpty()) null else plan.copy(edits = plan.edits + drops)
    }

    /** The nodes on the way down from [root] to [targetId], excluding both. */
    private fun enclosing(root: Node, targetId: String): List<Node> = buildList {
        var n: Node = root
        while (n.id != targetId) {
            val child = n.children.firstOrNull { targetId == it.id || targetId.startsWith(it.id + ".") || targetId.startsWith(it.id + "[") } ?: break
            if (child.id != targetId) add(child)
            n = child
        }
    }

    /** A written head: a dotted name, as a typed record value spells its branch. */
    private val HEAD = Regex("""[A-Za-z_][A-Za-z0-9_]*(\.[A-Za-z_][A-Za-z0-9_]*)*""")

    /**
     * [plan] with a typed head added to each union value that encloses [targetId] and meets two conditions. The value
     * is written in this document as an anonymous block, and no edit of [plan] covers its start. The head names the
     * branch that the value has now. It is null when there is none to add.
     */
    private fun pinBranches(text: String, root: Node, targetId: String, plan: EditPlan.Planned): EditPlan.Planned? {
        val heads = mutableListOf<TextEdit>()
        for (child in enclosing(root, targetId)) {
            val written = child.writtenValue
            val label = child.branch
            if (label != null && written != null && text.getOrNull(written.start) == '{' && plan.edits.none { it.start <= written.start && written.start < it.end }) {
                heads += TextEdit(written.start, written.start, "$label ")
            }
        }
        return if (heads.isEmpty()) null else plan.copy(edits = plan.edits + heads)
    }

    // endregion

    private val EditOpKind.verb: String get() = wire.replaceFirstChar { it.uppercaseChar() }

    /** The most characters of a dropped value's text that an entry of `dropped` holds, the ellipsis included. */
    private const val MAX_DROPPED_TEXT = 40

    /** The parse, the evaluation and the model of one text. */
    internal class Analysis(val file: ConfigFile, val definition: EffectiveDefinition?, val indexed: EditorModelBuilder.Indexed) {
        companion object {
            fun of(
                registry: SchemaRegistry,
                text: String,
                evaluate: (ConfigFile, SourceMap) -> EvaluationResult,
                index: SchemaIndex?,
                presets: PresetTable = PresetTable.EMPTY,
                presetSources: List<Contribution> = emptyList(),
            ): Analysis? {
                analysesRun++
                val parsed = Parser.parse("edit", text) as? ParseResult.Valid ?: return null
                val result = evaluate(parsed.file, parsed.sourceMap)
                // The models of the planner take a rule's problem only from its head, with no errors of the defaults
                // composition (`docs/specs/visual-editor-edits.md` §8.3).
                return Analysis(parsed.file, result.definition, EditorModelBuilder.buildIndexed(registry, parsed.file, parsed.sourceMap, result, index, presets = presets, presetSources = presetSources))
            }
        }
    }

    // region Steps
    // The step that the planner of an operation gives `plan`, with what its check requires, and the refusal that it
    // throws instead.

    /**
     * What the check of `docs/specs/visual-editor-edits.md` §4 requires of the target after the edit. The target must
     * be in one of the [states]. When it is `SET_HERE`, it must have the [value] and resolve to the [branch], each when
     * it is not null.
     */
    internal class Promise(val states: Set<NodeState>, val value: String? = null, val branch: String? = null)

    /** One planned operation before its check: its text edits, and what the check requires of them. */
    internal class Step(
        val edits: List<TextEdit>,
        /** What the check requires of the target, unless [rootSwitch] or [containerCheck] is set. */
        val promise: Promise,
        /** The ids that the check treats as part of the edit; see [Planning.chain]. */
        val chain: Set<String> = emptySet(),
        /** The label of the plan, or null for the label that [plan] gives from the op and the node. */
        val label: String? = null,
        val dropped: List<String>? = null,
        val added: List<String>? = null,
        val retyped: List<String>? = null,
        /** The input of the relaxed check that takes the place of the others, for a root switch. */
        val rootSwitch: RootSwitch? = null,
        /** The node that the plan selects, or null for the target. [plan] ignores it for a remove ([afterRemove]). */
        val select: String? = null,
        /** The check that takes the place of [promise]. */
        val containerCheck: ContainerCheck? = null,
    )

    /**
     * The check of a container op (`docs/specs/visual-editor-edits.md` §7.4), which other ops take too, such as the
     * rule ops and `deactivate`. The check compares the nodes outside [container] as §4 compares those outside the
     * target. In place of a promise, [verify] then compares the container's node before and after the edit, and gives
     * why the plan fails, or null.
     */
    internal class ContainerCheck(val container: String, val verify: (before: Node, after: Node) -> String?)

    /**
     * The input of the relaxed check of `switchRoot` ([checkRoot]): the root to reach, and the top-level properties and
     * extensions to keep. For `applyPreset` on the root, [preset] is the preset that the root must then apply
     * (`docs/specs/visual-editor-edits.md` §9.2).
     */
    internal class RootSwitch(val target: ResolvedRoot, val kept: List<String>, val keptExtensions: List<String>, val preset: String? = null)

    /** The refusal of the plan being made, which [plan] catches and returns as an [EditPlan.Refused]. */
    private class Refusal(val reason: String) : RuntimeException(reason)

    /**
     * Refuses the plan being made with [reason].
     *
     * @throws Refusal at every call.
     */
    internal fun refuse(reason: String): Nothing = throw Refusal(reason)

    // endregion

    /** The line width when an op sends no `lineWidth` (`docs/specs/visual-editor-edits.md` §3). */
    const val DEFAULT_LINE_WIDTH = 100

    /** The indentation of one level, the formatter's (`docs/specs/canonical-format.md` §1.4). */
    internal const val INDENT_UNIT = "  "

    /**
     * The count of the full analyses (parse, evaluation and model) that the planner has run, for a timing trace of a
     * caller. A plan runs one for its text, and one for each intermediate text that its operation reads. Unless it is
     * refused before its check, it also runs one or more for the texts that it plans.
     */
    var analysesRun: Int = 0
        private set

    /**
     * The state of one plan: the inputs of [plan], the analysis of the text [before] the edit, and the target [node].
     * It creates the classes that plan one kind of operation, such as [ContainerEdits], with itself as their state.
     * They use its placement and layout functions.
     */
    internal class Planning(
        val registry: SchemaRegistry,
        val text: String,
        val before: Analysis,
        val node: Node,
        val evaluate: (ConfigFile, SourceMap) -> EvaluationResult,
        val index: SchemaIndex?,
        val presets: PresetTable,
        /**
         * The columns that a line laid out by the planner may take (`docs/specs/visual-editor-edits.md` §3), the
         * client's, else [DEFAULT_LINE_WIDTH].
         */
        val lineWidth: Int = DEFAULT_LINE_WIDTH,
        /** The contributions of the other documents that [presets] was composed from ([EditPlanner.plan]). */
        val presetSources: List<Contribution> = emptyList(),
    ) {
        val anchors = before.indexed.anchors
        val id = node.id

        /** The node that [id] sits directly under, or null at the root. */
        val parent: Node? = parentOf(before.indexed.model.root!!, id)

        // region Dispatch

        fun plan(op: EditOp): Step {
            // The two container shapes take different ops (`docs/specs/visual-editor-model.md` §6 and §8.3).
            // `PayloadEdits` plans those of an `OPS` container, a contribution in a rule body, whose items are its ops
            // and their payloads. `ContainerEdits` plans those of a `VALUE` container, an instance.
            return when {
                node.kind == NodeKind.OP || parent?.kind == NodeKind.OP -> payloads.plan(op)
                node.container == ContainerShape.OPS -> payloads.container(op) ?: run { guardRules(op.kind); dispatch(op) }
                else -> { guardRules(op.kind); dispatch(op) }
            }
        }

        /**
         * Refuses an op of [kind] that does not apply to a rule body or to a quotation slot
         * (`docs/specs/visual-editor-edits.md` §8.3). A container in a rule body takes no container op here, since
         * [PayloadEdits] edits its ops, and `set` and `reset` edit it as a whole. A quotation slot takes rules, and
         * not a literal.
         *
         * The properties of a record under a payload item are a rule body of their own. They take the rule-body edits
         * as the properties of a rule do.
         */
        private fun guardRules(kind: EditOpKind) {
            if (kind in CONTAINER_OPS && node.kind != NodeKind.RULE && ruleSlotOf(before.indexed.model.root!!, id) != null && node.ruleSlot.not()) {
                refuse("'$id' is in a rule body; its container is set or reset as a whole")
            }
            if (node.ruleSlot && kind in setOf(EditOpKind.SET, EditOpKind.OVERRIDE, EditOpKind.SWITCH_BRANCH)) {
                refuse("'$id' holds rules; add them with ${if (node.type.label == "[default]") "addRule" else "addPreset"}")
            }
            if (node.ruleSlot && kind in CONTAINER_OPS) {
                refuse("'$id' holds rules; edit them with ${if (node.type.label == "[default]") "addRule, removeRule and moveRule" else "addPreset, removePreset and renameKey"}")
            }
        }

        private fun dispatch(op: EditOp): Step = when (op.kind) {
            EditOpKind.SET -> set(op.literal ?: refuse("set needs a literal"))
            EditOpKind.OVERRIDE -> override()
            EditOpKind.RESET -> reset()
            EditOpKind.ADD -> add()
            EditOpKind.ACTIVATE -> activate()
            EditOpKind.DEACTIVATE -> deactivate()
            EditOpKind.SWITCH_BRANCH -> switchBranch(op.branch ?: refuse("switchBranch needs a branch"), op.literal)
            EditOpKind.SWITCH_ROOT -> switchRoot(op.root ?: refuse("switchRoot needs a root"))
            EditOpKind.ADD_ELEMENT -> containers.addElement(op.literal, op.branch, op.at, op.index)
            EditOpKind.ADD_ENTRY -> containers.addEntry(op.key ?: refuse("addEntry needs a key"), op.literal, op.branch, op.index)
            EditOpKind.REMOVE_ELEMENT -> containers.removeElement()
            EditOpKind.RESTORE_ELEMENT -> containers.restoreElement()
            EditOpKind.MOVE_ELEMENT -> containers.moveElement(op.index ?: refuse("moveElement needs an index"))
            EditOpKind.OWN -> containers.own()
            EditOpKind.RENAME_KEY -> if (node.kind == NodeKind.RULE) rules.renamePreset(op.key ?: refuse("renameKey needs a key"))
                else containers.renameKey(op.key ?: refuse("renameKey needs a key"))
            EditOpKind.ADD_RULE -> rules.addRule(op.head ?: refuse("addRule needs a head"), op.at, op.index)
            EditOpKind.REMOVE_RULE -> rules.removeRule()
            EditOpKind.MOVE_RULE -> rules.moveRule(op.index ?: refuse("moveRule needs an index"))
            EditOpKind.ADD_PRESET -> rules.addPreset(op.key ?: refuse("addPreset needs a key"), op.head ?: refuse("addPreset needs a head"))
            EditOpKind.REMOVE_PRESET -> rules.removePreset()
            EditOpKind.SET_HEAD -> rules.setHead(op.head ?: refuse("setHead needs a head"))
            EditOpKind.APPLY_PRESET -> presetEdits.apply(op.preset ?: refuse("applyPreset needs a preset"))
            EditOpKind.CLEAR_PRESET -> presetEdits.clear()
            EditOpKind.ADD_OP, EditOpKind.REMOVE_OP, EditOpKind.MOVE_OP -> refuse("${op.kind.wire} applies to a container in a rule body; '$id' is ${article(node.kind)}")
        }

        // endregion

        /**
         * The ids of the nodes that the check treats as part of the edit (`docs/specs/visual-editor-edits.md` §6.2):
         *
         * - the unwritten enclosing blocks that the plan writes;
         * - the map of an inherited entry that the plan writes through;
         * - the container or slot that [ContainerEdits] or [RuleEdits] edits.
         */
        val chain = mutableSetOf<String>()

        private val containers = ContainerEdits(this)

        private val presetEdits = PresetEdits(this)
        private val rules = RuleEdits(this, containers)
        private val payloads = PayloadEdits(this, containers)

        fun step(edits: List<TextEdit>, promise: Promise, label: String? = null, dropped: List<String>? = null) =
            Step(edits, promise, chain.toSet(), label, dropped = dropped)

        /**
         * The analysis of an intermediate text, [text] with [edit] applied, which an operation reads before it plans.
         */
        fun intermediateAnalysis(edit: TextEdit): Analysis? = Analysis.of(registry, apply(text, listOf(edit)), evaluate, index, presets, presetSources)

        internal fun slot(op: String, kind: NodeKind): Anchor.Slot {
            if (node.kind != kind) refuse("$op applies to ${article(kind)}; '$id' is ${article(node.kind)}")
            return anchors[id] as? Anchor.Slot ?: refuse("no node '$id' in this document's model")
        }

        // region Operations
        // The ops of `docs/specs/visual-editor-edits.md` §2. `switchBranch` and `switchRoot` have regions of their
        // own, and `dispatch` calls the classes that plan the ops of §7 to §9.

        private fun set(literal: String): Step {
            val trimmed = literal.trim()
            return when (node.kind) {
                NodeKind.PROPERTY -> {
                    val slot = slot("set", NodeKind.PROPERTY)
                    val property = slot.property!!
                    // A client sets a record through its properties. A union takes a literal of any of its branches.
                    if (property.type is ResolvedRecord) refuse("'$id' is a record; set its properties instead")
                    // A property takes any single value, also one that its type rejects
                    // (`docs/specs/visual-editor-edits.md` §2). The file keeps what the user entered, and the row
                    // shows the evaluator's error as `INVALID`.
                    val value = accepted(trimmed, property.type)
                    val edit = slot.written?.let { replaceInBlock(slot.block, TextEdit(it.value.loc, it.value.endLoc, trimmed)) }
                        ?: insertThrough(slot, id) { "${slot.name} $trimmed" }
                    val dropped = slot.written?.takeIf { property.type is ResolvedUnion }?.let { droppedBySet(it.value, trimmed) }
                    step(listOf(edit), Promise(setOf(NodeState.SET_HERE, NodeState.INVALID), value?.primitiveText()),
                        dropped = dropped?.ifEmpty { null })
                }
                NodeKind.ELEMENT, NodeKind.ENTRY -> {
                    val member = anchors[id] as? Anchor.Member ?: refuse("no node '$id' in this document's model")
                    if (node.kind == NodeKind.ENTRY && member.written == null && node.state == NodeState.INHERITED) {
                        if (member.type is ResolvedRecord) refuse("'$id' is a record; set its properties instead")
                        val value = validate(trimmed, member.type)
                        return containers.writeEntry(member, trimmed, value.primitiveText())
                    }
                    val written = member.written ?: refuse("'$id' is not written in this document")
                    if (member.type is ResolvedRecord) refuse("'$id' is a record; set its properties instead")
                    val value = validate(trimmed, member.type)
                    val dropped = if (member.type is ResolvedUnion) droppedBySet(written, trimmed) else emptyList()
                    Step(listOf(TextEdit(written.loc, written.endLoc, trimmed)), Promise(setOf(NodeState.SET_HERE), value.primitiveText()),
                        dropped = dropped.ifEmpty { null })
                }
                else -> refuse("set applies to a property, a list element or a map entry; '$id' is ${article(node.kind)}")
            }
        }

        private fun override(): Step {
            if (node.kind == NodeKind.ENTRY) {
                val member = anchors[id] as? Anchor.Member ?: refuse("no node '$id' in this document's model")
                if (member.written != null) refuse("'$id' is already written in this document")
                if (node.state != NodeState.INHERITED) refuse("'$id' has no inherited value to override")
                val value = member.value ?: refuse("'$id' has no value")
                val text = if (value is EffectiveRecord) recordText(value, member.type)
                else valueLiteral(value, member.type, registry) ?: refuse("the value of '$id' cannot be written as a literal")
                return containers.writeEntry(member, text, node.value)
            }
            val slot = slot("override", NodeKind.PROPERTY)
            if (slot.written != null) refuse("'$id' is already written in this document")
            if (node.state != NodeState.INHERITED) refuse("'$id' has no inherited value to override")
            val effective = slot.effective?.value
            if (effective is EffectiveRecord) presetForm(slot)?.let { return it }
            val literal = if (effective is EffectiveRecord) recordText(effective, slot.property!!.type)
            else (if (effective != null) literalOf(effective) else node.value)
                ?: refuse("the value of '$id' cannot be written as a literal")
            return step(listOf(insertThrough(slot, id) { "${slot.name} $literal" }), Promise(setOf(NodeState.SET_HERE), node.value))
        }

        /**
         * The override of an inherited record whose definition invokes a preset ([Node.invokedPreset]), written as that
         * preset's reference, as in `thermals hot {}` (`docs/specs/visual-editor-edits.md` §2). The value then still
         * names the preset in this document. Null when the record invokes no preset, or when the model of the text
         * with the reference differs in its [values]. [override] then writes the record as [recordText] gives it.
         *
         * The reference invokes a preset that the definition already applies at this position, so the two compose
         * (`docs/specs/presets-spec.md` §6.4).
         *
         * Deliberate: it compares the two models, and does not write the reference with no comparison. The preset is
         * read from the text of the definition, and not from the presets that the evaluation applies at the position,
         * so the planner does not assume that the two agree.
         */
        private fun presetForm(slot: Anchor.Slot): Step? {
            val preset = node.invokedPreset?.name ?: return null
            val edits = listOf(insertThrough(slot, id) { "${slot.name} $preset {}" })
            val after = Analysis.of(registry, apply(text, edits), evaluate, index, presets, presetSources)
                ?.indexed?.model?.root ?: return null
            val root = before.indexed.model.root ?: return null
            return if (values(after) == values(root)) step(edits, Promise(setOf(NodeState.SET_HERE), node.value)) else null
        }

        /**
         * The text that `override` writes for an inherited [record] of the declared type [declared]
         * (`docs/specs/visual-editor-edits.md` §2). It is an empty block, with the typed head of the record's branch
         * where an empty block does not pick that branch (§6.2). By §2, the block changes no value of the effective
         * definition, and the leaves of the record stay inherited.
         */
        private fun recordText(record: EffectiveRecord, declared: ResolvedType?): String =
            typedHead(declared, record.type as? ResolvedRecord, emptySet(), registry) + "{}"

        /**
         * For each node under [root], by its id, what [presetForm] compares: the node's value, its branch, whether it
         * is present and whether its contributions conflict. The source of a value is not among them, nor is a state
         * that differs only by where the value comes from.
         */
        private fun values(root: Node): Map<String, List<Any?>> = buildMap {
            fun walk(n: Node) {
                val present = n.state != NodeState.NOT_SET && n.state != NodeState.MISSING && n.state != NodeState.AVAILABLE && n.state != NodeState.REMOVED
                put(n.id, listOf(n.value, n.branch, present, n.state == NodeState.CONFLICT))
                n.children.forEach(::walk)
            }
            walk(root)
        }

        private fun reset(): Step {
            if (node.kind == NodeKind.ENTRY) return containers.resetEntry()
            val slot = slot("reset", NodeKind.PROPERTY)
            val written = slot.written ?: refuse("'$id' is not written in this document")
            return Step(listOf(delete(written)), Promise(setOf(NodeState.INHERITED, NodeState.NOT_SET, NodeState.MISSING)))
        }

        private fun add(): Step {
            val slot = slot("add", NodeKind.PROPERTY)
            if (slot.written != null) refuse("'$id' is already written in this document")
            val type = slot.property!!.type
            // The reason names the op that changes an inherited container. Setting a property of a record writes the
            // record around it, and adding to a list or a map keeps what it inherits.
            //
            // Deliberate: the reason names `override` only for a type that is not a record, a list or a map. `override`
            // copies an inherited list or map. In the eval of the edit planner, agents told to override a list or a
            // map copied inherited values into the document (`docs/specs/edit-planner-eval.md` §10.1). `override`
            // writes an inherited record as an empty block (`recordText`), and a change to the record still sets its
            // properties.
            if (node.state == NodeState.INHERITED) {
                refuse(when (type) {
                    is ResolvedRecord -> "'$id' is an inherited record; set only the properties the change needs, each as '$id.<property>'"
                    is ResolvedList -> "'$id' is inherited; add to it with addElement, which keeps the inherited elements"
                    is ResolvedMap -> "'$id' is inherited; add to it with addEntry, which keeps the inherited entries"
                    else -> "'$id' is inherited; override it instead"
                })
            }
            // `add` invents no value; see `emptyValue`.
            val value = emptyValue(type) ?: refuse("'$id' has no empty value to start from; give it a value")
            val edit = insertThrough(slot, id) { _ -> "${slot.name} $value" }
            // TODO: Report under `needs` the required properties that a record added empty leaves unset
            // (`docs/specs/edit-planner-for-agents.md` §4.3). Today this step names none in `added`, and `EditBatch`
            // refuses a batch whose result leaves such a property unset.
            return step(listOf(edit), Promise(setOf(NodeState.SET_HERE, NodeState.INVALID)))
        }

        private fun activate(): Step {
            val slot = slot("activate", NodeKind.EXTENSION)
            if (node.state == NodeState.ACTIVE) refuse("'$id' is already active")
            return step(listOf(insertThrough(slot, id) { "${slot.name} {}" }), Promise(setOf(NodeState.ACTIVE)))
        }

        /**
         * The step that deletes this document's activation, with the promise of `docs/specs/visual-editor-edits.md`
         * §4. When a default or the applied root preset also activates the extension, it stays `ACTIVE`. Only what
         * is written in it in this document goes.
         */
        private fun deactivate(): Step {
            val slot = slot("deactivate", NodeKind.EXTENSION)
            val written = slot.written ?: refuse(
                when {
                    node.state != NodeState.ACTIVE -> "'$id' is not active"
                    // The reason names what activates the extension, and how to deactivate it here
                    // (`docs/specs/visual-editor-edits.md` §2.1).
                    node.activatedBy?.preset != null -> {
                        val by = node.activatedBy!!
                        val root = before.indexed.model.root!!.presetApplied
                        val where = by.at?.document?.let { " in $it" } ?: ""
                        "'$id' is activated by preset '${by.preset}'" +
                            (if (root != null && root != by.preset) " through root preset '$root', which this document applies" else "") +
                            "; to deactivate it here, " + (if (root != null) "detach '$root' at the top first, or " else "") + "change preset '${by.preset}'$where"
                    }
                    else -> "'$id' is activated by a default, not by this document"
                },
            )
            return Step(
                listOf(delete(written)), Promise(setOf(NodeState.AVAILABLE, NodeState.ACTIVE)),
                containerCheck = ContainerCheck(id) { _, after -> if (after.written == null) null else "the planned edit leaves '$id' written" },
            )
        }

        // endregion

        // region Literal checks

        /**
         * The value of [literal], checked against [type] by the evaluator (`docs/specs/visual-editor-edits.md` §2).
         * Refuses the plan when [literal] is not one value, or when [type] rejects it, with the evaluator's message.
         */
        internal fun validate(literal: String, type: ResolvedType): EffectiveValue {
            val value = parseLiteral(literal) ?: refuse("'$literal' is not one value")
            val evaluator = Evaluator.bodyEvaluator(registry)
            val result = evaluator.evaluateStandalone(value, type)
            evaluator.takeErrors().firstOrNull()?.let { refuse(it.message) }
            return result ?: refuse("'$literal' is not a value of type ${renderTypeName(type)}")
        }

        /**
         * [literal]'s value when [type] accepts it, or null when [type] rejects it. Refuses the plan only when
         * [literal] is not one value, since it would then not parse as the text of a property.
         */
        internal fun accepted(literal: String, type: ResolvedType): EffectiveValue? {
            val value = parseLiteral(literal) ?: refuse("'$literal' is not one value")
            val evaluator = Evaluator.bodyEvaluator(registry)
            val result = evaluator.evaluateStandalone(value, type)
            return result?.takeIf { evaluator.takeErrors().isEmpty() }
        }

        /** Whether [literal] is one value that [type] accepts, by the check of [validate]. */
        internal fun accepts(literal: String, type: ResolvedType): Boolean {
            val value = parseLiteral(literal) ?: return false
            val evaluator = Evaluator.bodyEvaluator(registry)
            val result = evaluator.evaluateStandalone(value, type)
            return evaluator.takeErrors().isEmpty() && result != null
        }

        // endregion

        // region switchBranch

        /**
         * The step of `switchBranch` on a property, an element or an entry (`docs/specs/visual-editor-edits.md` §6.2).
         *
         * TODO: Stop ignoring a [literal] that the planner has validated for a switch to a record branch. Today
         * [branchValue] does not read it for a record, and the plan writes the kept properties in its place.
         */
        private fun switchBranch(label: String, literal: String?): Step {
            val type: ResolvedType
            val current: EffectiveValue?
            val written: Value?
            var slot: Anchor.Slot? = null
            when (node.kind) {
                NodeKind.PROPERTY -> {
                    val s = slot("switchBranch", NodeKind.PROPERTY)
                    slot = s
                    type = s.property!!.type
                    current = s.effective?.value
                    written = s.written?.value
                }
                NodeKind.ELEMENT, NodeKind.ENTRY -> {
                    val member = anchors[id] as? Anchor.Member ?: refuse("no node '$id' in this document's model")
                    type = member.type
                    current = member.value
                    written = member.written ?: refuse("'$id' is not written in this document")
                }
                else -> refuse("switchBranch applies to a property, a list element or a map entry; '$id' is ${article(node.kind)}")
            }
            val union = type as? ResolvedUnion ?: refuse("'$id' is not a union")
            val target = union.branches.firstOrNull { EditorModelBuilder.branchLabel(it) == label }
                ?: refuse("'$id' has no branch '$label'; its branches are ${union.branches.joinToString(", ") { EditorModelBuilder.branchLabel(it) }}")
            if (node.branch == label) refuse("'$id' is already $label")
            val stepLabel = switchLabel(node, label)
            val given = literal?.trim()?.also { lit ->
                val value = validate(lit, union)
                if (EditorModelBuilder.branchLabel(value.type) != label) refuse("'$lit' is ${EditorModelBuilder.branchLabel(value.type)}, not $label")
            }
            val promise = Promise(setOf(NodeState.SET_HERE, NodeState.INVALID), branch = label)
            if (written != null) {
                val singleLine = text.substring(written.loc, written.endLoc).indexOf('\n') < 0
                val value = branchValue(union, target, current, written as? Block, Shape(singleLine, indentOf(lineStart(written.loc)), lineWidth), given)
                // A switch from one scalar to another names nothing in `dropped` (`docs/specs/visual-editor-edits.md`
                // §6.2).
                val scalarSwap = written !is Block && written !is ListValue && written !is MapValue &&
                    target !is ResolvedRecord && target !is ResolvedList && target !is ResolvedMap
                val dropped = if (scalarSwap) emptyList() else droppedBySwitch(target, current, written)
                val added = addedBySwitch(target, current, written as? Block)
                val declared = (target as? ResolvedRecord)?.declaredProperties.orEmpty().mapTo(HashSet()) { it.name }
                val retyped = if (written is Block) dropped.filter { it in declared } else emptyList()
                return Step(
                    listOf(replaceInBlock(slot?.block, TextEdit(written.loc, written.endLoc, value))), promise, chain.toSet(), stepLabel,
                    dropped = dropped.ifEmpty { null }, added = added.ifEmpty { null }, retyped = retyped.ifEmpty { null },
                )
            }
            val s = slot!!
            val edit = insertThrough(s, id) { shape -> "${s.name} ${branchValue(union, target, current, null, shape, given)}" }
            return Step(listOf(edit), promise, chain.toSet(), stepLabel, added = addedBySwitch(target, current, null).ifEmpty { null })
        }

        /**
         * The required properties without a default that a switch to [target] does not carry over, which `added` names
         * (`docs/specs/visual-editor-edits.md` §6.2).
         */
        private fun addedBySwitch(target: ResolvedType, current: EffectiveValue?, writtenBlock: Block?): List<String> {
            if (target !is ResolvedRecord) return emptyList()
            return target.declaredProperties
                .filter { p -> !p.optional && p.default == null && reusedProperty(p, current, writtenBlock) == null }
                .map { it.name }
        }

        /**
         * What a switch to [target] deletes of the value [written] written in this document. For a written record,
         * these are the properties that [branchValue] does not carry over. For a written scalar, or a non-empty list or
         * map, that the switch cannot keep, it is one entry, the value's text cut to [MAX_DROPPED_TEXT] characters.
         */
        private fun droppedBySwitch(target: ResolvedType, current: EffectiveValue?, written: Value): List<String> {
            if (written is Block) {
                val kept = (target as? ResolvedRecord)?.declaredProperties.orEmpty()
                    .filter { reusedProperty(it, current, written) != null }.mapTo(HashSet()) { it.name }
                return written.properties.map { it.name.name }.filter { it !in kept }
            }
            if (target !is ResolvedRecord && scalarReuse(current, target) != null) return emptyList()
            if (written is ListValue && written.elements.isEmpty() || written is MapValue && written.entries.isEmpty()) return emptyList()
            return listOf(droppedText(written))
        }

        /**
         * The `dropped` of [literal] written over the union value [written] of this document, by the rule of
         * `docs/specs/visual-editor-edits.md` §2. A written scalar gives no entry, also when [literal] is a record, a
         * list or a map.
         */
        private fun droppedBySet(written: Value, literal: String): List<String> {
            val now = parseLiteral(literal)
            return when (written) {
                is Block -> {
                    val kept = (now as? Block)?.properties.orEmpty().mapTo(HashSet()) { it.name.name }
                    written.properties.map { it.name.name }.filter { it !in kept }
                }
                is ListValue -> if (written.elements.isEmpty() || now is ListValue) emptyList() else listOf(droppedText(written))
                is MapValue -> if (written.entries.isEmpty() || now is MapValue) emptyList() else listOf(droppedText(written))
                else -> emptyList()
            }
        }

        /** The entry of `dropped` that names the written value [v]: its text, cut to [MAX_DROPPED_TEXT] characters. */
        private fun droppedText(v: Value): String = text.substring(v.loc, v.endLoc).trim()
            .let { if (it.length > MAX_DROPPED_TEXT) it.take(MAX_DROPPED_TEXT - 1) + "…" else it }

        /**
         * A value of [target], built from the node's [current] effective value by the reuse rules of
         * `docs/specs/visual-editor-edits.md` §6.2.
         *
         * - A record keeps each property that [reusedProperty] carries over. It has a typed head when another record
         *   branch also accepts its keys ([typedHead]). This function leaves out its other properties, and does not
         *   read [given]; see the `TODO` of [switchBranch].
         * - Any other type takes [given], else the old scalar when [target] accepts it ([scalarReuse]), else its
         *   [emptyValue], else its [startingValue]. Otherwise this function refuses the plan.
         */
        internal fun branchValue(
            union: ResolvedUnion, target: ResolvedType, current: EffectiveValue?, writtenBlock: Block?, shape: Shape,
            given: String? = null,
        ): String {
            if (target !is ResolvedRecord) {
                return given ?: scalarReuse(current, target) ?: emptyValue(target) ?: startingValue(target)
                    ?: refuse("'$id' needs a value for its ${EditorModelBuilder.branchLabel(target)} branch; send a literal")
            }
            val items = target.declaredProperties.mapNotNull { p ->
                reusedProperty(p, current, writtenBlock)?.let { kept -> p.name to { _: Shape -> kept } }
            }
            val head = typedHead(union, target, items.mapTo(mutableSetOf()) { it.first }, registry)
            return head + block(shape, items.map { it.second }, head.length)
        }

        /**
         * The starting value of a new scalar, or of a scalar branch that the old value cannot become
         * (`docs/specs/visual-editor-edits.md` §6.2). It is a set's first member, else the zero of the type or
         * `:name`. It is null when [target] does not accept that value, a refinement's rule included.
         */
        internal fun startingValue(target: ResolvedType): String? {
            if (target is ResolvedRefinement) {
                (target.predicate as? ResolvedSetMembership)?.values?.firstOrNull()?.let { return renderResolvedLiteral(it) }
            }
            val kind = when (target) {
                is ResolvedPrimitive -> target.kind
                is ResolvedRefinement -> target.base.kind
                else -> return null
            }
            val zero = when (kind) {
                PrimitiveKind.Int -> "0"
                PrimitiveKind.Float -> "0.0"
                PrimitiveKind.Bool -> "false"
                PrimitiveKind.String -> "\"\""
                PrimitiveKind.Symbol -> ":name"
            }
            return zero.takeIf { accepts(it, target) }
        }

        /**
         * The text `name value` that carries [property] of the new record branch over from the [current] record
         * value. It is null in these cases:
         *
         * - [current] does not have the property;
         * - only a schema default gives it;
         * - it is not written in this document, and its value has no literal;
         * - it has another type, and no written value that the new type accepts.
         */
        private fun reusedProperty(property: xdl.eval.ResolvedProperty, current: EffectiveValue?, writtenBlock: Block?): String? {
            val record = current as? EffectiveRecord ?: return null
            val scope = record.type as? ExtensibleScope ?: return null
            val old = scope.declaredProperties.firstOrNull { it.name == property.name } ?: return null
            val written = writtenBlock?.properties?.firstOrNull { it.name.name == property.name }
            // The new type keeps a written value of another type that it accepts, for example a refinement whose rule
            // the value meets.
            if (renderTypeName(old.type) != renderTypeName(property.type)) {
                return written?.takeIf { accepts(text.substring(it.value.loc, it.value.endLoc), property.type) }
                    ?.let { text.substring(it.name.loc, it.value.endLoc) }
            }
            written?.let { a -> return text.substring(a.name.loc, a.value.endLoc) }
            val effective = record.properties.firstOrNull { it.name == property.name } ?: return null
            if (effective.provenance == Provenance.SchemaDefault) return null
            return literalOf(effective.value)?.let { "${property.name} $it" }
        }

        /**
         * The old scalar [current] converted to [target] by the reuse rules of `docs/specs/visual-editor-edits.md`
         * §6.2, or null when [target] does not accept it.
         */
        private fun scalarReuse(current: EffectiveValue?, target: ResolvedType): String? {
            val value = (current as? EffectivePrimitive)?.value ?: return null
            val kind = when (target) {
                is ResolvedPrimitive -> target.kind
                is ResolvedRefinement -> target.base.kind
                else -> return null
            }
            val converted: PrimitiveValue = when (kind) {
                PrimitiveKind.Int -> when (value) {
                    is PrimitiveValue.Int -> value
                    is PrimitiveValue.Float -> if (value.v == kotlin.math.floor(value.v) && !value.v.isInfinite()) PrimitiveValue.Int(value.v.toLong()) else return null
                    else -> return null
                }
                PrimitiveKind.Float -> when (value) {
                    is PrimitiveValue.Float -> value
                    is PrimitiveValue.Int -> PrimitiveValue.Float(value.v.toDouble())
                    else -> return null
                }
                PrimitiveKind.String -> when (value) {
                    is PrimitiveValue.Str -> value
                    is PrimitiveValue.Sym -> PrimitiveValue.Str(value.v)
                    else -> return null
                }
                PrimitiveKind.Symbol -> when (value) {
                    is PrimitiveValue.Sym -> value
                    is PrimitiveValue.Str -> if (SYMBOL.matches(value.v)) PrimitiveValue.Sym(value.v) else return null
                    else -> return null
                }
                PrimitiveKind.Bool -> value as? PrimitiveValue.Bool ?: return null
            }
            return renderPrimitiveLiteral(converted).takeIf { accepts(it, target) }
        }

        // endregion

        // region switchRoot

        /**
         * The step of `switchRoot` (`docs/specs/visual-editor-edits.md` §6.2). [named] is the spelling of a root, or
         * its declared or qualified name ([rootByDeclaredName]). The step writes the head with the spelling of the root
         * in each case.
         */
        private fun switchRoot(named: String): Step {
            val roots = before.indexed.model.roots
            val choice = roots.firstOrNull { it.spelling == named }
                ?: rootByDeclaredName(roots, named)
                ?: refuse("unknown root '$named'; the roots are ${roots.joinToString(", ") { it.spelling }}")
            val spelling = choice.spelling
            val target = registry.rootAtTopLevel(spelling) ?: refuse("unknown root '$spelling'")
            val current = before.definition?.root ?: refuse("the document has no definition to edit")
            if (target === current && before.indexed.model.root?.presetApplied == null) refuse("the document's root is already '$spelling'")
            return rewriteRoot(spelling, target, "Switch to ${choice.displayName ?: choice.rootName}", preset = null)
        }

        /**
         * The root of [roots] whose declared or qualified name is [name], such as `Tool` for the block name `tool`,
         * else null. It is null also when several roots of the registry have that name. It exists since an agent reads
         * that name in the schema.
         */
        private fun rootByDeclaredName(roots: List<RootChoice>, name: String): RootChoice? =
            registry.allRoots().filter { it.qname.last == name || it.qname.toString() == name }.singleOrNull()
                ?.let { r -> roots.firstOrNull { registry.rootAtTopLevel(it.spelling) === r } }

        /**
         * The step of a root switch to [target], written with the head [spelling]. It keeps and drops the top-level
         * assignments by the rule of `docs/specs/visual-editor-edits.md` §6.2. `applyPreset` on the root (§9.1)
         * writes a preset's name as the head, and the check then also requires the root to apply [preset].
         */
        internal fun rewriteRoot(spelling: String, target: ResolvedRoot, label: String, preset: String?): Step {
            val current = before.definition?.root ?: refuse("the document has no definition to edit")
            val body = before.file.bodies.single()
            val newExtensions = registry.extensionsFor(target)
            // The extension that each top-level assignment activates, as the model resolved it. The model reads it
            // by its block name, or through the preset table for an extension-headed preset invocation, such as
            // `myDeps { … }` activating `dependencies` (`docs/specs/visual-editor-edits.md` §9).
            //
            // Deliberate: the planner does not derive the extension again from the block name, which would drop such
            // an invocation from every switch.
            val activations = before.indexed.anchors.values.filterIsInstance<Anchor.Slot>()
                .filter { it.prefix.isEmpty() && it.extension != null && it.written != null }
            val kept = mutableListOf<String>()
            val keptExtensions = mutableListOf<String>()
            val dropped = mutableListOf<PropertyAssignment>()
            val retyped = mutableListOf<String>()
            for (a in body.properties) {
                val name = a.name.name
                val old = current.declaredProperties.firstOrNull { it.name == name }
                val new = target.declaredProperties.firstOrNull { it.name == name }
                val oldExtension = activations.firstOrNull { it.written === a }?.extension
                when {
                    old != null && new != null && renderTypeName(old.type) == renderTypeName(new.type) -> kept += name
                    // A new type that accepts the written value, such as a refinement whose rule it meets, keeps it.
                    old != null && new != null && accepts(text.substring(a.value.loc, a.value.endLoc), new.type) -> kept += name
                    // Deliberate: the planner keeps the extension under its block name, and not under the assignment's
                    // name, which can be a preset's. `checkRoot` finds the extension by its block name, which is its
                    // id.
                    oldExtension != null && newExtensions.any { it === oldExtension } -> keptExtensions += oldExtension.blockName
                    else -> {
                        dropped += a
                        if (new != null) retyped += name
                    }
                }
            }
            val head = TextEdit(body.head.first().loc, body.head.last().endLoc, spelling)
            val edits = listOf(head) + merge(dropped.map(::delete))
            return Step(
                edits,
                Promise(setOf(NodeState.ACTIVE)),
                label = label,
                dropped = dropped.map { it.name.name },
                retyped = retyped.ifEmpty { null },
                // `plan` fills `added` from the model of the result.
                added = emptyList(),
                rootSwitch = RootSwitch(target, kept, keptExtensions, preset),
            )
        }

        /** [deletions] in text order, with each group of overlapping deletions merged into one. */
        internal fun merge(deletions: List<TextEdit>): List<TextEdit> {
            val out = mutableListOf<TextEdit>()
            for (d in deletions.sortedBy { it.start }) {
                val last = out.lastOrNull()
                if (last != null && d.start < last.end) out[out.size - 1] = TextEdit(last.start, maxOf(last.end, d.end), "")
                else out += d
            }
            return out
        }

        // endregion

        // region Placement

        /**
         * The edit of [insert] for [slot], whose id is [slotId]. When the block of [slot] is not written, the edit also
         * writes the enclosing blocks not written in this document, by `docs/specs/visual-editor-edits.md` §6.2.
         * Adds the id of each such block to [chain], and that of the map of an inherited entry that it writes through.
         * Refuses the plan where §6.2 stops the chain, at a list element or a map entry not written in this document.
         * An inherited record entry is the exception.
         */
        internal fun insertThrough(slot: Anchor.Slot, slotId: String, render: (Shape) -> String): TextEdit {
            if (slot.block != null) return insert(slot, slotId, render)
            val parentId = slot.prefix.removeSuffix(".")
            val parent = anchors[parentId]
            if (parent is Anchor.Member && !(parent.key != null && parent.written == null && !parent.own && parent.value is EffectiveRecord)) {
                refuse("'$id' is inside a list element or map entry this document does not write")
            }
            if (parent is Anchor.Slot && parent.written != null) refuse("the value of '$parentId' is not a block this document writes")
            if (parent !is Anchor.Slot && parent !is Anchor.Member) refuse("the block that holds '$id' is not written in this document")
            chain += parentId
            val siblings = find(before.indexed.model.root!!, parentId)?.children.orEmpty()
            val items = siblings.filter { it.id == slotId }.map { render }
            if (parent is Anchor.Member) {
                // The planner writes an inherited record entry through `put`, and the merge per leaf keeps the entry's
                // other leaves (`docs/specs/visual-editor-edits.md` §7.6).
                chain += parent.prefix
                return containers.entryEdit(parent.prefix, parent.key!!) { shape -> block(shape, items) }
            }
            parent as Anchor.Slot
            return insertThrough(parent, parentId) { shape -> "${parent.name} ${block(shape, items, parent.name.length + 1)}" }
        }

        /**
         * The edit that inserts the item that [render] gives for [slot] into its written block, by the placement and
         * shape rules of `docs/specs/visual-editor-edits.md` §3.
         */
        internal fun insert(slot: Anchor.Slot, slotId: String, render: (Shape) -> String): TextEdit {
            val block = slot.block ?: refuse("the block that holds '$id' is not written in this document")
            val open = openBrace(block) ?: refuse("cannot find the opening brace of the block that holds '$id'")
            val close = block.endLoc - 1
            if (close !in text.indices || text[close] != '}') refuse("cannot find the closing brace of the block that holds '$id'")
            val braceIndent = indentOf(lineStart(open))
            if (text.substring(open + 1, close).isBlank()) {
                val indent = "$braceIndent$INDENT_UNIT"
                return TextEdit(open, close + 1, "{\n$indent${render(ownLine(indent))}\n$braceIndent}")
            }
            val (prev, next) = writtenNeighbours(slot, slotId)
            if (text.substring(open, close).indexOf('\n') < 0) {
                val item = render(INLINE)
                val inline = when {
                    prev != null -> TextEdit(prev.endLoc, prev.endLoc, ", $item")
                    next != null -> TextEdit(next.loc, next.loc, "$item, ")
                    else -> lastContentEnd(close).let { TextEdit(it, it, ", $item") }
                }
                return if (fits(inline)) inline else wrapBlock(block, open, close, prev, next, braceIndent, render)
            }
            if (prev != null) {
                val lineEnd = lineEnd(prev.endLoc)
                val rest = text.substring(prev.endLoc, lineEnd).trim()
                val indent = indentOf(lineStart(prev.loc))
                val ownLine = TextEdit(lineEnd, lineEnd, "\n$indent${render(ownLine(indent))}")
                if (rest.isEmpty() || rest.startsWith("//")) return ownLine
                val inline = TextEdit(prev.endLoc, prev.endLoc, ", ${render(INLINE)}")
                return if (fits(inline)) inline else ownLine
            }
            if (next != null) {
                val start = lineStart(next.loc)
                val indent = indentOf(start)
                val ownLine = TextEdit(start, start, "$indent${render(ownLine(indent))}\n")
                if (text.substring(start, next.loc).isBlank()) {
                    val at = commentRunStart(start) { it.startsWith("//") }
                    return TextEdit(at, at, ownLine.newText)
                }
                val inline = TextEdit(next.loc, next.loc, "${render(INLINE)}, ")
                return if (fits(inline)) inline else ownLine
            }
            val closeLine = lineStart(close)
            if (text.substring(closeLine, close).isBlank()) {
                val indent = "${text.substring(closeLine, close)}$INDENT_UNIT"
                return TextEdit(closeLine, closeLine, "$indent${render(ownLine(indent))}\n")
            }
            val end = lastContentEnd(close)
            val inline = TextEdit(end, end, ", ${render(INLINE)}")
            if (fits(inline)) return inline
            val indent = indentOf(lineStart(end))
            return TextEdit(end, end, "\n$indent${render(ownLine(indent))}")
        }

        /**
         * [edit], which replaces one property's value inside [block], laid out by `docs/specs/visual-editor-edits.md`
         * §3. A multi-line new value, such as a record body, has a layout of its own, and this function returns [edit]
         * unchanged.
         */
        internal fun replaceInBlock(block: Block?, edit: TextEdit): TextEdit {
            if (block == null || edit.newText.indexOf('\n') >= 0) return edit
            val open = openBrace(block) ?: return edit
            val close = block.endLoc - 1
            if (close !in text.indices || text[close] != '}') return edit
            if (text.substring(open, close).indexOf('\n') >= 0 || fits(edit)) return edit
            val braceIndent = indentOf(lineStart(open))
            val indent = "$braceIndent$INDENT_UNIT"
            val texts = block.properties.map { p ->
                val own = text.substring(p.loc, p.endLoc)
                if (edit.start >= p.loc && edit.end <= p.endLoc) own.substring(0, edit.start - p.loc) + edit.newText + own.substring(edit.end - p.loc) else own
            }
            return TextEdit(open, close + 1, texts.joinToString("", "{\n", "$braceIndent}") { "$indent$it\n" })
        }

        /**
         * The one-line [block] rewritten with each property on its own line, and the item that [render] gives after
         * [prev], else before [next], else last. The `}` goes on a line of its own at [braceIndent]. This is the
         * multi-line form of a block of `docs/specs/canonical-format.md` §3.1.
         */
        private fun wrapBlock(
            block: Block, open: Int, close: Int, prev: PropertyAssignment?, next: PropertyAssignment?,
            braceIndent: String, render: (Shape) -> String,
        ): TextEdit {
            val indent = "$braceIndent$INDENT_UNIT"
            val texts = block.properties.mapTo(mutableListOf()) { text.substring(it.loc, it.endLoc) }
            val at = when {
                prev != null -> block.properties.indexOf(prev) + 1
                next != null -> block.properties.indexOf(next)
                else -> texts.size
            }
            texts.add(at, render(ownLine(indent)))
            return TextEdit(open, close + 1, texts.joinToString("", "{\n", "$braceIndent}") { "$indent$it\n" })
        }

        /** The shape of an item on a line of its own at [indent], laid out within this planning's width. */
        internal fun ownLine(indent: String) = Shape(false, indent, lineWidth)

        /** Whether the line of [edit], with [edit] applied, stays within the line width. */
        internal fun fits(edit: TextEdit): Boolean {
            val start = lineStart(edit.start)
            val end = lineEnd(edit.end)
            return (text.substring(start, edit.start) + edit.newText + text.substring(edit.end, end)).length <= lineWidth
        }

        /** The written assignments of [slot]'s nearest siblings before and after it in declaration order. */
        private fun writtenNeighbours(slot: Anchor.Slot, slotId: String): Pair<PropertyAssignment?, PropertyAssignment?> {
            val siblings = find(before.indexed.model.root!!, slot.prefix.removeSuffix("."))?.children.orEmpty()
                .filter { it.kind == NodeKind.PROPERTY || it.kind == NodeKind.EXTENSION }
            val at = siblings.indexOfFirst { it.id == slotId }
            fun written(n: Node) = (anchors[n.id] as? Anchor.Slot)?.written
            val prev = siblings.take(at).asReversed().firstNotNullOfOrNull(::written)
            val next = siblings.drop(at + 1).firstNotNullOfOrNull(::written)
            return prev to next
        }

        internal fun delete(written: PropertyAssignment): TextEdit = deleteSpan(written.loc, written.endLoc)

        /**
         * The deletion of the item from [start] to before [end], an assignment, a list element or a map entry
         * (`docs/specs/visual-editor-edits.md` §3). For an item that stands alone on its line, the deletion is the
         * line, with the `///` run above it and a trailing `//` comment. For any other item, it is the item and one
         * separator.
         */
        internal fun deleteSpan(start: Int, end: Int): TextEdit {
            val lineStart = lineStart(start)
            val lineEnd = lineEnd(end)
            // A separator after the item counts as part of it (`"a",` on its own line in a list).
            val after = text.substring(end, lineEnd).trim().removePrefix(",").trim()
            if (text.substring(lineStart, start).isBlank() && (after.isEmpty() || after.startsWith("//"))) {
                val from = commentRunStart(lineStart) { it.startsWith("///") }
                return TextEdit(from, if (lineEnd < text.length) lineEnd + 1 else lineEnd, "")
            }
            var e = end
            if (e < text.length && text[e] == ',') {
                e++
                while (e < text.length && (text[e] == ' ' || text[e] == '\t')) e++
                return TextEdit(start, e, "")
            }
            var s = start
            while (s > 0 && (text[s - 1] == ' ' || text[s - 1] == '\t')) s--
            if (s > 0 && text[s - 1] == ',') return TextEdit(s - 1, end, "")
            if (start > 0 && text[start - 1] == ' ' && e < text.length && text[e] == ' ') e++
            return TextEdit(start, e, "")
        }

        internal fun openBrace(block: Block): Int? {
            val from = if (block is NamedBlock) block.head.last().endLoc else block.loc
            return text.indexOf('{', from).takeIf { it in from..<block.endLoc }
        }

        internal fun lineStart(offset: Int): Int = text.lastIndexOf('\n', offset - 1) + 1

        internal fun lineEnd(offset: Int): Int = text.indexOf('\n', offset).let { if (it < 0) text.length else it }

        internal fun indentOf(lineStart: Int): String = text.substring(lineStart).takeWhile { it == ' ' || it == '\t' }

        /** The start of the run of lines directly above [lineStart] whose trimmed text [matches], such as comments. */
        internal fun commentRunStart(lineStart: Int, matches: (String) -> Boolean): Int {
            var at = lineStart
            while (at > 0) {
                val prev = lineStart(at - 1)
                if (!matches(text.substring(prev, at - 1).trim())) break
                at = prev
            }
            return at
        }

        /** The offset just after the last non-blank character before [close]. */
        internal fun lastContentEnd(close: Int): Int {
            var i = close
            while (i > 0 && text[i - 1].isWhitespace()) i--
            return i
        }

        // endregion
    }

    // region Item shapes

    /**
     * How an inserted item is laid out: on one line, or on lines of its own at [indent], where a line may take [width]
     * columns. The edit that places an inline item checks its width ([Planning.fits]).
     */
    internal class Shape(val singleLine: Boolean, val indent: String, val width: Int = DEFAULT_LINE_WIDTH)

    /** The shape of an item laid out inline, on the line of what it joins. */
    internal val INLINE = Shape(true, "")

    /**
     * A block of [items], each of which renders itself for a shape. The block is on one line when [shape] is
     * single-line and no item spans several lines. It is also on one line when it holds one item that fits on one line
     * within the shape's width, by `docs/specs/visual-editor-edits.md` §6.2. That line holds the shape's indent and
     * the [prefix] columns written before the block.
     */
    internal fun block(shape: Shape, items: List<(Shape) -> String>, prefix: Int = 0): String {
        if (items.isEmpty()) return "{}"
        val inner = Shape(false, "${shape.indent}$INDENT_UNIT", shape.width)
        val multi = items.map { it(inner) }
        if (shape.singleLine && multi.none { '\n' in it }) return items.joinToString(", ", "{ ", " }") { it(INLINE) }
        if (multi.size == 1 && '\n' !in multi[0]) {
            val one = "{ ${items[0](INLINE)} }"
            if (shape.indent.length + prefix + one.length <= shape.width) return one
        }
        return multi.joinToString("", "{\n", "${shape.indent}}") { "${inner.indent}$it\n" }
    }

    // endregion

    private val CONTAINER_OPS = setOf(
        EditOpKind.ADD_ELEMENT, EditOpKind.ADD_ENTRY, EditOpKind.REMOVE_ELEMENT, EditOpKind.RESTORE_ELEMENT,
        EditOpKind.MOVE_ELEMENT, EditOpKind.OWN, EditOpKind.RENAME_KEY,
    )

    // region Literals

    private val SYMBOL = Regex("[A-Za-z_][A-Za-z0-9_.-]*")

    /**
     * The value of [type] that the planner writes without inventing one (`docs/specs/visual-editor-edits.md` §6.2):
     * an empty record, list or map, or `""` for a plain `String`. It is null for any other scalar, and for a refined
     * string, which may reject `""`. It is null for a union too, whose value is the user's to give.
     */
    internal fun emptyValue(type: ResolvedType): String? = when (type) {
        is ResolvedRecord -> "{}"
        is ResolvedList -> "[]"
        is ResolvedMap -> "[:]"
        is ResolvedPrimitive -> "\"\"".takeIf { type.kind == PrimitiveKind.String }
        else -> null
    }


    /**
     * The literal of [value] by `configSourceLiteral`.
     *
     * Deliberate: a `when`, and not one call of `configSourceLiteral`. The `when` smart-casts a composed list or map
     * to its own overload, since the overload for an `EffectiveValue` returns null for a composed value.
     */
    private fun literalOf(value: EffectiveValue): String? = when (value) {
        is EffectiveComposedList -> configSourceLiteral(value)
        is EffectiveComposedMap -> configSourceLiteral(value)
        else -> configSourceLiteral(value)
    }

    internal fun EffectiveValue.primitiveText(): String? = (this as? EffectivePrimitive)?.let { renderPrimitiveLiteral(it.value) }

    /** [literal] parsed as one value, or null when it is not one value. */
    internal fun parseLiteral(literal: String): Value? {
        val prefix = "edit {\n  v "
        val parsed = Parser.parse("literal", "$prefix$literal\n}\n") as? ParseResult.Valid ?: return null
        val assignment = parsed.file.bodies.singleOrNull()?.properties?.singleOrNull() ?: return null
        return assignment.value.takeIf { it.loc == prefix.length && it.endLoc == prefix.length + literal.length }
    }

    // endregion

    /** A `switchBranch` step's label: the node and the branch by their display names. */
    internal fun switchLabel(node: Node, label: String): String {
        val branchName = (node.type.control as? xdl.editor.model.Control.Union)?.branches?.firstOrNull { it.label == label }?.displayName ?: label
        return "Switch ${node.displayName ?: node.name} to $branchName"
    }

    internal fun article(kind: NodeKind): String = when (kind) {
        NodeKind.ROOT -> "the root"
        NodeKind.PROPERTY -> "a property"
        NodeKind.EXTENSION -> "an extension"
        NodeKind.ELEMENT -> "a list element"
        NodeKind.ENTRY -> "a map entry"
        NodeKind.RULE -> "a rule"
        NodeKind.OP -> "a container op"
    }

    // region Check

    /**
     * The refusal of [plan] by the check of `docs/specs/visual-editor-edits.md` §4, or null when the plan passes. With
     * a [ruleSlot], the check is that of §8.2, under which a rule's consequences outside the slot may change.
     */
    private fun check(
        registry: SchemaRegistry,
        text: String,
        plan: EditPlan.Planned,
        before: Analysis,
        target: Node,
        promise: Promise,
        chain: Set<String>,
        containerCheck: ContainerCheck?,
        evaluate: (ConfigFile, SourceMap) -> EvaluationResult,
        index: SchemaIndex?,
        presets: PresetTable,
        presetSources: List<Contribution>,
        ruleSlot: String?,
    ): EditPlan.Refused? {
        val after = Analysis.of(registry, apply(text, plan), evaluate, index, presets, presetSources)
            ?: return EditPlan.Refused("the planned edit to '${target.id}' does not parse")
        val afterRoot = after.indexed.model.root
            ?: return EditPlan.Refused("the planned edit to '${target.id}' leaves no definition")
        val scope = containerCheck?.container ?: target.id
        val outsideBefore = outside(before.indexed.model.root!!, scope)
        val outsideAfter = outside(afterRoot, scope)
        // A node of the chain may change its row, except its kind. Nodes may also appear under it, such as a block's
        // properties when it gets a value (`docs/specs/visual-editor-edits.md` §6.2). Every other node must stay as it
        // was.
        fun underChain(id: String) = chain.any { id.startsWith("$it.") || id.startsWith("$it[") }
        val changed = (outsideBefore.keys + outsideAfter.keys).filter { id ->
            val b = outsideBefore[id]
            val a = outsideAfter[id]
            when {
                id in chain -> b?.kind != a?.kind
                b == null && underChain(id) -> false
                else -> b != a
            }
        }
        // An edit to a rule may change what this document's rules contribute to this document
        // (`docs/specs/visual-editor-edits.md` §8.2). Outside the slot, only the nodes that a rule reaches, and the
        // nodes under them, may change.
        val consequences = if (ruleSlot == null) emptySet() else changed.filterTo(mutableSetOf()) { id ->
            !under(id, ruleSlot) && (ruleReaches(outsideBefore[id]) || ruleReaches(outsideAfter[id]))
        }
        changed.firstOrNull { id ->
            id !in consequences && !(ruleSlot != null && !under(id, ruleSlot) && consequences.any { under(id, it) })
        }?.let {
            return EditPlan.Refused("the planned edit to '${target.id}' would also change '$it'")
        }
        if (containerCheck != null) {
            val now = find(afterRoot, scope) ?: return EditPlan.Refused("the planned edit removes '$scope' from the model")
            return containerCheck.verify(find(before.indexed.model.root!!, scope)!!, now)?.let(EditPlan::Refused)
        }
        val now = find(afterRoot, target.id) ?: return EditPlan.Refused("the planned edit removes '${target.id}' from the model")
        if (now.state !in promise.states) {
            return EditPlan.Refused("the planned edit leaves '${target.id}' ${now.state}, not ${promise.states.joinToString(" or ")}")
        }
        if (promise.value != null && now.state == NodeState.SET_HERE && now.value != promise.value) {
            return EditPlan.Refused("the planned edit leaves '${target.id}' = ${now.value}, not ${promise.value}")
        }
        if (promise.branch != null && now.state == NodeState.SET_HERE && now.branch != promise.branch) {
            return EditPlan.Refused("the planned edit leaves '${target.id}' ${now.branch}, not ${promise.branch}")
        }
        return null
    }

    /**
     * The refusal of [plan] by the relaxed check of `switchRoot` (`docs/specs/visual-editor-edits.md` §6.2), or null
     * when the plan passes. For `applyPreset` on the root, the check also requires the root to apply
     * [RootSwitch.preset] (§9.2).
     */
    private fun checkRoot(
        registry: SchemaRegistry,
        text: String,
        plan: EditPlan.Planned,
        before: Analysis,
        switch: RootSwitch,
        evaluate: (ConfigFile, SourceMap) -> EvaluationResult,
        index: SchemaIndex?,
        presets: PresetTable,
        presetSources: List<Contribution>,
    ): EditPlan.Refused? {
        val after = Analysis.of(registry, apply(text, plan), evaluate, index, presets, presetSources)
            ?: return EditPlan.Refused("the planned root switch does not parse")
        val afterRoot = after.indexed.model.root
        if (after.definition?.root !== switch.target || afterRoot == null) {
            return EditPlan.Refused("the planned root switch does not evaluate to '${switch.target.blockName}'")
        }
        val beforeRoot = before.indexed.model.root!!
        for (name in switch.kept) {
            val b = find(beforeRoot, name)
            val a = find(afterRoot, name)
            if (a == null || b?.value != a.value || b?.let(::where) != where(a)) {
                return EditPlan.Refused("the planned root switch would change '$name'")
            }
        }
        for (name in switch.keptExtensions) {
            if (find(afterRoot, name)?.state != NodeState.ACTIVE) return EditPlan.Refused("the planned root switch would deactivate '$name'")
        }
        if (switch.preset != null && afterRoot.presetApplied != switch.preset) {
            return EditPlan.Refused("the planned edit leaves the root applying ${afterRoot.presetApplied?.let { "preset '$it'" } ?: "no preset"}, not '${switch.preset}'")
        }
        return null
    }

    /**
     * Whether the [outside] row [row] may change as a consequence of a rule (`docs/specs/visual-editor-edits.md`
     * §8.2). Such a row is an extension, which a rule may activate, or a row whose source is a rule's.
     */
    private fun ruleReaches(row: Row?): Boolean {
        if (row == null) return false
        if (row.kind == NodeKind.EXTENSION) return true
        val kind = row.source?.kind
        return kind == SourceKind.USER_DEFAULT || kind == SourceKind.PRESET || kind == SourceKind.COMPOSED
    }

    /**
     * The refusal of [plan] when one of its edits reaches outside the quotation [slot]
     * (`docs/specs/visual-editor-edits.md` §8.2), else null. An edit may cover the slot's written assignment, with its
     * `///` run and its line. When [slot] is not written, the plan must be one insertion, which may replace the braces
     * and blanks of the empty block that receives it.
     */
    private fun checkConfined(planning: Planning, slot: String, plan: EditPlan.Planned): EditPlan.Refused? {
        val written = (planning.anchors[slot] as? Anchor.Slot)?.written
        val ok = if (written == null) plan.edits.size == 1 && plan.edits.single().let { e ->
            planning.text.substring(e.start, e.end).all { it.isWhitespace() || it == '{' || it == '}' }
        }
        else {
            val from = planning.commentRunStart(planning.lineStart(written.loc)) { it.startsWith("///") }
            val to = planning.lineEnd(written.endLoc).let { if (it < planning.text.length) it + 1 else it }
            plan.edits.all { it.start >= from && it.end <= to }
        }
        return if (ok) null else EditPlan.Refused("the planned edit to '${planning.id}' reaches outside '$slot'")
    }

    internal fun apply(text: String, plan: EditPlan.Planned): String = apply(text, plan.edits)

    internal fun apply(text: String, edits: List<TextEdit>): String =
        edits.sortedByDescending { it.start }.fold(text) { acc, e -> acc.substring(0, e.start) + e.newText + acc.substring(e.end) }

    /**
     * Where a node's value comes from, without the location of its source. In a document that hosts defaults rules for
     * itself, an edit before the rules moves their text. It then moves the location of each value that they
     * contribute. That is not a change of where the value comes from.
     */
    internal fun where(n: Node) = n.source?.copy(at = null)

    /**
     * What the check of `docs/specs/visual-editor-edits.md` §4 compares of a node outside the target's subtree.
     * [source] is the node's source as [where] reads it.
     */
    private data class Row(val kind: NodeKind, val state: NodeState, val value: String?, val branch: String?, val source: Source?)

    /** The [Row] of each node outside [target]'s subtree, by id. */
    private fun outside(root: Node, target: String): Map<String, Row> {
        val out = LinkedHashMap<String, Row>()
        fun walk(n: Node) {
            if (n.id == target) return
            out[n.id] = Row(n.kind, n.state, n.value, n.branch, where(n))
            n.children.forEach(::walk)
        }
        walk(root)
        return out
    }

    // endregion

    // region Model tree

    /** Whether [id] is [ancestor] or lies under it. */
    private fun under(id: String, ancestor: String) =
        id == ancestor || id.startsWith("$ancestor.") || id.startsWith("$ancestor[") || id.startsWith("$ancestor{")

    /** The node that [id] sits directly under, or null for the root or an unknown id. */
    internal fun parentOf(root: Node, id: String): Node? = ancestorsOf(root, id).lastOrNull()

    /** The ops that take an item out of its container, whose plans select the node of [afterRemove]. */
    private val REMOVES = setOf(EditOpKind.REMOVE_ELEMENT, EditOpKind.REMOVE_OP, EditOpKind.REMOVE_RULE, EditOpKind.REMOVE_PRESET)

    /**
     * The node that a plan removing [removed] selects: the next live item of its container, which takes its place,
     * else the container. It is null for the root.
     *
     * The check of each remove requires the removed item to leave the live items, and a removed inherited element
     * shows apart, as removed. The id is then the id that the next item has after the edit:
     *
     * - for an item addressed by index (`tags[1]`, `defaults[0]`, an op `{1}`), the removed item's id, which passes
     *   to the next item;
     * - for a keyed item (`env["B"]`, `presets["b"]`), the next item's id, which does not change.
     */
    internal fun afterRemove(root: Node, removed: Node): String? {
        val container = parentOf(root, removed.id) ?: return null
        val live = container.children.filter { it.kind == removed.kind && it.state != NodeState.REMOVED }
        val i = live.indexOfFirst { it.id == removed.id }
        val next = live.getOrNull(i + 1)?.takeIf { i >= 0 } ?: return container.id
        val keyed = removed.kind == NodeKind.ENTRY || (removed.kind == NodeKind.RULE && removed.rule?.preset != null)
        return if (keyed) next.id else removed.id
    }

    /** The nodes above [id], root first; empty for the root or an unknown id. */
    internal fun ancestorsOf(root: Node, id: String): List<Node> {
        val path = ArrayList<Node>()
        var n = root
        while (n.id != id) {
            path += n
            n = n.children.firstOrNull { c -> id == c.id || under(id, c.id) } ?: return emptyList()
        }
        return path
    }

    /**
     * The quotation slot that is [id] or whose subtree holds [id] (`docs/specs/visual-editor-edits.md` §8.2), or null
     * when there is none.
     */
    internal fun ruleSlotOf(root: Node, id: String): String? {
        fun walk(n: Node, slot: String?): String? {
            val here = if (n.ruleSlot) n.id else slot
            if (n.id == id) return here
            return n.children.firstNotNullOfOrNull { c -> if (id == c.id || under(id, c.id)) walk(c, here) else null }
        }
        return walk(root, null)
    }

    internal fun find(root: Node, id: String): Node? {
        if (root.id == id) return root
        return root.children.firstNotNullOfOrNull { find(it, id) }
    }

    // endregion
}
