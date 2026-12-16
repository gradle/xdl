package org.xdl.ide.visual

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.utf16CodePoint
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.unit.dp
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.Orientation
import org.jetbrains.jewel.ui.component.Divider
import org.jetbrains.jewel.ui.component.Icon
import org.jetbrains.jewel.ui.component.PopupMenu
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.icons.AllIconsKeys

/**
 * A choice of a [PickerMenu]. [pick] runs when the user picks the choice. [content] draws the choice, given the ranges
 * of its shown name that the typed text matches ([PickerSearch.Match.ranges]).
 */
internal class PickerChoice(val pick: () -> Unit, val content: @Composable (ranges: List<IntRange>) -> Unit)

/** A picker menu's entry for a choice shown by [displayName], or by [codeName] when it has none. */
internal fun pickerItem(displayName: String?, codeName: String, current: Boolean = false, enabled: Boolean = true, choice: PickerChoice) =
    PickerSearch.Item(choice, displayName ?: codeName, ModelRows.choiceCodeName(displayName, codeName), current, enabled)

/**
 * The menu of a picker, the platform's popup menu, which filters its items by the text that the user types
 * (`docs/specs/visual-editor-ux.md` §3a). [PickerSearch] holds the rules of the typed text. [initialQuery] is the
 * character that opened the menu from a closed dropdown ([opensOnType]). A pick runs [PickerChoice.pick], and the
 * platform's menu then closes, which calls [onDismiss].
 *
 * A caller narrows what it offers by the [entries] it passes, and greys a choice out with [PickerSearch.Item.enabled].
 */
@Composable
internal fun PickerMenu(entries: List<PickerSearch.Entry<PickerChoice>>, onDismiss: () -> Unit, initialQuery: String = "") {
    var query by remember { mutableStateOf(initialQuery) }
    val filtered = PickerSearch.filter(entries, query)
    // When the menu opens on its current item, the platform's menu focuses that item. The effect in the menu's
    // first line then moves no focus for the opening, and moves the focus for each later query.
    var focusedByMenu by remember { mutableStateOf(initialQuery.isEmpty() && entries.any { it is PickerSearch.Item && it.current && it.enabled }) }
    val matchStyle = rememberFindStyle().other
    PopupMenu(
        onDismissRequest = { onDismiss(); true },
        horizontalAlignment = Alignment.Start,
        // The search gets a key first. An item or the popup then handles a key that the search does not take, such
        // as Up, Down or Enter.
        modifier = Modifier.onPreviewKeyEvent { event ->
            val next = event.typed()?.let { PickerSearch.type(query, it, event.isCtrlPressed || event.isAltPressed || event.isMetaPressed) }
            if (event.type == KeyEventType.KeyDown && next != null) { query = next; true } else false
        },
    ) {
        // This line is in the menu also with no typed text, as an empty box, since its effect moves the focus for
        // every query.
        passiveItem {
            val focus = LocalFocusManager.current
            // With no match, the menu has no item to focus, and a popup that loses the focus gets no key. The
            // search line then takes the focus, so that Backspace still edits the text and Escape clears it.
            //
            // Deliberate: the search line is focusable only with no match, and not always. A line that is always
            // focusable would be a stop of the menu's Up and Down among the items.
            val searchLine = remember { FocusRequester() }
            LaunchedEffect(query) {
                if (focusedByMenu) { focusedByMenu = false; return@LaunchedEffect }
                val steps = filtered.stepsTo
                if (steps == null) {
                    if (filtered.noMatch) { withFrameNanos {}; searchLine.requestFocus() }
                    return@LaunchedEffect
                }
                // The effect waits a frame, for the layout of the filtered items. With no focus, a move to `Next`
                // focuses the first focusable item, as the menu's Down does. `steps` more moves reach the item to
                // select.
                withFrameNanos {}
                focus.clearFocus()
                if (focus.moveFocus(FocusDirection.Next)) repeat(steps) { focus.moveFocus(FocusDirection.Next) }
            }
            if (query.isNotEmpty()) SearchLine(query, filtered.noMatch, if (filtered.noMatch) Modifier.focusRequester(searchLine).focusable() else Modifier)
            else Box {}
        }
        filtered.lines.forEach { line ->
            when (line) {
                is PickerSearch.Rule -> passiveItem { Divider(Orientation.Horizontal, Modifier.fillMaxWidth().padding(vertical = 2.dp)) }
                is PickerSearch.Match -> selectableItem(selected = line.item.current, enabled = line.item.enabled, onClick = { line.item.value.pick() }) {
                    CompositionLocalProvider(LocalPickerMatchStyle provides matchStyle) {
                        line.item.value.content(line.ranges)
                    }
                }
            }
        }
    }
}

/** The typed text over a picker's items, in the error color with "No matches" when nothing is left. */
@Composable
private fun SearchLine(query: String, noMatch: Boolean, modifier: Modifier = Modifier) {
    val colors = JewelTheme.globalColors.text
    Row(
        modifier.padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(AllIconsKeys.Actions.Search, contentDescription = "Search")
        Text(query, maxLines = 1, color = if (noMatch) colors.error else colors.normal)
        if (noMatch) Text("No matches", maxLines = 1, color = colors.info)
    }
}

/** The key [this] event gives a picker's search, if any. */
private fun KeyEvent.typed(): PickerSearch.Typed? = when (key) {
    Key.Escape -> PickerSearch.Typed.Escape
    Key.Backspace -> PickerSearch.Typed.Backspace
    else -> utf16CodePoint.takeIf { it > 0 }?.toChar()?.let(PickerSearch.Typed::Text)
}

/**
 * A modifier that handles a letter or digit typed on the closed button of a dropdown ([PickerSearch.opensWith]). It
 * calls [open] with the character, and the caller opens the menu with that character as its query. For the pickers
 * that open this way, see `docs/specs/visual-editor-ux.md` §3a.
 */
internal fun Modifier.opensOnType(open: (String) -> Unit): Modifier = onPreviewKeyEvent { event ->
    val char = event.utf16CodePoint.takeIf { it > 0 }?.toChar()
    if (event.type == KeyEventType.KeyDown && PickerSearch.opensWith(char, event.isCtrlPressed || event.isAltPressed || event.isMetaPressed)) {
        open(char.toString()); true
    } else false
}

/**
 * The style of the characters of a picker item that the typed text matches. [PickerMenu] provides the style that the
 * tree's search gives a match that is not the current one ([FindStyle.other]).
 */
internal val LocalPickerMatchStyle = compositionLocalOf { SpanStyle() }

/** [text] with the characters at [ranges] marked as a picker's match. */
@Composable
internal fun matched(text: String, ranges: List<IntRange>): AnnotatedString = highlighted(text, ranges, LocalPickerMatchStyle.current)

/** A picker item that is a plain name: [text] with its match, in the code font when it is [code]. */
@Composable
internal fun PickerText(text: String, ranges: List<IntRange>, code: Boolean = false) {
    Text(matched(text, ranges), maxLines = 1, fontFamily = if (code) codeFont() else null)
}
