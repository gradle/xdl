package org.xdl.ide.visual

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.utf16CodePoint
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.intellij.openapi.editor.colors.EditorColors
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.vcs.FileStatus
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import org.jetbrains.jewel.bridge.toComposeColor
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.Orientation
import org.jetbrains.jewel.ui.Outline
import org.jetbrains.jewel.ui.component.Divider
import org.jetbrains.jewel.ui.component.Icon
import org.jetbrains.jewel.ui.component.IconButton
import org.jetbrains.jewel.ui.component.PopupMenu
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.TextField
import org.jetbrains.jewel.ui.component.ToggleableIconButton
import org.jetbrains.jewel.ui.component.Tooltip
import org.jetbrains.jewel.ui.icon.PathIconKey
import org.jetbrains.jewel.ui.icons.AllIconsKeys
import xdl.editor.model.EditorModel
import xdl.editor.model.ModelState
import xdl.editor.model.Control
import xdl.editor.model.Node
import xdl.editor.model.NodeKind
import xdl.editor.model.NodeState
import xdl.editor.model.PresetChoice
import xdl.editor.model.RootChoice

// region Pane
/** What the Visual tab shows: the model, and why it may be behind the text. */
internal data class VisualState(
    val model: EditorModel? = null,
    /** Why the last refresh failed, or null. After a failure, [model], if any, is the last model that worked. */
    val problem: String? = null,
    /**
     * The message of the gate of the tab when the server does not serve the editor model, or null
     * ([EditorModelFetcher.Result.Unsupported]). The tab shows it in place of the tree until a model arrives.
     */
    val unsupported: String? = null,
    val loading: Boolean = true,
    /** The hash of the text from which the server built [model], which the planner plans each operation against. */
    val textSha: String? = null,
    /**
     * The server's refusals, by the node id of the operation refused, shown at that node's row. [EditFlow]
     * removes a refusal when its node's field drops or replaces the refused text ([LocalRefusalCleared]), or
     * when the next operation on the node is sent.
     */
    val refusals: Map<String, String> = emptyMap(),
    /** The rows that the last model changed, which the tree flashes briefly, so that an edit or an undo shows. */
    val changed: Set<String> = emptySet(),
    /** The platform's undo for this file, as its action name ("Undo Set port"), or null when it is unavailable. */
    val undo: String? = null,
    /** The platform's redo for this file, as for [undo]. */
    val redo: String? = null,
    /**
     * The node whose key field takes the focus, a one-shot request like [focusValueOf]. [focusTaken]
     * clears it when the field takes the focus, so that no later model or rebuilt row takes the focus again.
     */
    val focusKeyOf: String? = null,
    /**
     * The new element, entry or switched value whose field takes the focus, with its starting value
     * selected. The row of a node with no field takes the focus instead. It is a one-shot request, which
     * [focusTaken] clears.
     */
    val focusValueOf: String? = null,
    /**
     * The row that takes the selection and the focus, not a field in the row, a one-shot request like
     * [focusValueOf]. After a removal, it is the item that took the place of the removed item, else its
     * container ([EditFollow.focusesResultRow]).
     */
    val focusRowOf: String? = null,
    /**
     * A row to bring into view when a model has it, such as an item that an operation added or moved, or the
     * caret's row. Its containers open, and the list scrolls to it.
     */
    val reveal: Reveal? = null,
    /**
     * The literals sent and not yet in a model, by the draft they came from. The literal of a `set` is
     * under its node id, and the key of a `renameKey` is under `<id>#key`. The controls show these
     * literals until a model has them. Without them, a control such as a slider knob would show the
     * file's value again between the edit and the model.
     */
    val pending: Map<String, String> = emptyMap(),
) {
    /**
     * This state with its focus requests cleared, after [id]'s field or row took the focus it was asked to take. A
     * kept request takes the focus again whenever the field is composed again, as after a refresh or when its row
     * scrolls into view. The focus would then move back from where the user put it.
     */
    fun focusTaken(id: String): VisualState =
        if (focusValueOf == id || focusKeyOf == id || focusRowOf == id) copy(focusValueOf = null, focusKeyOf = null, focusRowOf = null) else this

    /**
     * This state after the user focused [id]'s row or one of its controls. It drops a focus request for another
     * node, so that a later value does not move the focus from where the user put it.
     */
    fun focusMovedTo(id: String): VisualState =
        if ((focusValueOf != null || focusKeyOf != null || focusRowOf != null) && id != focusValueOf && id != focusKeyOf && id != focusRowOf)
            copy(focusValueOf = null, focusKeyOf = null, focusRowOf = null) else this
}

/**
 * The pane of the Visual tab, which shows the tree of [state]'s model, the start page of an empty file, or a message.
 * [onRowSelected] takes a row that the user picked, by a click or a key, for the editor to follow in the text.
 * [findRequests] carries the platform's Find shortcuts while the Visual side has the focus. Each value of
 * [closeRequests] is the ids of rows that the tree closes.
 */
@Composable
internal fun VisualEditorPane(
    state: VisualState, selection: MutableState<String?>, onEdit: OnEdit = {}, onSwitchRoot: (RootChoice) -> Unit = {},
    onRowSelected: (String) -> Unit = {},
    onUndo: () -> Unit = {},
    onRedo: () -> Unit = {},
    findRequests: Flow<FindRequest> = emptyFlow(),
    closeRequests: Flow<Set<String>> = emptyFlow(),
) {
    // Deliberate: a pane narrower than `MIN_VISUAL_WIDTH` keeps the tree at that width, and clips it at the right.
    // An example is the Visual editor by itself in a narrow window. The tree does not squeeze its controls, since
    // the range hint of a squeezed field covers its value.
    Column(Modifier.fillMaxSize().clipToBounds().layout { measurable, constraints ->
        val width = maxOf(constraints.maxWidth, MIN_VISUAL_WIDTH.roundToPx())
        val placeable = measurable.measure(constraints.copy(minWidth = width, maxWidth = width))
        layout(constraints.maxWidth, placeable.height) { placeable.place(0, 0) }
    }) {
        state.problem?.let { Banner(if (state.model != null) "Showing the last valid state. $it" else it) }
        val root = state.model?.root
        when {
            state.unsupported != null -> Message(state.unsupported)
            root != null -> ModelTree(state, root, selection, readOnly = state.problem != null || state.textSha == null, onEdit, onSwitchRoot, onRowSelected, onUndo, onRedo, findRequests, closeRequests)
            // An empty file offers what it can start with. The user fixes another file with no root in the text.
            StartPage.choices(state.model).isNotEmpty() -> StartPageView(StartPage.choices(state.model), state.refusals[""], onEdit)
            state.model?.state == ModelState.NO_DEFINITION -> Message("This file defines no root yet.")
            state.loading -> Message("Waiting for the XDL language server…")
        }
    }
}

@Composable
private fun Banner(text: String) {
    Box(Modifier.fillMaxWidth().background(JewelTheme.globalColors.outlines.warning.copy(alpha = 0.15f)).padding(8.dp)) {
        Text(text)
    }
}

@Composable
private fun Message(text: String) {
    Box(Modifier.fillMaxSize().padding(16.dp)) { Text(text, color = JewelTheme.globalColors.text.info) }
}
// endregion

// region Layout
/** The narrowest name column; see [nameColumnWidth]. */
private val MIN_NAME_COLUMN = 200.dp

/** The same in a compact tree. */
private val MIN_NAME_COLUMN_COMPACT = 120.dp

/** The widest name column, as a fraction of the width of the tree; see [nameColumnWidth]. */
private const val MAX_NAME_COLUMN_FRACTION = 0.55f

/** The same in a compact tree. */
private const val MAX_NAME_COLUMN_FRACTION_COMPACT = 0.45f

/** How long a changed row stays highlighted. */
private const val FLASH_MS = 900L

/**
 * The width below which the tree takes its compact layout. A source with an icon then shows only its icon, the
 * controls take the width that the row leaves them, and the name column narrows.
 */
private val COMPACT_BELOW = 520.dp

/** The gap between a row's value control and its action buttons. */
private val ACTIONS_GAP = 12.dp

/** The operations of the Move up and Move down buttons. */
private val MOVE_OPS = setOf("moveElement", "moveRule")

/** The width of one action button with the gap after it, as [NodeActionButtons] lays them out. */
private val ACTION_BUTTON = 34.dp

/**
 * The width that a compact row keeps beside its value control. It holds a selected row's two action buttons (Reset,
 * and an add or a move), the source icon, the gaps and the end padding.
 */
private val COMPACT_ROW_RESERVE = 100.dp

/**
 * The narrowest width the Visual editor lays out: the indent of a nested row, the compact name column, the
 * narrowest value control and [COMPACT_ROW_RESERVE]. At this width, the action buttons of a selected row keep
 * their size. The divider of the split stops at this width. A narrower pane clips the tree at the right.
 */
internal val MIN_VISUAL_WIDTH = 420.dp
private const val INDENT = 16

/** The padding before the arrow of a row at depth 0, in dp. */
private const val ROW_START = 8

/** The width of the box of the open and close arrow. Its glyph is centered, so that a nesting guide lines up. */
private const val ARROW_WIDTH = 12

/** The gap between a row's arrow and its name, and between the parts of its name line. */
private const val NAME_GAP = 6

/** The least height of a line of a row: its key line, the title line of a preset, or an add slot. */
private val LINE_HEIGHT = 28.dp

/** The size of the smaller text of the tab, such as the docs and the range of a number, against the default size. */
internal const val SMALL_TEXT_SCALE = 0.92f

/** The widest a tooltip of the tab grows before its text wraps. */
internal val MAX_TOOLTIP_WIDTH = 420.dp

/**
 * This modifier with nesting guides drawn behind [row], like the indent guides of an editor. A guide is a
 * thin vertical line, centered under the arrow of each open block and drawn down every row inside it. The
 * open row draws its line from [openFrom], in pixels from the row's top, just under its arrow. The line has no
 * gaps, since the rows touch.
 */
private fun Modifier.indentGuides(row: ModelRows.Row, color: Color, openFrom: Float?): Modifier = drawBehind {
    val stroke = 1.dp.toPx()
    // The guide of each level is drawn under the arrow of that level. A record-branch element shifts that
    // arrow into the slot of the marker.
    val x = { level: Int, shift: Int -> (ROW_START + level * INDENT + ARROW_WIDTH / 2 + shift).dp.toPx() }
    for (level in 0 until row.depth) {
        val at = x(level, row.levelShifts.getOrElse(level) { 0 })
        drawLine(color, Offset(at, 0f), Offset(at, size.height), stroke)
    }
    openFrom?.let { drawLine(color, Offset(x(row.depth, row.arrowShift), it), Offset(x(row.depth, row.arrowShift), size.height), stroke) }
}

@Composable
private fun guideColor(): Color = JewelTheme.globalColors.borders.normal.copy(alpha = 0.6f)
// endregion

// region Tree
/**
 * A request to reveal row [id]. Each request has its own [serial], so that a second request for the same
 * row reveals it again.
 */
internal data class Reveal(val id: String, val serial: Int)

/** A request of Enter to move the focus into a control of row [id]: its key field when [key], else its value field. */
private data class ControlFocus(val id: String, val key: Boolean)

@Composable
private fun ModelTree(state: VisualState, root: Node, selection: MutableState<String?>, readOnly: Boolean, onEdit: OnEdit, onSwitchRoot: (RootChoice) -> Unit, onRowSelected: (String) -> Unit, onUndo: () -> Unit, onRedo: () -> Unit, findRequests: Flow<FindRequest>, closeRequests: Flow<Set<String>>) {
    // The timing trace (`VisualTiming`) counts the compositions of an edit, and marks the first frame drawn with a
    // model.
    SideEffect { VisualTiming.treeComposed() }
    LaunchedEffect(state.model) { withFrameNanos {}; VisualTiming.markCompositions("frame") }
    var expanded by remember(root.name) { mutableStateOf(ModelRows.expandableIds(root)) }
    // Nodes that appear later (an extension just activated, a record just added) open expanded too. The nodes
    // that the user collapsed stay collapsed.
    var known by remember(root.name) { mutableStateOf(ModelRows.expandableIds(root)) }
    LaunchedEffect(root) {
        val ids = ModelRows.expandableIds(root)
        expanded = expanded + (ids - known)
        known = ids
    }
    // The key `root.name` starts the collection again when `expanded` starts again with every row open; see
    // `closeRequests` in `XdlVisualEditor.kt`.
    LaunchedEffect(root.name, closeRequests) { closeRequests.collect { expanded = expanded - it } }
    // The editor holds the selection, for Jump to Source on the selected row.
    var selected by selection
    var filter by remember { mutableStateOf(ModelRows.Filter.ALL) }
    val rows = ModelRows.filtered(root, expanded, filter)
    // Each row's container, for the actions that depend on its siblings (moving an element).
    val parents = remember(root) { ModelRows.parents(root) }
    // The new item that the user is entering, if any, on a row of its own (`NewItem`). Its container opens
    // to show it. The row stays until the item is complete, whether it is entered in part or not. When the
    // item is sent, the row stays until the model has the item, or no longer has its container. The tree removes
    // it in the frame that shows the item, so that no frame is without the row. A refused item is editable again,
    // with what the user entered. A switch of the root drops the item.
    val newItem = remember(root.name) { mutableStateOf<NewItem?>(null) }
    val currentRoot by rememberUpdatedState(root)
    val newItems = remember(newItem) {
        NewItems(newItem, open = { id -> expanded = expanded + id }, count = { id -> ModelRows.nodeById(currentRoot, id)?.let(ModelRows::liveCount) ?: 0 },
            under = { id, ancestor -> ancestor in FindModel.ancestors(currentRoot, id) })
    }
    // Each edit reaches the pending item first. An edit to its container, or to an ancestor of the
    // container, drops the item.
    val edit: OnEdit = { op -> newItems.edited(op); onEdit(op) }
    val landed = newItem.value?.let { n ->
        n.sent && (ModelRows.nodeById(root, n.container)?.let(ModelRows::liveCount) ?: Int.MAX_VALUE) >= n.expected
    } == true
    if (landed) SideEffect { newItem.value = null }
    // The pending item is editable again when the operation on its container is refused.
    val itemRefusal = newItem.value?.let { state.refusals[it.container] }
    LaunchedEffect(itemRefusal) { if (itemRefusal != null) newItems.refused() }
    // Each error shows once, on its row or on the nearest visible parent of that row.
    val errorRows = remember(root, rows) { ModelRows.errorRows(root, rows.mapTo(HashSet()) { it.node.id }) }
    val shownRows = newItem.value?.takeUnless { landed || readOnly }?.let { ModelRows.withNewItem(rows, it) } ?: rows
    // The schema of an available extension shows read-only until the extension is activated.
    val inactive = remember(root) { ModelRows.insideInactiveExtension(root) }
    // So does the schema of a record that this document does not write, until the record is added
    // (`docs/specs/visual-editor-model.md` §13).
    val unsetRecord = remember(root) { ModelRows.insideUnsetRecord(root) }
    // A container that a lower layer's `restrict` seals, and what is under it, is read-only too, and says so.
    val restricted = remember(root) { ModelRows.restrictionNotes(root) }
    val unwritten = remember(root) { ModelRows.insideUnwrittenMember(root) }
    // The rows to flash, cleared again after a moment.
    var flashing by remember { mutableStateOf(emptySet<String>()) }
    LaunchedEffect(state.changed) {
        flashing = state.changed
        if (state.changed.isNotEmpty()) { delay(FLASH_MS); flashing = emptySet() }
    }
    // The find bar is open while the user searches, and the rows highlight its query. Closing the bar
    // keeps the query for the next search, as the find bar of the editor does.
    var findOpen by remember { mutableStateOf(false) }
    val findText = rememberTextFieldState()
    var lastQuery by remember { mutableStateOf("") }
    // Each increment moves the focus into the bar when it shows.
    var focusBar by remember { mutableIntStateOf(0) }
    val query = if (findOpen) findText.text.toString() else ""
    val rootSwitch = (state.model?.roots?.size ?: 0) > 1
    // Under a filter, only the rows that the filter shows are searched, with every path open. The docs
    // are searched while the rows show them.
    val showDocs = VisualSettings.showDocs
    val matches = remember(root, query, filter, readOnly, state.pending, rootSwitch, showDocs) {
        val among = if (filter == ModelRows.Filter.ALL) null else ModelRows.filtered(root, emptySet(), filter).map { it.node.id }.toSet()
        FindModel.matches(root, query, readOnly, among, state.pending, rootSwitch, docs = showDocs)
    }
    val matchById = remember(matches) { matches.associateBy { it.id } }
    val matchIds = remember(matches) { matches.map { it.id } }
    val order = remember(root) { FindModel.order(root).map { it.id } }
    val findStyle = rememberFindStyle()
    BoxWithConstraints(Modifier.fillMaxSize()) {
    val compact = maxWidth < COMPACT_BELOW
    val showCodeNames = VisualSettings.showCodeNames
    // Deliberate: the column is measured over the whole tree, and not over the visible rows, so that expanding a
    // block does not move the values.
    val nameColumn = nameColumnWidth(remember(root) { ModelRows.visible(root, ModelRows.expandableIds(root)) }, maxWidth, compact, showCodeNames)
    // In a compact tree, the value controls grow into the spare width of the row, and do not keep the
    // narrowest width.
    val fieldWidth = if (compact) maxWidth - nameColumn - COMPACT_ROW_RESERVE else null
    // Enter on a focused row asks for the focus to move into one of its controls (`NodeEdits.enterAction`).
    // It is a one-shot request, like `VisualState.focusValueOf` and `focusKeyOf`. The control clears it
    // when it takes the focus, and the tree drops it when the user focuses another row first.
    var controlFocus by remember { mutableStateOf<ControlFocus?>(null) }
    val focusTakenOuter = LocalFocusTaken.current
    val focusManager = LocalFocusManager.current
    CompositionLocalProvider(LocalCompact provides compact, LocalShowCodeNames provides showCodeNames,
        LocalFocusValueOf provides (state.focusValueOf ?: controlFocus?.takeIf { !it.key }?.id),
        LocalFocusTaken provides { id -> if (controlFocus?.id == id) controlFocus = null; focusTakenOuter(id) },
        LocalFieldWidth provides fieldWidth, LocalNewItems provides newItems, LocalRootPreset provides root.presetApplied) {
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val focus = remember { FocusRequester() }
    val barFocus = remember { FocusRequester() }
    var treeFocused by remember { mutableStateOf(false) }
    // Each row is a focus stop of its own, before its controls in the tab order
    // (`docs/specs/visual-editor-ux.md` §3a). The keys below act while the tree or a row holds the focus, not a
    // control. A row that the keyboard selects takes the focus.
    val rowFocus = remember { HashMap<String, FocusRequester>() }
    var rowFocused by remember { mutableStateOf(false) }
    var focusRowRequest by remember { mutableStateOf<Reveal?>(null) }
    var focusSerial by remember { mutableIntStateOf(0) }
    val focusRow = { id: String -> focusRowRequest = Reveal(id, ++focusSerial) }
    // Scrolls the list to row `id` of `rows` when that row is out of view.
    val revealIn = { id: String, rows: List<ModelRows.Row> ->
        val index = rows.indexOfFirst { it.node.id == id }
        val visible = listState.layoutInfo.visibleItemsInfo
        if (index >= 0 && (visible.isEmpty() || index <= visible.first().index || index >= visible.last().index)) {
            scope.launch { listState.animateScrollToItem(maxOf(0, index - 1)) }
        }
    }
    // The same, for the rows that `nextExpanded` shows.
    val reveal = { id: String, nextExpanded: Set<String> -> revealIn(id, ModelRows.filtered(root, nextExpanded, filter)) }
    // The pending row of a new item comes into view, as the row of an added item does
    // (`docs/specs/visual-editor-ux.md` §6). The row is in the shown rows, and not in the rows of the model,
    // and this effect looks it up there.
    val shownNow by rememberUpdatedState(shownRows)
    val pendingRow = newItem.value?.takeIf { !it.sent }?.rowId
    LaunchedEffect(pendingRow) {
        if (pendingRow == null) return@LaunchedEffect
        // The row is laid out on the next frame.
        withFrameNanos {}
        revealIn(pendingRow, shownNow)
    }
    // When the model has the item that an operation added or moved, the containers of the item open.
    // This includes a collapsed container whose "+" added the item. The list scrolls to the item only
    // when it is out of view.
    var revealed by remember { mutableStateOf<Reveal?>(null) }
    val focusTaken = LocalFocusTaken.current
    val focusMoved = LocalFocusMoved.current
    LaunchedEffect(state.reveal, root) {
        val request = state.reveal ?: return@LaunchedEffect
        val id = request.id
        val node = ModelRows.find(root, id)
        if (request == revealed || node == null) return@LaunchedEffect
        revealed = request
        val nextExpanded = expanded + FindModel.ancestors(root, id)
        expanded = nextExpanded
        // The rows of the opened containers are laid out on the next frame.
        withFrameNanos {}
        reveal(id, nextExpanded)
        // A new item with a field, such as a map entry's key or a primitive element's value, has a field that
        // takes the focus itself. Any other new item has its row focused, for the keyboard.
        val typesInto = id == state.focusKeyOf || (id == state.focusValueOf && NodeEdits.hasField(node))
        if (!typesInto && (id == state.focusValueOf)) {
            focusRow(id)
            focusTaken(id)
        }
    }
    // After a removal, the item that took the place of the removed item, else its container, takes the
    // selection and the row focus. It does when the model with the change is here, and its containers open.
    LaunchedEffect(state.focusRowOf, root) {
        val id = state.focusRowOf ?: return@LaunchedEffect
        if (ModelRows.find(root, id) == null) return@LaunchedEffect
        expanded = expanded + FindModel.ancestors(root, id)
        selected = id
        onRowSelected(id)
        focusRow(id)
        focusTaken(id)
    }
    // Going to a match opens its containers, selects its row and scrolls it into view.
    val goTo = { id: String ->
        val nextExpanded = expanded + FindModel.ancestors(root, id)
        expanded = nextExpanded
        selected = id
        onRowSelected(id)
        reveal(id, nextExpanded)
    }
    val openBar = { initial: String? ->
        if (initial != null) findText.setTextAndPlaceCursorAtEnd(initial)
        else {
            if (!findOpen) findText.setTextAndPlaceCursorAtEnd(lastQuery)
            // As the editor's Find does, the bar selects the query, so that typing replaces it.
            findText.edit { this.selection = TextRange(0, length) }
        }
        findOpen = true
        focusBar++
    }
    val closeBar: () -> Unit = {
        if (findOpen) lastQuery = findText.text.toString()
        findOpen = false
        // The focus goes back to the row that the search ended on, or to the tree when no row is selected.
        selected?.let(focusRow) ?: focus.requestFocus()
    }
    val step: (Boolean) -> Unit = { forward ->
        if (!findOpen) openBar(null)
        else FindModel.step(order, matchIds, selected, forward)?.let(goTo)
    }
    // Typing selects the first match from the current row. The current row stays selected while it still
    // matches.
    LaunchedEffect(query) {
        if (query.isNotEmpty()) FindModel.step(order, matchIds, selected, forward = true, inclusive = true)?.let(goTo)
    }
    LaunchedEffect(focusBar) { if (focusBar > 0) barFocus.requestFocus() }
    // The platform's Find, Find Next and Find Previous shortcuts, as the editor binds them.
    val latestOpen by rememberUpdatedState(openBar)
    val latestStep by rememberUpdatedState(step)
    // When the panel takes the keyboard focus, as when the Visual editor action shows it, the selected
    // row takes the focus, else the tree. The focus of the panel does not reach a row or the tree by
    // itself after the tree is composed. No key then reaches the tree.
    val latestFocus by rememberUpdatedState({ VisualTiming.mark("focus: asked into the tree, selected=$selected"); selected?.let(focusRow) ?: focus.requestFocus() })
    LaunchedEffect(findRequests) {
        findRequests.collect { request ->
            when (request) {
                FindRequest.OPEN -> latestOpen(null)
                FindRequest.NEXT -> latestStep(true)
                FindRequest.PREVIOUS -> latestStep(false)
                FindRequest.FOCUS -> latestFocus()
            }
        }
    }
    // Whether a row is in a read-only part of the model. Such a part is under an available extension, under an
    // unset record, in a restricted container, or under an unwritten member.
    val inReadOnlyPart = { id: String -> id in inactive || id in unsetRecord || id in restricted || id in unwritten }
    val rowReadOnly = { id: String -> readOnly || inReadOnlyPart(id) }
    // Enter on a focused row (`NodeEdits.enterAction`). A row with children opens or closes, and keeps the
    // focus. A value field or a key field takes the focus through a focus request, which selects its text.
    // For any other control, a picker, a checkbox or an add button, the focus moves to the next focus stop,
    // the row's first control.
    val enter = { node: Node ->
        when (NodeEdits.enterAction(node, parents[node.id], expandable = node.children.isNotEmpty(), readOnly = rowReadOnly(node.id))) {
            NodeEdits.EnterAction.Toggle -> {
                expanded = if (node.id in expanded) expanded - node.id else expanded + node.id
                focusRow(node.id)
            }
            NodeEdits.EnterAction.FocusValue ->
                if (NodeEdits.hasField(node)) controlFocus = ControlFocus(node.id, key = false) else focusManager.moveFocus(FocusDirection.Next)
            NodeEdits.EnterAction.FocusKey -> controlFocus = ControlFocus(node.id, key = true)
            is NodeEdits.EnterAction.FocusAction -> focusManager.moveFocus(FocusDirection.Next)
            null -> {}
        }
    }
    // The tree takes the keys of a platform tree only while the tree or a row holds the focus. In a text field,
    // the arrows move the caret. A letter or a digit starts a search with it, as the speed search of a platform
    // tree does.
    val onKey = { event: KeyEvent ->
        val down = (treeFocused || rowFocused) && event.type == KeyEventType.KeyDown
        // Logs each key down that this handler gets, with the focus state. A key that does not reach the
        // handler is absent from the trace.
        if (event.type == KeyEventType.KeyDown) VisualTiming.mark("key: ${event.key} tree=$treeFocused row=$rowFocused selected=$selected")
        val typed = event.utf16CodePoint.takeIf { it > 0 }?.toChar()
        val plain = !event.isShiftPressed && !event.isCtrlPressed && !event.isMetaPressed && !event.isAltPressed
        // The keys that act on the focused row act only while the row holds the focus, not a control in
        // the row. Backspace in a field then still deletes text, and Enter in a field commits.
        val focusedRow = if (down && rowFocused && plain) selected?.let { ModelRows.find(root, it) } else null
        val key = if (!down) null else when (event.key) {
            Key.DirectionUp -> ModelRows.Key.UP
            Key.DirectionDown -> ModelRows.Key.DOWN
            Key.DirectionLeft -> ModelRows.Key.LEFT
            Key.DirectionRight -> ModelRows.Key.RIGHT
            Key.MoveHome -> ModelRows.Key.HOME
            Key.MoveEnd -> ModelRows.Key.END
            else -> null
        }
        val findStep = if (down) findStepKey(event) else null
        when {
            down && event.key == Key.Escape && findOpen -> { closeBar(); true }
            findStep != null -> { step(findStep); true }
            focusedRow != null && (event.key == Key.Delete || event.key == Key.Backspace) -> {
                // Delete sends at once what the row's buttons send (`NodeEdits.deleteAction`).
                NodeEdits.deleteAction(focusedRow, parents[focusedRow.id], readOnly = rowReadOnly(focusedRow.id))
                    ?.let { edit(EditPlanClient.Op(it.op, focusedRow.id)) }
                true
            }
            focusedRow != null && (event.key == Key.Enter || event.key == Key.NumPadEnter) -> { enter(focusedRow); true }
            down && key == null && !event.isCtrlPressed && !event.isMetaPressed && !event.isAltPressed && typed != null && typed.isLetterOrDigit() -> {
                openBar(typed.toString()); true
            }
            key == null -> false
            else -> {
                val nav = ModelRows.navigate(rows, expanded, selected, key)
                expanded = nav.expanded
                selected = nav.selected
                nav.selected?.let(onRowSelected)
                // The focus request scrolls the row into view with no animation, so that a held key does
                // not move faster than the list.
                nav.selected?.let(focusRow)
                true
            }
        }
    }
    // Up and Down in a row's control (a field, a picker) move to the row above or below, as they do from the
    // row. The other keys stay the control's.
    val navigateFrom: (ModelRows.Key) -> Unit = { key ->
        val nav = ModelRows.navigate(rows, expanded, selected, key)
        selected = nav.selected
        nav.selected?.let { id ->
            onRowSelected(id)
            focusRow(id)
        }
    }
    // The focus of the tab goes to the tree, so that the keys work with no click first.
    LaunchedEffect(Unit) { focus.requestFocus() }
    // A row that the keyboard selected takes the focus when it is laid out, which can be after it scrolls
    // into view.
    LaunchedEffect(focusRowRequest) {
        val id = focusRowRequest?.id ?: return@LaunchedEffect
        // The row is scrolled into view first, with no animation. A row outside the window of the list is
        // not composed, and cannot take the focus.
        val index = rows.indexOfFirst { it.node.id == id && !it.addSlot }
        val visible = listState.layoutInfo.visibleItemsInfo
        if (index >= 0 && (visible.isEmpty() || index <= visible.first().index || index >= visible.last().index)) {
            listState.scrollToItem(maxOf(0, index - 1))
        }
        withFrameNanos {}
        // A requester attached to no node only logs a warning. One frame later, when the row does not
        // hold the focus, the tree takes it, so that the keys still work.
        rowFocus[id]?.requestFocus()
        withFrameNanos {}
        if (!rowFocused) focus.requestFocus()
    }
    // A focused row that scrolls out of the list, by the scrollbar or the wheel, is disposed with its focus. The
    // tree then takes the focus, so that the keys still work.
    var rowFocusLost by remember { mutableIntStateOf(0) }
    LaunchedEffect(rowFocusLost) { if (rowFocusLost > 0) focus.requestFocus() }
    // The rows changed while the tree or a row held the focus, as after a toggle, a removal or the model
    // of an undo. The focus can leave with a row that is laid out again, where the bookkeeping above does
    // not track it. Up and Down then do nothing, for example after a double-click, or after a remove and
    // its undo. Two frames later, when neither a row nor the tree holds the focus, the tree takes it. The tree
    // takes it only when it or a row had the focus, so that an edited field, or the text editor, keeps it.
    val focusHeld = rowFocused || treeFocused
    LaunchedEffect(shownRows) {
        if (!focusHeld) return@LaunchedEffect
        withFrameNanos {}
        withFrameNanos {}
        if (!rowFocused && !treeFocused) {
            VisualTiming.mark("focus: tree reclaims after the rows changed")
            focus.requestFocus()
        }
    }
    Column(Modifier.fillMaxSize()) {
    Toolbar(filter, onFilter = { filter = it }, state.undo, state.redo, onUndo, onRedo, showCodeNames, onShowCodeNames = { VisualSettings.showCodeNames = it },
        showDocs = VisualSettings.showDocs, onShowDocs = { VisualSettings.showDocs = it })
    Box(Modifier.fillMaxSize()) {
    LazyColumn(
        Modifier.fillMaxSize()
            .focusRequester(focus)
            .onFocusChanged { treeFocused = it.isFocused; VisualTiming.mark("focus: tree isFocused=${it.isFocused} hasFocus=${it.hasFocus}") }
            .focusable()
            .onKeyEvent(onKey),
        state = listState,
    ) {
        items(shownRows, key = { it.key }) { row ->
            if (row.addSlot) {
                // The add at the end of a container, at the indent of its items.
                Row(Modifier.fillMaxWidth().heightIn(min = LINE_HEIGHT).indentGuides(row, guideColor(), openFrom = null), verticalAlignment = Alignment.CenterVertically) {
                    Row(
                        // At least as wide as the name column, since the line of a new element continues
                        // into the value column.
                        Modifier.widthIn(min = nameColumn).padding(start = (ROW_START + row.depth * INDENT + ARROW_WIDTH + NAME_GAP + row.shift).dp, end = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {

                        // The "+" stands at the indent of the items, centered with their bullets.
                        if (!readOnly) AddSlot(row.node, enabled = true, onEdit = edit)
                    }
                }
                return@items
            }
            val match = matchById[row.node.id]
            Box {
                NodeRow(
                    row = row,
                    nameColumn = nameColumn,
                    value = state.pending[row.node.id] ?: row.node.value,
                    pendingKey = state.pending["${row.node.id}#key"],
                    error = state.refusals[row.node.id] ?: errorRows[row.node.id]?.let(ModelRows::errorText),
                    errorTooltip = ModelRows.errorIconText(errorRows[row.node.id].orEmpty(), state.refusals[row.node.id]),
                    expanded = row.node.id in expanded,
                    selected = row.node.id == selected,
                    flashing = row.node.id in flashing,
                    parent = parents[row.node.id] ?: newItem.value?.takeIf { it.rowId == row.node.id }?.let { ModelRows.nodeById(root, it.container) },
                    inactive = inReadOnlyPart(row.node.id),
                    schemaOnly = row.node.id in inactive || row.node.id in unsetRecord,
                    readOnlyNote = restricted[row.node.id]?.replaceFirstChar { it.uppercaseChar() } ?: unwritten[row.node.id]
                        ?: if (row.node.id in unsetRecord) "Add the record to edit" else "Activate the extension to edit",
                    focusKeyOf = state.focusKeyOf ?: controlFocus?.takeIf { it.key }?.id,
                    rowsReadOnly = readOnly,
                    onToggle = { expanded = if (row.node.id in expanded) expanded - row.node.id else expanded + row.node.id },
                    onSelect = { selected = row.node.id; focusRow(row.node.id); onRowSelected(row.node.id) },
                    rowFocus = rowFocus.getOrPut(row.node.id) { FocusRequester() },
                    onRowFocused = { rowFocused = it },
                    onFocusedRowDisposed = { rowFocused = false; rowFocusLost++ },
                    onNavigateFromControl = navigateFrom,
                    onFocusWithin = {
                        focusMoved(row.node.id)
                        if (controlFocus != null && controlFocus?.id != row.node.id) controlFocus = null
                        if (selected != row.node.id) { selected = row.node.id; onRowSelected(row.node.id) }
                    },
                    onEdit = edit,
                    roots = state.model?.roots.orEmpty(),
                    rootPresets = state.model?.rootPresets.orEmpty(),
                    onSwitchRoot = onSwitchRoot,
                    find = match?.let { FindHighlight(query, it, if (it.id == selected) findStyle.current else findStyle.other) },
                )
            }
        }
    }
    if (findOpen) FindBar(
        findText, query, FindModel.count(matchIds, selected), noResults = query.isNotEmpty() && matches.isEmpty(),
        barFocus, onStep = step, onClose = closeBar,
        modifier = Modifier.align(Alignment.TopEnd).padding(top = 4.dp, end = 12.dp),
    )
    }
    }
    }
    }
}
// endregion

// region Find
/**
 * The direction of [event] as a Find Next or Find Previous key of the editor. It is true for F3 and Cmd+G, false for
 * the same keys with Shift, and null for any other key.
 */
private fun findStepKey(event: KeyEvent): Boolean? = when {
    event.key == Key.F3 && !event.isCtrlPressed && !event.isMetaPressed -> !event.isShiftPressed
    event.key == Key.G && event.isMetaPressed -> !event.isShiftPressed
    else -> null
}

/**
 * A request from the IDE to the tree. It is a find action of the platform, bound to its shortcut on the Visual side,
 * or [FOCUS], the keyboard focus going into the tree. [FOCUS] focuses the selected row, else the tree.
 */
internal enum class FindRequest { OPEN, NEXT, PREVIOUS, FOCUS }

/** The search highlight's two looks, from the editor's colors: every match, and the current one. */
private class FindStyle(val other: SpanStyle, val current: SpanStyle)

/**
 * The search colors of the editor, so that a match here looks like a match in the text. Every match
 * has the background of a search result, and the current match has the selection's, since the editor
 * selects it.
 */
@Composable
private fun rememberFindStyle(): FindStyle {
    val dark = JewelTheme.isDark
    return remember(dark) {
        val scheme = EditorColorsManager.getInstance().globalScheme
        val result = scheme.getAttributes(EditorColors.TEXT_SEARCH_RESULT_ATTRIBUTES)
        val selection = scheme.getColor(EditorColors.SELECTION_BACKGROUND_COLOR)
        val selectionText = scheme.getColor(EditorColors.SELECTION_FOREGROUND_COLOR)
        fun compose(color: java.awt.Color?) = color?.let { Color(it.rgb) } ?: Color.Unspecified
        FindStyle(
            other = SpanStyle(background = compose(result?.backgroundColor).takeIf { it != Color.Unspecified } ?: Color(0x66FFD700),
                color = compose(result?.foregroundColor)),
            current = SpanStyle(background = compose(selection).takeIf { it != Color.Unspecified } ?: Color(0x993875D7),
                color = compose(selectionText)),
        )
    }
}

/** [text] with [style] over [ranges]. */
private fun highlighted(text: String, ranges: List<IntRange>, style: SpanStyle): AnnotatedString = buildAnnotatedString {
    append(text)
    ranges.forEach { addStyle(style, it.first, it.last + 1) }
}

/**
 * The find bar over the tree's top-right corner, like the editor's: the query, the match count, previous and next,
 * and close. A count of "0 results" is in the error color. Enter and Shift+Enter, F3 and Cmd+G (with Shift) step
 * through the matches. Escape closes the bar.
 */
@OptIn(ExperimentalFoundationApi::class) // Jewel's `Tooltip` takes Compose's experimental `TooltipPlacement`.
@Composable
private fun FindBar(
    text: TextFieldState, query: String, count: String, noResults: Boolean, focus: FocusRequester,
    onStep: (Boolean) -> Unit, onClose: () -> Unit, modifier: Modifier = Modifier,
) {
    val colors = JewelTheme.globalColors
    Row(
        modifier
            .background(colors.panelBackground, RoundedCornerShape(4.dp))
            .border(1.dp, colors.borders.normal, RoundedCornerShape(4.dp))
            .padding(horizontal = 4.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        TextField(
            state = text,
            placeholder = { Text("Find") },
            leadingIcon = { Icon(AllIconsKeys.Actions.Search, contentDescription = null, modifier = Modifier.padding(end = 4.dp)) },
            outline = if (noResults) Outline.Error else Outline.None,
            modifier = Modifier.width(200.dp).focusRequester(focus).onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                val stepKey = findStepKey(event)
                when {
                    event.key == Key.Enter || event.key == Key.NumPadEnter -> { onStep(!event.isShiftPressed); true }
                    event.key == Key.Escape -> { onClose(); true }
                    stepKey != null -> { onStep(stepKey); true }
                    else -> false
                }
            },
        )
        if (query.isNotEmpty()) Text(count, color = if (noResults) colors.text.error else colors.text.info, maxLines = 1, modifier = Modifier.padding(horizontal = 4.dp))
        Tooltip(tooltip = { Text("Previous Occurrence (⇧Enter)") }) {
            IconButton(onClick = { onStep(false) }, enabled = !noResults && query.isNotEmpty()) { Icon(AllIconsKeys.Actions.PreviousOccurence, contentDescription = "Previous Occurrence") }
        }
        Tooltip(tooltip = { Text("Next Occurrence (Enter)") }) {
            IconButton(onClick = { onStep(true) }, enabled = !noResults && query.isNotEmpty()) { Icon(AllIconsKeys.Actions.NextOccurence, contentDescription = "Next Occurrence") }
        }
        Tooltip(tooltip = { Text("Close (Escape)") }) {
            IconButton(onClick = onClose) { Icon(AllIconsKeys.Actions.Close, contentDescription = "Close") }
        }
    }
}
// endregion

// region Toolbar
/**
 * The small toolbar over the tree: undo and redo for the file, the toggles of code names and of docs, and the
 * filter menu. Undo and redo are the platform's actions of Cmd+Z and of Undo in the Edit menu, and their tooltips
 * name them. The active filter, when it is not All, is named beside the filter icon.
 */
@OptIn(ExperimentalFoundationApi::class) // Jewel's `Tooltip` takes Compose's experimental `TooltipPlacement`.
@Composable
private fun Toolbar(
    filter: ModelRows.Filter, onFilter: (ModelRows.Filter) -> Unit,
    undo: String?, redo: String?, onUndo: () -> Unit, onRedo: () -> Unit,
    showCodeNames: Boolean, onShowCodeNames: (Boolean) -> Unit,
    showDocs: Boolean, onShowDocs: (Boolean) -> Unit,
) {
    val colors = JewelTheme.globalColors.text
    var menu by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Tooltip(tooltip = { Text(undo ?: "Nothing to undo") }) {
            IconButton(onClick = onUndo, enabled = undo != null) { Icon(AllIconsKeys.Actions.Undo, contentDescription = "Undo") }
        }
        Tooltip(tooltip = { Text(redo ?: "Nothing to redo") }) {
            IconButton(onClick = onRedo, enabled = redo != null) { Icon(AllIconsKeys.Actions.Redo, contentDescription = "Redo") }
        }
        Divider(Orientation.Vertical, Modifier.height(16.dp))
        Tooltip(tooltip = { Text("Show code names") }) {
            ToggleableIconButton(value = showCodeNames, onValueChange = onShowCodeNames) {
                Icon(AllIconsKeys.Actions.ShowCode, contentDescription = "Show code names")
            }
        }
        Tooltip(tooltip = { Text("Show documentation") }) {
            ToggleableIconButton(value = showDocs, onValueChange = onShowDocs) {
                Icon(AllIconsKeys.Toolwindows.Documentation, contentDescription = "Show documentation")
            }
        }
        Box {
            Tooltip(tooltip = { Text("Filter: ${filter.label}") }) {
                IconButton(onClick = { menu = !menu }) { Icon(AllIconsKeys.General.Filter, contentDescription = "Filter") }
            }
            if (menu) PopupMenu(onDismissRequest = { menu = false; true }, horizontalAlignment = Alignment.Start) {
                ModelRows.Filter.entries.forEach { f ->
                    selectableItem(selected = f == filter, onClick = { onFilter(f); menu = false }) { Text(f.label) }
                }
            }
        }
        if (filter != ModelRows.Filter.ALL) Text(filter.label, color = colors.info, maxLines = 1)
    }
}
// endregion

// region Rows
/**
 * The width of the name column, wide enough for the indent, arrow, name, code name and kind icon of each row in
 * [rows]. The names are then not cut, and the values line up. It is capped, so that a very long name leaves room for
 * the value.
 *
 * It applies the rule of [xdl.editor.presentation.NameColumn] (`docs/specs/visual-editor-ux.md` §11), with
 * constants of this file that have the module's values.
 */
@Composable
private fun nameColumnWidth(rows: List<ModelRows.Row>, available: Dp, compact: Boolean, codeNames: Boolean): Dp {
    val measurer = rememberTextMeasurer()
    val style = JewelTheme.defaultTextStyle
    val codeStyle = style.copy(fontFamily = codeFont())
    val density = LocalDensity.current
    val widest = remember(rows, style, codeStyle, density, codeNames) {
        rows.maxOfOrNull { row ->
            val picker = ModelRows.pickerInName(row.node)
            // A picker in the name column is as wide as its longest branch name plus the button's chrome.
            val title = if (row.markerBesideValue) null else if (picker) (row.node.type.control as Control.Union).branches.maxByOrNull { NodeEdits.branchName(it).length }?.let(NodeEdits::branchName) else ModelRows.title(row.node)
            val icon = if (title != null && ModelRows.kindIcon(row.node) != null) 16 + NAME_GAP else if (picker) 44 else 0
            val code = if (codeNames && title != null) ModelRows.codeName(row.node) else null
            val textPx = (title?.let { measurer.measure(it, style).size.width } ?: 0) +
                (code?.let { measurer.measure(it, codeStyle).size.width } ?: 0)
            with(density) { textPx.toDp() } + (ROW_START + row.depth * INDENT + row.arrowShift + ARROW_WIDTH + NAME_GAP * 2 + icon + (if (code != null) NAME_GAP else 0) + 8 + 4).dp
        } ?: MIN_NAME_COLUMN
    }
    val min = if (compact) MIN_NAME_COLUMN_COMPACT else MIN_NAME_COLUMN
    return widest.coerceIn(min, maxOf(min, available * if (compact) MAX_NAME_COLUMN_FRACTION_COMPACT else MAX_NAME_COLUMN_FRACTION))
}

/**
 * The row of [row]'s node, with its name column, its value control, its actions and its docs.
 *
 * - [value] is the value that the row shows, which can be a sent value that no model has yet.
 * - [pendingKey] is a renamed key that is not yet in a model, which the key field shows until then.
 * - [errorTooltip] is the tooltip of the error icon ([ModelRows.errorIconText]), which the row shows beside its
 *   source when it is not null.
 * - [schemaOnly] is whether the row only shows a schema ([ModelRows.schemaOnly]).
 * - [readOnlyNote] is the tooltip on the value of an [inactive] row, which says why the row is read-only.
 * - [onFocusWithin] runs when the focus enters one of the row's controls, which takes the press itself, as a field
 *   does. It selects the row and leaves the focus in the control.
 * - [rowFocus] is the row's own focus stop, ahead of its controls in the tab order.
 * - [onRowFocused] takes whether the row itself, and not one of its controls, holds the focus.
 * - [onNavigateFromControl] takes Up or Down pressed inside one of the row's controls.
 * - [onFocusedRowDisposed] runs when the row leaves the list while it holds the focus itself.
 * - [find] is the row's find match while the user searches, which its texts and fields highlight.
 */
@OptIn(ExperimentalFoundationApi::class) // Jewel's `Tooltip` takes Compose's experimental `TooltipPlacement`.
@Composable
private fun NodeRow(
    row: ModelRows.Row, nameColumn: Dp, value: String?,
    pendingKey: String?, error: String?,
    errorTooltip: String?, expanded: Boolean, selected: Boolean, flashing: Boolean, parent: Node?, inactive: Boolean,
    schemaOnly: Boolean,
    readOnlyNote: String, focusKeyOf: String?, rowsReadOnly: Boolean,
    onToggle: () -> Unit, onSelect: () -> Unit,
    onFocusWithin: () -> Unit,
    rowFocus: FocusRequester,
    onRowFocused: (Boolean) -> Unit,
    onNavigateFromControl: (ModelRows.Key) -> Unit,
    onFocusedRowDisposed: () -> Unit,
    onEdit: OnEdit, roots: List<RootChoice>, rootPresets: List<PresetChoice>, onSwitchRoot: (RootChoice) -> Unit,
    find: FindHighlight? = null,
) {
    // The text fields of the row highlight the query themselves (`CommitField`). A field with an open
    // suggestion list keeps Up and Down. Otherwise the row moves the selection on them.
    val arrows = remember { ArrowKeys() }
    CompositionLocalProvider(LocalFindHighlight provides find, LocalArrowKeys provides arrows) {
    val node = row.node
    SideEffect { VisualTiming.rowComposed() }
    // The row of a new item being entered has its own key and value fields, and no actions.
    val newItemRow = LocalNewItems.current?.current?.rowId == node.id
    val colors = JewelTheme.globalColors.text
    // A row that is `inactive` is read-only, as every row is when the tree is out of date.
    val readOnly = rowsReadOnly || inactive
    val muted = node.state == NodeState.NOT_SET || node.state == NodeState.AVAILABLE || node.state == NodeState.REMOVED || readOnly
    // The gesture detector outlives a recomposition; it calls the latest handlers.
    val select by rememberUpdatedState(onSelect)
    val toggle by rememberUpdatedState(onToggle)
    val focusWithin by rememberUpdatedState(onFocusWithin)
    val rowFocused by rememberUpdatedState(onRowFocused)
    val navigateFromControl by rememberUpdatedState(onNavigateFromControl)
    var selfFocused by remember { mutableStateOf(false) }
    val focusedRowDisposed by rememberUpdatedState(onFocusedRowDisposed)
    DisposableEffect(Unit) { onDispose { if (selfFocused) focusedRowDisposed() } }
    var rowTop by remember { mutableFloatStateOf(0f) }
    var arrowBottom by remember { mutableFloatStateOf(0f) }
    // `nameStart` is where the row's name line starts, at its arrow. `textStart` is where what follows the
    // arrow starts, such as a title, a key field and the docs under them.
    val nameStart = (ROW_START + row.depth * INDENT + row.arrowShift).dp
    val textStart = nameStart + (ARROW_WIDTH + NAME_GAP).dp
    // A row whose key is a field, a map entry's or a preset's, in an editable tree.
    val keyField = parent != null && !readOnly && NodeEdits.keyEditable(node, parent)
    val presetKeyField = keyField && node.kind == NodeKind.RULE
    // The key field of a preset is taller than a line of title text, and fills the key line to its
    // bottom. A title is centered in that line, with room below. The summary under the field then starts
    // half that difference lower. The gap from the field to the summary is then the gap from the title to the
    // summary in a regular row.
    var keyFieldHeight by remember { mutableIntStateOf(0) }
    val lineMeasurer = rememberTextMeasurer()
    val textStyle = JewelTheme.defaultTextStyle
    // The height is measured only for a row with a key field, which most rows do not have.
    val titleLineHeight = remember(textStyle) { lazy { lineMeasurer.measure("X", textStyle).size.height } }
    val guideGap = with(LocalDensity.current) { 2.dp.toPx() }
    Column(
        Modifier.fillMaxWidth()
            // The selection changes with no animation, as in a platform tree. Only the highlight of a
            // change fades.
            .then(if (selected) Modifier.background(JewelTheme.globalColors.outlines.focused.copy(alpha = 0.18f)) else Modifier)
            // A new item that is not written yet has a neutral tint over the selection. The row is selected
            // while its field has the focus.
            .then(if (newItemRow) Modifier.background(pendingTint()) else Modifier)
            .background(animateColorAsState(
                if (flashing) JewelTheme.globalColors.outlines.warning.copy(alpha = 0.22f) else Color.Transparent,
                animationSpec = tween(if (flashing) 120 else 600),
            ).value)
            // The top of the row in the window. The guide of an open row starts at the bottom of its arrow,
            // measured from here.
            .onGloballyPositioned { rowTop = it.positionInWindow().y }
            .indentGuides(row, guideColor(), arrowBottom.takeIf { row.expandable && expanded && it > 0f }?.let { it - rowTop + guideGap })
            // The row is selected on press, so that a wait for a second click does not delay a click.
            // A double-click opens or closes an expandable row. The row asks for the focus again after
            // the toggle, since the rows change under it. The row must hold the focus for the keys to work.
            .pointerInput(row.expandable) { detectTapGestures(onPress = { select() }, onDoubleTap = { if (row.expandable) { toggle(); select() } }) }
            .onFocusChanged { if (it.hasFocus) focusWithin() }
            // The row's own focus stop comes before its controls in the tab order.
            .focusRequester(rowFocus)
            .onFocusChanged { selfFocused = it.isFocused; rowFocused(it.isFocused); VisualTiming.mark("focus: row ${node.id} isFocused=${it.isFocused} hasFocus=${it.hasFocus}") }
            .focusable()
            // Up and Down in a control of the row select another row and do not move the caret, since
            // a field has one line.
            .onPreviewKeyEvent { event ->
                val plain = !event.isShiftPressed && !event.isCtrlPressed && !event.isMetaPressed && !event.isAltPressed
                val key = when (event.key) {
                    Key.DirectionUp -> ModelRows.Key.UP
                    Key.DirectionDown -> ModelRows.Key.DOWN
                    else -> null
                }
                if (key != null && plain && !selfFocused && !arrows.held && event.type == KeyEventType.KeyDown) { navigateFromControl(key); true } else false
            }
            // Escape in a control, when the control does not take it, moves the focus back to the row, as
            // Up and Down do. The cancel of a draft and the close of a suggestion list take Escape first.
            .onKeyEvent { event ->
                if (!selfFocused && event.type == KeyEventType.KeyDown && event.key == Key.Escape) { rowFocus.requestFocus(); true } else false
            }
            .padding(end = 8.dp, top = 2.dp, bottom = 2.dp),
    ) {
        // The open and close arrow is on the row's first line, the key line, or the title line of a preset that
        // has one. The other line keeps an empty box, so that what follows the arrow lines up on both lines.
        val presetTitle = ModelRows.presetTitle(node)
        val arrow: @Composable (Boolean) -> Unit = { here ->
            Box(
                // The arrow is not a focus stop, since it shows no focus. The row is a focus stop, and
                // Left and Right open and close it.
                Modifier.width(ARROW_WIDTH.dp).focusProperties { canFocus = false }.clickable(enabled = here && row.expandable, onClick = onToggle)
                    .then(if (here) Modifier.onGloballyPositioned { arrowBottom = it.positionInWindow().y + it.size.height } else Modifier),
                contentAlignment = Alignment.Center,
            ) {
                if (here && row.expandable) Text(if (expanded) "▾" else "▸", color = colors.info)
            }
        }
        // The title of a preset, the `# heading` of its docs, on a line of its own above its key field. It looks
        // like the arrow and the title of a record row in the name column, with their padding, spacing, text
        // style and color. The key field below starts under the title. The title is read-only, as plain text with
        // no field and no focus stop.
        //
        // TODO: Make the title of a preset editable.
        presetTitle?.let { title ->
            Row(Modifier.heightIn(min = LINE_HEIGHT).padding(start = nameStart, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(NAME_GAP.dp)) {
                arrow(true)
                RowTitle(node, title, find?.match?.presetTitle, code = false, muted = muted, find = find)
            }
        }
        Row(Modifier.fillMaxWidth().heightIn(min = LINE_HEIGHT), verticalAlignment = Alignment.CenterVertically) {
            // A scalar list element has no name. Its bullet and then its editor follow the indent
            // directly, leaving no gap up to the value column.
            Row(
                (if (row.markerBesideValue) Modifier else Modifier.width(nameColumn))
                    .padding(start = nameStart, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(NAME_GAP.dp),
            ) {
                arrow(presetTitle == null)
                if (row.markerBesideValue) {
                    // A scalar list element's marker sits at its indent, where a map entry's key starts.
                    MarkerSlot { Tooltip(tooltip = { NodeTooltip(node) }) { Text(ModelRows.LIST_MARKER, color = colors.info) } }
                } else {
                    // When the column is capped, the code name is cut before the name is. The name is
                    // measured first, with no weight, and the code name gets the width that is left.
                    // A map entry has the bullet of the list items before its key.
                    if (ModelRows.listMarker(node)) MarkerSlot { Text(ModelRows.LIST_MARKER, color = colors.info) }
                    if (newItemRow && parent != null) {
                        NewItemKey(parent, onEdit)
                    } else if (keyField) {
                        Box(if (presetKeyField) Modifier.onSizeChanged { keyFieldHeight = it.height } else Modifier) {
                            EntryKeyField(node, parent!!, enabled = true, onEdit = onEdit, autofocus = node.id == focusKeyOf, pendingKey = pendingKey)
                        }
                    } else if (NodeEdits.pickerSwitchable(node) && !readOnly && !inactive) {
                        // The branch picker stands where the record's name would be, and names the branch itself.
                        Tooltip(tooltip = { NodeTooltip(node) }) {
                            NameBranchPicker(node, enabled = true, onEdit = onEdit, width = nameColumn - textStart - 8.dp)
                        }
                    } else if (ModelRows.pickerInName(node)) {
                        // Read-only, the name of the branch is text where the picker would be, with no
                        // disabled picker.
                        Tooltip(tooltip = { NodeTooltip(node) }) {
                            Text(NodeEdits.currentBranchName(node) ?: ModelRows.title(node), maxLines = 1, overflow = TextOverflow.Ellipsis, color = if (muted) colors.info else colors.normal)
                        }
                    } else Box {
                        RowTitle(node, ModelRows.title(node), find?.match?.title, code = ModelRows.titleIsCode(node), muted = muted, find = find)
                    }
                    // The code name beside a display name that does not show it, when code names are on, or
                    // while a search matches the code name. It is cut before the kind icon is.
                    val codeName = ModelRows.codeName(node)
                    val matched = find != null && find.match.name.isNotEmpty()
                    // The code name does not show beside an editable key, of a preset or of an entry, since the field
                    // shows that code.
                    if (codeName != null && !keyField && (LocalShowCodeNames.current || matched)) {
                        CodeName(highlighted(codeName, find?.match?.name.orEmpty(), find?.style ?: SpanStyle()), Modifier.weight(1f, fill = false))
                    }
                    ModelRows.kindIcon(node)?.let { icon ->
                        val label = icon.replaceFirstChar(Char::uppercase)
                        Tooltip(tooltip = { Text(label) }) { VisualIcon(icon, label) }
                    }
                    // The `:` of a map entry, centered in the gap between its key and its value. The box
                    // spans from the key, after the 6dp spacing of the row, to the 8dp end padding of the
                    // column. Its center is then 1dp left of the center of the gap, and the offset adds it.
                    if (node.kind == NodeKind.ENTRY && node.state != NodeState.REMOVED) {
                        Box(Modifier.weight(1f).offset(x = 1.dp), contentAlignment = Alignment.Center) { Text(":", color = colors.info) }
                    }
                }
            }
            // The measured width of the value column. Its controls shrink to leave room for the row's action
            // buttons, also on a row that is not selected, so that nothing moves on selection.
            var valueColumn by remember { mutableStateOf<Dp?>(null) }
            val density = LocalDensity.current
            // A row that can move keeps room for both move buttons, though the first and the last item show
            // only one. Its siblings' controls then line up.
            val edits = if (readOnly) 0 else NodeEdits.actions(node, parent).let { actions ->
                actions.count { it.op !in MOVE_OPS } + if (actions.any { it.op in MOVE_OPS }) 2 else 0
            }
            val space = valueColumn?.let { it - if (edits == 0) 0.dp else ACTIONS_GAP + ACTION_BUTTON * edits }
            Row(Modifier.weight(1f).onSizeChanged { valueColumn = with(density) { it.width.toDp() } },
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(ACTIONS_GAP)) {
                CompositionLocalProvider(LocalRowSpace provides space) {
                val toggle = NodeEdits.extensionToggle(node)
                // A checkbox or a dropdown highlights no part of itself, and the row marks the whole control.
                val marked = find != null && find.match.value.isNotEmpty() && find.match.shown?.shape == FindModel.Shape.CONTROL
                Box(if (marked) Modifier.background(find.style.background, RoundedCornerShape(4.dp)).padding(2.dp) else Modifier) {
                when {
                    // The row of a new item first. Its placeholder node has the kind of what it will be (a
                    // preset is a rule). The branches below would read it as that, with nothing to show.
                    newItemRow -> parent?.let { NewItemValue(it, onEdit) }
                    // A rule names what its head resolves to, or its problem.
                    node.kind == NodeKind.RULE -> ModelRows.ruleProblem(node)?.let { Text(it, color = colors.error, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                        ?: ModelRows.ruleTarget(node)?.let { Text(it, color = colors.info, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    inactive -> Tooltip(tooltip = { Text(readOnlyNote) }) { ValueText(node, value, schemaOnly) }
                    readOnly -> ValueText(node, value)
                    node.kind == NodeKind.ROOT && (roots.size > 1 || rootPresets.isNotEmpty() || node.presetApplied != null) ->
                        RootSwitcher(node, roots, rootPresets, enabled = true, onSwitchRoot = onSwitchRoot, onEdit = onEdit)
                    toggle != null -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        ExtensionToggle(node, toggle, enabled = true, onEdit = onEdit)
                        if (NodeEdits.presetPickable(node)) PresetPicker(node, enabled = true, onEdit = onEdit)
                    }
                    NodeEdits.editable(node) -> InlineValueControl(node, value, enabled = true, onEdit = onEdit)
                    NodeEdits.branchSwitchable(node) -> UnionControl(node, value, enabled = true, onEdit = onEdit)
                    NodeEdits.presetPickable(node) -> PresetPicker(node, enabled = true, onEdit = onEdit)
                    else -> ValueText(node, value)
                }
                }
                if (selected && !readOnly && !newItemRow) NodeActionButtons(node, parent, enabled = true, onEdit = onEdit)
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                // An error on this row, its own, one inside a collapsed container, or the refusal of an
                // edit. The platform's error icon is beside the source, with the messages on hover. The
                // red line under the row stays.
                errorTooltip?.let { text ->
                    Tooltip(tooltip = { WarningTooltip(text) }) { Icon(AllIconsKeys.General.Error, contentDescription = "Error") }
                }
                // A warning that the toolchain reports on this row, as a triangle beside the source with the
                // message on hover.
                ModelRows.warningText(node)?.let { text ->
                    Tooltip(tooltip = { WarningTooltip(text) }) { Icon(AllIconsKeys.General.Warning, contentDescription = "Warning") }
                }
                // The source shows as its icon with its label, as only its label, or not at all.
                ModelRows.sourceText(node)?.let { label ->
                    val icon = ModelRows.sourceIcon(node)
                    // In a compact tree, a source with an icon shows only the icon, and its label is the tooltip.
                    if (LocalCompact.current && icon != null) Tooltip(tooltip = { Text(label) }) { VisualIcon(icon, label) }
                    else {
                        icon?.let { VisualIcon(it, label) }
                        Text(label, color = colors.info, maxLines = 1)
                    }
                }
            }
        }
        // The first paragraph of the docs, under the name, unless the toolbar hides the docs. When the docs
        // have more, a click shows them in full in place, and another click folds them. Hovering shows
        // them too.
        val summary = node.summary
        if (summary != null && !row.markerBesideValue && VisualSettings.showDocs) {
            val docs = node.docs
            val more = docs != null && DocsMarkdown.hasMore(docs, summary)
            var open by remember(node.id) { mutableStateOf(false) }
            val below = if (presetKeyField) with(LocalDensity.current) { ((keyFieldHeight - titleLineHeight.value).coerceAtLeast(0) / 2).toDp() } else 0.dp
            val style = Modifier.padding(start = textStart, top = below, bottom = 2.dp)
            val small = JewelTheme.defaultTextStyle.fontSize * SMALL_TEXT_SCALE
            // A find match that is only past the summary opens the docs in full, so that the match is
            // visible. The matches are highlighted in the text that the row shows.
            val query = find?.query.takeIf { find?.match?.docs?.isNotEmpty() == true }
            val hidden = query != null && FindModel.occurrences(summary, query).isEmpty()
            val mark = { text: String -> highlighted(text, query?.let { FindModel.occurrences(text, it) }.orEmpty(), find?.style ?: SpanStyle()) }
            // The docs render as Markdown, except while the find query matches them (`DocsMarkdown.rendered`).
            val markdown = DocsMarkdown.rendered(query)
            if ((open || hidden) && docs != null) {
                if (markdown) {
                    // A click on a link opens it, for web links only. That click does not also fold the
                    // docs, whether or not the link passes the click on.
                    val linkClickedAt = remember(node.id) { longArrayOf(0L) }
                    DocsBlock(
                        docs,
                        color = colors.info,
                        fontSize = small,
                        modifier = style.clickable { if (!DocsMarkdown.justClicked(linkClickedAt[0], System.nanoTime())) open = false },
                        onUrlClick = { linkClickedAt[0] = System.nanoTime(); DocsMarkdown.open(it) },
                    )
                } else {
                    Text(mark(docs), color = colors.info, fontSize = small, modifier = style.clickable { open = false })
                }
            } else {
                val shown = if (more) "$summary …" else summary
                // A summary cut short at its last line opens in full too, whatever the docs say past it.
                var overflowed by remember(node.id) { mutableStateOf(false) }
                val expandable = DocsMarkdown.expandable(more, overflowed)
                val modifier = if (expandable) style.clickable { open = true } else style
                val laidOut = { layout: TextLayoutResult -> overflowed = layout.hasVisualOverflow }
                val plain = @Composable {
                    Text(mark(shown), color = colors.info, fontSize = small, maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = modifier, onTextLayout = laidOut)
                }
                Tooltip(tooltip = { NodeTooltip(node) }) {
                    // A link in the summary opens the docs in full, where it can be clicked.
                    if (markdown) DocsSummary(shown, modifier, colors.info, small, maxLines = 3, onUrlClick = { if (expandable) open = true }, onTextLayout = laidOut, fallback = plain)
                    else plain()
                }
            }
        }
        val message = error
        if (message != null) Text(message, color = colors.error, modifier = Modifier.padding(start = nameColumn, bottom = 2.dp))
    }
    }
}

/**
 * The tint of the row of a new item that is not written yet. It is a neutral gray, lighter in a dark theme and
 * darker in a light theme. It shows over the selection, and does not color the controls of the row.
 */
@Composable
private fun pendingTint(): Color =
    if (JewelTheme.isDark) Color.White.copy(alpha = 0.07f) else Color.Black.copy(alpha = 0.06f)

/**
 * The width of a list's marker column, which is an icon button's. The bullets and the "+" at the end of a list share
 * one centerline.
 */
private val MARKER_SLOT = 24.dp

@Composable
internal fun MarkerSlot(content: @Composable () -> Unit) {
    Box(Modifier.width(MARKER_SLOT), contentAlignment = Alignment.Center) { content() }
}

/**
 * A row's title, [text], with its find matches [ranges] highlighted, and its tooltip ([NodeTooltip]). It is in the
 * code font where it is [code], a name with no display name or a preset's key. It is in the "modified" color where
 * this file writes the node, and quieter where it is [muted].
 */
@OptIn(ExperimentalFoundationApi::class) // Jewel's `Tooltip` takes Compose's experimental `TooltipPlacement`.
@Composable
private fun RowTitle(node: Node, text: String, ranges: List<IntRange>?, code: Boolean, muted: Boolean, find: FindHighlight?) {
    val colors = JewelTheme.globalColors.text
    Tooltip(tooltip = { NodeTooltip(node) }) {
        Text(highlighted(text, ranges.orEmpty(), find?.style ?: SpanStyle()),
            fontFamily = if (code) codeFont() else null,
            maxLines = 1, overflow = TextOverflow.Ellipsis, color = when {
                ModelRows.writtenHere(node) -> modifiedColor()
                muted -> colors.info
                else -> colors.normal
            })
    }
}

/** The platform's "modified" color (changed settings, modified files), for names this file writes. */
@Composable
private fun modifiedColor(): Color {
    val fallback = JewelTheme.globalColors.text.normal
    return FileStatus.MODIFIED.color?.toComposeColor() ?: fallback
}

/**
 * One of the tab's own icons, in `editors/intellij/plugin/src/main/resources/icons/xdl/visual`, each with a `_dark`
 * variant for dark themes.
 */
@Composable
internal fun VisualIcon(name: String, description: String) {
    Icon(PathIconKey("icons/xdl/visual/$name.svg", VisualIcons::class.java), contentDescription = description)
}

/** The class that [VisualIcon] loads the icon resources through. */
private object VisualIcons

/**
 * A value as text. A row that only shows a schema, of an extension not yet active or of a record not
 * yet written, is [schemaOnly]. In such a row, a missing property is one that adding the record, or
 * activating the extension, requires. It reads "required", in the info color with the not-set icon,
 * since nothing there is wrong yet.
 */
@Composable
private fun ValueText(node: Node, value: String?, schemaOnly: Boolean = false) {
    val colors = JewelTheme.globalColors.text
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        ModelRows.stateIcon(node, schemaOnly)?.let { VisualIcon(it, valueText(node, value, schemaOnly)) }

        // A read-only union value still names its branch, as the dropdown does where the value is
        // editable. It does not when its picker is in the name column, which names the branch
        // (`NodeEdits.readOnlyBranchName`).
        NodeEdits.readOnlyBranchName(node)?.let { Text(it, color = colors.info, maxLines = 1) }
        val shown = valueText(node, value, schemaOnly)
        val find = LocalFindHighlight.current
        // The text is highlighted only where the find model matched against the same text, so that the ranges line up.
        val ranges = find?.match?.takeIf { it.shown?.shape == FindModel.Shape.TEXT && it.shown.text == shown }?.value.orEmpty()
        Text(highlighted(shown, ranges, find?.style ?: SpanStyle()), maxLines = 1, overflow = TextOverflow.Ellipsis, color = when {
            ModelRows.required(node, schemaOnly) -> colors.info
            else -> when (node.state) {
            NodeState.MISSING, NodeState.INVALID, NodeState.CONFLICT -> colors.error
            NodeState.SET_HERE, NodeState.ACTIVE -> colors.normal
            else -> colors.info
            }
        })
    }
}

/**
 * What a read-only value cell says: [node]'s condition where its state is one, else [value] as
 * [NodeEdits.displayText] shows it, else a container's [ModelRows.containerSummary]. With [schemaOnly] true, a
 * missing property reads "required". It is the plugin's copy of [xdl.editor.presentation.ModelRows.valueText]
 * (`docs/specs/visual-editor-ux.md` §9).
 */
private fun valueText(node: Node, value: String?, schemaOnly: Boolean = false): String = when (node.state) {
    NodeState.NOT_SET -> "not set"
    NodeState.MISSING -> if (schemaOnly) "required" else "missing"
    NodeState.AVAILABLE -> "available"
    NodeState.CONFLICT -> "conflict"
    else -> NodeEdits.displayText(node, value) ?: ModelRows.containerSummary(node) ?: if (node.state == NodeState.ACTIVE && node.id.isNotEmpty()) "active" else ""
}

/**
 * What hovering a name shows:
 *
 * - the title;
 * - the raw name or path, and the type;
 * - the head of a rule;
 * - the docs in full, where the row shows their summary;
 * - where the value comes from, with its document.
 *
 * It gives no restriction note, where [xdl.editor.presentation.ModelRows.tooltip] gives one. A restricted row shows
 * that note as the tooltip of its value.
 */
@Composable
private fun NodeTooltip(node: Node) {
    val colors = JewelTheme.globalColors.text
    Column(Modifier.widthIn(max = MAX_TOOLTIP_WIDTH), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        // The row's title comes first, whole, since the row may have cut it short.
        (ModelRows.presetTitle(node) ?: ModelRows.title(node)).takeIf { it != ModelRows.LIST_MARKER }?.let { Text(it, fontWeight = FontWeight.Bold) }
        Text(ModelRows.declaration(node), color = colors.info)
        ModelRows.ruleHeadDetail(node)?.let { Text(it, color = colors.info) }
        // Links do not open from a tooltip, which closes as the pointer leaves for them.
        node.docs?.let { DocsBlock(it) }
        ModelRows.sourceDetail(node.source)?.let { label ->
            Text("Value from: $label" + (node.source?.at?.let { " (${it.document.substringAfterLast('/')})" } ?: ""), color = colors.info)
        }
    }
}

/** A row's warnings, or its errors. */
@Composable
private fun WarningTooltip(text: String) {
    Column(Modifier.widthIn(max = MAX_TOOLTIP_WIDTH)) { Text(text) }
}
// endregion
