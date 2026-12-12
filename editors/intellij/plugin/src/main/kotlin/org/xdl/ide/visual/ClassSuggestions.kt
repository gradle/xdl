package org.xdl.ide.visual

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import com.intellij.codeInsight.completion.impl.CamelHumpMatcher
import com.intellij.openapi.application.readAction
import com.intellij.openapi.project.Project
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.Text
import org.xdl.ide.classref.ClassCandidate
import org.xdl.ide.classref.ClassRefLookup
import xdl.editor.model.ClassRef

/** The project of the file that the Visual editor edits, for the lookups of its fields in the IDE (the class index). */
internal val LocalProject = staticCompositionLocalOf<Project?> { null }

/**
 * Whether a control in a row handles Up and Down, as the open suggestion list of a field does. The row moves
 * to the row above or below on these keys only while no control handles them.
 */
internal class ArrowKeys {
    var held: Boolean = false
}

/** The [ArrowKeys] of the row, for the controls inside it. */
internal val LocalArrowKeys = compositionLocalOf<ArrowKeys?> { null }

/**
 * The classes that a `ClassRef` field suggests while the user types (`docs/specs/visual-editor-ux.md` §5). They
 * are the classes of the class index of the IDE ([ClassRefLookup]) that the slot accepts. IntelliJ's
 * `CamelHumpMatcher` matches them against the simple and the qualified name, and the best match is first. There
 * are none while the IDE is indexing. In an IDE without the Java plugin there are none, and the field stays a plain
 * text field.
 */
internal class ClassSuggestions(private val project: Project, private val ref: ClassRef) {

    /** The classes that [typed] matches, at most [LIMIT] of them, read in the background. */
    suspend fun matching(typed: String): List<ClassCandidate> = withContext(Dispatchers.Default) {
        val text = typed.trim().removePrefix(":")
        val matcher = CamelHumpMatcher(text, false)
        readAction { ClassRefLookup.candidatesOf(project, org.xdl.ide.classref.ClassRef(ref.supertype, ref.nestedAllowed), matcher, LIMIT) }
            .sortedWith(compareByDescending<ClassCandidate> { maxOf(matcher.matchingDegree(it.simpleName), matcher.matchingDegree(it.qualifiedName)) }
                .thenBy { it.simpleName }.thenBy { it.qualifiedName })
    }

    companion object {
        /** The largest number of suggestions. The user narrows them by typing more of the name. */
        const val LIMIT = 50

        /**
         * Whether a field holding [text] has suggestions. It has them when the user typed the text, which then differs
         * from [committed], or when the user pressed the completion shortcut at it ([invoked]). A field that takes
         * the focus opens no list, since the text of the file gives no suggestions by itself.
         */
        fun wanted(text: String, committed: String, invoked: String?): Boolean = text != committed || text == invoked

        /**
         * Whether the list of the suggestions found shows for [text]. It shows when [wanted] is true and Escape did
         * not close it at [text] ([dismissed]).
         */
        fun shown(text: String, committed: String, invoked: String?, dismissed: String?): Boolean =
            wanted(text, committed, invoked) && text != dismissed

        /** The suggestions of a field of [control], or null when it offers none. */
        fun of(project: Project?, control: xdl.editor.model.Control.Text): ClassSuggestions? {
            val ref = control.classRef ?: return null
            if (project == null || !ClassRefLookup.available()) return null
            return ClassSuggestions(project, ref)
        }
    }
}

/** The number of rows of the list shown at once. The list scrolls through more. */
private const val VISIBLE_ROWS = 10

/** The height that the list allows for each row, in dp, so that it shows [VISIBLE_ROWS] rows before it scrolls. */
private const val ROW_HEIGHT = 24

/**
 * The suggestion list under a field of [fieldWidth], at [fieldHeight] below its top. It shows each class by its
 * simple name with its package beside it, and highlights [active]. The list is not focusable. The field keeps the
 * focus and the keys (Up, Down, Enter, Escape), and a click picks a class.
 */
@Composable
internal fun ClassSuggestionList(
    classes: List<ClassCandidate>,
    active: Int,
    fieldWidth: Dp,
    fieldHeight: Int,
    onPick: (ClassCandidate) -> Unit,
) {
    val listState = rememberLazyListState()
    LaunchedEffect(active) { if (active in classes.indices) listState.scrollToItem(maxOf(0, active - VISIBLE_ROWS + 1).coerceAtMost(active)) }
    Popup(alignment = Alignment.TopStart, offset = IntOffset(0, fieldHeight), properties = PopupProperties(focusable = false)) {
        LazyColumn(
            Modifier.widthIn(min = fieldWidth, max = fieldWidth * 2)
                .heightIn(max = (VISIBLE_ROWS * ROW_HEIGHT).dp)
                .background(JewelTheme.globalColors.panelBackground)
                .border(1.dp, JewelTheme.globalColors.borders.normal),
            state = listState,
        ) {
            itemsIndexed(classes, key = { _, c -> c.qualifiedName }) { i, c ->
                Row(
                    Modifier.fillMaxWidth()
                        .then(if (i == active) Modifier.background(JewelTheme.globalColors.outlines.focused.copy(alpha = 0.25f)) else Modifier)
                        .pointerInput(c) { detectTapGestures(onTap = { onPick(c) }) }
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(c.simpleName, maxLines = 1)
                    if (c.packageName.isNotEmpty()) {
                        Text(c.packageName, color = JewelTheme.globalColors.text.info, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}
