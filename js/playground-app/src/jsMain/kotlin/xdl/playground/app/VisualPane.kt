package xdl.playground.app

import kotlinx.browser.document
import kotlinx.browser.window
import org.w3c.dom.CanvasRenderingContext2D
import org.w3c.dom.HTMLButtonElement
import org.w3c.dom.HTMLCanvasElement
import org.w3c.dom.HTMLElement
import org.w3c.dom.HTMLInputElement
import org.w3c.dom.HTMLOptionElement
import org.w3c.dom.HTMLSelectElement
import org.w3c.dom.HTMLTextAreaElement
import org.w3c.dom.events.Event
import org.w3c.dom.events.KeyboardEvent
import org.w3c.dom.events.MouseEvent
import xdl.editor.model.Control
import xdl.editor.model.EditOp
import xdl.editor.model.EditOpKind
import xdl.editor.model.EditPlan
import xdl.editor.model.EditorModel
import xdl.editor.model.Location
import xdl.editor.model.ModelState
import xdl.editor.model.Node
import xdl.editor.model.NodeKind
import xdl.editor.model.NodeState
import xdl.editor.model.PresetChoice
import xdl.editor.model.RootChoice
import xdl.editor.presentation.FieldInput
import xdl.editor.presentation.FieldInputKind
import xdl.editor.presentation.FieldKeys
import xdl.editor.presentation.FieldPhase
import xdl.editor.presentation.ModelRows
import xdl.editor.presentation.NameColumn
import xdl.editor.presentation.NodeEdits
import xdl.editor.presentation.NodeNavigation
import xdl.playground.EditorModelResult
import xdl.playground.editorModel
import xdl.playground.planEdit

/**
 * The Visual pane, which shows the editor model (`docs/specs/visual-editor-model.md`) as a tree of rows, by the rules
 * of `docs/specs/visual-editor-ux.md`. A row has a name column sized to the widest name, and a value column with the
 * control of its type. On the selected row, the value column also has the actions of the row, as icon buttons. A
 * source column follows, then the error and warning icons of the row.
 *
 * Each change is an op that `planEdit` of `:playground` turns into text edits (`docs/specs/visual-editor-edits.md`).
 * [apply] writes them into the configuration pane as one change, and the pane then renders again from the new text.
 * The presentation rules are those of `:xdl-editor-presentation`. This class builds the elements, and sets each string
 * of the model as text, not as markup.
 */
internal class VisualPane(
    private val host: HTMLElement,
    private val schemaText: () -> String,
    private val configText: () -> String,
    /** Writes a planned edit into the configuration pane, and refreshes this pane after it ([refresh]). */
    private val apply: (EditPlan.Planned) -> Unit,
    /**
     * Marks in the configuration pane the node that the user picked here, or clears the mark for null. The focus stays
     * in this pane. [renderModel] calls it again after each rebuild while a row is marked, so that the mark follows an
     * edit.
     */
    private val mark: (Node?) -> Unit,
    /** Undoes, or redoes for `true`, one step of the history of the configuration pane, and refreshes this pane. */
    private val history: (Boolean) -> Unit,
    /** Marks a [Location] that Go to Declaration reaches, in the pane of its document. */
    private val declare: (Location) -> Unit = {},
) {
    private var expanded: Set<String> = emptySet()
    /**
     * The expandable ids of the last model. A row whose id is new in a model opens expanded
     * (`docs/specs/visual-editor-ux.md` §9).
     */
    private var known: Set<String> = emptySet()
    private var rootName: String? = null
    private var selected: String? = null
    private var filter = ModelRows.Filter.ALL
    private var query = ""
    /** The toggle "Show code names" of the toolbar (`docs/specs/visual-editor-ux.md` §3). */
    private var codeNames = storedFlag(CODE_NAMES_KEY, false)
    /** The toggle "Show documentation" of the toolbar (`docs/specs/visual-editor-ux.md` §3). */
    private var showDocs = storedFlag(DOCS_KEY, true)
    private var message: String? = null
    /** The [focusKey] of the control to focus after the next render. */
    private var pendingFocus: String? = null
    /**
     * The value that the user is to replace after an edit, which the next render focuses. It takes precedence over
     * [pendingFocus].
     */
    private var focusRequest: FocusRequest? = null
    /** The focus key of the control that had the focus when an edit was sent, for the render after the edit. */
    private var sentFrom: String? = null
    /** The id of the field shown expanded as a text area (`docs/specs/visual-editor-ux.md` §5). */
    private var expandedField: String? = null
    /** Docs shown in full under their row, by node id. */
    private val docsOpen = HashSet<String>()
    /** A new map entry that waits on a row of its own for its key, and for the branch of a union value. */
    private val newEntries = NewEntries()
    /** The drafts of the text fields and the refusals of the rows; see [FieldDrafts]. */
    private val drafts = FieldDrafts()
    /** The row marked in the configuration pane, until the user goes back to the text. */
    private var marked: String? = null
    /** The rows that the last change of the model changed, flashed on the next render only. */
    private var flash: Set<String> = emptySet()

    /** The model the rows were last built from, so a refresh that changes nothing rebuilds nothing. */
    private var shown: EditorModelResult? = null
    private var tree: HTMLElement? = null
    private var cells: List<ModelRows.NameCell> = emptyList()
    private var openMenu: HTMLElement? = null
    /** The note of each read-only row, by id, which says why it is read-only ([ModelRows.readOnlyNotes]). */
    private var readOnly: Map<String, String> = emptyMap()
    /**
     * The ids of the rows that only show a schema, such as an unwritten record or an inactive
     * extension. [valueText] shows a missing property of such a row as required.
     */
    private var schemaOnly: Set<String> = emptySet()
    private var parents: Map<String, Node> = emptyMap()
    /** Why the start page's last pick was refused, shown on the page until a pick works. */
    private var startRefusal: String? = null
    /** The hover tooltip that is shown. [tipTimer] is the timer that shows the next one. */
    private var tipShown: HTMLElement? = null
    private var tipTimer: Int? = null

    init {
        host.classList.add("pg-visual")
        // The width of the pane caps the name column, and a narrow pane takes the compact layout
        // (`NameColumn.compact`). Both follow a resize of the pane, with no rebuild of the rows.
        val observer = js("ResizeObserver")
        if (observer != undefined) {
            val callback: () -> Unit = { layout() }
            js("new observer(callback)").observe(host)
        } else {
            window.addEventListener("resize", { layout() })
        }
        document.addEventListener("mousedown", { e ->
            val menu = openMenu ?: return@addEventListener
            if (!menu.contains(e.target as? org.w3c.dom.Node)) closeMenu()
        })
    }

    /**
     * Refreshes the pane after a validation. It rebuilds the rows only when the model changed, or
     * when a message or a focus is pending.
     *
     * Deliberate: it does not rebuild on each validation. A rebuild replaces each control, and a
     * control replaced while the user has it open, such as a native dropdown, loses their choice.
     */
    fun refresh() {
        val result = editorModel(schemaText(), configText())
        if (result != shown || message != null || pendingFocus != null || focusRequest != null) {
            val before = (shown as? EditorModelResult.Model)?.model?.root
            val after = (result as? EditorModelResult.Model)?.model?.root
            if (after != null && before != null && before.name == after.name) flash = ModelRows.changedIds(before, after)
            render(result)
        }
    }

    /** Clears [marked], when the user is back in the configuration text. */
    fun unmark() { marked = null }

    /** Selects the row written around [offset] of the configuration, for the caret there. */
    fun followCaret(offset: Int) {
        val root = ((shown as? EditorModelResult.Model)?.model?.root) ?: return
        val node = ModelRows.nodeAt(root, offset) ?: return
        if (node.id != selected && rowElement(node.id) != null) select(node.id, revealText = false)
    }

    /**
     * Sends an undo, or a redo for [redo], of the toolbar to the configuration pane. The focus goes
     * back to its button after the render. Each field then shows the file's value again
     * ([FieldDrafts.followFileAll]).
     */
    private fun fileHistory(redo: Boolean) {
        pendingFocus = if (redo) "|redo" else "|undo"
        drafts.followFileAll()
        history(redo)
    }

    fun render(result: EditorModelResult = editorModel(schemaText(), configText())) {
        shown = result
        closeMenu()
        // A render builds each control again. The control that has the focus gets it back in its new instance. The
        // text of a field is that of its draft (`FieldDrafts`), so that nothing typed is lost. While an edit is
        // applied, the focus is in the configuration pane, so this function takes the control that sent the edit from
        // `sentFrom`.
        val active = (document.activeElement as? HTMLElement)?.takeIf { host.contains(it) }
        val focusKey = active?.getAttribute(FOCUS_ATTR) ?: sentFrom
        val caret = (active as? HTMLInputElement)?.takeIf { it.type == "text" }?.let { runCatching { it.selectionStart to it.selectionEnd }.getOrNull() }
        sentFrom = null
        host.clearChildren()
        hideTip()
        tree = null
        val status = div("pg-vstatus")
        host.appendChild(status)
        message?.let { status.textContent = it }
        when (result) {
            is EditorModelResult.Unavailable -> host.appendChild(div("pg-vempty", "(no model: ${result.reason})"))
            is EditorModelResult.Model -> renderModel(result.model)
        }
        val request = focusRequest
        val requested = request?.keys?.firstNotNullOfOrNull { k -> focusTarget(k)?.let { k to it } }
        val key = requested?.first ?: pendingFocus ?: focusKey
        val target = requested?.second ?: key?.let(::focusTarget)
        when {
            target != null -> {
                target.focus()
                val field = (target as? HTMLInputElement)?.takeIf { it.type == "text" }
                when {
                    field == null -> {}
                    requested != null && request.selectText -> field.select()
                    key == focusKey && caret != null -> runCatching { field.setSelectionRange(caret.first ?: 0, caret.second ?: 0) }
                }
            }
            // For a new value with no field, such as a record or a list, the tree takes the focus.
            request != null || pendingFocus != null || focusKey != null -> tree?.focus()
        }
        request?.let { r -> rowElement(r.node)?.asDynamic()?.scrollIntoView(js("({block: 'nearest'})")) }
        // A focus request is done when a render has placed it, so that no later rebuild takes the focus back.
        pendingFocus = null
        focusRequest = null
        flash = emptySet()
    }

    private fun renderModel(model: EditorModel) {
        val root = model.root
        if (model.state == ModelState.NO_DEFINITION || root == null) {
            val choices = StartPage.choices(model)
            if (choices.isNotEmpty()) startPage(choices) else host.appendChild(div("pg-vempty", "This file defines no root yet."))
            return
        }
        startRefusal = null
        val ids = ModelRows.expandableIds(root)
        if (root.name != rootName) {
            rootName = root.name
            expanded = ids
            docsOpen.clear()
        } else {
            expanded = expanded + (ids - known)
        }
        known = ids
        if (selected != null && ModelRows.find(root, selected!!) == null) selected = null

        host.appendChild(toolbar())
        val t = div("pg-vtree")
        t.setAttribute("role", "tree")
        t.setAttribute("tabindex", "0")
        t.setAttribute("aria-label", "Configuration tree")
        t.setAttribute(FOCUS_ATTR, TREE_FOCUS)
        t.addEventListener("keydown", { e -> onTreeKey(model, e as KeyboardEvent) })
        tree = t
        parents = ModelRows.parents(root)
        readOnly = ModelRows.readOnlyNotes(root)
        schemaOnly = ModelRows.schemaOnly(root)
        val rows = ModelRows.filtered(root, expanded, filter, query)
        // In this frame, `NewEntries.settle` replaces a sent entry with the written one, and drops an entry whose map
        // is gone.
        newEntries.current?.let { newEntries.settle(NewEntryRows.liveEntries(root, it.container)) }
        val entry = newEntries.current
        val entryAt = entry?.let { NewEntryRows.position(rows, it.container) }
        val errors = ModelRows.errorRows(root, rows.filter { !it.addSlot }.mapTo(HashSet()) { it.node.id })
        // This drops the idle drafts of the fields that no row shows, and keeps the drafts of the user.
        val live = rows.mapTo(HashSet()) { it.node.id }
        drafts.prune { id -> id.removeSuffix("#key") in live || id.startsWith(entry?.rowId ?: "\u0000") }
        rows.forEachIndexed { i, row ->
            if (i == entryAt) t.appendChild(newEntryRow(rows, entry))
            when {
                // A read-only container has no add slot.
                row.addSlot -> if (readOnly[row.node.id] == null) t.appendChild(addSlotRow(row))
                else -> t.appendChild(nodeRow(model, row, parents[row.node.id], errors[row.node.id].orEmpty()))
            }
        }
        if (entryAt == rows.size) t.appendChild(newEntryRow(rows, entry))
        if (rows.size <= 1 && (query.isNotEmpty() || filter != ModelRows.Filter.ALL)) {
            t.appendChild(div("pg-vempty", "Nothing matches."))
        }
        host.appendChild(t)
        // The name column fits every row of the tree, shown or not, so that opening a block does not move the values.
        cells = ModelRows.nameCells(root)
        layout()
        // After each edit, this marks the marked row again, since its range moves, or clears the mark when its node
        // is gone.
        marked?.let { id -> mark(ModelRows.find(root, id)) }
    }

    // region Start page

    /**
     * Adds the page of an empty file, with the [choices] of [StartPage]. The code name of a choice is
     * always shown, since the page has no toolbar to show it. It shows the refusal of the last pick
     * ([start]). The first choice takes the focus when the pane has it.
     */
    private fun startPage(choices: List<StartPage.Choice>) {
        val page = div("pg-vstart")
        page.appendChild(div("pg-vstarttitle", "This file is empty."))
        page.appendChild(div("pg-vstarthint", "Pick what it configures to start it, or write it in the text editor."))
        startRefusal?.let { page.appendChild(div("pg-vdiag", it)) }
        val (presets, roots) = choices.partition { it.preset }
        roots.forEachIndexed { i, c -> page.appendChild(startChoice(c, "|start$i")) }
        if (presets.isNotEmpty()) {
            page.appendChild(div("pg-vstarttitle pg-vstartgroup", "Presets"))
            presets.forEachIndexed { i, c -> page.appendChild(startChoice(c, "|start${roots.size + i}")) }
        }
        host.appendChild(page)
        if (pendingFocus == null && document.activeElement?.let { host.contains(it) } == true) pendingFocus = "|start0"
    }

    private fun startChoice(choice: StartPage.Choice, focusKey: String): HTMLElement {
        val b = document.createElement("button") as HTMLElement
        b.className = "pg-vstartchoice"
        b.setAttribute("type", "button")
        b.setAttribute(FOCUS_ATTR, focusKey)
        val head = span("pg-vstarthead")
        if (choice.preset) head.appendChild(icon("preset", "Preset"))
        head.appendChild(span(if (choice.displayName == null) "pg-vcodename" else "", choice.displayName ?: choice.codeName))
        if (choice.displayName != null) head.appendChild(span("pg-vcode", choice.codeName))
        b.appendChild(head)
        choice.summary?.let { b.appendChild(span("pg-vmenudetail").also { d -> appendInlineDocs(d, it) }) }
        b.addEventListener("click", { start(choice) })
        return b
    }

    private fun start(choice: StartPage.Choice) {
        when (val plan = planEdit(schemaText(), configText(), choice.op)) {
            is EditPlan.Refused -> { startRefusal = plan.reason; pendingFocus = "|start0"; render() }
            is EditPlan.Planned -> {
                startRefusal = null
                selected = plan.select
                focusRequest = FocusRequest(plan.select ?: Node.ROOT_ID, emptyList())
                applyPlanned(choice.op, plan, null)
            }
        }
    }

    // endregion

    // region Layout

    private val canvas by lazy { (document.createElement("canvas") as HTMLCanvasElement).getContext("2d") as CanvasRenderingContext2D }

    private fun layout() {
        val t = tree ?: return
        val available = host.clientWidth.toDouble()
        if (available <= 0.0) return
        markOverflowingDocs(t)
        val compact = NameColumn.compact(available)
        host.classList.toggle("pg-vcompact", compact)
        val style = window.getComputedStyle(t)
        canvas.font = "${style.fontWeight} ${style.fontSize} ${style.fontFamily}"
        val widest = VisualLayout.widest(cells) { canvas.measureText(it).width }
        t.style.setProperty("--pg-name-col", "${NameColumn.width(widest, available, compact)}px")
    }

    // endregion

    // region Toolbar

    /**
     * The small toolbar over the tree. It has these controls:
     *
     * - undo and redo, in the history of the configuration pane, which Ctrl+Z there uses too;
     * - the toggles of the code names and of the documentation;
     * - a filter icon that opens a menu, with the name of the active filter beside it when it is not All;
     * - the query of speed search, while there is one.
     */
    private fun toolbar(): HTMLElement {
        val bar = div("pg-vtoolbar")
        bar.appendChild(iconButton("undo", "Undo", "|undo") { fileHistory(false) })
        bar.appendChild(iconButton("redo", "Redo", "|redo") { fileHistory(true) })
        bar.appendChild(span("pg-vdivider"))
        bar.appendChild(toggleButton("code", "Show code names", "|code", codeNames) { codeNames = it; storeFlag(CODE_NAMES_KEY, it) })
        bar.appendChild(toggleButton("docs", "Show documentation", "|docs", showDocs) { showDocs = it; storeFlag(DOCS_KEY, it) })
        val filterButton = iconButton("filter", "Filter: ${filter.label}", "|filter") {}
        filterButton.setAttribute("aria-haspopup", "menu")
        filterButton.addEventListener("click", {
            showMenu(filterButton, ModelRows.Filter.entries.map { f ->
                MenuItem(f.label, checked = f == filter) { filter = f; pendingFocus = TREE_FOCUS; render() }
            })
        })
        bar.appendChild(filterButton)
        if (filter != ModelRows.Filter.ALL) bar.appendChild(span("pg-vinfo", filter.label))
        bar.appendChild(span("pg-vgrow"))
        if (query.isNotEmpty()) {
            bar.appendChild(span("pg-vinfo", "Search: $query"))
            val clear = document.createElement("button") as HTMLElement
            clear.className = "pg-vlink"
            clear.setAttribute("type", "button")
            clear.textContent = "Clear"
            clear.addEventListener("click", { query = ""; pendingFocus = TREE_FOCUS; render() })
            bar.appendChild(clear)
        }
        return bar
    }

    // endregion

    // region Rows

    private fun nodeRow(model: EditorModel, row: ModelRows.Row, parent: Node?, errors: List<String>): HTMLElement {
        val node = row.node
        val note = readOnly[node.id]
        val el = div("pg-vrow")
        el.setAttribute("role", "treeitem")
        el.setAttribute(ROW_ATTR, node.id)
        el.setAttribute("aria-level", (row.depth + 1).toString())
        if (row.expandable) el.setAttribute("aria-expanded", (node.id in expanded).toString())
        if (node.id == selected) { el.classList.add("pg-vsel"); el.setAttribute("aria-selected", "true") }
        if (ModelRows.muted(node)) el.classList.add("pg-vmuted")
        if (ModelRows.writtenHere(node)) el.classList.add("pg-vwritten")
        if (node.id in flash) el.classList.add("pg-vflash")
        if (note != null) el.classList.add("pg-vreadonly")
        // A press selects the row, with no wait for the end of the click. A double-click opens or closes the row.
        el.addEventListener("mousedown", { e ->
            if ((e as MouseEvent).button.toInt() != 0) return@addEventListener
            if (node.id != selected) select(node.id, revealText = true)
            // Outside a control, the press focuses the tree for its keys, and selects no text.
            if (!isControl(e.target)) { e.preventDefault(); tree?.focus() }
        })
        el.addEventListener("dblclick", { e ->
            if (row.expandable && !isControl(e.target)) toggle(node.id)
        })

        val line = div("pg-vline")
        // A scalar list element has no name column, only its bullet, with its value control right after it.
        val name = div(if (row.markerBesideValue) "pg-vnamecol pg-vbulletcol" else "pg-vnamecol")
        // The rows of a record-branch element, and what nests under them, shift with its arrow (`Row.shift`).
        name.style.paddingLeft = "${VisualLayout.ROW_START + row.depth * VisualLayout.INDENT + row.shift}px"
        val pickerInName = ModelRows.pickerInName(node)
        // An empty marker slot puts the arrow where the marker would stand.
        if (pickerInName) name.appendChild(span("pg-vmarker"))
        val caret = span("pg-vcaret")
        if (row.expandable) {
            caret.textContent = if (node.id in expanded) "▾" else "▸"
            caret.addEventListener("click", { toggle(node.id) })
        }
        name.appendChild(caret)
        // A read-only row says why on hover, unless the tooltip of a restricted container says it already.
        val tip = ModelRows.tooltip(node) + listOfNotNull(note?.takeIf { it != ModelRows.restrictionNote(node) }?.let(::capitalized))
        when {
            row.markerBesideValue -> {
                // The bullet sits at the items' indent, where a map entry's key starts.
                val marker = span("pg-vmarker", ModelRows.LIST_MARKER)
                nameTip(marker, node, tip)
                name.appendChild(marker)
            }
            pickerInName -> {
                // The picker names the branch, in the place of the name. A read-only row shows the branch name as text.
                val union = node.type.control as Control.Union
                if (NodeEdits.pickerSwitchable(node) && note == null) name.appendChild(branchPicker(node, union))
                else name.appendChild(span("pg-vtitle pg-vcodename", NodeEdits.currentBranchName(node) ?: node.branch.orEmpty()).also { nameTip(it, node, tip) })
            }
            NodeEdits.keyEditable(node, parent) && note == null -> {
                // The key of a map entry, or the name of a preset, is edited in place (`renameKey`).
                if (ModelRows.listMarker(node)) name.appendChild(span("pg-vmarker", ModelRows.LIST_MARKER))
                name.appendChild(keyField(node, parent!!))
                ModelRows.kindIcon(node)?.let { name.appendChild(icon(it, ModelRows.kindLabel(it))) }
            }
            else -> {
                if (ModelRows.listMarker(node)) name.appendChild(span("pg-vmarker", ModelRows.LIST_MARKER))
                val title = span(if (ModelRows.titleIsCode(node)) "pg-vtitle pg-vcodename" else "pg-vtitle", ModelRows.title(node))
                nameTip(title, node, tip)
                name.appendChild(title)
                if (codeNames) ModelRows.codeName(node)?.let { name.appendChild(span("pg-vcode", it)) }
                ModelRows.kindIcon(node)?.let { name.appendChild(icon(it, ModelRows.kindLabel(it))) }
            }
        }
        line.appendChild(name)

        val value = div("pg-vvaluecol")
        valueCell(model, node, value, note)
        if (note == null) actionButtons(node, parent)?.let(value::appendChild)
        line.appendChild(value)

        val source = div("pg-vsourcecol")
        ModelRows.sourceLabel(node)?.let { label ->
            // The icon and the label together. The compact layout shows only the icon, with the source in full
            // (`ModelRows.sourceDetail`) as its tooltip.
            val detail = ModelRows.sourceDetail(node.source ?: node.activatedBy) ?: label
            val i = ModelRows.sourceIcon(node)?.let { icon(it, detail) }
            i?.let(source::appendChild)
            source.appendChild(span(if (i != null) "pg-vsrclabel" else "pg-vsrclabel pg-vkeep", label).also { it.title = detail })
        }
        // The trailing slot has the error icon first, then the warning triangle (`docs/specs/visual-editor-ux.md` §4).
        val refusal = drafts.refusal(node.id)
        ModelRows.errorIconText(errors, refusal)?.let { source.appendChild(icon("error", it)) }
        ModelRows.warningText(node)?.let { source.appendChild(icon("warning", it)) }
        line.appendChild(source)
        el.appendChild(line)

        // The first paragraph of the docs is under the name, as Markdown, unless the toolbar hides the
        // docs. A click shows the docs in full when they say more, or when the summary is cut off at its
        // line limit (`markOverflowingDocs`). Another click folds them. A link opens only from the docs
        // in full, and its click does not fold them (`renderDocs`).
        ModelRows.docsLine(node)?.takeIf { !row.markerBesideValue && showDocs }?.let { docs ->
            val box = div("pg-vdocs")
            box.style.paddingLeft = "${VisualLayout.textStart(row.depth) + row.shift}px"
            if (node.id in docsOpen && node.docs != null) {
                box.classList.add("pg-vdocs-open")
                renderDocs(box, node.docs)
                box.addEventListener("click", { docsOpen -= node.id; render() })
            } else {
                appendInlineDocs(box, node.summary ?: docs.text)
                if (docs.more) box.appendChild(document.createTextNode(" …"))
                nameTip(box, node, tip)
                if (docs.more) box.classList.add("pg-vdocs-more")
                box.addEventListener("click", { if (box.classList.contains("pg-vdocs-more")) { docsOpen += node.id; render() } })
            }
            el.appendChild(box)
        }
        // Each error shows once, on the deepest row that has it, or on its nearest shown ancestor
        // (`ModelRows.errorRows`). One error shows its text, and several show their count. A refusal of
        // an edit made on the row shows in their place.
        (refusal ?: ModelRows.errorText(errors))?.let { el.appendChild(div("pg-vdiag", it)) }
        return el
    }

    private fun capitalized(s: String): String = s.replaceFirstChar(Char::uppercaseChar)

    /**
     * The row after the last item of an open list or map, with only a `+` where the new item will
     * appear. It stands at the indent of the items, on the centerline of their bullets, in one
     * [VisualLayout.MARKER_SLOT]. The entries of a map carry bullets too. The `+` writes a list
     * element at once, after a pick of its branch for a union list, or of its head for a rule slot. A
     * map entry waits on a row of its own for its key ([add]).
     */
    private fun addSlotRow(row: ModelRows.Row): HTMLElement {
        val container = row.node
        val el = div("pg-vrow pg-vaddslot")
        val line = div("pg-vline")
        // The row takes only the width of its `+`, since it has no value to line up.
        val name = div("pg-vnamecol pg-vbulletcol")
        name.style.paddingLeft = "${VisualLayout.textStart(row.depth) + row.shift}px"
        val map = NodeEdits.isMap(container)
        val slot = span("pg-vmarker")
        name.appendChild(slot)
        val plus = iconButton("add", if (map) "Add entry" else "Add element", focusKey(container.id, "addslot")) {}
        plus.addEventListener("click", { add(plus, container, null) })
        slot.appendChild(plus)
        line.appendChild(name)
        el.appendChild(line)
        return el
    }

    /**
     * Adds to [container], after the live element [index], else at the end, one of these:
     *
     * - a list element at once, with the field of its value then focused and the starting value selected;
     * - the element of a union list after its branch is picked from a menu under [anchor];
     * - a map entry on a new row, for its key;
     * - the rule or the preset of a rule slot, under a head picked from a menu.
     */
    private fun add(anchor: HTMLElement, container: Node, index: Int?) {
        val union = NodeEdits.elementUnion(container)
        when {
            // A rule slot adds a rule, or a preset under the name typed next, for a head picked from a menu.
            ModelRows.isRuleSlot(container) -> showMenu(anchor, container.heads.map { h ->
                MenuItem(h.displayName ?: h.spelling, h.kind.name.lowercase(), code = ModelRows.choiceCodeName(h.displayName, h.spelling), summary = h.summary) {
                    if (NodeEdits.isMap(container)) startEntry(container, h.spelling)
                    else send(container, EditOp(EditOpKind.ADD_RULE, container.id, head = h.spelling, index = index)) { FocusRequest(it, emptyList()) }
                }
            })
            NodeEdits.isMap(container) -> startEntry(container)
            union != null -> branchMenu(anchor, container, union, index)
            else -> send(container, EditOp(EditOpKind.ADD_ELEMENT, container.id, index = index)) { FocusRequest(it, FocusRequest.VALUE_ROLES, selectText = true) }
        }
    }

    private fun startEntry(map: Node, head: String? = null) {
        val open = newEntries.current
        // A second request for a map that already waits for its entry goes back to the first empty part of that row.
        if (open == null || open.container != map.id || open.sent || open.head != head) newEntries.start(map.id, head)
        expanded = expanded + map.id
        pendingFocus = firstEmptyPart(newEntries.current!!, map)
        render()
    }

    // endregion

    // region New map entry

    /** The focus key of the pending entry: its key until entered, then the branch of a union value, else the value. */
    private fun firstEmptyPart(item: NewEntry, map: Node): String {
        val value = (NodeEdits.containerControl(map) as? Control.MapOf)?.value
        return when {
            item.key == null -> focusKey(item.rowId, "key")
            value is Control.Union && item.branch == null -> focusKey(item.rowId, "branch")
            else -> focusKey(item.rowId, "value")
        }
    }

    /**
     * The row of the new entry, drawn as the entries of the map are, on a neutral tint. It has the key, then the branch
     * of a union value, then the optional starting value of a scalar value or branch, and a Discard button until it is
     * sent. The rules of the entry are those of [NewEntries].
     */
    private fun newEntryRow(rows: List<ModelRows.Row>, item: NewEntry): HTMLElement {
        val mapRow = rows.first { !it.addSlot && it.node.id == item.container }
        val map = mapRow.node
        val control = NodeEdits.containerControl(map) as Control.MapOf
        val el = div("pg-vrow pg-vnew")
        el.setAttribute("role", "treeitem")
        el.setAttribute(ROW_ATTR, item.rowId)
        el.setAttribute("aria-level", (mapRow.depth + 2).toString())
        el.setAttribute("aria-label", "New entry of ${ModelRows.title(map)}")
        val line = div("pg-vline")
        val name = div("pg-vnamecol")
        // Laid out as the entries of the map are: the slot of the toggle, the bullet, then the key in
        // the place of the name.
        name.style.paddingLeft = "${VisualLayout.ROW_START + (mapRow.depth + 1) * VisualLayout.INDENT + mapRow.arrowShift}px"
        name.appendChild(span("pg-vcaret"))
        name.appendChild(span("pg-vmarker", ModelRows.LIST_MARKER))
        val enter = { change: (NewEntry) -> NewEntry, advance: Boolean ->
            val op = newEntries.enter(control.value, ModelRows.liveCount(map), change)
            when {
                op != null -> send(map, op, fieldId = "${item.rowId}#value") { FocusRequest(it, FocusRequest.VALUE_ROLES, selectText = true) }
                // Enter, or a pick, moves on to what is still empty. Leaving a field only records it.
                advance -> { pendingFocus = newEntries.current?.let { firstEmptyPart(it, map) }; render() }
            }
        }
        val discard = { newEntries.close(); drafts.operated(item.rowId); pendingFocus = TREE_FOCUS; render() }
        // A preset is named as a string key is.
        val keyControl = if (item.head != null) Control.Text(symbol = false) else control.key
        name.appendChild(newEntryField(item, "key", keyControl, item.keyText ?: item.key, if (item.head != null) "preset name" else "key", discard) { literal, text, advance ->
            enter({ it.copy(key = literal, keyText = text) }, advance)
        })
        line.appendChild(name)

        val value = div("pg-vvaluecol")
        // The value of a preset is the rule of its head, written when the preset is named. It reads
        // `for <head>`, as the row of a written preset does.
        item.head?.let { head ->
            val choice = map.heads.firstOrNull { it.spelling == head }
            value.appendChild(span("pg-vinfo", "for " + (choice?.displayName ?: head)).also { it.title = "Head: $head" + (choice?.qname?.let { q -> " → $q" } ?: "") })
        }
        val union = (control.value as? Control.Union)?.takeIf { item.head == null }
        if (union != null) {
            val picked = union.branches.firstOrNull { it.label == item.branch }
            val picker = dropdown(picked?.let(NodeEdits::branchName) ?: "Choose…", focusKey(item.rowId, "branch"), "New entry branch")
            choiceTip(picker) { picked?.let(NodeEdits::docsOf) }
            if (item.sent) picker.disabled = true
            picker.addEventListener("click", {
                showMenu(picker, union.branches.map { b ->
                    MenuItem(NodeEdits.branchName(b), checked = b.label == item.branch, code = ModelRows.choiceCodeName(b.displayName, b.label), summary = b.summary) { enter({ it.copy(branch = b.label) }, true) }
                })
            })
            value.appendChild(picker)
        }
        val scalar = when {
            item.head != null -> null
            union == null -> control.value.takeIf(NodeEdits::isScalar)
            else -> item.branch?.let(NodeEdits::primitiveBranchControl)
                ?: union.branches.firstOrNull { it.label == item.branch }?.takeIf { it.shape == xdl.editor.model.BranchShape.SCALAR }?.let { Control.Text(symbol = false) }
        }
        if (scalar != null) {
            // A branch other than a primitive one, such as a refinement, takes its literal as typed.
            //
            // TODO: Make the value field of a branch that refines a primitive take only the characters of a literal of
            // that primitive (`docs/specs/visual-editor-ux.md` §4). Today it takes any character, since the model
            // carries no base for a scalar branch.
            val raw = union != null && NodeEdits.primitiveBranchControl(item.branch.orEmpty()) == null
            value.appendChild(newEntryField(item, "value", scalar, item.valueText ?: item.value, "value", discard, raw) { literal, text, advance ->
                enter({ it.copy(value = literal, valueText = text) }, advance)
            })
        }
        if (!item.sent) {
            val box = span("pg-vactions")
            box.appendChild(iconButton("remove", "Discard", focusKey(item.rowId, "discard")) { discard() })
            value.appendChild(box)
        }
        line.appendChild(value)
        val source = div("pg-vsourcecol")
        val refusal = drafts.refusal(item.rowId)
        refusal?.let { source.appendChild(icon("error", it)) }
        line.appendChild(source)
        el.appendChild(line)
        refusal?.let { el.appendChild(div("pg-vdiag", it)) }
        return el
    }

    /**
     * A part of the new entry, empty until entered. It is a text field, which Enter, or leaving it
     * with text, enters. For a set or a `Bool`, it is a dropdown, which a pick enters. Leaving the part
     * empty keeps the row, and Escape drops it ([discard]). With [raw], the text is the literal, as
     * for a refinement branch.
     */
    private fun newEntryField(
        item: NewEntry, part: String, control: Control, entered: String?, label: String, discard: () -> Unit,
        raw: Boolean = false, onEnter: (literal: String, text: String, advance: Boolean) -> Unit,
    ): HTMLElement {
        val partKey = focusKey(item.rowId, part)
        val choices = when (control) {
            is Control.Choice -> control.values
            is Control.Bool -> listOf("true", "false")
            else -> null
        }
        if (choices != null && !raw) {
            val select = document.createElement("select") as HTMLSelectElement
            select.className = "pg-vselect" + if (part == "key") " pg-vkey" else ""
            select.setAttribute(FOCUS_ATTR, partKey)
            select.setAttribute("aria-label", "New entry $label")
            select.disabled = item.sent
            select.appendChild(option("", label))
            for (v in choices) select.appendChild(option(v, NodeEdits.choiceText(v)))
            select.value = entered.orEmpty()
            select.addEventListener("change", { if (select.value.isNotEmpty()) onEnter(select.value, select.value, true) })
            select.addEventListener("keydown", { e -> if ((e as KeyboardEvent).key == "Escape") { e.preventDefault(); discard() } })
            return select
        }
        val field = (document.createElement("input") as HTMLInputElement)
        field.type = "text"
        field.className = "pg-vfield " + if (part == "key") "pg-vkey" else "pg-vtextfield"
        field.setAttribute(FOCUS_ATTR, partKey)
        field.setAttribute("aria-label", "New entry $label")
        field.spellcheck = false
        field.placeholder = label
        val draftId = "${item.rowId}#$part"
        val draft = drafts.record(draftId, entered.orEmpty())
        field.value = draft.text
        field.disabled = item.sent
        val kind = if (raw) FieldInputKind.FREE else FieldInput.kindOf(control)
        val literal = { text: String -> if (raw) text.trim() else NodeEdits.literal(control, text.trim()) }
        // A part is entered when it holds text, since there is no file value to fall back on.
        val commitNow = {
            if (field.value.isNotBlank()) {
                drafts.commit(draftId, "")
                onEnter(literal(field.value), field.value, true)
            }
        }
        field.addEventListener("input", {
            val filtered = FieldInput.filtered(kind, field.value)
            if (filtered != field.value) field.value = filtered
            drafts.typed(draftId, field.value)
        })
        field.addEventListener("keydown", { e ->
            when ((e as KeyboardEvent).key) {
                "Enter" -> { e.preventDefault(); commitNow() }
                "Escape" -> { e.preventDefault(); discard() }
            }
            e.stopPropagation()
        })
        field.addEventListener("blur", {
            // Leaving with text enters it, and the row stays until it is complete. Leaving it empty enters nothing.
            if (field.isConnected && field.value.isNotBlank() && field.value != draft.committed) {
                drafts.commit(draftId, "")
                onEnter(literal(field.value), field.value, false)
            }
        })
        return field
    }

    // endregion

    // region Value column

    /**
     * Adds the control of the type, else the value or the state as text. On a read-only row, it
     * disables the controls.
     */
    private fun valueCell(model: EditorModel, node: Node, cell: HTMLElement, note: String?) {
        val toggle = NodeEdits.extensionToggle(node)
        val rootPreset = model.root?.presetApplied
        when {
            node.kind == NodeKind.ROOT -> rootControls(model, node, cell)
            node.kind == NodeKind.RULE -> {
                ModelRows.ruleProblem(node)?.let { cell.appendChild(span("pg-vtext pg-vtone-error", it)) }
                    ?: ModelRows.ruleTarget(node)?.let { cell.appendChild(span("pg-vtext pg-vtone-muted", it).also { s -> s.title = ModelRows.ruleHeadDetail(node).orEmpty() }) }
            }
            toggle != null -> {
                val box = input("checkbox", node, "toggle")
                box.checked = toggle.active
                box.disabled = toggle.op == null
                // On hover, the box of an activation made elsewhere says who made it, and where to undo it.
                if (toggle.op == null) box.title = NodeEdits.activationNote(node, rootPreset)
                box.addEventListener("change", { toggle.op?.let { send(node, EditOp(EditOpKind.ofWire(it)!!, node.id)) { id -> FocusRequest(id, listOf("toggle")) } } })
                cell.appendChild(box)
                if (NodeEdits.presetPickable(node)) cell.appendChild(presetPicker(node, node.presets, rootPreset))
            }
            // The union of a record-branch element is in its name column. The value column holds only
            // the detach button of an applied preset.
            ModelRows.pickerInName(node) -> if (node.presetApplied != null) cell.appendChild(detachButton(node, rootPreset))
            // What an unwritten record or an inactive extension will require, as text, with nothing to edit yet.
            ModelRows.required(node, node.id in schemaOnly) -> valueText(node, cell, schemaOnly = true)
            NodeEdits.editable(node) -> scalarControl(node, node.type.control, cell)
            NodeEdits.branchSwitchable(node) -> {
                unionControl(node, node.type.control as Control.Union, cell)
                if (NodeEdits.presetPickable(node)) cell.appendChild(presetPicker(node, node.presets, rootPreset))
            }
            else -> {
                valueText(node, cell, node.id in schemaOnly)
                if (NodeEdits.presetPickable(node)) cell.appendChild(presetPicker(node, node.presets, rootPreset))
            }
        }
        if (note != null) {
            // A read-only row has each control disabled, with its note as the tooltip (`readOnly`).
            val controls = cell.querySelectorAll("input, select, button, textarea")
            for (i in 0 until controls.length) {
                val c = controls.item(i) as? HTMLElement ?: continue
                c.setAttribute("disabled", "")
                c.title = note
            }
        }
    }

    /**
     * Adds a value as text. In a row that only shows a schema ([schemaOnly]), a missing property is
     * one that adding the record will require. It reads "required", muted, with the not-set icon,
     * since nothing there is wrong yet.
     */
    private fun valueText(node: Node, cell: HTMLElement, schemaOnly: Boolean = false) {
        val box = span("pg-vtext")
        ModelRows.stateIcon(node, schemaOnly)?.let { box.appendChild(icon(it, ModelRows.valueText(node, schemaOnly = schemaOnly))) }
        // A read-only union value says which branch it is, as the picker does where it can be edited.
        NodeEdits.readOnlyBranchName(node)?.let { box.appendChild(span("pg-vbranchname", it)) }
        val text = ModelRows.valueText(node, schemaOnly = schemaOnly)
        if (text.isNotEmpty()) box.appendChild(span("pg-vliteral pg-vtone-${ModelRows.valueTone(node, schemaOnly).name.lowercase()}", text).also { it.title = ModelRows.restrictionNote(node)?.let(::capitalized).orEmpty() })
        if (box.firstChild != null) cell.appendChild(box)
    }

    private fun scalarControl(node: Node, control: Control, cell: HTMLElement) {
        val set = { literal: String, fieldId: String? -> if (literal != node.value) send(node, EditOp(EditOpKind.SET, node.id, literal = literal), fieldId) { FocusRequest(it, listOf("value")) } }
        when (control) {
            is Control.Bool -> {
                val box = input("checkbox", node, "value")
                box.checked = node.value == "true"
                box.addEventListener("change", { set(box.checked.toString(), null) })
                cell.appendChild(box)
                val unset = node.value == null || node.state == NodeState.NOT_SET || node.state == NodeState.MISSING
                val label = span("pg-vinfo", if (unset) "not set" else box.checked.toString())
                cell.appendChild(withStateIcon(node, label))
            }
            is Control.Choice -> {
                val select = document.createElement("select") as HTMLSelectElement
                select.className = "pg-vselect"
                select.setAttribute(FOCUS_ATTR, focusKey(node.id, "value"))
                select.setAttribute("aria-label", ModelRows.title(node))
                if (node.value == null || node.value !in control.values) select.appendChild(option("", ModelRows.valueText(node)))
                // A member shows as a text field shows a value, with no `:` and no quotes.
                for (v in control.values) select.appendChild(option(v, NodeEdits.choiceText(v)))
                select.value = node.value.orEmpty()
                select.addEventListener("change", { if (select.value.isNotEmpty()) set(select.value, null) })
                cell.appendChild(select)
            }
            is Control.Number -> numberControl(node, control, cell, set)
            is Control.Text -> {
                val field = commitField(node, "value", node.id, NodeEdits.fieldText(control, node.value), FieldInput.kindOf(control), expandable = !control.symbol) { set(NodeEdits.literal(control, it, node.value), node.id) }
                field.classList.add("pg-vtextfield")
                (field as? HTMLInputElement)?.placeholder = ModelRows.valueText(node, null)
                control.pattern?.let { field.title = "matches $it" }
                cell.appendChild(field)
            }
            else -> {}
        }
    }

    private fun numberControl(node: Node, control: Control.Number, cell: HTMLElement, set: (String, String?) -> Unit) {
        val field = commitField(node, "value", node.id, node.value.orEmpty(), FieldInput.kindOf(control)) { if (it.isNotBlank()) set(NodeEdits.literal(control, it), node.id) }
        field.classList.add("pg-vnumber")
        field.setAttribute("inputmode", if (control.integral) "numeric" else "decimal")
        (field as? HTMLInputElement)?.placeholder = ModelRows.valueText(node, null)
        cell.appendChild(field)
        // In the compact layout, CSS hides the span, and the hint is the tooltip of the field.
        NodeEdits.rangeHint(control)?.let { hint ->
            field.title = hint
            cell.appendChild(span("pg-vhint", hint))
        }
        NodeEdits.sliderRange(control)?.let { range ->
            val slider = input("range", node, "slider")
            slider.className = "pg-vslider"
            slider.min = range.first.toString()
            slider.max = range.last.toString()
            slider.value = node.value ?: range.first.toString()
            // The field follows the knob while it moves; releasing it commits.
            slider.addEventListener("input", { (field as? HTMLInputElement)?.value = slider.value })
            slider.addEventListener("change", { set(slider.value, null) })
            cell.appendChild(slider)
        }
    }

    /**
     * Adds the controls of a union value. The picker shows its branches by display name. Beside it is the literal of a
     * scalar branch, or the count of items of a list or map branch, whose items are the rows under it. A pick switches
     * the branch. The switch keeps the old value where it fits, and else writes the starting value of the
     * branch, selected in its field. A switch between scalar branches asks no question.
     */
    private fun unionControl(node: Node, union: Control.Union, cell: HTMLElement) {
        cell.appendChild(branchPicker(node, union))
        if (NodeEdits.scalarBranch(node)) {
            // TODO: Make the field of a branch that refines a primitive take only the characters of a literal of that
            // primitive (`docs/specs/visual-editor-ux.md` §4). Today `FieldInput.kindOf` reads only the branch label,
            // and gives `FREE` to a label that names no primitive, such as `Port` for a refinement of `Int`. The model
            // carries no base for a scalar branch (`Control.Union.Branch`). The field then takes letters, and the
            // planner refuses a text that is not one value, such as `8a0`, under the row.
            val kind = FieldInput.kindOf(null, node.branch)
            val field = commitField(node, "literal", node.id, NodeEdits.branchFieldText(node, node.value), kind, expandable = node.branch == "String") { input ->
                val literal = NodeEdits.branchLiteral(node, input)
                if (literal != node.value) send(node, EditOp(EditOpKind.SET, node.id, literal = literal), node.id) { FocusRequest(it, listOf("literal")) }
            }
            field.classList.add("pg-vtextfield")
            cell.appendChild(field)
        } else if (NodeEdits.isContainer(node)) {
            ModelRows.containerSummary(node)?.let { cell.appendChild(span("pg-vtext pg-vtone-${ModelRows.valueTone(node).name.lowercase()}", it)) }
        }
    }

    /** The branch picker of a union value, in the value column, or in the name column for a record-branch element. */
    private fun branchPicker(node: Node, union: Control.Union): HTMLButtonElement {
        val current = union.branches.firstOrNull { it.label == node.branch }
        val picker = dropdown(current?.let(NodeEdits::branchName) ?: "Choose…", focusKey(node.id, "branch"), "${ModelRows.title(node)} branch")
        choiceTip(picker) { NodeEdits.selectedChoiceDocs(node) }
        picker.addEventListener("click", {
            showMenu(picker, union.branches.map { b ->
                MenuItem(NodeEdits.branchName(b), checked = b.label == node.branch, code = ModelRows.choiceCodeName(b.displayName, b.label), summary = b.summary) {
                    if (b.label != node.branch) send(node, EditOp(EditOpKind.SWITCH_BRANCH, node.id, branch = b.label)) { FocusRequest(it, listOf("literal", "branch"), selectText = true) }
                }
            })
        })
        return picker
    }

    /**
     * Adds the value column of the root row, which has three states:
     *
     * - with a root preset applied, the picker names it, with the detach button and the pencil beside it;
     * - with none applied but some headed by this root, it shows "Choose preset…" and the pencil;
     * - with no root preset for this root, it shows only the pencil, or nothing when there is no other
     *   root and no root preset.
     *
     * The menu of the pencil lists the roots to switch to, then each root preset after a divider. A
     * root preset headed by another root switches the root and applies the preset in one edit.
     */
    private fun rootControls(model: EditorModel, root: Node, cell: HTMLElement) {
        val forThisRoot = NodeEdits.presetsOfRoot(root, model.rootPresets)
        if (forThisRoot.isNotEmpty() || root.presetApplied != null) cell.appendChild(presetPicker(root, forThisRoot, root.presetApplied))
        if (model.roots.size <= 1 && model.rootPresets.isEmpty()) return
        val pencil = iconButton("edit", "Switch root…", "|root") {}
        pencil.setAttribute("aria-haspopup", "menu")
        pencil.addEventListener("click", {
            val roots = model.roots.map { r ->
                val current = r.rootName == root.name && root.presetApplied == null
                MenuItem(r.displayName ?: r.rootName, checked = current, code = ModelRows.choiceCodeName(r.displayName, r.spelling), summary = r.summary) {
                    if (!current) switchRoot(root, r)
                }
            }
            showMenu(pencil, roots + presetItems(root, model.rootPresets, divider = roots.isNotEmpty()))
        })
        cell.appendChild(pencil)
    }

    private fun switchRoot(root: Node, choice: RootChoice) {
        send(root, EditOp(EditOpKind.SWITCH_ROOT, Node.ROOT_ID, root = choice.spelling)) { FocusRequest(it, emptyList()) }
    }

    /**
     * The presets of a record value, of an extension or of the root. A button names the applied one,
     * or "Choose preset…", and opens them as a menu. While a preset is applied, the button that
     * detaches it is beside it. An activation made by a bundle shows its preset as locked, and so does
     * a node with a [Node.invokedPreset]. The picker then names it, and offers only the presets that
     * still apply here.
     */
    private fun presetPicker(node: Node, presets: List<PresetChoice>, rootPreset: String?): HTMLElement {
        val box = span("pg-vpresets")
        val (applied, locked) = NodeEdits.shownPreset(node, presets) ?: (null to false)
        val picker = dropdown(applied ?: "Choose preset…", focusKey(node.id, "preset"), "${ModelRows.title(node)} preset")
        if (applied != null) picker.insertBefore(icon(if (locked) "preset_locked" else "preset", if (locked) "Preset applied elsewhere" else "Preset"), picker.firstChild)
        choiceTip(picker, note = if (!locked) null else NodeEdits.invokedNote(node).takeIf { node.activatedByPreset == null } ?: NodeEdits.activationNote(node, rootPreset)) { NodeEdits.shownPresetDocs(node, presets) }
        val offered = presets.filter { it.name != node.activatedByPreset?.name }
        picker.disabled = locked && offered.isEmpty()
        picker.addEventListener("click", { showMenu(picker, presetItems(node, offered, divider = false)) })
        box.appendChild(picker)
        if (node.presetApplied != null) box.appendChild(detachButton(node, rootPreset))
        return box
    }

    /** The [presets] that [node] can apply, as menu items, under a divider when [divider], the applied one checked. */
    private fun presetItems(node: Node, presets: List<PresetChoice>, divider: Boolean): List<MenuItem> {
        if (presets.isEmpty()) return emptyList()
        return presets.mapIndexed { i, preset ->
            MenuItem(preset.displayName ?: preset.name, checked = preset.name == node.presetApplied, code = ModelRows.choiceCodeName(preset.displayName, preset.name), summary = preset.summary, icon = "preset", divided = divider && i == 0) {
                if (preset.name != node.presetApplied) send(node, EditOp(EditOpKind.APPLY_PRESET, node.id, preset = preset.name)) { FocusRequest(it, listOf("preset")) }
            }
        }
    }

    /** The button that detaches the applied preset, and keeps what it gives as values written here. */
    private fun detachButton(node: Node, rootPreset: String?): HTMLElement =
        iconButton("preset_detach", NodeEdits.detachNote(node, rootPreset), focusKey(node.id, "clearPreset")) {
            send(node, EditOp(EditOpKind.CLEAR_PRESET, node.id)) { FocusRequest(it, listOf("preset")) }
        }

    /** The field of the key of a map entry, or of the name of a preset, edited in place. A commit renames it. */
    private fun keyField(node: Node, parent: Node): HTMLElement {
        val control = if (node.kind == NodeKind.RULE) Control.Text(symbol = false) else (NodeEdits.containerControl(parent) as Control.MapOf).key
        val literal = NodeEdits.keyLiteral(node)
        val draftId = "${node.id}#key"
        val field = commitField(node, "key", draftId, NodeEdits.fieldText(control, literal), FieldInput.kindOf(control)) { text ->
            val key = NodeEdits.literal(control, text.trim())
            if (key != literal) send(node, EditOp(EditOpKind.RENAME_KEY, node.id, key = key), draftId) { FocusRequest(it, listOf("key")) }
        }
        field.classList.add("pg-vkey")
        field.classList.remove("pg-vtextfield")
        return field
    }

    // endregion

    // region Actions

    /**
     * The structural actions of the node as icon buttons, each named in its tooltip, or null when it
     * has none. CSS shows them only on the selected row. An add to a union list first asks for the
     * branch. An add to a map opens the row of the new entry for its key. The head of a
     * rule and the op of a container are picked from menus.
     */
    private fun actionButtons(node: Node, parent: Node?): HTMLElement? {
        val actions = NodeEdits.actions(node, parent)
        if (actions.isEmpty()) return null
        val box = span("pg-vactions")
        for (action in actions) {
            val container = NodeEdits.actionTarget(node, parent, action)
            val role = action.op + (action.index ?: "")
            val b = iconButton(NodeEdits.actionIcon(action) ?: "edit", action.label, focusKey(node.id, role)) {}
            b.addEventListener("click", {
                when (val kind = EditOpKind.ofWire(action.op)) {
                    EditOpKind.ADD_ELEMENT, EditOpKind.ADD_ENTRY, EditOpKind.ADD_RULE, EditOpKind.ADD_PRESET -> add(b, container, action.index)
                    EditOpKind.ADD_OP -> showMenu(b, node.ops.map { op ->
                        MenuItem(op, code = null) { send(node, EditOp(EditOpKind.ADD_OP, node.id, opName = op)) { FocusRequest(it, emptyList()) } }
                    })
                    EditOpKind.SET_HEAD -> showMenu(b, parent?.heads.orEmpty().map { h ->
                        MenuItem(h.displayName ?: h.spelling, h.kind.name.lowercase(), checked = h.spelling == node.rule?.head, code = ModelRows.choiceCodeName(h.displayName, h.spelling), summary = h.summary) {
                            if (h.spelling != node.rule?.head) send(node, EditOp(EditOpKind.SET_HEAD, node.id, head = h.spelling)) { FocusRequest(it, emptyList()) }
                        }
                    })
                    else -> send(node, EditOp(kind!!, container.id, index = action.index)) { FocusRequest(it, listOf(role)) }
                }
            })
            box.appendChild(b)
        }
        return box
    }

    private fun branchMenu(anchor: HTMLElement, container: Node, union: Control.Union, index: Int?) {
        showMenu(anchor, union.branches.map { b ->
            MenuItem(NodeEdits.branchName(b), code = ModelRows.choiceCodeName(b.displayName, b.label), summary = b.summary) {
                send(container, EditOp(EditOpKind.ADD_ELEMENT, container.id, branch = b.label, index = index)) { FocusRequest(it, FocusRequest.VALUE_ROLES, selectText = true) }
            }
        })
    }

    // endregion

    // region Selection and keys

    private fun rowElement(id: String): HTMLElement? =
        tree?.querySelector("[$ROW_ATTR=\"${cssEscape(id)}\"]") as? HTMLElement

    /**
     * Selects the row [id] at once, with no rebuild. It changes only the class of the row, which shows its actions, and
     * its `aria-selected`, and scrolls the row into view. With [revealText], it also marks the row in the configuration
     * pane.
     */
    private fun select(id: String, revealText: Boolean) {
        selected?.let { rowElement(it) }?.let { it.classList.remove("pg-vsel"); it.removeAttribute("aria-selected") }
        selected = id
        val el = rowElement(id) ?: return
        el.classList.add("pg-vsel")
        el.setAttribute("aria-selected", "true")
        el.asDynamic().scrollIntoView(js("({block: 'nearest'})"))
        if (revealText) {
            val root = (shown as? EditorModelResult.Model)?.model?.root ?: return
            marked = id
            mark(ModelRows.find(root, id))
        }
    }

    private fun toggle(id: String) {
        expanded = if (id in expanded) expanded - id else expanded + id
        pendingFocus = TREE_FOCUS
        render()
    }

    /**
     * Handles the keys of the platform tree and speed search, only while the tree has the focus, and
     * not a control in it. On the selected row, it also handles the row keys ([VisualKeys.rowKey]).
     */
    private fun onTreeKey(model: EditorModel, e: KeyboardEvent) {
        if (e.target !== tree) return
        val root = model.root ?: return
        val shortcut = e.ctrlKey || e.metaKey || e.altKey
        val treeKey = if (shortcut) null else VisualKeys.treeKey(e.key)
        if (treeKey != null) {
            e.preventDefault()
            val rows = ModelRows.filtered(root, expanded, filter, query)
            val nav = ModelRows.navigate(rows, expanded, selected, treeKey)
            if (nav.expanded != expanded) {
                expanded = nav.expanded
                selected = nav.selected
                pendingFocus = TREE_FOCUS
                render()
                nav.selected?.let { select(it, revealText = true) }
            } else {
                nav.selected?.let { select(it, revealText = true) }
            }
            return
        }
        val rowKey = VisualKeys.rowKey(e.key, e.ctrlKey || e.metaKey)
        val node = selected?.let { ModelRows.find(root, it) }
        if (rowKey != null && node != null && !e.altKey) {
            e.preventDefault()
            when (rowKey) {
                VisualKeys.RowKey.ENTER -> enterRow(node)
                VisualKeys.RowKey.DELETE -> NodeEdits.deleteAction(node, parents[node.id], readOnly = readOnly[node.id] != null)?.let { action ->
                    send(node, EditOp(EditOpKind.ofWire(action.op)!!, node.id)) { FocusRequest(it, emptyList()) }
                }
                VisualKeys.RowKey.DECLARATION -> NodeNavigation.knownDeclaration(node)?.let(declare)
            }
            return
        }
        val next = VisualKeys.search(query, e.key, shortcut) ?: return
        e.preventDefault()
        query = next
        pendingFocus = TREE_FOCUS
        render()
    }

    /**
     * Handles Enter on a focused row (`docs/specs/visual-editor-ux.md` §3a), by [NodeEdits.enterAction]:
     *
     * - a row with something under it opens or closes, and keeps the focus;
     * - the control of an editable row takes the focus. A field has its text selected, and a key
     *   field has the caret after the text;
     * - the add control of a missing or unset row, or the checkbox of an available extension, takes the
     *   focus, before any toggle;
     * - else the Override button of the row, when it has one, takes the focus.
     *
     * A read-only row only opens or closes.
     */
    private fun enterRow(node: Node) {
        val expandable = node.children.isNotEmpty()
        when (val action = NodeEdits.enterAction(node, parents[node.id], expandable, readOnly = readOnly[node.id] != null)) {
            NodeEdits.EnterAction.Toggle -> toggle(node.id)
            NodeEdits.EnterAction.FocusValue -> {
                val target = listOf("value", "literal", "branch", "toggle").firstNotNullOfOrNull { focusTarget(focusKey(node.id, it)) } ?: return
                target.focus()
                (target as? HTMLInputElement)?.takeIf { it.type == "text" }?.select()
            }
            NodeEdits.EnterAction.FocusKey -> {
                val field = focusTarget(focusKey(node.id, "key")) as? HTMLInputElement ?: return
                field.focus()
                runCatching { field.setSelectionRange(field.value.length, field.value.length) }
            }
            is NodeEdits.EnterAction.FocusAction -> focusTarget(focusKey(node.id, if (action.op == EditOpKind.ACTIVATE.wire) "toggle" else action.op))?.focus()
            null -> {}
        }
    }

    // endregion

    // region Edits

    /**
     * Plans [op] and applies it, then focuses what [focus] names for the node that the plan selects,
     * else for [node]. [fieldId] is the draft of the field that the op was committed from, if any. This
     * function accepts or refuses that draft with the plan, so that a refused value stays in its field
     * with the refusal under its row. Any other refusal shows under the row until the next operation on it.
     */
    private fun send(node: Node, op: EditOp, fieldId: String? = null, focus: (String) -> FocusRequest) {
        sentFrom = (document.activeElement as? HTMLElement)?.takeIf { host.contains(it) }?.getAttribute(FOCUS_ATTR)
        if (fieldId == null) drafts.operated(node.id)
        when (val plan = planEdit(schemaText(), configText(), op)) {
            is EditPlan.Refused -> {
                newEntries.refused()
                if (fieldId != null) drafts.refused(fieldId, plan.reason) else drafts.refusedOperation(node.id, plan.reason)
                refused()
            }
            is EditPlan.Planned -> {
                // An edit that removes what is written in the configuration asks first (`confirmText`). Examples
                // are a switch away from a record, a new head of a rule or a switch of the root.
                val question = confirmText(plan.label, removedNames(plan.dropped.orEmpty(), ModelRows.displayNames(node, plan.dropped.orEmpty()), plan.retyped.orEmpty()), (plan.addedLabels ?: plan.added).orEmpty())
                if (question == null || window.confirm(question)) {
                    val target = plan.select ?: node.id
                    selected = target
                    focusRequest = focus(target)
                    applyPlanned(op, plan, fieldId)
                } else { newEntries.refused(); render() }
            }
        }
    }

    private fun applyPlanned(op: EditOp, plan: EditPlan.Planned, fieldId: String?) {
        message = plan.label
        selected = plan.select ?: selected
        // An edit of the container of the pending item, or of anything above it, drops the item.
        newEntries.edited(op)
        expandedField = null
        apply(plan)
        message = null
        // The drafts move to the ids that their nodes have now, and the draft of the sent field becomes accepted.
        val accepted = fieldId?.let { FieldKeys.translate(op, plan.select, it) }
        drafts.follow(op, plan.select)
        accepted?.let(drafts::accepted)
    }

    private fun refused() {
        // The row of the new entry is the user's again. Its first empty part takes the focus, unless
        // the focus is in the pane.
        newEntries.current?.let { item ->
            val map = ((shown as? EditorModelResult.Model)?.model?.root)?.let { ModelRows.find(it, item.container) }
            if (map != null && document.activeElement?.let { host.contains(it) } != true) pendingFocus = firstEmptyPart(item, map)
        }
        render()
    }

    private fun focusTarget(key: String): HTMLElement? =
        host.querySelector("[$FOCUS_ATTR=\"${cssEscape(key)}\"]") as? HTMLElement

    /**
     * A text field over its draft ([FieldDrafts], `docs/specs/visual-editor-ux.md` §4). It commits on Enter, when the
     * focus leaves it, or after a pause in typing, and only when its text differs from what it last committed. A
     * refused value stays until the user types or leaves the field. Escape puts back what the file says. The field
     * takes only the characters of a literal of [kind]. An [expandable] string field opens into a text area on
     * Shift+Enter or by its expand button (§5), where Enter starts a line.
     */
    private fun commitField(node: Node, role: String, draftId: String, fileValue: String, kind: FieldInputKind, expandable: Boolean = false, commit: (String) -> Unit): HTMLElement {
        val draft = drafts.record(draftId, fileValue)
        if (expandable && expandedField == draftId) return expandedArea(node, role, draftId, fileValue, draft, commit)
        val field = input("text", node, role)
        field.className = "pg-vfield"
        field.value = if (expandable) LineBreaks.show(draft.text) else draft.text
        if (draft.phase == FieldPhase.REFUSED) field.classList.add("pg-vrefusedfield")
        var timer: Int? = null
        val read = { if (expandable) LineBreaks.read(field.value) else field.value }
        // What a transition asks for: send the text, or show the value of the file, and drop a refusal
        // shown under the row. The drop is a rebuild, done only when a refusal was shown, since the
        // focus is moving elsewhere.
        val outcome = { transition: () -> xdl.editor.presentation.FieldState.Outcome ->
            val shownRefusal = drafts.refusal(node.id) != null
            val o = transition()
            if (o.send) commit(draft.text)
            else {
                if (o.sync) field.value = if (expandable) LineBreaks.show(fileValue) else fileValue
                if (o.clearRefusal && shownRefusal) render()
            }
        }
        val commitNow = {
            timer?.let { window.clearTimeout(it) }
            timer = null
            outcome { drafts.commit(draftId, fileValue) }
        }
        field.addEventListener("input", {
            val filtered = FieldInput.filtered(kind, field.value)
            if (filtered != field.value) field.value = filtered
            drafts.typed(draftId, read())
            timer?.let { window.clearTimeout(it) }
            timer = window.setTimeout({ if (field.isConnected) commitNow() }, VisualKeys.COMMIT_PAUSE_MS)
        })
        field.addEventListener("keydown", { e ->
            val k = e as KeyboardEvent
            when {
                k.key == "Enter" && k.shiftKey && expandable -> { k.preventDefault(); expandedField = draftId; pendingFocus = focusKey(node.id, role); render() }
                k.key == "Enter" -> { k.preventDefault(); commitNow() }
                k.key == "Escape" -> {
                    k.preventDefault()
                    timer?.let { window.clearTimeout(it) }
                    outcome { drafts.followFile(draftId, fileValue) }
                }
            }
        })
        field.addEventListener("blur", {
            timer?.let { window.clearTimeout(it) }
            timer = null
            if (field.isConnected) outcome { drafts.leave(draftId, fileValue) }
        })
        if (!expandable) return field
        // The field and its expand button, which is not a focus stop.
        val box = span("pg-vexpandable")
        box.appendChild(field)
        val expand = iconButton("expand", "Expand (Shift+Enter)", focusKey(node.id, "expand")) { expandedField = draftId; pendingFocus = focusKey(node.id, role); render() }
        expand.tabIndex = -1
        expand.addEventListener("mousedown", { e -> e.preventDefault() })
        box.appendChild(expand)
        return box
    }

    /**
     * The expanded editor of a string field (`docs/specs/visual-editor-ux.md` §5), a text area in the place of the
     * field, where Enter starts a line. Its collapse button, Shift+Enter, Ctrl+Enter, Cmd+Enter and leaving it close it
     * with the text applied. Escape closes it with the text dropped.
     */
    private fun expandedArea(node: Node, role: String, draftId: String, fileValue: String, draft: FieldDrafts.Draft, commit: (String) -> Unit): HTMLElement {
        val box = span("pg-vexpandable pg-vexpanded")
        val area = document.createElement("textarea") as HTMLTextAreaElement
        area.className = "pg-vfield pg-vtextarea"
        area.setAttribute(FOCUS_ATTR, focusKey(node.id, role))
        area.setAttribute("aria-label", "${ModelRows.title(node)} $role")
        area.spellcheck = false
        area.value = draft.text
        area.rows = maxOf(3, draft.text.count { it == '\n' } + 2)
        var closing = false
        val close = { drop: Boolean ->
            if (!closing) {
                closing = true
                expandedField = null
                val o = if (drop) drafts.followFile(draftId, fileValue) else drafts.commit(draftId, fileValue)
                pendingFocus = focusKey(node.id, role)
                if (o.send) commit(draft.text) else render()
            }
        }
        area.addEventListener("input", { drafts.typed(draftId, area.value) })
        area.addEventListener("keydown", { e ->
            val k = e as KeyboardEvent
            when {
                k.key == "Enter" && (k.shiftKey || k.ctrlKey || k.metaKey) -> { k.preventDefault(); close(false) }
                k.key == "Escape" -> { k.preventDefault(); close(true) }
            }
            k.stopPropagation()
        })
        area.addEventListener("blur", { if (area.isConnected) close(false) })
        box.appendChild(area)
        val collapse = iconButton("collapse", "Collapse", focusKey(node.id, "collapse")) { close(false) }
        collapse.tabIndex = -1
        collapse.addEventListener("mousedown", { e -> e.preventDefault() })
        box.appendChild(collapse)
        return box
    }

    // endregion

    // region Menus

    /**
     * A menu choice. It has its [label], with a [detail] always shown under it (the kind of a head).
     * While code names are on, its [code] name is beside it. While docs are on, the [summary] of its
     * docs is under it as Markdown.
     */
    private class MenuItem(
        val label: String, val detail: String? = null, val checked: Boolean = false, val code: String? = null,
        val summary: String? = null, val icon: String? = null, val divided: Boolean = false, val run: () -> Unit,
    )

    /**
     * Shows a popup menu of [items] under [anchor], or closes the open menu. The arrows move, Enter
     * picks, and Escape or a click outside closes it.
     */
    private fun showMenu(anchor: HTMLElement, items: List<MenuItem>) {
        if (openMenu != null) { closeMenu(); return }
        hideTip()
        if (items.isEmpty()) return
        val menu = div("pg-vmenu")
        menu.setAttribute("role", "menu")
        val buttons = items.map { item ->
            if (item.divided) menu.appendChild(div("pg-vmenudivider"))
            val b = document.createElement("button") as HTMLElement
            b.className = "pg-vmenuitem" + if (item.checked) " pg-vchecked" else ""
            b.setAttribute("type", "button")
            b.setAttribute("role", "menuitem")
            val label = span("pg-vmenulabel")
            item.icon?.let { label.appendChild(icon(it, "")) }
            label.appendChild(span("", item.label))
            if (codeNames) item.code?.let { label.appendChild(span("pg-vcode", it)) }
            b.appendChild(label)
            val summary = item.summary?.takeIf { showDocs }
            if (item.detail != null || summary != null) {
                val detail = span("pg-vmenudetail")
                item.detail?.let { detail.appendChild(document.createTextNode(if (summary != null) "$it · " else it)) }
                summary?.let { appendInlineDocs(detail, it) }
                b.appendChild(detail)
            }
            b.addEventListener("click", { closeMenu(); item.run() })
            menu.appendChild(b)
            b
        }
        menu.addEventListener("keydown", { e ->
            val k = (e as KeyboardEvent).key
            val i = buttons.indexOf(document.activeElement)
            when (k) {
                "ArrowDown" -> { e.preventDefault(); buttons[(i + 1).mod(buttons.size)].focus() }
                "ArrowUp" -> { e.preventDefault(); buttons[(i - 1).mod(buttons.size)].focus() }
                "Escape" -> { e.preventDefault(); closeMenu(); anchor.focus() }
                "Tab" -> closeMenu()
            }
            e.stopPropagation()
        })
        val r = anchor.getBoundingClientRect()
        menu.style.left = "${r.left + window.scrollX}px"
        menu.style.top = "${r.bottom + window.scrollY + 2}px"
        document.body!!.appendChild(menu)
        openMenu = menu
        (buttons.firstOrNull { it.classList.contains("pg-vchecked") } ?: buttons.firstOrNull())?.focus()
    }

    private fun closeMenu() {
        openMenu?.remove()
        openMenu = null
    }

    // endregion

    // region Tooltips

    /**
     * Adds the hover tooltip of a row name (`docs/specs/visual-editor-ux.md` §4), with the [paragraphs] of
     * [ModelRows.tooltip] and a read-only note. It renders the docs of the node among them as Markdown, and the rest as
     * text.
     */
    private fun nameTip(target: HTMLElement, node: Node, paragraphs: List<String>) = hoverTip(target) { tip ->
        for (p in paragraphs) {
            if (p == node.docs) div("pg-vtipdocs").also { renderDocs(it, p); tip.appendChild(it) }
            else tip.appendChild(div("pg-vtippara", p))
        }
        true
    }

    /**
     * Adds the tooltip of a closed picker. After a [note], which says why a locked picker is locked,
     * it shows what the current choice is. That is its name, its code name while code names are on,
     * and the first paragraph of its docs as Markdown. Nothing shows when there is neither, or while a
     * menu is open.
     */
    private fun choiceTip(target: HTMLElement, note: String? = null, docs: () -> NodeEdits.ChoiceDocs?) = hoverTip(target) { tip ->
        note?.let { tip.appendChild(div("pg-vtippara", it)) }
        docs()?.let { d ->
            val head = div("pg-vtippara pg-vtiphead")
            head.appendChild(span(if (d.displayName == null) "pg-vcodename" else "", d.displayName ?: d.codeName))
            if (codeNames) ModelRows.choiceCodeName(d.displayName, d.codeName)?.let { head.appendChild(span("pg-vcode", it)) }
            tip.appendChild(head)
            tip.appendChild(div("pg-vtippara").also { appendInlineDocs(it, d.summary) })
        }
        tip.firstChild != null
    }

    /**
     * Shows a tooltip under [target] after a hover of [TIP_DELAY_MS], built by [fill], which returns
     * false when there is nothing to show. Hides it when the pointer leaves, a button is pressed or a
     * menu opens ([showMenu]).
     */
    private fun hoverTip(target: HTMLElement, fill: (HTMLElement) -> Boolean) {
        target.addEventListener("mouseenter", {
            hideTip()
            tipTimer = window.setTimeout({
                tipTimer = null
                if (openMenu != null || !target.isConnected) return@setTimeout
                val tip = div("pg-vtip")
                tip.setAttribute("role", "tooltip")
                if (!fill(tip)) return@setTimeout
                val r = target.getBoundingClientRect()
                tip.style.left = "${r.left + window.scrollX}px"
                tip.style.top = "${r.bottom + window.scrollY + 4}px"
                document.body!!.appendChild(tip)
                tipShown = tip
            }, TIP_DELAY_MS)
        })
        target.addEventListener("mouseleave", { hideTip() })
        target.addEventListener("mousedown", { hideTip() })
    }

    private fun hideTip() {
        tipTimer?.let(window::clearTimeout)
        tipTimer = null
        tipShown?.remove()
        tipShown = null
    }

    /**
     * Marks each collapsed docs summary that is cut off at its line limit as expandable, as a summary
     * whose docs say more is, so that the user can open the rest. It runs after the rows are laid out.
     */
    private fun markOverflowingDocs(t: HTMLElement) {
        val boxes = t.querySelectorAll(".pg-vdocs:not(.pg-vdocs-open):not(.pg-vdocs-more)")
        for (i in 0 until boxes.length) {
            val box = boxes.item(i) as? HTMLElement ?: continue
            if (box.scrollHeight > box.clientHeight + 1) box.classList.add("pg-vdocs-more")
        }
    }

    // endregion

    // region Elements

    private fun isControl(target: Any?): Boolean {
        val el = target as? HTMLElement ?: return false
        return el.closest("input, select, button, textarea, .pg-vdocs") != null
    }

    /** One of the monochrome icons of the pane (`.pg-vi-<name>` in `index.html`), named for assistive technology. */
    private fun icon(name: String, label: String): HTMLElement {
        val i = span("pg-vi pg-vi-$name")
        i.setAttribute("role", "img")
        i.setAttribute("aria-label", label)
        i.title = label
        return i
    }

    private fun withStateIcon(node: Node, label: HTMLElement): HTMLElement {
        val icon = ModelRows.stateIcon(node) ?: return label
        val box = span("pg-vtext")
        box.appendChild(icon(icon, ModelRows.valueText(node)))
        box.appendChild(label)
        return box
    }

    private fun iconButton(icon: String, label: String, focusKey: String, onClick: () -> Unit): HTMLButtonElement =
        (document.createElement("button") as HTMLButtonElement).also {
            it.setAttribute("type", "button")
            it.className = "pg-vibtn"
            it.setAttribute(FOCUS_ATTR, focusKey)
            it.setAttribute("aria-label", label)
            it.title = label
            it.appendChild(span("pg-vi pg-vi-$icon"))
            it.addEventListener("click", { onClick() })
        }

    /** A toolbar toggle (`aria-pressed`), shown pressed while on; a click flips it and redraws the tree. */
    private fun toggleButton(icon: String, label: String, focusKey: String, on: Boolean, onChange: (Boolean) -> Unit): HTMLElement =
        iconButton(icon, label, focusKey) { pendingFocus = focusKey; onChange(!on); render() }.also {
            it.setAttribute("aria-pressed", on.toString())
            if (on) it.classList.add("pg-von")
        }

    /** A view setting stored in this browser; [default] where storage holds none or cannot be read. */
    private fun storedFlag(key: String, default: Boolean): Boolean =
        runCatching { window.localStorage.getItem(key) }.getOrNull()?.toBooleanStrictOrNull() ?: default

    private fun storeFlag(key: String, value: Boolean) {
        runCatching { window.localStorage.setItem(key, value.toString()) }
    }

    /** A button that looks like a combo box, opening a [showMenu] of its choices. */
    private fun dropdown(text: String, focusKey: String, label: String): HTMLButtonElement =
        (document.createElement("button") as HTMLButtonElement).also {
            it.setAttribute("type", "button")
            it.className = "pg-vdropdown"
            it.setAttribute(FOCUS_ATTR, focusKey)
            it.setAttribute("aria-haspopup", "menu")
            it.setAttribute("aria-label", label)
            it.appendChild(span("pg-vdropdowntext", text))
            it.appendChild(span("pg-vdropdownarrow", "▾"))
        }

    private fun input(type: String, node: Node, role: String): HTMLInputElement =
        (document.createElement("input") as HTMLInputElement).also {
            it.type = type
            it.setAttribute(FOCUS_ATTR, focusKey(node.id, role))
            it.setAttribute("aria-label", "${ModelRows.title(node)} $role")
            it.spellcheck = false
        }

    private fun option(value: String, label: String): HTMLOptionElement =
        (document.createElement("option") as HTMLOptionElement).also { it.value = value; it.textContent = label }

    private fun div(cls: String, text: String? = null): HTMLElement =
        (document.createElement("div") as HTMLElement).also { it.className = cls; text?.let { t -> it.textContent = t } }

    private fun span(cls: String, text: String? = null): HTMLElement =
        (document.createElement("span") as HTMLElement).also { it.className = cls; text?.let { t -> it.textContent = t } }

    private fun cssEscape(s: String): String = s.replace("\\", "\\\\").replace("\"", "\\\"")

    // endregion

    companion object {
        private const val FOCUS_ATTR = "data-vfocus"
        private const val ROW_ATTR = "data-vrow"
        private const val TREE_FOCUS = "|tree"
        private const val CODE_NAMES_KEY = "xdl.visual.showCodeNames"
        private const val DOCS_KEY = "xdl.visual.showDocs"
        /** How long the pointer rests on a name or picker before its tooltip shows. */
        private const val TIP_DELAY_MS = 500
    }
}
