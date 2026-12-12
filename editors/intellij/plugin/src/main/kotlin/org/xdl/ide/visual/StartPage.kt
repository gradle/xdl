package org.xdl.ide.visual

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.Text
import xdl.editor.model.EditorModel
import xdl.editor.model.ModelState

/**
 * What the Visual tab shows for an empty file, in place of a message (`docs/specs/visual-editor-ux.md` §2). It shows
 * the roots and the root presets that the file can start with. Each shows its name, the code name that the file will
 * have, and the first paragraph of its docs. A pick writes the first body of the file
 * (`docs/specs/visual-editor-edits.md` §6.2). The tab applies the edit at once, as one undo step, since it drops
 * nothing.
 */
internal object StartPage {

    /** One choice on the page: what it shows, and the operation that starts the file with it. */
    data class Choice(val displayName: String?, val codeName: String, val summary: String?, val preset: Boolean, val op: EditPlanClient.Op)

    /**
     * The choices that [model] offers, roots first. They are empty unless [model] is the model of an empty
     * document, with its roots set and no root.
     */
    fun choices(model: EditorModel?): List<Choice> {
        if (model == null || model.state != ModelState.NO_DEFINITION || model.root != null) return emptyList()
        return model.roots.map { Choice(it.displayName, it.spelling, it.summary, preset = false, EditPlanClient.Op("switchRoot", "", root = it.spelling)) } +
            model.rootPresets.map { Choice(it.displayName, it.name, it.summary, preset = true, EditPlanClient.Op("applyPreset", "", preset = it.name)) }
    }
}

@Composable
internal fun StartPageView(choices: List<StartPage.Choice>, refusal: String?, onEdit: OnEdit) {
    val colors = JewelTheme.globalColors.text
    val first = remember { FocusRequester() }
    // The first choice takes the focus, so that the keys work at once. Tab and Shift+Tab move between the choices.
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("This file is empty.", fontWeight = FontWeight.Bold)
        Text("Pick what it configures to start it, or write it in the text editor.", color = colors.info, modifier = Modifier.padding(bottom = 8.dp))
        refusal?.let { Text(it, color = colors.error, modifier = Modifier.padding(bottom = 8.dp)) }
        val roots = choices.filter { !it.preset }
        val presets = choices.filter { it.preset }
        roots.forEachIndexed { i, choice -> StartChoice(choice, if (i == 0) Modifier.focusRequester(first) else Modifier, onEdit) }
        if (presets.isNotEmpty()) {
            Text("Presets", fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 12.dp, bottom = 4.dp))
            presets.forEachIndexed { i, choice -> StartChoice(choice, if (i == 0 && roots.isEmpty()) Modifier.focusRequester(first) else Modifier, onEdit) }
        }
    }
}

/** One choice, as a row. A click, or Enter or Space while it has the focus, starts the file with it. */
@Composable
private fun StartChoice(choice: StartPage.Choice, modifier: Modifier, onEdit: OnEdit) {
    val colors = JewelTheme.globalColors.text
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val focused by interaction.collectIsFocusedAsState()
    val highlight = if (JewelTheme.isDark) Color.White.copy(alpha = 0.07f) else Color.Black.copy(alpha = 0.06f)
    val small = JewelTheme.defaultTextStyle.fontSize * SMALL_TEXT_SCALE
    Column(
        modifier
            .widthIn(max = 640.dp)
            .fillMaxWidth()
            .background(if (hovered || focused) highlight else Color.Transparent, RoundedCornerShape(4.dp))
            .hoverable(interaction)
            .clickable(interactionSource = interaction, indication = null) { onEdit(choice.op) }
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (choice.preset) VisualIcon("preset", "preset")
            Text(choice.displayName ?: choice.codeName, maxLines = 1, overflow = TextOverflow.Ellipsis,
                fontFamily = if (choice.displayName == null) codeFont() else null)
            // The page always shows the code name, since it has no toggle for code names.
            if (choice.displayName != null) CodeName(AnnotatedString(choice.codeName))
        }
        choice.summary?.let { summary ->
            DocsSummary(summary, Modifier, colors.info, small, maxLines = 2, onUrlClick = {}) {
                Text(summary, color = colors.info, fontSize = small, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
