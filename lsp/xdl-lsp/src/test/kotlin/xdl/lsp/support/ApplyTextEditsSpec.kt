package xdl.lsp.support

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.TextEdit

/** The application of an edit list by [applyTextEdits], as the LSP 3.17 specification says a client applies one. */
class ApplyTextEditsSpec : FunSpec({

    fun insert(line: Int, character: Int, text: String) = TextEdit(Range(Position(line, character), Position(line, character)), text)

    test("edits apply against the original text, whatever their order in the list") {
        val edits = listOf(
            insert(1, 0, "  c 3\n"),
            TextEdit(Range(Position(0, 4), Position(0, 5)), "z"),
        )

        applyTextEdits("t { a\n}\n", edits) shouldBe "t { z\n  c 3\n}\n"
    }

    test("edits at one offset are inserted in the order of the list") {
        val edits = listOf(insert(1, 0, "  a 1\n"), insert(1, 0, "  b 2\n"))

        applyTextEdits("t {\n}\n", edits) shouldBe "t {\n  a 1\n  b 2\n}\n"
    }
})
