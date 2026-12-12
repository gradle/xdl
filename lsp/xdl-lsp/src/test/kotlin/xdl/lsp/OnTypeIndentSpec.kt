package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.TextEdit

/**
 * The indent rule of [OnTypeIndent], and its edits applied as LSP4IJ 0.21 applies them. In the texts,
 * `|` is the caret.
 */
class OnTypeIndentSpec : FunSpec({

    fun indent(textWithCaret: String): String {
        val caret = textWithCaret.indexOf('|')
        require(caret >= 0) { "no caret in $textWithCaret" }
        return OnTypeIndent.indentAt(textWithCaret.removeRange(caret, caret + 1), caret)
    }

    fun offsetOf(text: String, position: Position): Int {
        var start = 0
        repeat(position.line) { start = text.indexOf('\n', start) + 1 }
        return start + position.character
    }

    /**
     * [before] after [typed] went in, with the edits applied and the caret moved as
     * `LSPIJUtils.applyEdits` of LSP4IJ 0.21 moves it. An edit moves the caret by the text it inserts
     * when it starts at or before the caret, measured on the text before any edit.
     */
    fun type(before: String, typed: String = "\n"): String {
        val caret = before.indexOf('|')
        var text = before.removeRange(caret, caret + 1)
        val line = text.substring(0, caret).count { it == '\n' }
        val position = Position(line, caret - text.lastIndexOf('\n', caret - 1) - 1)
        val edits: List<TextEdit> = OnTypeIndent.edits(text, position, typed)
        var newCaret = caret
        for (edit in edits) {
            val start = offsetOf(text, edit.range.start)
            val end = offsetOf(text, edit.range.end)
            val increment = when {
                start > caret -> 0
                caret > end -> end - start
                else -> caret - start
            }
            newCaret += when {
                edit.newText.isEmpty() -> -increment
                start == end -> if (start > caret) 0 else edit.newText.length
                else -> edit.newText.length - increment
            }
            text = text.replaceRange(start, end, edit.newText)
        }
        return text.substring(0, newCaret) + "|" + text.substring(newCaret)
    }

    test("after a brace or a bracket the line goes one level in") {
        indent("app {\n|") shouldBe "  "
        indent("deps [\n|") shouldBe "  "
        indent("app { // opens\n|") shouldBe "  "
        indent("x r\"not a { string\" {\n|") shouldBe "  "
    }

    test("a balanced line and a plain line keep their indent") {
        indent("app { a 1 }\n|") shouldBe ""
        indent("app {\n  a 1\n|") shouldBe "  "
        indent("app {\n  deps [a, b]\n|") shouldBe "  "
        indent("app {\n  a 1\n\n\n|") shouldBe "  "
        indent("|") shouldBe ""
        indent("\n\n|") shouldBe ""
    }

    test("a bracket in a string or in a comment opens nothing") {
        indent("name \"a {\"\n|") shouldBe ""
        indent("name \"a { \\\" {\"\n|") shouldBe ""
        indent("name r\"a {\"\n|") shouldBe ""
        indent("name \"unterminated {\n|") shouldBe ""
        indent("app // { not opened\n|") shouldBe ""
        indent("/// doc {\n|") shouldBe ""
    }

    test("nested levels build on the previous line's indent") {
        indent("app {\n  deps {\n|") shouldBe "    "
        indent("app {\n  deps {\n    groovy {\n|") shouldBe "      "
        indent("app {\n  deps {\n    a 1\n|") shouldBe "    "
        // A line after a line that closes a block.
        indent("app {\n  deps {\n    a 1\n  }\n|") shouldBe "  "
        // A file indented by four spaces, whose indent is kept as written.
        indent("app {\n    deps {\n|") shouldBe "      "
    }

    test("a line starting with a closer goes to the outer level") {
        indent("app {\n|}") shouldBe ""
        indent("app {\n  deps [\n|]") shouldBe "  "
        indent("app {\n  a 1\n|}") shouldBe ""
        indent("app {\n  deps {\n    a 1\n|  }") shouldBe "  "
        indent("app {\n|  }") shouldBe ""
    }

    test("unmatched openers are counted after their own closers") {
        OnTypeIndent.unmatchedOpeners("a { b [ ] }") shouldBe 0
        OnTypeIndent.unmatchedOpeners("} else {") shouldBe 1
        OnTypeIndent.unmatchedOpeners("a { b [") shouldBe 2
        OnTypeIndent.unmatchedOpeners("]") shouldBe 0
    }

    test("Enter indents the new line, whatever indent the client gave it") {
        type("app {\n|") shouldBe "app {\n  |"
        type("app {\n  a { b 1 }\n|") shouldBe "app {\n  a { b 1 }\n  |"
        type("app {\n  a 1\n        |") shouldBe "app {\n  a 1\n  |"
        type("app {\n  deps {\n  |") shouldBe "app {\n  deps {\n    |"
    }

    test("Enter that leaves the new line as it is gives no edit") {
        OnTypeIndent.edits("app {\n  a 1\n  ", Position(2, 2), "\n") shouldBe emptyList()
    }

    test("Enter between an opener and its closer puts the closer on its own line") {
        type("record R {\n|}") shouldBe "record R {\n  |\n}"
        type("app {\n  deps [\n  |]\n}") shouldBe "app {\n  deps [\n    |\n  ]\n}"
        type("app {\n  deps [\n|]\n}") shouldBe "app {\n  deps [\n    |\n  ]\n}"
        type("app {\n  x {\n|  } // end") shouldBe "app {\n  x {\n    |\n  } // end"
    }

    test("Enter before a closer that closes a block opened further up outdents it") {
        type("app {\n  a 1\n  |}") shouldBe "app {\n  a 1\n|}"
    }

    test("a closer typed on a line of its own goes to the outer level") {
        type("app {\n  a 1\n  }|", "}") shouldBe "app {\n  a 1\n}|"
        type("app {\n  deps [\n    a\n    ]|", "]") shouldBe "app {\n  deps [\n    a\n  ]|"
        // A closer after other text is left where it is.
        type("app {\n  a { b 1 }|", "}") shouldBe "app {\n  a { b 1 }|"
    }

    test("Enter in a comment continues it at the indent of its line") {
        // The client indented the new line by two spaces, and the caret is after them.
        type("app {\n  // some\n  |text\n}") shouldBe "app {\n  // some\n  // |text\n}"
        type("/// The name.\n|\nrecord R {}") shouldBe "/// The name.\n/// |\nrecord R {}"
        type("//tight\n|") shouldBe "//tight\n//|"
        type("////  banner\n|") shouldBe "////  banner\n////  |"
    }

    test("Enter in a trailing comment continues it at the indent of the line, not at the comment") {
        type("app {\n  name \"x\" // a\n  |b\n}") shouldBe "app {\n  name \"x\" // a\n  // |b\n}"
    }

    test("the text that Enter moves down into a comment loses its leading blanks") {
        type("// a\n| b") shouldBe "// a\n// |b"
        type("app {\n  // a\n  |   b\n}") shouldBe "app {\n  // a\n  // |b\n}"
    }

    test("Enter before a comment or between its slashes adds no slashes") {
        type("app {\n  name \"x\"\n  |// a\n}") shouldBe "app {\n  name \"x\"\n  |// a\n}"
        type("/\n|/ a") shouldBe "/\n|/ a"
        type("//\n|/ a") shouldBe "//\n|/ a"
    }

    test("slashes inside a string open no comment") {
        type("url \"http://x\n|\"") shouldBe "url \"http://x\n|\""
        type("path \"a\\\"//b\n|\"") shouldBe "path \"a\\\"//b\n|\""
        type("url \"http://x\" // n\n|ote") shouldBe "url \"http://x\" // n\n// |ote"
    }
})
