package xdl.lsp

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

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

/** What the new line starts with after Enter at the `|` of [source]. */
private fun continued(source: String): String? =
    LineComments.continuation(source.replace("|", ""), source.indexOf('|'))

/** The toggle and the Enter continuation of [LineComments]. */
class LineCommentsSpec : StringSpec({
    "the caret's line is commented at its indent and the caret keeps its place in the text" {
        toggled("a {\n  na|me \"x\"\n}") shouldBe "a {\n  // na|me \"x\"\n}"
    }

    "a commented line loses the marker and one space" {
        toggled("  // na|me \"x\"") shouldBe "  na|me \"x\""
        toggled("  //na|me") shouldBe "  na|me"
        toggled("  ////ba|nner") shouldBe "  //ba|nner"
    }

    "selected lines are commented at their smallest indent, blank lines left alone" {
        toggled("|a {\n  b 1\n\n}|") shouldBe "|// a {\n//   b 1\n\n// }|"
    }

    "a selection ending at the start of a line leaves that line out" {
        toggled("|a 1\nb 2\n|c 3") shouldBe "|// a 1\n// b 2\n|c 3"
    }

    "the lines are uncommented only when every non-blank one is commented" {
        toggled("|// a 1\n\n// b 2|") shouldBe "|a 1\n\nb 2|"
        toggled("|// a 1\nb 2|") shouldBe "|// // a 1\n// b 2|"
    }

    "a doc comment is content, so toggling comments it out and back" {
        toggled("/// Do|c") shouldBe "// /// Do|c"
        toggled("// /// Do|c") shouldBe "/// Do|c"
        toggled("|/// Doc\nname \"x\"|") shouldBe "|// /// Doc\n// name \"x\"|"
    }

    "a blank line toggled on its own gains the marker after its indent" {
        toggled("a {\n  |\n}") shouldBe "a {\n  // |\n}"
    }

    "Enter in a comment continues it with its own slashes and spacing" {
        continued("  // some| text") shouldBe "// "
        continued("/// Doc| text") shouldBe "/// "
        continued("//tight|") shouldBe "//"
        continued("////  banner|") shouldBe "////  "
        continued("name \"x\" // tra|iling") shouldBe "// "
    }

    "only spacing before the caret is carried" {
        continued("//| text") shouldBe "//"
    }

    "Enter outside a comment, or inside its slashes, does not continue it" {
        continued("name \"x\"|") shouldBe null
        continued("name| // later") shouldBe null
        continued("/|/ text") shouldBe null
        continued("//|/ text") shouldBe null
    }

    "slashes inside a string open no comment" {
        continued("url \"http://ex|ample\"") shouldBe null
        continued("path \"a\\\"//b|\"") shouldBe null
        continued("re r\"\\\\\" // af|ter") shouldBe "// "
        continued("url \"http://x\" // n|ote") shouldBe "// "
    }

    "an offset inside removed text moves to where the removal was" {
        val edits = listOf(LineComments.Edit(2, 5, ""))
        LineComments.mapOffset(3, edits, stickBefore = false) shouldBe 2
        LineComments.mapOffset(7, edits, stickBefore = false) shouldBe 4
    }
})
