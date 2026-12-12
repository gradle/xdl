package org.xdl.ide

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The text of [source] after a toggle of its line comments. In [source], one `|` marks the caret, or two `|` mark
 * the ends of the selection. The result marks the mapped caret or selection the same way.
 */
private fun toggled(source: String): String {
    val first = source.indexOf('|')
    val second = source.indexOf('|', first + 1).let { if (it < 0) first else it - 1 }
    val text = source.replace("|", "")
    val edits = LineComments.toggle(text, first, second)
    val after = LineComments.apply(text, edits)
    val start = LineComments.mapOffset(first, edits, stickBefore = first != second)
    val end = LineComments.mapOffset(second, edits, stickBefore = false)
    return if (first == second) after.substring(0, start) + "|" + after.substring(start)
    else after.substring(0, start) + "|" + after.substring(start, end) + "|" + after.substring(end)
}

/**
 * The toggle of the plugin's copy of [LineComments], over the cases of the rule that it shares
 * (`docs/specs/editor-line-comments.md` §3).
 */
class LineCommentsTest {

    @Test
    fun `the caret's line is commented at its indent and the caret keeps its place in the text`() {
        assertEquals("a {\n  // na|me \"x\"\n}", toggled("a {\n  na|me \"x\"\n}"))
    }

    @Test
    fun `a commented line loses the marker and one space`() {
        assertEquals("  na|me \"x\"", toggled("  // na|me \"x\""))
        assertEquals("  na|me", toggled("  //na|me"))
        assertEquals("  //ba|nner", toggled("  ////ba|nner"))
    }

    @Test
    fun `selected lines are commented at their smallest indent, blank lines left alone`() {
        assertEquals("|// a {\n//   b 1\n\n// }|", toggled("|a {\n  b 1\n\n}|"))
    }

    @Test
    fun `a selection ending at the start of a line leaves that line out`() {
        assertEquals("|// a 1\n// b 2\n|c 3", toggled("|a 1\nb 2\n|c 3"))
    }

    @Test
    fun `the lines are uncommented only when every non-blank one is commented`() {
        assertEquals("|a 1\n\nb 2|", toggled("|// a 1\n\n// b 2|"))
        assertEquals("|// // a 1\n// b 2|", toggled("|// a 1\nb 2|"))
    }

    @Test
    fun `a doc comment is content, so toggling comments it out and back`() {
        assertEquals("// /// Do|c", toggled("/// Do|c"))
        assertEquals("/// Do|c", toggled("// /// Do|c"))
        assertEquals("|// /// Doc\n// name \"x\"|", toggled("|/// Doc\nname \"x\"|"))
    }

    @Test
    fun `a blank line toggled on its own gains the marker after its indent`() {
        assertEquals("a {\n  // |\n}", toggled("a {\n  |\n}"))
    }

    @Test
    fun `an offset inside removed text moves to where the removal was`() {
        val edits = listOf(LineComments.Edit(2, 5, ""))
        assertEquals(2, LineComments.mapOffset(3, edits, stickBefore = false))
        assertEquals(4, LineComments.mapOffset(7, edits, stickBefore = false))
    }
}
