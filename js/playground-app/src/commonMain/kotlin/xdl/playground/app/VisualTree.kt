package xdl.playground.app

import xdl.editor.model.Node
import xdl.editor.model.TextEdit
import xdl.editor.presentation.ModelRows

// The rules of the Visual pane that are the browser's own. The presentation rules are those of
// `:xdl-editor-presentation` (`docs/specs/visual-editor-ux.md` §9), and `VisualPane` draws the pane.

/**
 * The edits of a plan as one replacement of the range from [start] to [end], end excluded, of the original text by
 * [text]. The page writes a plan with it as one change of the textarea, which native undo takes back in one step.
 */
data class SpanReplacement(val start: Int, val end: Int, val text: String)

/**
 * The [edits] of [original], which do not overlap, folded into the smallest span that covers them, or null for no
 * edits.
 *
 * @throws IndexOutOfBoundsException on the JVM, when an edit of [edits] does not lie in [original].
 */
fun coveringReplacement(original: String, edits: List<TextEdit>): SpanReplacement? {
    if (edits.isEmpty()) return null
    val start = edits.minOf { it.start }
    val end = edits.maxOf { it.end }
    var region = original.substring(start, end)
    for (e in edits.sortedByDescending { it.start }) {
        region = region.substring(0, e.start - start) + e.newText + region.substring(e.end - start)
    }
    return SpanReplacement(start, end, region)
}

/**
 * The range of the new text of an applied plan in the text after [edits], where the caret goes
 * (`docs/specs/visual-editor-ux.md` §2). It is the first text that is not blank that the edits wrote, without the
 * blanks around it. For a plan that writes nothing but blanks, such as one that only deletes, it is an empty range at
 * the first edit. It is null for no edits.
 *
 * Deliberate: the blanks are cut, and the start of the edit is not the caret. The planner inserts a property on a line
 * of its own as a newline and its indent, at the end of the line before it. The start of the edit is then one line
 * above the property.
 */
fun writtenAfter(edits: List<TextEdit>): IntRange? {
    val ordered = edits.sortedBy { it.start }
    val followed = ordered.firstOrNull { it.newText.isNotBlank() } ?: ordered.firstOrNull() ?: return null
    val shift = ordered.takeWhile { it !== followed }.sumOf { it.newText.length - (it.end - it.start) }
    val text = followed.newText
    val first = text.indexOfFirst { !it.isWhitespace() }.coerceAtLeast(0)
    val last = text.indexOfLast { !it.isWhitespace() } + 1
    val start = followed.start + shift + first
    return start until followed.start + shift + maxOf(last, first)
}

/**
 * [names], the display names of [dropped] in its order, with each name in [retyped] marked as an
 * incompatible type.
 */
fun removedNames(dropped: List<String>, names: List<String>, retyped: List<String>): List<String> =
    dropped.zip(names) { name, shown -> if (name in retyped) "$shown (incompatible type)" else shown }

/**
 * The question that the page asks before it applies the plan [label], which removes [dropped] from the file, by display
 * name. It also names [added], the values that the plan leaves for the user to fill in. It is null when the plan
 * removes nothing (`docs/specs/visual-editor-ux.md` §7).
 */
fun confirmText(label: String, dropped: List<String>, added: List<String>): String? {
    if (dropped.isEmpty()) return null
    val parts = listOfNotNull(
        dropped.takeIf { it.isNotEmpty() }?.let { "removes: ${it.joinToString(", ")}" },
        added.takeIf { it.isNotEmpty() }?.let { "needs values for: ${it.joinToString(", ")}" },
    )
    return if (parts.isEmpty()) null else "$label ${parts.joinToString("; ")}. Continue?"
}

/** The keys of the Visual pane, by their DOM `KeyboardEvent.key`, and the timings of the pane. */
object VisualKeys {

    /** The tree key that the DOM `KeyboardEvent.key` [key] stands for. */
    fun treeKey(key: String): ModelRows.Key? = when (key) {
        "ArrowUp" -> ModelRows.Key.UP
        "ArrowDown" -> ModelRows.Key.DOWN
        "ArrowLeft" -> ModelRows.Key.LEFT
        "ArrowRight" -> ModelRows.Key.RIGHT
        "Home" -> ModelRows.Key.HOME
        "End" -> ModelRows.Key.END
        else -> null
    }

    /**
     * The query of speed search after [key], typed while the tree has the focus, or null when [key] is not for search.
     * A letter, a digit or a character of [ModelRows.SEARCH_PUNCTUATION] extends [query]. Backspace removes its last
     * character, and Escape clears it. No key is for search with [shortcut]. With nothing typed, neither are Backspace,
     * Escape and a space.
     *
     * Deliberate: a space with nothing typed starts no query, unlike the other characters of
     * [ModelRows.SEARCH_PUNCTUATION]. Its reason is not recorded.
     */
    fun search(query: String, key: String, shortcut: Boolean): String? = when {
        shortcut -> null
        key == "Escape" -> if (query.isNotEmpty()) "" else null
        key == "Backspace" -> if (query.isNotEmpty()) query.dropLast(1) else null
        key.length == 1 && (key[0].isLetterOrDigit() || key[0] in ModelRows.SEARCH_PUNCTUATION) ->
            if (key == " " && query.isEmpty()) null else query + key
        else -> null
    }

    /** What a key on a focused row does, other than moving. The tree has the focus, not a control in it. */
    enum class RowKey { ENTER, DELETE, DECLARATION }

    /**
     * The row key that a DOM `KeyboardEvent` stands for, or null for any other key (`docs/specs/visual-editor-ux.md`
     * §3a). [ctrlOrMeta] is whether Ctrl or Cmd is down. The row keys are:
     *
     * - Enter opens, closes or enters the row;
     * - Delete and Backspace send the delete of the row;
     * - F12, or B with Ctrl or Cmd, go to the declaration of the row.
     */
    fun rowKey(key: String, ctrlOrMeta: Boolean): RowKey? = when {
        key == "Enter" && !ctrlOrMeta -> RowKey.ENTER
        (key == "Delete" || key == "Backspace") && !ctrlOrMeta -> RowKey.DELETE
        key == "F12" || (ctrlOrMeta && (key == "b" || key == "B")) -> RowKey.DECLARATION
        else -> null
    }

    /** The pause in typing after which a field commits its text. Enter and leaving the field commit at once. */
    const val COMMIT_PAUSE_MS = 800

    /**
     * The time that a changed row stays highlighted after an edit. No code reads it, and the animation of `.pg-vflash`
     * in `index.html` lasts as long.
     */
    const val FLASH_MS = 900
}

/**
 * The layout numbers of the rows of the Visual pane (`docs/specs/visual-editor-ux.md` §11), in CSS pixels, and the
 * width of the name column computed from them. [xdl.editor.presentation.NameColumn] clamps that width.
 */
object VisualLayout {
    const val INDENT = 16
    const val ROW_START = 8
    const val TOGGLE = 12
    const val GAP = 6
    const val ICON = 16
    const val MARKER_SLOT = 24
    const val ROW_END = 8

    /** Where the name of a row starts, after the indent and the toggle, for its docs line and for an add slot. */
    fun textStart(depth: Int): Int = ROW_START + depth * INDENT + TOGGLE + GAP

    /**
     * The width in the name column of [cell] ([ModelRows.nameCells]), whose text [measure] measures. A cell with no
     * name takes the slot of its marker in place of the name.
     */
    fun cellWidth(cell: ModelRows.NameCell, measure: (String) -> Double): Double {
        val start = textStart(cell.depth)
        val text = cell.text ?: return (start + MARKER_SLOT + ROW_END).toDouble()
        val icon = if (cell.kindIcon) GAP + ICON else 0
        val bullet = if (cell.bullet) MARKER_SLOT + GAP else 0
        // The reason for the last 4 pixels is not recorded.
        return start + bullet + measure(text) + icon + ROW_END + 4
    }

    /** The width of the widest cell of [cells] that has a name, or null when none has one. */
    fun widest(cells: List<ModelRows.NameCell>, measure: (String) -> Double): Double? =
        cells.filter { it.text != null }.maxOfOrNull { cellWidth(it, measure) }
}

/**
 * How a field of one line shows a string that can hold line breaks (`docs/specs/visual-editor-ux.md` §5). A break
 * shows as [MARK] in the field and is written back as a break, so that the text is kept through the field. The
 * expanded editor, a text area, shows the breaks as they are.
 */
object LineBreaks {
    const val MARK = "⏎"
    fun show(text: String): String = text.replace("\n", MARK)
    fun read(shown: String): String = shown.replace(MARK, "\n")
}

/** The ranges that the configuration pane marks for the node selected in the Visual pane. */
object TextMarks {

    /**
     * What the configuration pane marks for [node], or null:
     *
     * - the range written in the configuration for [node];
     * - else, for a value that a rule of the configuration supplies (a defaults rule, a preset), the range of that
     *   rule, as a [TextMark.Kind.SOURCE];
     * - else nothing.
     *
     * [document] is the name of the configuration document, which the source of such a rule names. This function
     * clamps the range into a text of [textLength] characters, and an empty range marks nothing.
     *
     * Deliberate: a node not written in the configuration marks nothing, and not its enclosing block. The block
     * does not hold the value, and its mark would say that the value is written there.
     */
    fun forNode(node: Node, document: String, textLength: Int): TextMark? {
        val written = node.written
        val (range, kind) = when {
            written != null -> written to TextMark.Kind.WRITTEN
            node.source?.at?.document == document -> node.source!!.at!!.range to TextMark.Kind.SOURCE
            else -> return null
        }
        val start = range.start.coerceIn(0, textLength)
        val end = range.end.coerceIn(0, textLength)
        return if (start < end) TextMark(start, end, kind) else null
    }
}
