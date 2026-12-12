package org.xdl.ide.visual

import xdl.editor.model.BranchShape
import xdl.editor.model.ContainerShape
import xdl.editor.model.Control
import xdl.editor.model.Node
import xdl.editor.model.NodeKind
import xdl.editor.model.NodeState
import xdl.editor.model.Source
import xdl.editor.model.SourceKind
import xdl.editor.model.TypeInfo

/**
 * The presentation rules of the Visual tab's tree (`docs/specs/visual-editor-ux.md` §4). They set which rows of an
 * editor model show, in which order, and what each row shows besides its control. The tree lays out the rows of
 * [visible] or [filtered] in a lazy list. The rules are pure functions, so that tests run them without a UI.
 *
 * It is the plugin's copy of [xdl.editor.presentation.ModelRows] (`docs/specs/visual-editor-ux.md` §9). A member that
 * differs from the module's says how. The tree computes the text of a read-only value, the tooltip of a name and the
 * width of the name column itself. The module's rules give them too.
 */
internal object ModelRows {

    // region Rows
    /**
     * One row of the tree. With [addSlot], the row is the add slot that ends an open container's rows ([visible]), and
     * [node] is the container.
     */
    data class Row(
        val node: Node, val depth: Int, val expandable: Boolean, val addSlot: Boolean = false, private val slot: String? = null,
        /**
         * The extra indent, in dp, that the row takes from the record-branch elements ([pickerInName]) among its
         * ancestors ([arrowShift]).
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
         * preset has its place in its container as this identity. A rename of its key then keeps the row and the
         * focus of its key field (`docs/specs/visual-editor-ux.md` §4). In the rows that [filtered] builds under a
         * filter, this identity is its node's id, which a rename changes.
         */
        val key: String get() = slot ?: if (addSlot) node.id + "#add" else node.id

        /**
         * Whether the row's name column holds only the list marker, at its indent, and no title. It does for every
         * element with no children, a record element included, where the module's `markerBesideValue` requires an
         * element with no record name ([recordName]).
         */
        val markerBesideValue: Boolean get() = !addSlot && node.kind == NodeKind.ELEMENT && !expandable
    }

    /**
     * Whether [node] is a quotation slot, a property typed `[default]` or `[String: default]` ([Node.ruleSlot]). It
     * reads the type label as written, where the module's `isRuleSlot` strips a trailing `?` from it first.
     */
    fun isRuleSlot(node: Node): Boolean = node.ruleSlot || node.type.label in RULE_SLOT_TYPES

    private val RULE_SLOT_TYPES = setOf("[default]", "[String: default]")

    fun isPreset(node: Node): Boolean = node.kind == NodeKind.RULE && node.rule?.preset != null

    /**
     * A node's children in display order (`docs/specs/visual-editor-ux.md` §4). The quotation slots ([isRuleSlot])
     * come last, since they hold rules about other blocks and not this block's settings.
     */
    fun ordered(children: List<Node>): List<Node> = children.filterNot(::isRuleSlot) + children.filter(::isRuleSlot)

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
     * The source column's label for [source] (`docs/specs/visual-editor-ux.md` §4). A value written in this document
     * has none, since its text shows it. The label of a value from a preset names no preset. The tooltip names it
     * ([sourceDetail]), and so does the picker of the row that applies it.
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
     * The source column's text for [node], where its value comes from, else, for an extension, who activates it
     * ([Node.activatedBy]). An extension that a default activates, with no [Node.activatedBy], has none, where the
     * module's `sourceLabel` gives it "activated by a default".
     */
    fun sourceText(node: Node): String? = sourceLabel(node.source ?: node.activatedBy)

    private fun activatedByDefault(node: Node) =
        node.kind == NodeKind.EXTENSION && node.state == NodeState.ACTIVE && node.written == null

    private fun activatedByPresetBundle(node: Node) =
        node.kind == NodeKind.EXTENSION && node.activatedBy?.preset != null && node.source == null
    // endregion

    // region Titles and names
    /**
     * The title of [node]'s row (`docs/specs/visual-editor-ux.md` §4). A record element's title is its display name,
     * else its record's name. A map entry's title is its key, as [NodeEdits.choiceText] shows it. A preset's title is
     * its key, where the module's `title` takes the preset's display name first.
     *
     * Deliberate: the title of a list element with no record name ([recordName]) is a bullet, and not its index. The
     * order shows, and a move then renumbers nothing.
     */
    fun title(node: Node): String = when (node.kind) {
        NodeKind.ELEMENT -> recordName(node)?.let { node.displayName ?: it } ?: LIST_MARKER
        NodeKind.ENTRY -> entryKey(node.name)
        // A preset's heading is on a line of its own, above its key (`presetTitle`).
        NodeKind.RULE -> node.rule?.preset ?: node.displayName ?: node.rule?.headDisplayName ?: node.rule?.head ?: node.name
        else -> node.displayName ?: node.name
    }

    const val LIST_MARKER = "•"

    /**
     * The heading of a preset entry, its display name, which its row shows read-only on a line of its own above the
     * key line. Null for any other node, and for a preset with no heading, whose row is only the key line.
     */
    fun presetTitle(node: Node): String? = node.displayName?.takeIf { isPreset(node) }

    /**
     * The code name that a row shows after its title with code names on (`docs/specs/visual-editor-ux.md` §3), which
     * the find bar matches too. Null where the title says it already. A map entry has none, since its key is its title.
     */
    fun codeName(node: Node): String? = when (node.kind) {
        NodeKind.ELEMENT -> recordName(node)
        NodeKind.ENTRY -> null
        // A preset's code name is its head as written, as a defaults rule's is, since its title is its key. The
        // module's `codeName` gives a preset with a display name its key.
        NodeKind.RULE -> node.rule?.head
        else -> node.name
    }?.takeIf { it != title(node) }

    /**
     * Whether [node]'s title is a code name: a name with no display name, or a preset's key ([title]). The tree shows
     * such a title in the code font (`docs/specs/visual-editor-ux.md` §1). A list element's bullet and a map entry's
     * key are not code names. It is true for a preset with a display name, where the module's `titleIsCode` is false.
     */
    fun titleIsCode(node: Node): Boolean = when (node.kind) {
        NodeKind.ELEMENT -> recordName(node) != null && node.displayName == null
        NodeKind.ENTRY -> false
        NodeKind.RULE -> node.rule?.let { it.preset != null || node.displayName == null && it.headDisplayName == null } ?: false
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
     * Whether [node] is a union list element in a record branch, whose name column holds the branch picker, not the
     * record's name (`docs/specs/visual-editor-ux.md` §5). The value column then shows nothing of the union.
     * A map entry keeps its key in the name column.
     */
    fun pickerInName(node: Node): Boolean = node.kind == NodeKind.ELEMENT && node.type.control is Control.Union && recordName(node) != null

    /** Whether [node]'s row shows the list marker before its title (`docs/specs/visual-editor-ux.md` §4). */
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

    /**
     * The first line of the tooltip of [node]'s name, its id, else its name, then its declared type, `?` included. The
     * module's `tooltip` writes the type's label instead.
     */
    fun declaration(node: Node): String = node.id.ifEmpty { node.name } + ": " + node.type.declared
    // endregion

    // region Icons
    /**
     * The icon of the source column for where [node]'s value comes from (`docs/specs/visual-editor-ux.md` §4), beside
     * its label, or without its label in a compact tree. The icons differ by shape, and not by color. A value written
     * in this document has none.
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
     * The icon before a value that states a condition and not a value, or null. The tree shows it by the text that it
     * qualifies, and not among the sources. With [schemaOnly] true ([ModelRows.schemaOnly]), a `MISSING` property
     * takes the not-set icon, since it is [required] and not a problem.
     */
    fun stateIcon(node: Node, schemaOnly: Boolean = false): String? = when (node.state) {
        NodeState.CONFLICT -> CONFLICT_ICON
        NodeState.MISSING -> if (schemaOnly) NOT_SET_ICON else MISSING_ICON
        NodeState.REMOVED -> REMOVED_ICON
        NodeState.NOT_SET -> NOT_SET_ICON
        else -> null
    }

    private const val CONFLICT_ICON = "conflict"
    private const val MISSING_ICON = "missing"
    private const val NOT_SET_ICON = "absent"
    private const val REMOVED_ICON = "removed"
    private const val PRESET_ICON = "preset"

    private val LAYER_ICONS = setOf("plugin", "settings", "project", "init")

    /**
     * The icon beside [node]'s title for its kind (`docs/specs/visual-editor-ux.md` §4). A record or a scalar has
     * none. The tooltip gives every type.
     */
    fun kindIcon(node: Node): String? = when {
        isPreset(node) -> PRESET_ICON
        node.kind == NodeKind.EXTENSION -> "extension"
        NodeEdits.containerControl(node) is Control.ListOf -> "list"
        NodeEdits.containerControl(node) is Control.MapOf -> "map"
        else -> null
    }
    // endregion

    // region Values and styles
    /**
     * What a container row shows as its value (`docs/specs/visual-editor-ux.md` §4): "empty", else the count of its
     * live items ([liveCount]). Null for a node that is not a container, and for one that is not set, missing or
     * available.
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
     * (`docs/specs/visual-editor-ux.md` §4). A written node in a problem state does not, and keeps the color of its
     * problem.
     */
    fun writtenHere(node: Node): Boolean = node.kind != NodeKind.ROOT && node.written != null &&
        (node.state == NodeState.SET_HERE || node.state == NodeState.ACTIVE)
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
     * ([EditPlanClient.Plan.dropped]). A name that no child has stays as it is.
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
     * §2). A row flashes when its node is new, or when its value, state, source or branch has changed. A list element
     * that its list held before with the same content, at any position, has not changed, and neither has anything in
     * it. The root never flashes, and there is no flash on the first model.
     *
     * It compares a source without its range, where the module's `changedIds` compares the range too. An edit above a
     * rule or a preset of this document moves the range, and the value that it sets stays the same.
     */
    fun changedIds(previous: Node?, next: Node): Set<String> {
        if (previous == null) return emptySet()
        fun facts(n: Node) = listOf(n.value, n.state, n.source?.let { it.copy(at = null) to it.at?.document }, n.branch)
        val before = HashMap<String, Node>()
        fun index(n: Node) { before[n.id] = n; n.children.forEach(::index) }
        index(previous)
        // A node and its subtree, by content.
        //
        // Deliberate: this function compares an element by its print, and not by its id, since its id is its position.
        val prints = java.util.IdentityHashMap<Node, Any>()
        fun print(n: Node): Any = prints.getOrPut(n) {
            listOf(n.kind, n.name.takeIf { n.kind != NodeKind.ELEMENT }, facts(n), n.children.map(::print))
        }
        return buildSet {
            fun walk(n: Node, previousSiblings: List<Node>) {
                val prev = before[n.id]
                if (n.kind == NodeKind.ELEMENT) {
                    val print = print(n)
                    if ((prev != null && print(prev) == print) || previousSiblings.any { print(it) == print }) return
                }
                if (n.kind != NodeKind.ROOT && (prev == null || facts(prev) != facts(n))) add(n.id)
                n.children.forEach { walk(it, prev?.children.orEmpty()) }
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
     * The tooltip of a row's error icon (`docs/specs/visual-editor-ux.md` §4): the [refusal] of an edit made on the
     * row, else its [errors]. Several errors read as their count with each error under it, since the row's line has
     * room only for the count. Null when the row has neither, and the row then shows no icon.
     */
    fun errorIconText(errors: List<String>, refusal: String? = null): String? {
        if (refusal != null) return refusal
        val text = errorText(errors) ?: return null
        return if (errors.size == 1) text else errors.joinToString("\n", prefix = "$text\n")
    }

    /**
     * The errors that each row of [visible] shows, by the id of its node (`docs/specs/visual-editor-ux.md` §4). An
     * error shows on the deepest node that has it, or on that node's nearest visible ancestor when the node is hidden.
     * The other ancestors do not show it. Most of them hold it in their diagnostics too, all but the root and an
     * extension outside a rule body (`docs/specs/visual-editor-model.md` §3).
     */
    fun errorRows(root: Node, visible: Set<String>): Map<String, List<String>> {
        val shown = LinkedHashMap<String, MutableList<String>>()
        fun walk(node: Node, nearestVisible: String?) {
            val here = if (node.id in visible) node.id else nearestVisible
            // `left` holds the errors that none of the node's children holds. Each occurrence counts, since one text
            // may repeat.
            val left = node.diagnostics.toMutableList()
            node.children.forEach { child -> child.diagnostics.forEach { left.remove(it) } }
            if (left.isNotEmpty() && here != null) shown.getOrPut(here) { mutableListOf() } += left
            node.children.forEach { walk(it, here) }
        }
        walk(root, null)
        return shown
    }
    // endregion

    // region Read-only rows
    /**
     * The note of each row in a container that a lower layer's `restrict` seals, the container's row included, by id.
     * Such a row is read-only, since nothing that this document writes there takes effect
     * (`docs/specs/visual-editor-ux.md` §4).
     */
    fun restrictionNotes(root: Node): Map<String, String> =
        notesUnder(root, self = true) { n, inherited -> restrictionNote(n) ?: inherited }

    /** The note of a restricted [node], naming the restriction's source, for its row and its tooltip. */
    fun restrictionNote(node: Node): String? = node.restriction?.let { r ->
        "restricted by ${sourceLabel(r) ?: "a lower layer"}" + (r.at?.let { " (${it.document.substringAfterLast('/')})" } ?: "")
    }

    /**
     * The ids of the rows that only show a schema, under an available extension (`docs/specs/visual-editor-model.md`
     * §10) or an unset record ([isUnsetRecord], §13). A `MISSING` property there is [required] and not a problem.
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
        notesUnder(root, self = false) { n, inherited -> inherited ?: "inactive".takeIf { isInactiveExtension(n) } }.keys

    private fun isInactiveExtension(node: Node): Boolean = node.kind == NodeKind.EXTENSION && node.state == NodeState.AVAILABLE

    /**
     * The ids of the nodes under an unset record ([isUnsetRecord]), read-only until the record is added
     * (`docs/specs/visual-editor-model.md` §13). The record's row is not among them.
     */
    fun insideUnsetRecord(root: Node): Set<String> =
        notesUnder(root, self = false) { n, inherited -> inherited ?: "unset".takeIf { isUnsetRecord(n) } }.keys

    /**
     * Whether [node] is an unset record, a record property not written in this document, shown with its schema. Such
     * a property is the only `NOT_SET` or `MISSING` property with children (`docs/specs/visual-editor-model.md` §13).
     */
    fun isUnsetRecord(node: Node): Boolean =
        node.kind == NodeKind.PROPERTY && (node.state == NodeState.NOT_SET || node.state == NodeState.MISSING) && node.children.isNotEmpty()

    /**
     * The note of each node under a list element or map entry not written in this document, by id. An example is a
     * leaf of an inherited record element. These rows are read-only (`docs/specs/visual-editor-ux.md` §5), and the
     * member's row is not among them. The planner refuses each edit under such a member, except at a leaf of an
     * inherited record entry, which it writes through `put` (`docs/specs/visual-editor-edits.md` §6.2).
     */
    fun insideUnwrittenMember(root: Node): Map<String, String> = notesUnder(root, self = false) { n, inherited ->
        inherited ?: if (isUnwrittenMember(n)) {
            if (n.kind == NodeKind.ENTRY) "Inside a map entry this document does not write" else "Inside a list element this document does not write"
        } else null
    }

    private fun isUnwrittenMember(node: Node): Boolean =
        (node.kind == NodeKind.ELEMENT || node.kind == NodeKind.ENTRY) && node.writtenValue == null && node.state != NodeState.REMOVED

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

    fun nodeById(root: Node, id: String): Node? = find(root, id)

    // region Filters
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

    /**
     * The rows under a filter: every row that matches it, with its ancestors for context. The paths to them are open,
     * whatever [expanded] holds. With [Filter.ALL], the rows of [visible]. It takes no search query, where the module's
     * `filtered` takes one. The tab searches with [FindModel] instead.
     *
     * TODO: Key the row of a live map entry or a preset by its place under a filter, as [visible] does. The `TODO` at
     * [xdl.editor.presentation.ModelRows.filtered] is the same work. Today a row that this function builds under a
     * filter has its node's id as its [Row.key], which a rename changes. The tree keys its rows by [Row.key], so a
     * rename under a filter replaces the row and its focused key field.
     */
    fun filtered(root: Node, expanded: Set<String>, filter: Filter): List<Row> {
        if (filter == Filter.ALL) return visible(root, expanded)
        val schema = if (filter == Filter.PROBLEMS) schemaOnly(root) else emptySet()
        fun hit(n: Node) = n.kind != NodeKind.ROOT && matches(n, filter, n.id in schema)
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
     * (`docs/specs/visual-editor-ux.md` §3a). It skips the add slots. When the selection is not among the rows, any
     * key selects the first row.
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
                // The parent is the nearest row above at a smaller depth.
                else -> Nav(rows.subList(0, i).lastOrNull { it.depth < row.depth }?.node?.id ?: id, expanded)
            }
        }
    }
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
     * (`docs/specs/visual-editor-edits.md` §8.3a). The tree finds the arrival of an added item by this count.
     */
    fun liveCount(container: Node): Int =
        if (isOpContainer(container)) container.children.sumOf { it.children.size }
        else container.children.count { it.state != NodeState.REMOVED }

    /** Whether [node] is a contribution in a rule body, shown as ops (`docs/specs/visual-editor-model.md` §8.3). */
    fun isOpContainer(node: Node): Boolean = node.container == ContainerShape.OPS

    /**
     * [rows] with the row of the new [item] where it will go. An element goes after the live element it follows, or at
     * the end of the list. An entry or a preset goes at the end, before the add slot of the container. [rows] is
     * unchanged when the container is not shown. The node of the row is a placeholder of the container's item type,
     * with no value. It is an element, an entry, or a rule for a preset.
     */
    fun withNewItem(rows: List<Row>, item: NewItem): List<Row> {
        val at = rows.indexOfFirst { !it.addSlot && it.node.id == item.container }
        if (at < 0) return rows
        val container = rows[at]
        val control = itemControl(container.node) ?: return rows
        val kind = when (item.kind) {
            NewItemKind.ELEMENT -> NodeKind.ELEMENT
            NewItemKind.ENTRY -> NodeKind.ENTRY
            NewItemKind.PRESET -> NodeKind.RULE
        }
        val node = Node(
            id = item.rowId, kind = kind, name = "", state = NodeState.NOT_SET,
            type = TypeInfo(container.node.type.label.removeSurrounding("[", "]").substringAfter(": "), control),
        )
        val end = (at + 1 until rows.size).firstOrNull { rows[it].depth <= container.depth } ?: rows.size
        val pos = if (item.index == null) {
            (at + 1 until end).firstOrNull { rows[it].addSlot && rows[it].node.id == item.container } ?: end
        } else {
            val after = container.node.children.filter { it.state != NodeState.REMOVED }.getOrNull(item.index)?.id ?: return rows
            val i = (at + 1 until end).firstOrNull { rows[it].node.id == after && !rows[it].addSlot } ?: return rows
            // The new row goes after the element and after the rows under it.
            (i + 1 until end).firstOrNull { rows[it].depth <= rows[i].depth } ?: end
        }
        return rows.subList(0, pos) + Row(node, container.depth + 1, false, shift = container.arrowShift, levelShifts = container.levelShifts + container.arrowShift) + rows.subList(pos, rows.size)
    }
}
