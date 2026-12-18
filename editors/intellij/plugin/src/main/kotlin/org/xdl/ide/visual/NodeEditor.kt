package org.xdl.ide.visual

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.OutputTransformation
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import com.intellij.openapi.ui.popup.JBPopup
import java.awt.Rectangle
import org.jetbrains.jewel.foundation.LocalComponent
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.Orientation
import org.jetbrains.jewel.ui.component.Checkbox
import org.jetbrains.jewel.ui.component.Divider
import org.jetbrains.jewel.ui.component.Icon
import org.jetbrains.jewel.ui.component.IconButton
import org.jetbrains.jewel.ui.component.Link
import org.jetbrains.jewel.ui.component.MenuScope
import org.jetbrains.jewel.ui.component.OutlinedButton
import org.jetbrains.jewel.ui.component.PopupMenu
import org.jetbrains.jewel.ui.component.Slider
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.TextField
import org.jetbrains.jewel.ui.component.Tooltip
import org.jetbrains.jewel.ui.icon.IconKey
import org.jetbrains.jewel.ui.icons.AllIconsKeys
import org.xdl.ide.classref.ClassCandidate
import xdl.editor.model.BranchShape
import xdl.editor.model.Control
import xdl.editor.model.HeadChoice
import xdl.editor.model.HeadKind
import xdl.editor.model.Node
import xdl.editor.model.NodeKind
import xdl.editor.model.NodeState
import xdl.editor.model.PresetChoice
import xdl.editor.model.RootChoice
import xdl.editor.presentation.FieldPhase
import xdl.editor.presentation.FieldState

/**
 * The handler that sends one operation on a node to the server. The server plans the operation, and the editor
 * applies the plan as a text edit.
 */
internal typealias OnEdit = (EditPlanClient.Op) -> Unit

/** A row's find match while the user searches: the query that its text fields highlight, and in which look. */
internal class FindHighlight(val query: String, val match: FindModel.Match, val style: SpanStyle)

/** The row's [FindHighlight], for the text fields inside it. */
internal val LocalFindHighlight = compositionLocalOf<FindHighlight?> { null }

/**
 * Whether the Visual side is narrow, as side by side on a small screen. The controls then take the width that the row
 * leaves them, and a source with an icon shows only the icon.
 */
internal val LocalCompact = compositionLocalOf { false }

/** The node whose value field takes the focus, such as an element just added, for the user to type its value. */
internal val LocalFocusValueOf = compositionLocalOf<String?> { null }

/**
 * The callback that reports that the field or the row a focus request named took the focus, which ends the
 * request ([VisualState.focusTaken]).
 */
internal val LocalFocusTaken = staticCompositionLocalOf<(String) -> Unit> { {} }

/** The callback that reports that the user focused a row or one of its controls ([VisualState.focusMovedTo]). */
internal val LocalFocusMoved = staticCompositionLocalOf<(String) -> Unit> { {} }

/**
 * The callback for a node whose refusal, shown at its row, no longer applies. Either its field dropped the
 * refused text and shows the file's value again, or it committed new text in its place.
 */
internal val LocalRefusalCleared = staticCompositionLocalOf<(String) -> Unit> { {} }

/** Whether code names show beside display names, in the rows and the pickers, as the toolbar's toggle sets it. */
internal val LocalShowCodeNames = compositionLocalOf { false }

/** The root preset the document applies at the top, for the notes that say how to undo what its bundle does. */
internal val LocalRootPreset = compositionLocalOf<String?> { null }

/** A code name beside a display name: as code, in the editor's font, and quieter than the name. */
@Composable
internal fun CodeName(text: AnnotatedString, modifier: Modifier = Modifier) {
    Text(text, color = JewelTheme.globalColors.text.info, fontFamily = codeFont(), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = modifier)
}

@Composable
internal fun codeFont(): FontFamily = JewelTheme.editorTextStyle.fontFamily ?: FontFamily.Monospace

// region Widths
/** Control widths, wide and compact. */
private class Widths(
    val field: Dp,
    val number: Dp,
    /** The width of each of two controls side by side in the value column: a union's branch picker and its value. */
    val pair: Dp,
    /** The width of a map entry's key field in the name column, in proportion to the value field beside it. */
    val key: Dp,
)

/** The gap between a union's branch picker and its value field. */
private val PAIR_GAP = 10.dp

/** The gap between a number field and its slider. */
private val SLIDER_GAP = 10.dp

// Every value control has the width of a text field in total (`Widths.field`): a dropdown, a number
// field, and a number field with its slider. `Widths.number` is the share of the field beside a slider.
private val WIDE = Widths(field = 220.dp, number = 80.dp, pair = 220.dp, key = 160.dp)
private val COMPACT = Widths(field = 140.dp, number = 64.dp, pair = 90.dp, key = 130.dp)

private val widths: Widths
    @Composable get() = layoutWidths.fitting(LocalRowSpace.current)

/**
 * These widths, cut to fit [space], the room that a row's value column has beside its buttons. The field
 * is cut to [space], each half of a pair to half of it, and a number beside its slider to half the field.
 */
private fun Widths.fitting(space: Dp?): Widths {
    if (space == null) return this
    val f = field.coerceAtMost(space).coerceAtLeast(MIN_FIELD)
    // A pair holds two halves and the gap between them, and this function can cut it where a single field fits.
    val p = pair.coerceAtMost((space - PAIR_GAP) / 2).coerceAtLeast(MIN_FIELD / 2)
    val n = if (f < field) number.coerceAtMost(f / 2) else number
    return Widths(f, n, p, key)
}

/**
 * The narrowest width of a control, however little room a row has. The tree is at least [MIN_VISUAL_WIDTH]
 * wide, which leaves a row this room.
 */
private val MIN_FIELD = 80.dp

/** The room a row's value column has for its control beside the row's action buttons; null until measured. */
internal val LocalRowSpace = compositionLocalOf<Dp?> { null }

private val layoutWidths: Widths
    @Composable get() = when {
        !LocalCompact.current -> WIDE
        // In a compact tree, the fields take all the width the row leaves them, and at least the compact
        // width. The source column shows no labels there, so the row has room that the fields of the full
        // layout could not use. A number field beside a slider grows only to its width in the full layout,
        // and the slider takes the rest. A union's picker and value share the width equally, up to their
        // widths in the full layout. A map's key keeps its proportion to the value from the full layout, so
        // that both shrink with the row.
        else -> LocalFieldWidth.current?.let { w ->
            val field = w.coerceAtLeast(COMPACT.field)
            val grown = COMPACT.number + (WIDE.number - COMPACT.number) * ((field - COMPACT.field) / (WIDE.field - COMPACT.field))
            val pair = ((field - PAIR_GAP) / 2).coerceIn(COMPACT.pair, WIDE.pair)
            val key = (field * (WIDE.key / WIDE.field)).coerceIn(COMPACT.key, WIDE.key)
            Widths(field, grown.coerceAtMost(WIDE.number), pair, key)
        } ?: COMPACT
    }

/**
 * In the compact layout, the width that the rows leave a value control. It is the tree's width less the name column
 * and what the row keeps for its actions and its source icon. Null outside the compact layout.
 */
internal val LocalFieldWidth = compositionLocalOf<Dp?> { null }
// endregion

// region Value controls
/**
 * What an empty field of [node] says faintly, why it has no value ("not set", "missing"). The field then does not
 * read as an empty value. Null when there is a value, even an empty string.
 */
private fun emptyHint(node: Node, value: String?): String? = when {
    value != null -> null
    node.state == NodeState.MISSING -> "missing"
    else -> "not set"
}

/**
 * The control in a row's value column for a scalar that the user can edit. [value] is the value to show, the node's
 * value or the value just sent and not yet in a model. The control then does not show the old value again while the
 * server plans and evaluates.
 */
@Composable
internal fun InlineValueControl(node: Node, value: String?, enabled: Boolean, onEdit: OnEdit) {
    val unset = value == null || node.state == NodeState.NOT_SET || node.state == NodeState.MISSING
    ScalarControl(node.type.control, value, node.id, enabled, autofocus = node.id == LocalFocusValueOf.current, unset = unset, placeholder = emptyHint(node, value)) { literal, _ ->
        if (literal != value) onEdit(EditPlanClient.Op("set", node.id, literal))
        true
    }
}

/**
 * The control of a scalar, at every position where a scalar is entered (`docs/specs/visual-editor-ux.md` §5). Such a
 * position is the value of a property, an element or an entry, a map entry's key, or a part of a new item.
 * Each `Control` gets the same control at each position. That control is a checkbox for a Bool, a set's dropdown, a
 * number field with its range or slider, or a text field, with suggestions for a `ClassRef`.
 *
 * [value] is the literal as the file has it, or null. [set] gets the literal that the input makes and the
 * text as typed, and returns whether anything took it. [id] names the node for the focus and the refusals,
 * and [draftKey] names its draft ([CommitField]). With [unset], a Bool reads "not set".
 */
@Composable
internal fun ScalarControl(
    control: Control, value: String?, id: String, enabled: Boolean,
    width: Dp = widths.field, autofocus: Boolean = false, unset: Boolean = value == null,
    taken: Set<String> = emptySet(), placeholder: String? = null,
    draft: Boolean = false, eager: Boolean = false, onCancel: (() -> Unit)? = null,
    draftKey: String = id, selectAll: Boolean = true,
    set: (literal: String, text: String) -> Boolean,
) {
    when (control) {
        is Control.Bool -> BoolControl(value, unset, enabled) { set(it, it) }
        is Control.Choice -> ChoiceControl(control, value, enabled, taken = taken, width = width, autofocus = autofocus) { set(it, it) }
        is Control.Number -> NumberControl(control, value, id, enabled, width, autofocus, placeholder, draft, eager, onCancel, draftKey, selectAll, set)
        is Control.Text -> {
            // A `ClassRef` field suggests the classes that may go there, from the IDE's class index.
            val project = LocalProject.current
            val classes = remember(project, control.classRef) { ClassSuggestions.of(project, control) }
            CommitField(NodeEdits.fieldText(control, value), id, enabled, width, autofocus = autofocus, placeholder = placeholder, expandable = !control.symbol,
                suggestions = classes, draft = draft, eager = eager, onCancel = onCancel, input = FieldInput.kindOf(control), draftKey = draftKey, selectAll = selectAll) {
                set(NodeEdits.literal(control, it, value), it)
            }
        }
        else -> {}
    }
}

/**
 * A union value's control: a dropdown of its branches (by display name), which switches the branch, and for a scalar
 * branch the literal itself. The field edits the literal as `.xdl` text, a String or Symbol branch as its text, and
 * the planner validates it.
 */
@Composable
internal fun UnionControl(node: Node, value: String?, enabled: Boolean, onEdit: OnEdit) {
    val union = node.type.control as? Control.Union ?: return
    val scalar = NodeEdits.scalarBranch(node)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(PAIR_GAP)) {
        // With no field, the picker has the width of a value control. Beside the field of a scalar branch,
        // the two share that width. A switch is applied when the branch is picked. The old value is kept
        // where it fits, else the field gets the starting value of the branch, selected, and takes the
        // focus. The picker of a record element is in its name column instead (`ModelRows.pickerInName`).
        if (!ModelRows.pickerInName(node)) BranchPicker(node, union, enabled, onEdit, if (scalar) widths.pair else widths.field) { branch ->
            onEdit(EditPlanClient.Op("switchBranch", node.id, branch = branch.label))
        }
        // The detach button of a record branch's preset, applied in its place, is beside the picker.
        DetachPresetButton(node, enabled, onEdit)
        // A list or map branch reads as a container does, with its count beside the picker and its items below.
        if (NodeEdits.isContainer(node)) ModelRows.containerSummary(node)?.let { Text(it) }
        if (scalar) {
            // The field edits a String or Symbol branch as its text, as a plain string field does, and any other
            // scalar branch as its literal.
            //
            // TODO: Make the field of a branch that refines a primitive take only the characters of a literal of that
            // primitive (`docs/specs/visual-editor-ux.md` §4). Today `FieldInput.kindOf` reads only the branch label,
            // and gives `FREE` to a label that names no primitive, such as `Port` for a refinement of `Int`. The field
            // then takes letters, and the planner refuses a text that is not one value, such as `8a0`, under the row.
            // `FieldInput.kindOf` in `:xdl-editor-presentation` has the same shape.
            val text = NodeEdits.branchTextControl(node)
            CommitField(text?.let { NodeEdits.fieldText(it, value) } ?: value.orEmpty(), node.id, enabled, widths.pair, autofocus = node.id == LocalFocusValueOf.current,
                expandable = text?.symbol == false, input = FieldInput.kindOf(text, if (text == null) node.branch else null)) { input ->
                val literal = text?.let { NodeEdits.literal(it, input, value) } ?: input.trim()
                if (literal != value) { onEdit(EditPlanClient.Op("set", node.id, literal)); true } else false
            }
        }
    }
}
// endregion

// region Action buttons
/** The icon of each action of a row, a platform icon, so that it follows the theme. */
private fun actionIcon(action: NodeEdits.Action): IconKey? = when (action.op) {
    "reset", "removeElement", "removeRule", "removePreset", "removeOp" -> AllIconsKeys.Actions.DeleteTag
    "override", "own", "setHead" -> AllIconsKeys.General.Inline_edit
    "add", "addElement", "addEntry", "addRule", "addPreset" -> AllIconsKeys.General.InlineAdd
    "addOp" -> AllIconsKeys.Actions.AddList
    "restoreElement" -> AllIconsKeys.Actions.Rollback
    "moveElement", "moveRule", "moveOp" -> if (action.label == NodeEdits.MOVE_UP) AllIconsKeys.General.ArrowUp else AllIconsKeys.General.ArrowDown
    else -> null
}

/**
 * The node's actions as icon buttons, each named in its tooltip. Adding to a list of a union first asks for the
 * branch in a menu, and adding to a map first asks for the key.
 */
@OptIn(ExperimentalFoundationApi::class) // Jewel's `Tooltip` takes Compose's experimental `TooltipPlacement`.
@Composable
internal fun NodeActionButtons(node: Node, parent: Node?, enabled: Boolean, onEdit: OnEdit) {
    val actions = NodeEdits.actions(node, parent)
    if (actions.isEmpty()) return
    var branchMenu by remember(node.id) { mutableStateOf(false) }
    var pendingIndex by remember(node.id) { mutableStateOf<Int?>(null) }
    // The head picker for a rule's new head or for a new rule or preset of a slot, or the op menu of `addOp`.
    var headMenu by remember(node.id) { mutableStateOf<String?>(null) }
    val items = LocalNewItems.current
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        actions.forEach { action ->
            // Adding from an item adds to its container.
            val container = if (node.kind == NodeKind.ELEMENT || node.kind == NodeKind.ENTRY) parent ?: node else node
            val elementUnion = ((NodeEdits.containerControl(container) as? Control.ListOf)?.element as? Control.Union)
            val run: () -> Unit = when {
                action.op == "setHead" || action.op == "addRule" || action.op == "addPreset" || action.op == "addOp" -> { { headMenu = action.op } }
                action.op == "addElement" && elementUnion != null -> { { pendingIndex = action.index; branchMenu = true } }
                // A new item asks for what it requires on a row of its own, as "+" does.
                action.op == "addElement" -> { { addElement(container, action.index, null, items, onEdit) } }
                action.op == "addEntry" -> { { items?.start(container, NewItemKind.ENTRY, onEdit) } }
                else -> { { onEdit(EditPlanClient.Op(action.op, node.id, index = action.index)) } }
            }
            Box {
                val icon = actionIcon(action)
                if (icon == null) Link(action.label, onClick = run, enabled = enabled)
                else Tooltip(tooltip = { Text(action.label) }) {
                    val source = rememberMenuButtonSource(menuOpen = headMenu == action.op || (branchMenu && action.op == "addElement" && elementUnion != null))
                    IconButton(onClick = run, enabled = enabled, interactionSource = source) { Icon(icon, contentDescription = action.label) }
                }
                if (headMenu == "addOp" && action.op == "addOp") {
                    // The ops that the container can still take, as the model lists them
                    // (`docs/specs/visual-editor-edits.md` §8.3b).
                    OpMenu(node.ops, onDismiss = { headMenu = null }) { op ->
                        headMenu = null
                        onEdit(EditPlanClient.Op("addOp", node.id, opName = op))
                    }
                } else if (headMenu == action.op) {
                    // A rule's heads come from its slot; changing a preset's head never offers the preset itself.
                    val slot = if (node.kind == NodeKind.RULE) parent ?: node else node
                    HeadMenu(slot.heads.filter { it.kind != HeadKind.PRESET || it.spelling != node.rule?.preset }, onDismiss = { headMenu = null }) { head ->
                        headMenu = null
                        when (action.op) {
                            "setHead" -> onEdit(EditPlanClient.Op("setHead", node.id, head = head))
                            // The preset's name is typed next, on its new row.
                            "addPreset" -> items?.start(node, NewItemKind.PRESET, onEdit, head = head)
                            else -> onEdit(EditPlanClient.Op("addRule", node.id, head = head))
                        }
                    }
                }
                if (branchMenu && action.op == "addElement" && elementUnion != null) {
                    NewElementBranchMenu(elementUnion, onDismiss = { branchMenu = false }) { branch -> addElement(container, pendingIndex, branch, items, onEdit) }
                }
            }
        }
    }
}
// endregion

// region Toggles and pickers
/**
 * An extension's checkbox. Checking it activates the extension, and unchecking it deactivates an extension that this
 * document activates.
 */
@OptIn(ExperimentalFoundationApi::class) // Jewel's `Tooltip` takes Compose's experimental `TooltipPlacement`.
@Composable
internal fun ExtensionToggle(node: Node, toggle: NodeEdits.Toggle, enabled: Boolean, onEdit: OnEdit) {
    val box = @Composable {
        Checkbox(
            checked = toggle.active,
            onCheckedChange = { toggle.op?.let { op -> onEdit(EditPlanClient.Op(op, node.id)) } },
            enabled = enabled && toggle.op != null,
        )
    }
    if (toggle.op == null) Tooltip(tooltip = { Text(NodeEdits.activationNote(node, LocalRootPreset.current)) }) { box() } else box()
}

/**
 * The control of the root when the document could have another root or a root preset. The control is a pencil
 * button, since switching the root is rare and changes the whole document. It opens the roots as a menu in the form
 * of a rule's head menu (display name, code name, first paragraph of the docs). Picking another root asks to switch,
 * and the editor previews the switch before it applies it.
 */
@Composable
internal fun RootSwitcher(node: Node, roots: List<RootChoice>, presets: List<PresetChoice>, enabled: Boolean, onSwitchRoot: (RootChoice) -> Unit, onEdit: OnEdit) {
    // The control has three states. When a root preset is applied, the picker names it, with the pencil
    // beside it. When none is applied but some are headed by this root, the picker reads "Choose
    // preset…", with the pencil. When this root has no preset, only the pencil shows. The picker is the
    // picker of an extension, given the presets of the current root. A preset headed by another root
    // requires a root switch. The pencil's menu makes that switch in one pick, since it lists every root and
    // then every root preset.
    val forThisRoot = NodeEdits.presetsOfRoot(node, presets)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (forThisRoot.isNotEmpty() || node.presetApplied != null) PresetPicker(node, enabled, onEdit, forThisRoot)
        if (roots.size > 1 || presets.isNotEmpty()) RootSwitchButton(node, roots, presets, enabled, onSwitchRoot, onEdit)
    }
}

/**
 * The pencil that opens the roots as a menu (display name, code name, docs), with every root preset after
 * them. Picking another root asks to switch.
 */
@OptIn(ExperimentalFoundationApi::class) // Jewel's `Tooltip` takes Compose's experimental `TooltipPlacement`.
@Composable
private fun RootSwitchButton(node: Node, roots: List<RootChoice>, presets: List<PresetChoice>, enabled: Boolean, onSwitchRoot: (RootChoice) -> Unit, onEdit: OnEdit) {
    var open by remember(node.name) { mutableStateOf(false) }
    Box {
        Tooltip(tooltip = { Text("Switch root…") }) {
            IconButton(onClick = { open = true }, enabled = enabled, interactionSource = rememberMenuButtonSource(menuOpen = open)) {
                Icon(AllIconsKeys.General.Inline_edit, contentDescription = "Switch root")
            }
        }
        if (open) PopupMenu(onDismissRequest = { open = false; true }, horizontalAlignment = Alignment.Start) {
            roots.forEach { root ->
                val current = root.rootName == node.name && node.presetApplied == null
                selectableItem(selected = current, onClick = {
                    open = false
                    if (!current) onSwitchRoot(root)
                }) { ChoiceItem(root.displayName, root.spelling, null, root.summary) }
            }
            presetItems(node, presets, close = { open = false }, onEdit, divider = roots.isNotEmpty())
        }
    }
}

/**
 * A record value's, an extension's or the root's presets, as a button that names the applied one, or "Choose
 * preset…", and opens their menu. While one is applied, the button that detaches it ([DetachPresetButton]) is
 * beside it. Applying a preset to a value that writes properties it does not declare asks first, as a root switch
 * does.
 */
@Composable
internal fun PresetPicker(node: Node, enabled: Boolean, onEdit: OnEdit, presets: List<PresetChoice> = node.presets) {
    var open by remember(node.id) { mutableStateOf(false) }
    // A bundle's activation shows the preset that makes it, locked. The picker names it and offers nothing.
    val (applied, locked) = NodeEdits.shownPreset(node, presets) ?: (null to false)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box {
            ChooserButton(applied, "Choose preset…", icon = if (applied == null) null else if (locked) "preset_locked" else "preset", width = widths.field,
                enabled = enabled && !(locked && presets.isEmpty()), open = open, docs = NodeEdits.shownPresetDocs(node, presets)) { open = !open }
            if (open) PopupMenu(onDismissRequest = { open = false; true }, horizontalAlignment = Alignment.Start) {
                presetItems(node, presets, close = { open = false }, onEdit, divider = false)
            }
        }
        DetachPresetButton(node, enabled, onEdit)
    }
}

/**
 * The button that detaches the preset applied to [node], and keeps what the preset gives as values written here.
 * Its icon is the preset's bookmark struck through, the usual "off", since the value no longer follows the preset.
 * It is beside every picker that shows an applied preset.
 */
@OptIn(ExperimentalFoundationApi::class) // Jewel's `Tooltip` takes Compose's experimental `TooltipPlacement`.
@Composable
internal fun DetachPresetButton(node: Node, enabled: Boolean, onEdit: OnEdit) {
    if (node.presetApplied == null) return
    Tooltip(tooltip = { Text(NodeEdits.detachNote(node, LocalRootPreset.current)) }) {
        IconButton(onClick = { onEdit(EditPlanClient.Op("clearPreset", node.id)) }, enabled = enabled) {
            VisualIcon("preset_detach", "Detach preset")
        }
    }
}

/**
 * The presets a node can apply, as menu items, under a divider when [divider], the applied one selected. Detaching
 * the applied one is the button beside the picker ([DetachPresetButton]), not a menu item.
 */
private fun MenuScope.presetItems(node: Node, presets: List<PresetChoice>, close: () -> Unit, onEdit: OnEdit, divider: Boolean) {
    if (presets.isEmpty() && node.presetApplied == null) return
    if (divider) passiveItem { Divider(Orientation.Horizontal, Modifier.fillMaxWidth().padding(vertical = 2.dp)) }
    presets.forEach { preset ->
        val current = preset.name == node.presetApplied
        selectableItem(selected = current, onClick = {
            close()
            if (!current) onEdit(EditPlanClient.Op("applyPreset", node.id, preset = preset.name))
        }) { ChoiceItem(preset.displayName, preset.name, "preset", preset.summary, icon = "preset") }
    }
}

/**
 * The button with which every picker opens its menu, a preset's, a branch's or a new item's branch picker. It shows
 * the [chosen] name, else the [placeholder] in the info color, then the chevron. An [icon] stands before the name
 * where the choice has one. [open] keeps the button pressed while its menu shows.
 */
@OptIn(ExperimentalFoundationApi::class) // Jewel's `Tooltip` takes Compose's experimental `TooltipPlacement`.
@Composable
private fun ChooserButton(
    chosen: String?, placeholder: String, icon: String?, width: Dp, enabled: Boolean, open: Boolean, modifier: Modifier = Modifier,
    docs: NodeEdits.ChoiceDocs? = null, onClick: () -> Unit,
) {
    // Hovering a closed picker shows the docs of its current choice. In an open picker, each item shows
    // its docs.
    //
    // Deliberate: the tooltip is turned off and not left out, so that the button is not created again
    // when the menu opens.
    Tooltip(tooltip = { docs?.let { ChoiceTooltip(it) } }, enabled = docs != null && !open) {
        OutlinedButton(onClick = onClick, enabled = enabled, modifier = modifier.width(width), interactionSource = rememberMenuButtonSource(menuOpen = open)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                icon?.let { VisualIcon(it, it) }
                Text(chosen ?: placeholder, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                    color = if (chosen == null) JewelTheme.globalColors.text.info else Color.Unspecified)
                Icon(AllIconsKeys.General.ChevronDown, contentDescription = null)
            }
        }
    }
}

/** A picker's current choice on hover: its display name, its code name when code names are on, its docs as Markdown. */
@Composable
private fun ChoiceTooltip(docs: NodeEdits.ChoiceDocs) {
    Column(Modifier.widthIn(max = MAX_TOOLTIP_WIDTH), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(docs.displayName ?: docs.codeName, fontWeight = FontWeight.Bold, fontFamily = if (docs.displayName == null) codeFont() else null)
            ModelRows.choiceCodeName(docs.displayName, docs.codeName)?.takeIf { LocalShowCodeNames.current }?.let { CodeName(AnnotatedString(it)) }
        }
        DocsBlock(docs.summary)
    }
}

/**
 * One choice in a picker menu: its display name, else its code name, with the code name beside it when code names
 * are on. An optional kind follows, and its docs' first paragraph is under them.
 */
@Composable
private fun ChoiceItem(displayName: String?, codeName: String, kind: String?, summary: String?, icon: String? = null) {
    val info = JewelTheme.globalColors.text.info
    Column(Modifier.padding(vertical = 2.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            // The tree's own icon for the kind (a preset's), so that the menu and the rows read alike.
            icon?.let { VisualIcon(it, kind ?: it) }
            // With no display name the code name is the item's name, in the code font.
            Text(displayName ?: codeName, maxLines = 1, fontFamily = if (displayName == null) codeFont() else null)
            ModelRows.choiceCodeName(displayName, codeName)?.takeIf { LocalShowCodeNames.current }?.let { CodeName(AnnotatedString(it)) }
            kind?.let { Text(it, color = info, maxLines = 1) }
        }
        // Docs in menus follow the toolbar's documentation toggle, as the rows do.
        summary?.takeIf { VisualSettings.showDocs }?.let {
            val small = JewelTheme.defaultTextStyle.fontSize * SMALL_TEXT_SCALE
            // The summary renders as Markdown. A link in it does not open from a menu, whose click picks the item.
            DocsSummary(it, Modifier, info, small, maxLines = 2, onUrlClick = {}) {
                Text(it, color = info, fontSize = small, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
// endregion

// region Bool, choice and number controls
@Composable
private fun BoolControl(value: String?, unset: Boolean, enabled: Boolean, set: (String) -> Unit) {
    val checked = value == "true"
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Checkbox(checked = checked, onCheckedChange = { set(it.toString()) }, enabled = enabled)
        Text(if (unset) "not set" else checked.toString(), color = JewelTheme.globalColors.text.info)
    }
}

/**
 * A closed set of choices, as the branch picker's button and menu. [taken] are the members not to offer, since the
 * sibling keys of a map key take them. The current member is offered all the same. With [autofocus], the control
 * takes the focus when it is composed, as the first picker of a new row does (`docs/specs/visual-editor-ux.md` §6).
 *
 * Deliberate: the control is not a combo box, which always shows a selected item. A missing or unset value would
 * then read as the first choice.
 */
@Composable
private fun ChoiceControl(
    control: Control.Choice, value: String?, enabled: Boolean,
    taken: Set<String> = emptySet(),
    width: Dp = widths.field,
    autofocus: Boolean = false,
    set: (String) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    val current = value?.takeIf { it in control.values }
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(autofocus) { if (autofocus) focusRequester.requestFocus() }
    Box {
        OutlinedButton(onClick = { open = !open }, enabled = enabled, modifier = Modifier.width(width).focusRequester(focusRequester), interactionSource = rememberMenuButtonSource(menuOpen = open)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(current?.let(NodeEdits::choiceText) ?: "Choose…", maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                    color = if (current == null) JewelTheme.globalColors.text.info else Color.Unspecified)
                Icon(AllIconsKeys.General.ChevronDown, contentDescription = null)
            }
        }
        if (open) PopupMenu(onDismissRequest = { open = false; true }, horizontalAlignment = Alignment.Start) {
            control.values.filter { it == current || it !in taken }.forEach { choice ->
                selectableItem(selected = choice == current, onClick = {
                    open = false
                    if (choice != current) set(choice)
                }) { Text(NodeEdits.choiceText(choice)) }
            }
        }
    }
}

@Composable
private fun NumberControl(
    control: Control.Number, value: String?, id: String, enabled: Boolean, width: Dp, autofocus: Boolean, placeholder: String?,
    draft: Boolean, eager: Boolean, onCancel: (() -> Unit)?, draftKey: String, selectAll: Boolean, set: (literal: String, text: String) -> Boolean,
) {
    val min = control.min
    val max = control.max
    // The slider moves freely and commits when it is released. While it is dragged, the field shows the
    // position of the knob. A refresh moves the knob only while it is not dragged.
    var position by remember(draftKey) { mutableFloatStateOf(NodeEdits.sliderPosition(value, min)) }
    var dragging by remember(draftKey) { mutableStateOf(false) }
    // When the value is gone, as after a reset of the property, the knob moves to the start of the range.
    LaunchedEffect(value) { if (!dragging) position = NodeEdits.sliderPosition(value, min) }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        val shown = if (dragging) Math.round(position).toString() else value.orEmpty()
        val hint = NodeEdits.rangeHint(control)
        val slider = control.slider && min != null && max != null
        // Every value control has the width of a text field. A number field with no slider fills it. A
        // field with a slider shares it, and the slider takes the width that the field leaves.
        val field = @Composable {
            // The range is inside the field, at its right end, so that it always shows and a narrow row
            // does not wrap it.
            CommitField(shown, id, enabled, if (slider) widths.number else width, autofocus = autofocus, placeholder = placeholder, trailing = hint,
                draft = draft, eager = eager, onCancel = onCancel, input = FieldInput.kindOf(control), draftKey = draftKey, selectAll = selectAll) {
                set(NodeEdits.literal(control, it), it)
            }
        }
        Row(Modifier.width(width), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(SLIDER_GAP)) {
            field()
            if (slider) {
                val lo = if (control.minInclusive) min!! else min!! + 1
                val hi = if (control.maxInclusive) max!! else max!! - 1
                Slider(
                    value = position,
                    onValueChange = { dragging = true; position = it },
                    modifier = Modifier.weight(1f),
                    enabled = enabled,
                    valueRange = lo.toFloat()..hi.toFloat(),

                    // Deliberate: the slider draws no step marks. Step marks are drawn below the bar, which moves it
                    // off the center line of the field. Over a range of a few dozen steps, they are too dense to read.
                    // The value is still rounded to a whole number on release, and the field shows it while dragging.
                    steps = 0,
                    onValueChangeFinished = { dragging = false; set(Math.round(position).toString(), Math.round(position).toString()) },
                )
            }
        }
    }
}
// endregion

// region Text field
/** The pause after the last keystroke in a field, which commits the field. Enter, and leaving it, commit at once. */
private const val COMMIT_PAUSE_MS = 400L

/** The padding of a text field around its text, on both sides together: the part of its width the text cannot use. */
private val FIELD_TEXT_INSET = 20.dp

/** The focused field of the Visual editor this composition shows, for its Undo and Redo. */
internal val LocalFocusedField = staticCompositionLocalOf<FocusedField?> { null }

/**
 * A text field that commits on Enter, on leaving it or after a typing pause, and only when its text differs from the
 * last commit. A new value from the model replaces the text only while the user is not editing the field. A
 * refresh then never takes away the user's typing. Undo and Redo reach it through [LocalFocusedField] while it has
 * the focus ([FieldUndo] says what they do).
 *
 * - [onLeaveEmpty] runs in place of a commit when the user leaves the field empty.
 * - [placeholder] shows faint while the field is empty. It says why, such as "not set", so that the field does not
 *   read as an empty value.
 * - [trailing] shows faint at the field's right end, inside it, whatever the field holds, such as a number's range
 *   ("1–65535").
 * - [expandable] is whether the field is for a string. Such a field expands into a multi-line editor
 *   ([ExpandedTextPopup]) by its expand button or Shift+Enter, and shows each line break as `⏎`.
 * - [suggestions] are the classes of a `ClassRef` field, as a list under the field while the user types. Up and Down
 *   move through the list, Enter or a click picks a class, and Escape closes the list. A pick puts the qualified
 *   name of the class in the field and commits it. While the list is open, the field keeps Up and Down, and the row
 *   does not get them.
 * - The completion shortcut ([FieldHandle.complete]) opens the list of [suggestions] for the current text, also for
 *   the text of the file and after Escape.
 * - [draft] is whether the field is a part of a new item that is not in the file yet. The pause in typing then
 *   commits nothing, and Enter, a pick or leaving the field with text commits. Escape drops the item ([onCancel]),
 *   and a `ClassRef` field shows its classes when it appears.
 * - [eager] is whether a [draft] field still commits on the pause in typing, as the name of a preset does. The tab
 *   writes a preset as the user names it.
 * - [onCancel] runs on Escape in a [draft] field, to drop the new item.
 * - [input] is what the field lets the user type ([FieldInput]), a number's or a symbol's characters, or anything.
 * - [draftKey] is the key of the field's draft in the editor's [FieldStore]. It is the node's id, or `<id>#key` for
 *   the key field of an entry or a preset, beside the field of its value.
 * - [selectAll] is whether a field with [autofocus] selects its text, for typing to replace it (a starting value).
 *   Without it, the caret goes after the text, for typing on (a name that the user is in the middle of).
 * - [commit] commits the text. It returns true when an edit, or a part of a new item, took the text. It returns
 *   false when nothing did, and the field then stays in typing.
 */
@OptIn(ExperimentalFoundationApi::class) // Jewel's `Tooltip` takes Compose's experimental `TooltipPlacement`.
@Composable
private fun CommitField(
    initial: String, nodeId: String, enabled: Boolean, width: androidx.compose.ui.unit.Dp, autofocus: Boolean = false,
    onLeaveEmpty: (() -> Unit)? = null,
    placeholder: String? = null,
    trailing: String? = null,
    expandable: Boolean = false,
    suggestions: ClassSuggestions? = null,
    draft: Boolean = false,
    eager: Boolean = false,
    onCancel: (() -> Unit)? = null,
    input: FieldInputKind = FieldInputKind.FREE,
    draftKey: String = nodeId,
    selectAll: Boolean = true,
    commit: (String) -> Boolean,
) {
    // The draft belongs to the node that the field edits, and is in the editor's store (`FieldStore`). A
    // row that comes to show another node, such as an entry renamed or shifted, shows the draft of that
    // node. A draft that the user is typing follows its node when an edit of the editor changes the id of
    // the node.
    val store = LocalFieldStore.current
    // Deliberate: the field reads its draft from the store on every composition, and does not keep it in a
    // `remember`. An edit that shifts ids moves the draft to another key. This row must then show the draft of its
    // id, not of the old id.
    val record = store.record(draftKey, initial)
    val state = record.text
    val focusRequester = remember { FocusRequester() }
    val focusTaken = LocalFocusTaken.current
    val latest by rememberUpdatedState(initial)
    val sync = {
        if (state.text.toString() != latest) state.edit { replace(0, length, latest) }
        record.committed = latest
    }
    // A field just created for the user to type into, such as the starting value of a new element. It
    // takes the focus with its text selected, so that typing replaces it, or with the caret after the
    // text without `selectAll`. The request is then done, and is not taken again. The field shows the
    // value of the new node, since the rows of a list are its positions. For example, an element added
    // in the middle takes the row that showed the next element. A draft that the user has already typed
    // into keeps its text, and only takes the focus. An example is the value of a new entry typed while the
    // entry was written.
    LaunchedEffect(record, autofocus) {
        if (autofocus) {
            if (FieldState.takesFileValue(record.phase)) {
                record.committed = initial
                state.edit { replace(0, length, initial); selection = if (selectAll) TextRange(0, length) else TextRange(length) }
            }
            focusRequester.requestFocus()
            focusTaken(nodeId)
        }
    }
    var focused by remember { mutableStateOf(false) }
    // The typing an undo dropped, which a redo puts back.
    var discarded by remember(draftKey) { mutableStateOf<String?>(null) }
    // The file's value replaces the text only while the field is idle on the file (`FieldState`). Typed
    // text, a sent value and a refused value all stay, whatever the file says meanwhile. The tree echoes
    // a sent value before the server answers (`VisualState.pending`), and a value equal to the sent text is
    // then not an answer. The answer is the call of the editor to `FieldStore.accepted`.
    LaunchedEffect(record, initial) { if (FieldState.takesFileValue(record.phase)) sync() }
    val refusalCleared = LocalRefusalCleared.current
    val apply = { outcome: FieldState.Outcome ->
        record.phase = outcome.phase
        if (outcome.send) {
            // Text that nothing took is still typing. A new item that is already sent ignores its field
            // until the model has the item, and the text typed meanwhile is not committed.
            val text = state.text.toString()
            if (commit(text)) record.committed = text else record.phase = FieldPhase.TYPING
        }
        if (outcome.sync) sync()
        if (outcome.clearRefusal) refusalCleared(nodeId)
    }
    val commitNow = { apply(FieldState.commit(record.phase, state.text.toString(), record.committed, latest)) }
    // The effects below outlive a composition. A rename changes the id of the node, and with it the
    // commit closure. The effects then call the latest closure, not the closure captured when they started.
    // With the captured closure, the second pause after a rename sends the rename for the old id of the
    // node, which no row has.
    val commitLatest by rememberUpdatedState(commitNow)
    val applyLatest by rememberUpdatedState(apply)
    // Leaving the field applies the outcome of `FieldState.leave`, or calls `onLeaveEmpty` for an empty
    // field when there is one.
    val leave = {
        val text = state.text.toString()
        if (text.isEmpty() && onLeaveEmpty != null) onLeaveEmpty()
        else apply(FieldState.leave(record.phase, text, record.committed, latest))
    }
    // The suggestions for the text typed, after a short pause. The text of the file has none, unless the
    // completion shortcut asked for them.
    var classes by remember(draftKey) { mutableStateOf<List<ClassCandidate>>(emptyList()) }
    var active by remember(draftKey) { mutableIntStateOf(0) }
    // The text at which Escape closed the list, which stays closed until the text changes.
    var dismissed by remember(draftKey) { mutableStateOf<String?>(null) }
    // The text at which the user pressed the completion shortcut, whose suggestions show although it is the file's.
    var invoked by remember(draftKey) { mutableStateOf<String?>(if (draft) "" else null) }
    if (suggestions != null) {
        LaunchedEffect(draftKey, suggestions) {
            snapshotFlow { state.text.toString() to invoked }.collectLatest { (text, at) ->
                if (!ClassSuggestions.wanted(text, record.committed, at)) {
                    classes = emptyList()
                } else {
                    delay(SUGGEST_PAUSE_MS)
                    classes = suggestions.matching(text)
                    active = 0
                }
            }
        }
    }
    val shown = state.text.toString()
    val listOpen = suggestions != null && focused && enabled && classes.isNotEmpty() && ClassSuggestions.shown(shown, record.committed, invoked, dismissed)
    val listShown by rememberUpdatedState(listOpen)
    val arrows = LocalArrowKeys.current
    SideEffect { arrows?.held = listOpen }
    DisposableEffect(arrows) { onDispose { arrows?.held = false } }
    val pick = { c: ClassCandidate ->
        state.edit { replace(0, length, c.qualifiedName) }
        classes = emptyList()
        commitNow()
    }
    LaunchedEffect(record) {
        // The pause commits only what still differs when the pause is over. An undo that drops the typing, and
        // sets the text back to what is committed, then also stops its commit. While a suggestion list is open, the
        // typing is a search, and Enter, a pick or leaving the field commits it.
        snapshotFlow { state.text.toString() }.collectLatest { text ->
            record.phase = FieldState.typed(record.phase, text, record.committed)
            if (text != record.committed) { delay(COMMIT_PAUSE_MS); if (!listShown && (!draft || eager)) commitLatest() }
        }
    }
    // During a search, the query is highlighted in the text of the field, as typed. A line break shows as
    // `⏎`, one character for one, so that the offsets of the highlight stay correct. A one-line field
    // would otherwise show a space.
    val find = LocalFindHighlight.current
    val highlight = remember(find?.query, find?.style, expandable) {
        if (find == null && !expandable) null else OutputTransformation {
            val text = asCharSequence().toString()
            if (expandable) text.forEachIndexed { i, c -> if (c == '\n') replace(i, i + 1, "⏎") }
            find?.let { f -> FindModel.occurrences(text, f.query).forEach { addStyle(f.style, it.first, it.last + 1) } }
        }
    }
    // The expand button shows while the field has the focus, or when the field shows less than the whole
    // text. That is when the text is wider than the field or has line breaks.
    val host = LocalComponent.current
    val density = LocalDensity.current
    var bounds by remember { mutableStateOf<Rect?>(null) }
    var textWidth by remember { mutableIntStateOf(0) }
    var expanded by remember { mutableStateOf<JBPopup?>(null) }
    DisposableEffect(Unit) { onDispose { expanded?.cancel() } }
    val expand: () -> Unit = expand@{
        val b = bounds ?: return@expand
        if (expanded != null || !enabled) return@expand
        val field = with(density) { Rectangle(b.left.toDp().value.toInt(), b.top.toDp().value.toInt(), b.width.toDp().value.toInt(), b.height.toDp().value.toInt()) }
        expanded = ExpandedTextPopup.show(host, field, state.text.toString(),
            onApply = { text ->
                if (text != state.text.toString()) state.edit { replace(0, length, text) }
                commitNow()
            },
            onClosed = { expanded = null; focusRequester.requestFocus() })
    }
    val clipped = with(density) { bounds?.let { textWidth > it.width - FIELD_TEXT_INSET.toPx() } ?: false }
    val showExpand = expandable && enabled && (focused || clipped || state.text.contains('\n'))
    val focusedField = LocalFocusedField.current
    val handle = remember(record) {
        object : FieldHandle {
            override val typing: Boolean get() = state.text.toString() != record.committed
            override val restorable: Boolean get() = discarded.let { it != null && it != state.text.toString() }
            override fun discard() {
                val typed = state.text.toString()
                applyLatest(FieldState.followFile())
                discarded = typed
            }
            override fun restore() {
                val typed = discarded ?: return
                discarded = null
                state.edit { replace(0, length, typed) }
            }
            override fun followFile() {
                discarded = null
                applyLatest(FieldState.followFile())
            }
            // A field with no suggestions shows none; the shortcut's character is never typed either way.
            override fun complete() {
                dismissed = null
                invoked = state.text.toString()
            }
        }
    }
    val release = { if (focusedField?.current === handle) focusedField?.current = null }
    DisposableEffect(handle) { onDispose { release() } }
    // A number or symbol field takes only the characters of a literal (`FieldInput`), and sends no character
    // that its literal cannot hold. The file's diagnostic reports a value that the type of the field rejects.
    val filter = remember(input) {
        if (input == FieldInputKind.FREE) null else InputTransformation {
            val typed = asCharSequence().toString()
            val kept = FieldInput.filtered(input, typed)
            if (kept != typed) replace(0, length, kept)
        }
    }
    Box {
    TextField(
        state = state,
        enabled = enabled,
        inputTransformation = filter,
        placeholder = placeholder?.let { { Text(it, color = JewelTheme.globalColors.text.info) } },
        trailingIcon = when {
            showExpand -> { {
                Tooltip(tooltip = { Text("Expand (Shift+Enter)") }) {
                    // The button is not a focus stop, since Shift+Enter expands from the field.
                    IconButton(onClick = expand, modifier = Modifier.focusProperties { canFocus = false }) {
                        Icon(AllIconsKeys.General.ExpandComponent, contentDescription = "Expand")
                    }
                }
            } }
            trailing != null -> { { Text(trailing, color = JewelTheme.globalColors.text.info, fontSize = JewelTheme.defaultTextStyle.fontSize * SMALL_TEXT_SCALE, maxLines = 1, softWrap = false) } }
            else -> null
        },
        outputTransformation = highlight,
        // Deliberate: the field measures where the text ends, and not the layout's width. That width is at least
        // the box that the text sits in, which the expand button narrows. Measuring it would show and hide the
        // button in turn.
        onTextLayout = { layout -> layout()?.let { textWidth = it.getLineRight(0).toInt() } },
        modifier = Modifier.width(width).focusRequester(focusRequester)
            .onGloballyPositioned { bounds = it.boundsInWindow() }
            .onFocusChanged {
                if (focused && !it.isFocused) {
                    leave()
                    discarded = null
                    invoked = null
                    release()
                }
                if (it.isFocused) focusedField?.current = handle
                focused = it.isFocused
            }
            .onPreviewKeyEvent {
                val down = it.type == KeyEventType.KeyDown
                when {
                    listOpen && down && it.key == Key.DirectionDown -> { active = (active + 1) % classes.size; true }
                    listOpen && down && it.key == Key.DirectionUp -> { active = (active - 1 + classes.size) % classes.size; true }
                    listOpen && down && it.key == Key.Enter -> { classes.getOrNull(active)?.let(pick); true }
                    listOpen && down && it.key == Key.Escape -> { dismissed = state.text.toString(); true }
                    draft && down && it.key == Key.Escape -> { onCancel?.invoke(); true }
                    !down || it.key != Key.Enter -> false
                    expandable && it.isShiftPressed -> { expand(); true }
                    else -> { commitNow(); true }
                }
            },
    )
    if (listOpen) ClassSuggestionList(classes, active, width, bounds?.height?.toInt() ?: 0, onPick = pick)
    }
}

/** The pause after a keystroke in a `ClassRef` field, before the field looks up its suggestions again. */
private const val SUGGEST_PAUSE_MS = 120L
// endregion

// region New items
/** What a [NewItem] adds: a list element, a map entry, or a preset under a name. */
internal enum class NewItemKind { ELEMENT, ENTRY, PRESET }

/**
 * A new item of [container], typed on its own row before anything is written (`docs/specs/visual-editor-ux.md` §6).
 * The tab writes the item only when the user has entered each part that nothing can stand for:
 *
 * - an element goes after the live element [index] ("Add after"), or at the end, and the user picks the [branch]
 *   of a union element first;
 * - a map entry requires its key, the branch of a union value, and the value of a class name. Any other value
 *   starts as the planner's starting value;
 * - a preset requires its name, with its [head] picked first.
 *
 * [key] and [value] are the literals entered so far, with the text typed for them. After the item is
 * [sent], the row shows them until the item replaces the row. The tree detects that by the container
 * reaching [expected] items, or by the model no longer having the container.
 */
internal data class NewItem(
    val container: String,
    val kind: NewItemKind,
    val index: Int? = null,
    val branch: Control.Union.Branch? = null,
    val head: String? = null,
    val key: String? = null,
    val keyText: String? = null,
    val value: String? = null,
    val valueText: String? = null,
    val sent: Boolean = false,
    val expected: Int = 0,
) {
    /**
     * Whether the row's key control takes the focus as the row appears, since an entry or a preset requires its key
     * first. That holds whatever control enters the key, such as a field or a set's picker. The control takes the
     * focus once, and where the user goes after that is the user's choice.
     */
    val focusesKey: Boolean get() = key == null

    /** Whether the row's value control takes the focus, an element's at once and an entry's after its key. */
    val focusesValue: Boolean get() = value == null && (kind == NewItemKind.ELEMENT || key != null)

    /** The id of the item's row, which no node's id equals. */
    val rowId: String get() = "$container#new"
}

/**
 * The only [NewItem] row of the tree. [start] opens it, and opens the container first ([open]), so that
 * the row is visible. The fields of the row fill it in ([enter]), and it is sent when it is complete.
 * [count] counts the live items of a container in the model shown. [under] says whether a node is under
 * another node.
 */
internal class NewItems(
    private val state: MutableState<NewItem?>,
    private val open: (String) -> Unit,
    private val count: (String) -> Int,
    private val under: (id: String, ancestor: String) -> Boolean = { _, _ -> false },
) {
    val current: NewItem? get() = state.value

    fun start(container: String, kind: NewItemKind, index: Int? = null, branch: Control.Union.Branch? = null, head: String? = null) {
        open(container)
        state.value = NewItem(container, kind, index, branch, head)
    }

    /**
     * Opens a new item in [container] when the user asks to add one. Writes the container first
     * ([containerWrite]) when it is not in the file yet, since the add is applied at once. Only the parts of the
     * item wait on its row.
     */
    fun start(container: Node, kind: NewItemKind, onEdit: OnEdit, index: Int? = null, branch: Control.Union.Branch? = null, head: String? = null) {
        containerWrite(container)?.let(onEdit)
        start(container.id, kind, index, branch, head)
    }

    fun close() {
        state.value = null
    }

    /**
     * Drops the pending item, when it is not sent, for an edit [op] on its container or on an ancestor of the
     * container. Examples are a reset, a removal and an applied preset. What the item was to go into is then
     * rewritten or gone. An `add` that writes the container empty for the item ([containerWrite]), and an
     * `own`, keep the item, which still has its place.
     */
    fun edited(op: EditPlanClient.Op) {
        val item = state.value?.takeIf { !it.sent } ?: return
        if (op.kind == "add" || op.kind == "own") return
        if (op.node == item.container || under(item.container, op.node)) state.value = null
    }

    /**
     * Makes the sent item editable again after the planner refused it, with what the user entered. A refusal for
     * an item that is not sent changes nothing, and the item stays pending. An example is a refusal left at the
     * container from an earlier attempt, and seen when the item starts.
     */
    fun refused() {
        state.value = state.value?.let { if (it.sent) it.copy(sent = false) else it }
    }

    /**
     * Whether the pending item took what a field of the row entered, which is false when there is no item
     * or it is sent. Records the entry in the item, and sends the item ([onEdit]) when it is complete.
     * [valueControl] is the control of the container's values, which says whether the item requires a value.
     */
    fun enter(valueControl: Control, onEdit: OnEdit, change: (NewItem) -> NewItem): Boolean {
        val item = state.value?.takeIf { !it.sent }?.let(change) ?: return false
        val op = when (item.kind) {
            NewItemKind.ELEMENT -> item.value?.let { EditPlanClient.Op("addElement", item.container, literal = it, branch = item.branch?.label, index = item.index) }
            NewItemKind.ENTRY -> {
                // The value starts as the planner's starting value, so that the entry is written when its key is
                // entered. A union value requires its branch, and a class name requires its class.
                val needsValue = when (valueControl) {
                    is Control.Union -> item.branch == null
                    is Control.Text -> valueControl.classRef != null
                    else -> false
                }
                if (item.key == null || (needsValue && item.value == null)) null
                else EditPlanClient.Op("addEntry", item.container, key = item.key, literal = item.value, branch = item.branch?.label)
            }
            NewItemKind.PRESET -> item.key?.let { EditPlanClient.Op("addPreset", item.container, key = it, head = item.head) }
        }
        state.value = if (op == null) item else item.copy(sent = true, expected = count(item.container) + 1)
        op?.let(onEdit)
        return true
    }
}

/**
 * The edit that writes [container] empty before a new item goes into it, when the container is a property written
 * nowhere (missing or not set). Adding to a map or a list that the file does not have starts it.
 */
internal fun containerWrite(container: Node): EditPlanClient.Op? =
    EditPlanClient.Op("add", container.id).takeIf {
        container.kind == NodeKind.PROPERTY && container.written == null &&
            (container.state == NodeState.NOT_SET || container.state == NodeState.MISSING)
    }

/** The tree's [NewItems], for the controls that add an item. */
internal val LocalNewItems = compositionLocalOf<NewItems?> { null }

/** The control of [container]'s items' values: a list's elements, a map's or a preset slot's values. */
internal fun itemControl(container: Node): Control? = when (val c = NodeEdits.containerControl(container) ?: container.type.control) {
    is Control.ListOf -> c.element
    is Control.MapOf -> c.value
    else -> null
}

/**
 * Adds an element to the list [container], after the live element [index], else at its end. The add is applied at
 * once, as the action asks. A record, a list or a map is added empty, and a scalar with its starting value. That
 * value is `""`, the first member of a set, `:name`, a zero or `false`. A union element is of the [branch] picked
 * from the branch menu. The field of the element then takes the focus with that value selected, for the user to
 * replace. Only a class name is asked for first, on a new row with the classes of the slot listed, when there is a
 * [NewItems].
 */
internal fun addElement(container: Node, index: Int?, branch: Control.Union.Branch?, items: NewItems?, onEdit: OnEdit) {
    // The new row asks for a class name, with its classes listed, since a starting symbol would name no class.
    val asks = (itemControl(container) as? Control.Text)?.classRef != null
    if (asks && items != null) items.start(container, NewItemKind.ELEMENT, onEdit, index = index, branch = branch)
    else onEdit(EditPlanClient.Op("addElement", container.id, branch = branch?.label, index = index))
}

/**
 * A field of the new item's row for a value of [control], or of a union's scalar [branch], empty until the user
 * enters one. [entered] is what was entered. Leaving the field empty enters nothing and keeps the row. Escape drops
 * the item ([onCancel]). A `ClassRef` field shows its classes at once. [onEnter] enters the part, and returns true
 * when the item took it. It returns false when the item is sent already, since a sent item ignores its fields until
 * the model has it.
 */
@Composable
private fun NewItemField(
    id: String, control: Control, branch: Control.Union.Branch?, entered: String?, autofocus: Boolean, width: Dp,
    taken: Set<String> = emptySet(), placeholder: String? = null, onCancel: () -> Unit,
    onEnter: (literal: String, text: String) -> Boolean,
) {
    // A union's scalar branch takes the control that its primitive takes, and a plain part takes its own.
    //
    // TODO: Write the value of a union branch that refines a primitive as a literal of that primitive. Today a branch
    // whose label names no primitive takes a string field, which quotes what is typed. A refinement of `String` is
    // then written right. The planner refuses a refinement of `Int`, `Float` or `Symbol`, such as `"80"` for a
    // branch that refines `Int`.
    val scalar = if (branch == null) control else NodeEdits.primitiveBranchControl(branch.label) ?: Control.Text(symbol = false)
    // A pending part commits on the pause in typing, as any field does, and a key sends the entry when it
    // is entered. A Bool part reads `false`, the value it carries, not "not set".
    ScalarControl(scalar, entered, id, enabled = true, width = width, autofocus = autofocus, unset = false, taken = taken, placeholder = placeholder,
        draft = true, eager = true, onCancel = onCancel) { literal, text -> onEnter(literal, text) }
}

/** The new item row's name column: a map entry's or a preset's key, typed first. */
@Composable
internal fun NewItemKey(container: Node, onEdit: OnEdit) {
    val items = LocalNewItems.current ?: return
    val item = items.current ?: return
    val key = when (item.kind) {
        NewItemKind.ENTRY -> (NodeEdits.containerControl(container) as? Control.MapOf)?.key ?: return
        NewItemKind.PRESET -> Control.Text(symbol = false)
        NewItemKind.ELEMENT -> return
    }
    // A preset's name field says what the row waits for.
    val preset = item.kind == NewItemKind.PRESET
    NewItemField("${item.rowId}#key", key, null, item.key, autofocus = item.focusesKey, widths.key, taken = NodeEdits.usedKeys(container),
        placeholder = if (preset) "preset name" else null, onCancel = { if (!item.sent) items.close() }) { literal, text ->
        items.enter(itemControl(container) ?: Control.Record, onEdit) { it.copy(key = literal, keyText = text) }
    }
}

/** The new item row's value column: what the item still requires, or its preset's head. */
@OptIn(ExperimentalFoundationApi::class) // Jewel's `Tooltip` takes Compose's experimental `TooltipPlacement`.
@Composable
internal fun NewItemValue(container: Node, onEdit: OnEdit) {
    val items = LocalNewItems.current ?: return
    val item = items.current ?: return
    // A preset slot's items are rules, and not values. A preset's row renders before the code below reads the item
    // control.
    if (item.kind == NewItemKind.PRESET) {
        // The head, rendered as the row of a written preset renders it ("for <display name>",
        // `ModelRows.ruleTarget`). The display name comes from the head choice it was picked with. The name
        // field says what the row waits for.
        val choice = container.heads.firstOrNull { it.spelling == item.head }
        Tooltip(tooltip = { Text("Head: ${item.head.orEmpty()}" + (choice?.qname?.let { " → $it" } ?: "")) }) {
            Text("for ${choice?.displayName ?: choice?.qname ?: item.head.orEmpty()}", color = JewelTheme.globalColors.text.info, maxLines = 1)
        }
        return
    }
    val control = itemControl(container) ?: return
    val cancel = { if (!item.sent) items.close() }
    val shown = item.value
    val autofocus = item.focusesValue
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(PAIR_GAP)) {
        // A union value has its branch picker, as an existing item does, and the pick can change until the
        // item is written. The value field of a scalar branch is beside it, and the two share the width.
        val scalarBranch = item.branch?.shape == BranchShape.SCALAR
        if (control is Control.Union) {
            // With no branch yet, the row asks for the branch first, with the picker.
            NewBranchChoice(control, item.branch, if (scalarBranch) widths.pair else widths.field, autofocus = autofocus && item.branch == null) { picked ->
                items.enter(control, onEdit) { it.copy(branch = picked, value = null, valueText = null) }
            }
        }
        if (NodeEdits.isScalar(control) || (control is Control.Union && scalarBranch)) {
            NewItemField("${item.rowId}#value", control, item.branch, shown, autofocus,
                if (control is Control.Union) widths.pair else widths.field, onCancel = cancel) { literal, text ->
                items.enter(control, onEdit) { it.copy(value = literal, valueText = text) }
            }
        }
        // The item stays until it is complete, whatever is entered in part. This button drops it.
        if (!item.sent) Tooltip(tooltip = { Text("Discard") }) {
            IconButton(onClick = { items.close() }, modifier = Modifier.focusProperties { canFocus = false }) {
                Icon(AllIconsKeys.Actions.DeleteTag, contentDescription = "Discard")
            }
        }
    }
}

/**
 * A new item's branch picker: a button naming the [picked] branch, or "Choose…", and the branch menu, as an existing
 * value's picker has. Another pick replaces it while the item is pending.
 */
@Composable
private fun NewBranchChoice(union: Control.Union, picked: Control.Union.Branch?, width: Dp, autofocus: Boolean, pick: (Control.Union.Branch) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(autofocus) { if (autofocus) focusRequester.requestFocus() }
    Box {
        ChooserButton(picked?.let(NodeEdits::branchName), "Choose…", icon = null, width = width, enabled = true, open = open, modifier = Modifier.focusRequester(focusRequester),
            docs = picked?.let(NodeEdits::docsOf)) { open = !open }
        if (open) PopupMenu(onDismissRequest = { open = false; true }, horizontalAlignment = Alignment.Start) {
            branchItems(union, selected = { it == picked }, close = { open = false }) { if (it != picked) pick(it) }
        }
    }
}

/**
 * The row after an open list's or map's last item, only a "+", where the new item will appear. The item is a
 * [NewItem] row, or an item written at once. A union list asks for the branch first, and a rule slot asks for the
 * head.
 */
@OptIn(ExperimentalFoundationApi::class) // Jewel's `Tooltip` takes Compose's experimental `TooltipPlacement`.
@Composable
internal fun AddSlot(container: Node, enabled: Boolean, onEdit: OnEdit) {
    val map = NodeEdits.containerControl(container) as? Control.MapOf
    val union = (NodeEdits.containerControl(container) as? Control.ListOf)?.element as? Control.Union
    var branchMenu by remember(container.id) { mutableStateOf(false) }
    var heads by remember(container.id) { mutableStateOf(false) }
    val ruleSlot = ModelRows.isRuleSlot(container)
    val label = if (map != null) "Add entry" else "Add element"
    val items = LocalNewItems.current
    // The "+" in the marker slot of the items, centered with their bullets.
    val plusSource = rememberMenuButtonSource(menuOpen = heads || branchMenu)
    MarkerSlot { Box {
        Tooltip(tooltip = { Text(label) }) {
            IconButton(interactionSource = plusSource, onClick = {
                when {
                    // A rule slot adds a rule, or a preset under the name typed next, for a head picked from the menu.
                    ruleSlot -> heads = true
                    map != null -> items?.start(container, NewItemKind.ENTRY, onEdit)
                    union != null -> branchMenu = true
                    else -> addElement(container, null, null, items, onEdit)
                }
            }, enabled = enabled && !NodeEdits.keysExhausted(container)) { Icon(AllIconsKeys.General.InlineAdd, contentDescription = label) }
        }
        if (heads) HeadMenu(container.heads, onDismiss = { heads = false }) { head ->
            heads = false
            if (map != null) items?.start(container, NewItemKind.PRESET, onEdit, head = head)
            else onEdit(EditPlanClient.Op("addRule", container.id, head = head))
        }
        if (branchMenu && union != null) NewElementBranchMenu(union, onDismiss = { branchMenu = false }) { branch -> addElement(container, null, branch, items, onEdit) }
    } }
}
// endregion

/**
 * An own map entry's key, or a preset's name, edited in place. It shows as text, a string key unquoted and a symbol
 * without `:`, and commits as a `renameKey` with the key type's literal. [pendingKey] is the key that a rename sent
 * and that no model shows yet ([VisualState.pending]), which the field shows as it shows a sent value.
 */
@Composable
internal fun EntryKeyField(
    node: Node, parent: Node, enabled: Boolean, onEdit: OnEdit, autofocus: Boolean = false,
    pendingKey: String? = null,
) {
    val keyControl = (NodeEdits.containerControl(parent) as? Control.MapOf)?.key ?: return
    val literal = pendingKey ?: NodeEdits.keyLiteral(node)
    // A key takes the control that its type takes in value position (`ScalarControl`). It is a set's dropdown
    // with the members that no other entry uses, a number field with its range or slider, or a text field.
    // When it takes the focus after a write, it continues a name that the user is typing. The caret then goes
    // after the name, and nothing is selected.
    ScalarControl(keyControl, literal, node.id, enabled, width = widths.key, autofocus = autofocus, taken = NodeEdits.usedKeys(parent),
        draftKey = "${node.id}#key", selectAll = false) { key, text ->
        if (key != literal && text.isNotBlank()) { onEdit(EditPlanClient.Op("renameKey", node.id, key = key)); true } else false
    }
}

// region Branch pickers
/**
 * The branches of [union] as menu items, wherever a branch is picked, as in a switch or for a new union element.
 * Each reads as every picker's choice does ([ChoiceItem]), by its display name with its label beside it when code
 * names are on. Its docs' first paragraph is under it. A pick closes the menu, then calls [pick].
 */
private fun MenuScope.branchItems(union: Control.Union, selected: (Control.Union.Branch) -> Boolean, close: () -> Unit, pick: (Control.Union.Branch) -> Unit) {
    union.branches.forEach { branch ->
        selectableItem(selected = selected(branch), onClick = { close(); pick(branch) }) { ChoiceItem(branch.displayName, branch.label, null, branch.summary) }
    }
}

/**
 * The menu of the branch that a new element of a union list takes before it is added, from the "+" and from
 * "Add after".
 */
@Composable
private fun NewElementBranchMenu(union: Control.Union, onDismiss: () -> Unit, pick: (Control.Union.Branch) -> Unit) {
    PopupMenu(onDismissRequest = { onDismiss(); true }, horizontalAlignment = Alignment.Start) {
        branchItems(union, selected = { false }, close = onDismiss, pick = pick)
    }
}

/** A union element's branch picker in its name column ([ModelRows.pickerInName]), with the same switch. */
@Composable
internal fun NameBranchPicker(node: Node, enabled: Boolean, onEdit: OnEdit, width: Dp) {
    val union = node.type.control as? Control.Union ?: return
    BranchPicker(node, union, enabled, onEdit, width) { branch -> onEdit(EditPlanClient.Op("switchBranch", node.id, branch = branch.label)) }
}

/**
 * A union value's branch picker: a button naming the current branch, or "Choose…", that opens a menu of the
 * branches. Each branch shows its docs' first paragraph under its display name. A pick calls [pick].
 * The platform's menu gives the hover and selection highlights.
 */
@Composable
private fun BranchPicker(node: Node, union: Control.Union, enabled: Boolean, onEdit: OnEdit, width: Dp, pick: (Control.Union.Branch) -> Unit) {
    var open by remember(node.id) { mutableStateOf(false) }
    // An applied preset names the picker, with its icon, as in the menu. The preset of `Node.invokedPreset` shows
    // locked.
    val (preset, locked) = NodeEdits.branchPreset(node) ?: (null to false)
    Box {
        ChooserButton(preset ?: NodeEdits.currentBranchName(node), "Choose…", icon = if (preset == null) null else if (locked) "preset_locked" else "preset", width = width, enabled = enabled, open = open,
            docs = NodeEdits.selectedChoiceDocs(node)) { open = !open }
        if (open) PopupMenu(onDismissRequest = { open = false; true }, horizontalAlignment = Alignment.Start) {
            branchItems(union, selected = { it.label == node.branch && node.presetApplied == null }, close = { open = false }) { if (it.label != node.branch) pick(it) }
            // A record branch's presets, applied in its place.
            presetItems(node, node.presets, close = { open = false }, onEdit, divider = true)
        }
    }
}
// endregion

// region Head menus
/**
 * The heads that a rule can take, as a menu grouped by kind (roots, extensions, records, traits, presets). Each shows
 * its display name with its docs' first paragraph. Picking one gives its spelling.
 */
@Composable
internal fun HeadMenu(heads: List<HeadChoice>, onDismiss: () -> Unit, onPick: (String) -> Unit) = HeadMenuImpl(heads, onDismiss, onPick)

/**
 * The picker of a container op to add to a rule-body container (`docs/specs/visual-editor-edits.md` §8.3b), with the
 * ops that the container can still take.
 */
@Composable
internal fun OpMenu(ops: List<String>, onDismiss: () -> Unit, onPick: (String) -> Unit) {
    PopupMenu(onDismissRequest = { onDismiss(); true }, horizontalAlignment = Alignment.Start) {
        ops.forEach { op -> selectableItem(selected = false, onClick = { onPick(op) }) { Text(op) } }
    }
}

@Composable
private fun HeadMenuImpl(heads: List<HeadChoice>, onDismiss: () -> Unit, onPick: (String) -> Unit) {
    PopupMenu(onDismissRequest = { onDismiss(); true }, horizontalAlignment = Alignment.Start) {
        val groups = heads.groupBy { it.kind }
        var first = true
        HeadKind.entries.forEach { kind ->
            val choices = groups[kind] ?: return@forEach
            if (!first) passiveItem { Divider(Orientation.Horizontal, Modifier.fillMaxWidth().padding(vertical = 2.dp)) }
            first = false
            choices.forEach { head ->
                selectableItem(selected = false, onClick = { onPick(head.spelling) }) {
                    ChoiceItem(head.displayName, head.spelling, HEAD_KIND_LABELS.getValue(kind), head.summary, icon = "preset".takeIf { kind == HeadKind.PRESET })
                }
            }
        }
    }
}

private val HEAD_KIND_LABELS = mapOf(
    HeadKind.ROOT to "root", HeadKind.EXTENSION to "extension", HeadKind.RECORD to "record",
    HeadKind.TRAIT to "trait", HeadKind.TRAITS to "traits", HeadKind.PRESET to "preset",
)
// endregion
