package xdl.editor.presentation

import xdl.editor.model.BranchShape
import xdl.editor.model.ContainerShape
import xdl.editor.model.Control
import xdl.editor.model.Location
import xdl.editor.model.Node
import xdl.editor.model.NodeKind
import xdl.editor.model.NodeState
import xdl.editor.model.Source
import xdl.editor.model.SourceKind

/**
 * The presentation rules of the visual editor's tree (`docs/specs/visual-editor-ux.md` §4). They set which rows of an
 * editor model show, in which order, and what each row shows besides its control. A client lays out the rows of
 * [visible] or [filtered], and takes each row's title, icons, notes and tooltip from the other functions here. The
 * rules are pure functions and hold no state. An icon is a name, which each client maps to an image.
 */
object ModelRows {

    // region Rows
    /**
     * One row of the tree. With [addSlot], the row is the add slot that ends an open container's rows ([visible]), and
     * [node] is the container.
     */
    data class Row(
        val node: Node, val depth: Int, val expandable: Boolean, val addSlot: Boolean = false, private val slot: String? = null,
        /**
         * The extra indent, in the client's unit, that the row takes from the record-branch elements ([pickerInName])
         * among its ancestors ([arrowShift]).
         */
        val shift: Int = 0,
        /** The [arrowShift] of each ancestor row, nearest last, for the nesting guides. It has [depth] entries. */
        val levelShifts: List<Int> = emptyList(),
    ) {
        /**
         * How far right of its depth's indent the row's arrow stands. A record-branch element's arrow stands in the
         * slot of the list marker (`docs/specs/visual-editor-ux.md` §5), [PICKER_ARROW_SHIFT] further right. The
         * row's children and its guide start there.
         */
        val arrowShift: Int get() = shift + if (!addSlot && pickerInName(node)) PICKER_ARROW_SHIFT else 0

        /**
         * The row's identity across refreshes, unique among the rows. In the rows of [visible], a live map entry or a
         * preset has its place in its container as this identity. A rename of its key then keeps the row and the focus
         * of its key field. See `docs/specs/visual-editor-ux.md` §4. In the rows that [filtered] builds under a filter
         * or a search, this identity is its node's id.
         */
        val key: String get() = slot ?: if (addSlot) node.id + "#add" else node.id

        /** Whether the row's name column holds only the list marker, at its indent, and no title ([nameCell]). */
        val markerBesideValue: Boolean get() = !addSlot && node.kind == NodeKind.ELEMENT && !expandable && recordName(node) == null
    }

    /** Whether [node] is a quotation slot, a property typed `[default]` or `[String: default]` ([Node.ruleSlot]). */
    fun isRuleSlot(node: Node): Boolean = node.ruleSlot || node.type.label.removeSuffix("?") in RULE_SLOT_TYPES

    private val RULE_SLOT_TYPES = setOf("[default]", "[String: default]")

    internal fun isPreset(node: Node): Boolean = node.kind == NodeKind.RULE && node.rule?.preset != null

    /**
     * A node's children in display order (`docs/specs/visual-editor-ux.md` §4). The
     * quotation slots ([isRuleSlot]) come last, since they hold rules about other blocks and not this block's settings.
     */
    fun ordered(children: List<Node>): List<Node> {
        if (children.none(::isRuleSlot)) return children
        return children.filterNot(::isRuleSlot) + children.filter(::isRuleSlot)
    }

    private const val ARROW_BOX_WIDTH = 12
    private const val ARROW_TO_MARKER_GAP = 6
    private const val MARKER_SLOT_WIDTH = 24
    private const val ARROW_CENTER = ARROW_BOX_WIDTH / 2
    private const val MARKER_CENTER = ARROW_BOX_WIDTH + ARROW_TO_MARKER_GAP + MARKER_SLOT_WIDTH / 2

    /**
     * How far right of its depth's arrow column a record-branch element's arrow stands ([pickerInName]), to line up
     * with the markers of its scalar siblings.
     */
    const val PICKER_ARROW_SHIFT = MARKER_CENTER - ARROW_CENTER

    /**
     * The rows of [root] with the nodes of [expanded] open. An open node's row is followed by its children's rows in
     * display order ([ordered]), then by its add slot when it has one ([hasAddSlot]).
     */
    fun visible(root: Node, expanded: Set<String>): List<Row> = buildList {
        fun add(node: Node, depth: Int, slot: String? = null, shift: Int = 0, levelShifts: List<Int> = emptyList()) {
            val row = Row(node, depth, node.children.isNotEmpty(), slot = slot, shift = shift, levelShifts = levelShifts)
            add(row)
            if (node.id in expanded) {
                val below = levelShifts + row.arrowShift
                ordered(node.children).forEachIndexed { i, child -> add(child, depth + 1, entrySlot(node, child, i), row.arrowShift, below) }
                if (hasAddSlot(node)) {
                    add(Row(node, depth + 1, false, addSlot = true, shift = row.arrowShift, levelShifts = below))
                }
            }
        }
        add(root, 0)
    }

    /**
     * Whether the rows of [node], when it is open, end in an add slot. They do for a container with items, other than
     * the two below, and for an op, also while its payload is empty. An item of a container of a rule body is added
     * under its op (`docs/specs/visual-editor-ux.md` §4).
     *
     * An `OPS` container ([ContainerShape.OPS]) has none, since an item goes into one of its ops, and the container's
     * row adds an op. A restricted container has none either.
     */
    private fun hasAddSlot(node: Node): Boolean =
        (node.children.isNotEmpty() || node.kind == NodeKind.OP) && NodeEdits.isContainer(node) && !isOpContainer(node) && node.restriction == null

    /**
     * The identity of [child]'s row, by its place among [parent]'s children, when [child] is a live map entry or a
     * preset ([Row.key]).
     */
    private fun entrySlot(parent: Node, child: Node, index: Int): String? = when {
        child.kind == NodeKind.ENTRY && child.state != NodeState.REMOVED -> "${parent.id}#entry$index"
        isPreset(child) -> "${parent.id}#preset$index"
        else -> null
    }
    // endregion

    // region Warnings
    /**
     * The tooltip of a row's warning triangle, or null when [node] has no warning and the row shows no triangle. It
     * gives each warning of the node (`docs/specs/visual-editor-model.md` §11) without the code that ends its message
     * ([WARNING_CODE]). The fix of that code follows it, where [WARNING_FIXES] has one.
     */
    fun warningText(node: Node): String? = node.warnings.takeIf { it.isNotEmpty() }?.joinToString("\n\n") { message ->
        val match = WARNING_CODE.find(message)
        val code = match?.groupValues?.get(1)
        val text = if (match != null) message.removeRange(match.range).trimEnd() else message
        WARNING_FIXES[code]?.let { "$text.\n$it" } ?: text
    }

    /**
     * The code that ends a warning's message, such as ` (W-DEFAULT-REDUNDANT)`. Only some warnings end their message
     * in a code (`DiagnosticCodes` in `:xdl-eval`).
     */
    private val WARNING_CODE = Regex("""\s*\((W-[A-Z-]+)\)\s*$""")

    /**
     * The one-line fix of a warning, by its code (`docs/specs/visual-editor-ux.md` §4). The fix of
     * `W-DEFAULT-CONFLICT` is never shown, since the message of that warning ends in no code.
     */
    private val WARNING_FIXES = mapOf(
        "W-DEFAULT-REDUNDANT" to "Remove this value: the same rule already sets it.",
        "W-COMPOSE-NOOP-REMOVE" to "Remove the 'remove', or check the value it names.",
        "W-COMPOSE-NONEMPTY-EMPTY-SEED" to "Write '{ reset [] }' to empty the value.",
        "W-DEFAULT-CONFLICT" to "Make the contributions agree, or set the value explicitly.",
    )
    // endregion

    // region Source column
    /**
     * The source column's label for [source] (`docs/specs/visual-editor-ux.md` §4). A value written in this
     * document has none, since its text shows it. The label of a value from a preset names no preset. The
     * tooltip names it ([sourceDetail]), and so does the picker of the row that applies it.
     */
    fun sourceLabel(source: Source?): String? = when (source?.kind) {
        SourceKind.PRESET -> "preset"
        else -> sourceDetail(source)
    }

    /** Where a value comes from, in full, for the tooltip. */
    fun sourceDetail(source: Source?): String? = when (source?.kind) {
        null, SourceKind.CONFIG -> null
        SourceKind.SCHEMA_DEFAULT -> "schema default"
        SourceKind.USER_DEFAULT -> "${source.layer} default"
        SourceKind.PRESET -> "${source.layer} preset '${source.preset}'"
        SourceKind.COMPOSED -> "composed"
    }

    /**
     * The source column's text for [node]: where its value comes from, else, for an extension, who activates it
     * ([Node.activatedBy]).
     */
    fun sourceLabel(node: Node): String? = sourceLabel(node.source ?: node.activatedBy)
        ?: if (activatedByDefault(node)) ACTIVATED_LABEL else null

    private fun activatedByDefault(node: Node) =
        node.kind == NodeKind.EXTENSION && node.state == NodeState.ACTIVE && node.written == null

    private fun activatedByPresetBundle(node: Node) =
        node.kind == NodeKind.EXTENSION && node.activatedBy?.preset != null && node.source == null

    const val ACTIVATED_LABEL = "activated by a default"
    // endregion

    // region Titles and names
    /**
     * The title of [node]'s row (`docs/specs/visual-editor-ux.md` §4). A record element's title is its display name,
     * else its record's name. A map entry's title is its key, as [NodeEdits.choiceText] shows it.
     *
     * Deliberate: the title of a list element with no record name ([recordName]) is a bullet, and not its index. The
     * order shows, and a move then renumbers nothing.
     */
    fun title(node: Node): String = when (node.kind) {
        NodeKind.ELEMENT -> recordName(node)?.let { node.displayName ?: it } ?: LIST_MARKER
        NodeKind.ENTRY -> entryKey(node.name)
        NodeKind.RULE -> node.displayName ?: node.rule?.preset ?: node.rule?.headDisplayName ?: node.rule?.head ?: node.name
        else -> node.displayName ?: node.name
    }

    const val LIST_MARKER = "•"

    /**
     * The code name that a row shows after its title with code names on (`docs/specs/visual-editor-ux.md` §3), which
     * speed search matches too. Null where the title says it already. A map entry has none, since its key is its title.
     */
    fun codeName(node: Node): String? = when (node.kind) {
        NodeKind.ELEMENT -> recordName(node)
        NodeKind.ENTRY -> null
        NodeKind.RULE -> node.rule?.preset?.takeIf { it != title(node) } ?: node.rule?.head
        else -> node.name
    }?.takeIf { it != title(node) }

    /**
     * Whether [node]'s title is a code name, for a node with no display name. A client shows such a title in the code
     * font (`docs/specs/visual-editor-ux.md` §1). A list element's bullet and a map entry's key are not code names.
     */
    fun titleIsCode(node: Node): Boolean = when (node.kind) {
        NodeKind.ELEMENT -> recordName(node) != null && node.displayName == null
        NodeKind.ENTRY -> false
        NodeKind.RULE -> node.displayName == null && node.rule?.let { it.preset != null || it.headDisplayName == null } ?: false
        else -> node.displayName == null
    }

    /**
     * The record name of a record list element, or of the record branch that a union element resolved to. Null for any
     * other node, and for a removed element.
     */
    fun recordName(node: Node): String? {
        if (node.kind != NodeKind.ELEMENT || node.state == NodeState.REMOVED) return null
        return when (val control = node.type.control) {
            is Control.Record -> node.type.label
            is Control.Union -> control.branches.firstOrNull { it.label == node.branch }?.takeIf { it.shape == BranchShape.RECORD }?.label
            else -> null
        }
    }

    /**
     * Whether [node] is a union list element in a record branch, whose name column holds the branch picker where the
     * record's name would be. On a read-only row, it holds the branch's name as text ([NodeEdits.pickerSwitchable]).
     * The rule is `docs/specs/visual-editor-ux.md` §5. A map entry keeps its key in the name column.
     */
    fun pickerInName(node: Node): Boolean = node.kind == NodeKind.ELEMENT && node.type.control is Control.Union && recordName(node) != null

    /**
     * Whether [node]'s row shows the list marker before its title (`docs/specs/visual-editor-ux.md` §4).
     */
    fun listMarker(node: Node): Boolean = (node.kind == NodeKind.ENTRY || recordName(node) != null) && !pickerInName(node)

    /** The code name that a picker shows beside a choice's [displayName]. */
    fun choiceCodeName(displayName: String?, codeName: String): String? = codeName.takeIf { displayName != null && displayName != it }

    /**
     * The key of an entry as its title, from its [name] (`docs/specs/visual-editor-model.md` §3). The name is
     * `[<key literal>]` for a live entry, and the key literal for a removed one.
     */
    private fun entryKey(name: String): String {
        val key = name.removeSurrounding("[", "]")
        return NodeEdits.choiceText(key)
    }
    // endregion

    // region Icons
    /**
     * The icon of the source column for where [node]'s value comes from
     * (`docs/specs/visual-editor-ux.md` §4). A value written in this document has none.
     */
    fun sourceIcon(node: Node): String? = when {
        // An activation that a preset's bundle makes, which this document can neither deactivate nor detach
        // (`docs/specs/visual-editor-ux.md` §5).
        activatedByPresetBundle(node) -> "preset_locked"
        activatedByDefault(node) -> "activated"
        else -> when (node.source?.kind) {
            SourceKind.SCHEMA_DEFAULT -> "schema"
            SourceKind.USER_DEFAULT -> node.source?.layer?.takeIf { it in LAYER_ICONS }
            SourceKind.PRESET -> PRESET_ICON
            SourceKind.COMPOSED -> "composed"
            SourceKind.CONFIG, null -> null
        }
    }

    /**
     * The icon before a value that states a condition and not a value, or null. A client shows it by the text that it
     * qualifies. With [schemaOnly] true ([ModelRows.schemaOnly]), a [NodeState.MISSING] property takes the not-set
     * icon, since it is [required] and not a problem.
     */
    fun stateIcon(node: Node, schemaOnly: Boolean = false): String? = when (node.state) {
        NodeState.CONFLICT -> CONFLICT_ICON
        NodeState.MISSING -> if (schemaOnly) NOT_SET_ICON else MISSING_ICON
        NodeState.REMOVED -> REMOVED_ICON
        NodeState.NOT_SET -> NOT_SET_ICON
        else -> null
    }

    /** Whether the state icon [icon] is drawn in the error color; the other state icons take the muted color. */
    fun isErrorIcon(icon: String): Boolean = icon == CONFLICT_ICON || icon == MISSING_ICON

    private const val CONFLICT_ICON = "conflict"
    private const val MISSING_ICON = "missing"
    private const val NOT_SET_ICON = "absent"
    private const val REMOVED_ICON = "removed"
    private const val PRESET_ICON = "preset"

    private val LAYER_ICONS = setOf("plugin", "settings", "project", "init")

    /**
     * The icon beside [node]'s title for its kind (`docs/specs/visual-editor-ux.md` §4). A record or a
     * scalar has none. The tooltip gives every type.
     */
    fun kindIcon(node: Node): String? = when {
        isPreset(node) -> PRESET_ICON
        node.kind == NodeKind.EXTENSION -> "extension"
        NodeEdits.containerControl(node) is Control.ListOf -> "list"
        NodeEdits.containerControl(node) is Control.MapOf -> "map"
        else -> null
    }

    /** The tooltip of a kind icon, such as "List" for `list`. */
    fun kindLabel(icon: String): String = icon.replaceFirstChar(Char::uppercaseChar)
    // endregion

    // region Values and styles
    /**
     * What a read-only value cell says: [node]'s condition where its state is one, else [value] as
     * [NodeEdits.displayText] shows it, else a container's [containerSummary]. [value] is the node's literal, or one
     * that a client has sent and that no model carries yet (`docs/specs/visual-editor-ux.md` §4). With [schemaOnly]
     * true, a missing property reads "required" ([required]).
     */
    fun valueText(node: Node, value: String? = node.value, schemaOnly: Boolean = false): String = when (node.state) {
        NodeState.NOT_SET -> "not set"
        NodeState.MISSING -> if (schemaOnly) "required" else "missing"
        NodeState.AVAILABLE -> "available"
        NodeState.CONFLICT -> "conflict"
        else -> NodeEdits.displayText(node, value) ?: containerSummary(node) ?: if (node.state == NodeState.ACTIVE && node.id.isNotEmpty()) "active" else ""
    }

    /**
     * What a container row shows as its value (`docs/specs/visual-editor-ux.md` §4): "empty", else the
     * count of its live items ([liveCount]). Null for a node that is not a container, and for one that is not set,
     * missing or available.
     */
    fun containerSummary(node: Node): String? {
        val map = when (NodeEdits.containerControl(node)) {
            is Control.ListOf -> false
            is Control.MapOf -> true
            else -> return null
        }
        if (node.state == NodeState.NOT_SET || node.state == NodeState.MISSING || node.state == NodeState.AVAILABLE) return null
        val n = liveCount(node)
        val noun = when {
            isRuleSlot(node) -> if (map) "preset" else "rule"
            map -> "entry"
            else -> "item"
        }
        val count = when (n) {
            0 -> "empty"
            1 -> "1 $noun"
            else -> "$n " + if (noun == "entry") "entries" else noun + "s"
        }
        // A container that a lower layer's `restrict` seals says so in short. The tooltip gives the restriction in
        // full (`restrictionNote`).
        return if (node.restriction != null) "$count, restricted" else count
    }

    /**
     * Whether [node] shows as written in this document, in the platform's "modified" style
     * (`docs/specs/visual-editor-ux.md` §4). A written node in a problem state does not,
     * and keeps the color of its problem.
     */
    fun writtenHere(node: Node): Boolean = node.kind != NodeKind.ROOT && node.written != null &&
        (node.state == NodeState.SET_HERE || node.state == NodeState.ACTIVE)

    fun muted(node: Node): Boolean =
        node.state == NodeState.NOT_SET || node.state == NodeState.AVAILABLE || node.state == NodeState.REMOVED

    /** The tone of a read-only value ([valueTone]). */
    enum class Tone { ERROR, NORMAL, MUTED }

    fun valueTone(node: Node, schemaOnly: Boolean = false): Tone = when (node.state) {
        NodeState.MISSING -> if (schemaOnly) Tone.MUTED else Tone.ERROR
        NodeState.INVALID, NodeState.CONFLICT -> Tone.ERROR
        NodeState.SET_HERE, NodeState.ACTIVE -> Tone.NORMAL
        else -> Tone.MUTED
    }
    // endregion

    // region Rule heads
    /**
     * What a rule's value column says: what its head targets, by display name else qualified name, and the preset
     * that a refined head names ([xdl.editor.model.RuleTarget.via]). Where the title names the target already, it says
     * only that preset, or nothing. The head as written is in the tooltip ([ruleHeadDetail]). Null for a head that
     * does not resolve ([ruleProblem]).
     */
    fun ruleTarget(node: Node): String? {
        val rule = node.rule ?: return null
        val target = rule.target ?: return null
        val titled = rule.preset == null && node.displayName == null && rule.headDisplayName != null
        if (titled) return target.via?.let { "via preset $it" }
        return "for " + (rule.headDisplayName ?: target.qname) + (target.via?.let { " (via preset $it)" } ?: "")
    }

    /** The tooltip's line for a rule: its head as written, and the declaration that it resolves to. */
    fun ruleHeadDetail(node: Node): String? {
        val rule = node.rule ?: return null
        return "Head: ${rule.head}" + (rule.target?.let { " → ${it.qname}" } ?: "")
    }

    /** Why a rule's head does not resolve, or null when it resolves or [node] is not a rule. */
    fun ruleProblem(node: Node): String? = node.rule?.takeIf { it.target == null }?.let { it.problem ?: node.diagnostics.firstOrNull() ?: "the head does not resolve" }
    // endregion

    // region Docs and tooltip
    /**
     * The docs line under a row's title: the summary ([Node.summary]), ending in " …" when the docs go on ([more]). A
     * click then shows the docs in full (`docs/specs/visual-editor-ux.md` §4).
     */
    data class DocsLine(val text: String, val more: Boolean)

    /** The docs line of [node], or null when the node has no summary. */
    fun docsLine(node: Node): DocsLine? {
        val summary = node.summary ?: return null
        val more = node.docs?.let { hasMore(it, summary) } ?: false
        return DocsLine(if (more) "$summary …" else summary, more)
    }

    /**
     * Whether [docs] say more than their [summary], the first paragraph on one line. Docs that are only that
     * paragraph, wrapped over several lines, say no more, since they render the same.
     */
    fun hasMore(docs: String, summary: String): Boolean = docs.lines().joinToString(" ") { it.trim() }.trim() != summary

    /**
     * The paragraphs of the tooltip of [node]'s name, which follow its title (`docs/specs/visual-editor-ux.md` §4).
     */
    fun tooltip(node: Node): List<String> = buildList {
        add(node.id.ifEmpty { node.name } + ": " + node.type.label)
        ruleHeadDetail(node)?.let(::add)
        node.docs?.let(::add)
        sourceDetail(node.source)?.let { label ->
            add("Value from: $label" + documentSuffix(node.source?.at))
        }
        restrictionNote(node)?.let { add(it.replaceFirstChar(Char::uppercaseChar)) }
    }
    // endregion

    // region Name cells
    /**
     * What a row puts in the name column, from which a client measures the column's width ([NameColumn]). [text] is
     * the title, or null where the row shows none ([Row.markerBesideValue], an add slot). [kindIcon] is whether a kind
     * icon follows it, and [bullet] whether the list marker comes before it ([listMarker]).
     */
    data class NameCell(val text: String?, val depth: Int, val kindIcon: Boolean, val bullet: Boolean = false)

    fun nameCell(row: Row): NameCell {
        val text = if (row.markerBesideValue || row.addSlot) null else title(row.node)
        return NameCell(text, row.depth, text != null && kindIcon(row.node) != null, bullet = text != null && listMarker(row.node))
    }

    fun entryBullet(node: Node): Boolean = listMarker(node)

    /**
     * The name cells that the column is sized from, those of every row of the tree with every node expanded.
     * Expanding or collapsing a block then does not move the values.
     */
    fun nameCells(root: Node): List<NameCell> = visible(root, expandableIds(root)).map(::nameCell)
    // endregion

    /** Where Jump to Source goes, with [document] null for this document. */
    data class Target(val document: String?, val offset: Int)

    /**
     * Where Jump to Source goes from [node]'s row, what is written in this document for it, else the location of its
     * value's source ([Node.source]). That location is a defaults rule, a preset or a schema declaration. Null for a
     * node with neither, such as one not set.
     */
    fun target(node: Node): Target? =
        node.written?.let { Target(null, it.start) } ?: node.source?.at?.let { Target(it.document, it.range.start) }

    /**
     * The titles of [root]'s children named by [names], such as the `dropped` of a root switch's plan
     * ([xdl.editor.model.EditPlan.Planned.dropped]). A name that no child has stays as it is.
     */
    fun displayNames(root: Node, names: List<String>): List<String> =
        names.map { name -> root.children.firstOrNull { it.name == name }?.let(::title) ?: name }

    /**
     * The deepest node whose written range holds [offset] or ends at it. It is the row that a caret at [offset]
     * selects (`docs/specs/visual-editor-ux.md` §2). A root with no written range holds every offset.
     */
    fun nodeAt(root: Node, offset: Int): Node? {
        val here = root.written?.let { offset >= it.start && offset <= it.end } ?: (root.kind == NodeKind.ROOT)
        if (!here) return null
        return root.children.firstNotNullOfOrNull { nodeAt(it, offset) } ?: root.takeIf { it.written != null || it.kind == NodeKind.ROOT }
    }

    /**
     * The ids of the rows that flash after a refresh, against the [previous] model (`docs/specs/visual-editor-ux.md`
     * §2). A row flashes when its node is new, or when its value, state, source or branch
     * has changed. A list element that its list held before with the same content, at any position, has not changed,
     * and neither has anything in it. The root never flashes, and there is no flash on the first model.
     *
     * TODO: Compare a source without its offsets. Today an edit above a rule or a preset moves it, which changes the
     * source of every value that it sets. Each of those rows then flashes.
     */
    fun changedIds(previous: Node?, next: Node): Set<String> {
        if (previous == null) return emptySet()
        fun facts(n: Node) = listOf(n.value, n.state, n.source, n.branch)
        val before = HashMap<String, Node>()
        fun index(n: Node) { before[n.id] = n; n.children.forEach(::index) }
        index(previous)
        // A node and its subtree, by content.
        //
        // Deliberate: `changedIds` compares an element by this print, and not by its id, since its id is its position.
        fun print(n: Node): Any = listOf(n.kind, n.name.takeIf { n.kind != NodeKind.ELEMENT }, facts(n), n.children.map(::print))
        return buildSet {
            fun walk(n: Node, previousSiblings: List<Any>) {
                val prev = before[n.id]
                if (n.kind == NodeKind.ELEMENT) {
                    val print = print(n)
                    if ((prev != null && print(prev) == print) || previousSiblings.any { it == print }) return
                }
                if (n.kind != NodeKind.ROOT && (prev == null || facts(prev) != facts(n))) add(n.id)
                val siblings = prev?.children.orEmpty().map(::print)
                n.children.forEach { walk(it, siblings) }
            }
            walk(next, emptyList())
        }
    }

    // region Errors
    /**
     * What a row shows for the [errors] that it carries ([errorRows]), by `docs/specs/visual-editor-ux.md` §4. Several
     * errors read as their count, so that a collapsed container does not show one of them as if it were the only one.
     */
    fun errorText(errors: List<String>): String? = when (errors.size) {
        0 -> null
        1 -> errors[0]
        else -> "${errors.size} errors"
    }

    /**
     * The tooltip of a row's error icon (`docs/specs/visual-editor-ux.md` §4): the [refusal] of
     * an edit made on the row, else its [errors]. Several errors read as their count with each error under it, since
     * the row's line has room only for the count. Null when the row has neither, and the row then shows no icon.
     */
    fun errorIconText(errors: List<String>, refusal: String? = null): String? {
        if (refusal != null) return refusal
        val text = errorText(errors) ?: return null
        return if (errors.size == 1) text else errors.joinToString("\n", prefix = "$text\n")
    }

    /**
     * The errors that each row of [visible] shows, by the id of its node (`docs/specs/visual-editor-ux.md` §4). An
     * error shows on the deepest node that has it, or on that node's nearest visible ancestor when the node is hidden.
     * The other ancestors do not show it, although their [Node.diagnostics] hold it.
     */
    fun errorRows(root: Node, visible: Set<String>): Map<String, List<String>> {
        val shown = LinkedHashMap<String, MutableList<String>>()
        fun walk(node: Node, nearestVisible: String?) {
            val here = if (node.id in visible) node.id else nearestVisible
            // `own` holds the errors that none of the node's children holds. Each occurrence counts, since one text
            // may repeat.
            val own = node.diagnostics.toMutableList()
            node.children.forEach { child -> child.diagnostics.forEach { own.remove(it) } }
            if (own.isNotEmpty() && here != null) shown.getOrPut(here) { mutableListOf() } += own
            node.children.forEach { walk(it, here) }
        }
        walk(root, null)
        return shown
    }
    // endregion

    // region Read-only rows
    /**
     * The note of each row in a container that a lower layer's `restrict` seals, the container's row included, by id.
     * Such a row is read-only, since nothing that this document adds there takes effect
     * (`docs/specs/visual-editor-ux.md` §4).
     */
    fun restrictionNotes(root: Node): Map<String, String> =
        notesUnder(root, self = true) { n, inherited -> restrictionNote(n) ?: inherited }

    /** The note of a restricted [node], naming the restriction's source, for its row and its tooltip. */
    fun restrictionNote(node: Node): String? = node.restriction?.let { r ->
        "restricted by ${sourceLabel(r) ?: "a lower layer"}" + documentSuffix(r.at)
    }

    private fun documentSuffix(at: Location?): String = at?.let { " (${it.document.substringAfterLast('/')})" } ?: ""

    /**
     * The ids of the rows that only show a schema, under an available extension (`docs/specs/visual-editor-model.md`
     * §10) or an unset record ([isUnsetRecord], §13). A [NodeState.MISSING] property there is [required] and not a
     * problem.
     */
    fun schemaOnly(root: Node): Set<String> = insideInactiveExtension(root) + insideUnsetRecord(root)

    /**
     * Whether [node] is a property that adding its record or activating its extension requires, in a row that only
     * shows a schema ([schemaOnly]). It reads "required" and not "missing" (`docs/specs/visual-editor-ux.md` §4).
     */
    fun required(node: Node, schemaOnly: Boolean): Boolean = schemaOnly && node.state == NodeState.MISSING

    /**
     * The ids of the nodes under an available extension, read-only until it is activated
     * (`docs/specs/visual-editor-model.md` §10).
     */
    fun insideInactiveExtension(root: Node): Set<String> =
        notesUnder(root, self = false) { n, inherited -> inherited ?: INACTIVE_NOTE.takeIf { isInactiveExtension(n) } }.keys

    private fun isInactiveExtension(node: Node): Boolean = node.kind == NodeKind.EXTENSION && node.state == NodeState.AVAILABLE

    /**
     * The ids of the nodes under an unset record ([isUnsetRecord]), read-only until the record is added
     * (`docs/specs/visual-editor-model.md` §13). The record's row is not among them.
     */
    fun insideUnsetRecord(root: Node): Set<String> =
        notesUnder(root, self = false) { n, inherited -> inherited ?: UNSET_RECORD_NOTE.takeIf { isUnsetRecord(n) } }.keys

    /**
     * Whether [node] is an unset record, a record property not written in this document, shown with its schema.
     * Such a property is the only `NOT_SET` or `MISSING` property with children (`docs/specs/visual-editor-model.md`
     * §13).
     */
    fun isUnsetRecord(node: Node): Boolean =
        node.kind == NodeKind.PROPERTY && (node.state == NodeState.NOT_SET || node.state == NodeState.MISSING) && node.children.isNotEmpty()

    /**
     * The note of each node under a list element or map entry not written in this document, by id. An example is
     * a leaf of an inherited record element. These rows are read-only, and the member's row is not among them. The
     * rule is `docs/specs/visual-editor-ux.md` §5, which records the open question of an inherited record entry.
     */
    fun insideUnwrittenMember(root: Node): Map<String, String> = notesUnder(root, self = false) { n, inherited ->
        inherited ?: if (isUnwrittenMember(n)) {
            if (n.kind == NodeKind.ENTRY) "Inside a map entry this document does not write" else "Inside a list element this document does not write"
        } else null
    }

    private fun isUnwrittenMember(node: Node): Boolean =
        (node.kind == NodeKind.ELEMENT || node.kind == NodeKind.ENTRY) && node.writtenValue == null && node.state != NodeState.REMOVED

    /**
     * The note of every read-only row, by id, for a client that reads one note per row. Where several apply, a row
     * takes the first of a restriction's, an available extension's, an unset record's ([isUnsetRecord]) and an
     * unwritten member's ([insideUnwrittenMember]).
     */
    fun readOnlyNotes(root: Node): Map<String, String> {
        val restricted = restrictionNotes(root)
        val inactive = insideInactiveExtension(root)
        val unset = insideUnsetRecord(root)
        val unwritten = insideUnwrittenMember(root)
        return buildMap {
            putAll(unwritten)
            for (id in unset) put(id, UNSET_RECORD_NOTE)
            for (id in inactive) put(id, INACTIVE_NOTE)
            putAll(restricted)
        }
    }

    const val INACTIVE_NOTE = "Inside an inactive extension; activate it to edit"
    const val UNSET_RECORD_NOTE = "Inside a record this document does not write; add it to edit"

    /**
     * The note of each node under [root], by id. [note] gives the note of a node's subtree, from the node and from the
     * note that it inherits, either of which may take precedence. With [self], a node carries its subtree's note, as
     * a restricted container does. Without it, only the nodes under it do, as under an available extension, an unset
     * record ([isUnsetRecord]) or an unwritten member ([insideUnwrittenMember]).
     */
    private fun notesUnder(root: Node, self: Boolean, note: (Node, String?) -> String?): Map<String, String> = buildMap {
        fun walk(n: Node, inherited: String?) {
            val own = note(n, inherited)
            val shown = if (self) own else inherited
            if (shown != null) put(n.id, shown)
            n.children.forEach { walk(it, own) }
        }
        walk(root, null)
    }
    // endregion

    /** Each node's parent, by the node's id. */
    fun parents(root: Node): Map<String, Node> = buildMap {
        fun walk(n: Node) { n.children.forEach { put(it.id, n); walk(it) } }
        walk(root)
    }

    fun find(root: Node, id: String): Node? =
        if (root.id == id) root else root.children.firstNotNullOfOrNull { find(it, id) }

    // region Filters and search
    /**
     * A filter of the tree's filter menu (`docs/specs/visual-editor-ux.md` §3), with the [label] that the menu shows.
     */
    enum class Filter(val label: String) {
        ALL("All"), SET_HERE("Set here"), INHERITED("Inherited"), NOT_SET("Not set"), PROBLEMS("Problems");
    }

    /** Whether [node] matches [filter]. With [schemaOnly], a [required] property does not match [Filter.PROBLEMS]. */
    fun matches(node: Node, filter: Filter, schemaOnly: Boolean = false): Boolean = when (filter) {
        Filter.ALL -> true
        Filter.SET_HERE -> node.state == NodeState.SET_HERE || (node.state == NodeState.ACTIVE && node.written != null)
        Filter.INHERITED -> node.state == NodeState.INHERITED || (node.state == NodeState.ACTIVE && node.written == null && node.kind != NodeKind.ROOT)
        Filter.NOT_SET -> node.state == NodeState.NOT_SET || node.state == NodeState.AVAILABLE || node.state == NodeState.MISSING
        Filter.PROBLEMS -> node.state == NodeState.INVALID || (node.state == NodeState.MISSING && !schemaOnly) || node.state == NodeState.CONFLICT || node.diagnostics.isNotEmpty() || node.warnings.isNotEmpty()
    }

    /** Whether speed search finds [node] for [query], which its title, name or code name holds, ignoring case. */
    fun matches(node: Node, query: String): Boolean =
        query.isBlank() || title(node).contains(query, ignoreCase = true) || node.name.contains(query, ignoreCase = true) ||
            codeName(node)?.contains(query, ignoreCase = true) == true

    /** The characters speed search takes besides letters and digits. */
    val SEARCH_PUNCTUATION: Set<Char> = setOf(' ', '_', '-', '.')

    /**
     * The rows under a filter and a search: every row that matches both, with its ancestors for context. The paths to
     * them are open, whatever [expanded] holds. With no filter and no search, the rows of [visible].
     *
     * TODO: Key the row of a live map entry or a preset by its place under a filter or a search, as [visible] does.
     * Today a row that this function builds under a filter or a search has its node's id as its [Row.key], which a
     * rename changes.
     */
    fun filtered(root: Node, expanded: Set<String>, filter: Filter, query: String = ""): List<Row> {
        if (filter == Filter.ALL && query.isBlank()) return visible(root, expanded)
        val schema = if (filter == Filter.PROBLEMS) schemaOnly(root) else emptySet()
        fun hit(n: Node) = n.kind != NodeKind.ROOT && matches(n, filter, n.id in schema) && matches(n, query)
        val keep = HashSet<String>()
        fun mark(n: Node): Boolean {
            val below = n.children.map(::mark).any { it }
            return (hit(n) || below).also { if (it) keep += n.id }
        }
        mark(root)
        return buildList {
            fun add(n: Node, depth: Int, shift: Int, levelShifts: List<Int>) {
                if (n.id !in keep && n.kind != NodeKind.ROOT) return
                val row = Row(n, depth, n.children.any { it.id in keep }, shift = shift, levelShifts = levelShifts)
                add(row)
                ordered(n.children).forEach { add(it, depth + 1, row.arrowShift, levelShifts + row.arrowShift) }
            }
            add(root, 0, 0, emptyList())
        }
    }
    // endregion

    // region Tree keys
    /** A key of the tree's navigation ([navigate]). */
    enum class Key { UP, DOWN, LEFT, RIGHT, HOME, END }

    /** The selection and the expanded set after a key ([navigate]). */
    data class Nav(val selected: String?, val expanded: Set<String>)

    /**
     * The selection and the expanded set after [key] over [allRows], by the keys of the platform's trees
     * (`docs/specs/visual-editor-ux.md` §3a). It skips the add slots. When the selection is not
     * among the rows, any key selects the first row.
     */
    fun navigate(allRows: List<Row>, expanded: Set<String>, selected: String?, key: Key): Nav {
        val rows = allRows.filter { !it.addSlot }
        if (rows.isEmpty()) return Nav(selected, expanded)
        val i = rows.indexOfFirst { it.node.id == selected }
        if (i < 0) return Nav(rows.first().node.id, expanded)
        val row = rows[i]
        val id = row.node.id
        return when (key) {
            Key.UP -> Nav(rows[maxOf(0, i - 1)].node.id, expanded)
            Key.DOWN -> Nav(rows[minOf(rows.lastIndex, i + 1)].node.id, expanded)
            Key.HOME -> Nav(rows.first().node.id, expanded)
            Key.END -> Nav(rows.last().node.id, expanded)
            Key.RIGHT -> when {
                !row.expandable -> Nav(id, expanded)
                id !in expanded -> Nav(id, expanded + id)
                else -> Nav(rows.getOrNull(i + 1)?.node?.id ?: id, expanded)
            }
            Key.LEFT -> when {
                row.expandable && id in expanded -> Nav(id, expanded - id)
                else -> Nav(parentRow(rows, i)?.node?.id ?: id, expanded)
            }
        }
    }

    private fun parentRow(rows: List<Row>, i: Int): Row? = rows.subList(0, i).lastOrNull { it.depth < rows[i].depth }
    // endregion

    /** The ids of the nodes that have children, the expanded set with every node open. */
    fun expandableIds(root: Node): Set<String> = buildSet {
        fun walk(node: Node) {
            if (node.children.isNotEmpty()) add(node.id)
            node.children.forEach(::walk)
        }
        walk(root)
    }

    /**
     * The count of [container]'s live items, its elements or entries that are not removed. The items of an `OPS`
     * container ([ContainerShape.OPS]) are the items of its ops' payloads. An item added from its row goes there
     * (`docs/specs/visual-editor-edits.md` §8.3a). A client finds the arrival of an added item by this count.
     */
    fun liveCount(container: Node): Int =
        if (isOpContainer(container)) container.children.sumOf { it.children.size }
        else container.children.count { it.state != NodeState.REMOVED }

    fun isOpContainer(node: Node): Boolean = node.container == ContainerShape.OPS
}

/**
 * The width rule of the visual editor's name column (`docs/specs/visual-editor-ux.md` §11). Its unit is the client's,
 * such as density-independent pixels or CSS pixels. The column fits its widest row, so that no name is cut and the
 * values line up. Its maximum, a fraction of the available width, leaves room for the value beside a long name.
 */
object NameColumn {
    const val MIN = 200.0
    const val MIN_COMPACT = 120.0
    const val MAX_FRACTION = 0.55
    const val MAX_FRACTION_COMPACT = 0.45

    /**
     * The available width below which the tree takes its compact layout (`docs/specs/visual-editor-ux.md` §11). A
     * source with an icon then shows only its icon, and the controls and the name column narrow.
     */
    const val COMPACT_BELOW = 520.0

    fun compact(available: Double): Boolean = available < COMPACT_BELOW

    fun width(widest: Double?, available: Double, compact: Boolean = compact(available)): Double {
        val min = if (compact) MIN_COMPACT else MIN
        val max = maxOf(min, available * if (compact) MAX_FRACTION_COMPACT else MAX_FRACTION)
        return (widest ?: min).coerceIn(min, max)
    }
}
