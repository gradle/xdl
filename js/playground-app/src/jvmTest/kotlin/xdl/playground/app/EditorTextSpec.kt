package xdl.playground.app

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import org.eclipse.lsp4j.CompletionItem
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.TextEdit
import org.eclipse.lsp4j.jsonrpc.messages.Either
import xdl.playground.Diagnostic
import xdl.playground.SemanticTokenSpan

/** An item [label] whose `textEdit` replaces line [line] from character [from] to [to], as in a symbol literal. */
private fun symbolItem(label: String, line: Int, from: Int, to: Int) = CompletionItem(label).apply {
    textEdit = Either.forLeft(TextEdit(Range(Position(line, from), Position(line, to)), label))
}

/** The text and caret arithmetic of `EditorText.kt`, the runs of [highlightSegments] and the [SnippetSession]. */
class EditorTextSpec : StringSpec({
    "wordStart walks identifiers including hyphens" {
        wordStart("  root-wi", 9) shouldBe 2
        wordStart("name value", 4) shouldBe 0
    }

    "wordStart takes a symbol's leading colon only when it starts the symbol" {
        wordStart("mode :fa", 8) shouldBe 5 // a `:` that starts a symbol
        wordStart("key: val", 4) shouldBe 4 // a `:` after an identifier
    }

    "an item's own textEdit decides where it replaces from, wordStart only where it has none" {
        // A cursor after `:a.`, in a symbol literal.
        val text = "t {\n  d :a.\n}\n"
        val cursor = text.indexOf(":a.") + 3
        wordStart(text, cursor) shouldBe cursor
        replaceStart(text, cursor, symbolItem(":a.b", line = 1, from = 4, to = 7)) shouldBe cursor - 3
        replaceStart(text, cursor, CompletionItem(":a.b")) shouldBe cursor
    }

    "the popup filters each item against the text it replaces" {
        val text = "t {\n  d :a.\n}\n"
        val cursor = text.indexOf(":a.") + 3
        val items = listOf(
            symbolItem(":a.b", line = 1, from = 4, to = 7),
            symbolItem("Dep", line = 1, from = 4, to = 7), // a union's record scaffold, with the same range
            CompletionItem("zeta"), // an item with no edit
        )
        filterAndSort(items, text, cursor).map { it.label } shouldBe listOf(":a.b", "zeta")
    }

    "an item's own textEdit decides where it replaces TO, the cursor where it has none" {
        // An item at a dotted head, whose edit runs past the cursor to the end of the name.
        val text = "a.javaLib {\n}\n"
        val cursor = 4 // a.ja|vaLib
        val item = CompletionItem("javaLib").apply {
            textEdit = Either.forLeft(TextEdit(Range(Position(0, 2), Position(0, 9)), "javaLib {\n  \$0\n}"))
            filterText = "javaLib"
        }
        replaceStart(text, cursor, item) shouldBe 2
        replaceEnd(text, cursor, item) shouldBe 9
        replaceEnd(text, cursor, CompletionItem("javaLib")) shouldBe cursor
        // An edit that ends at the cursor, then one that ends before it.
        replaceEnd(text, cursor, symbolItem(":a.b", line = 0, from = 0, to = 4)) shouldBe cursor
        replaceEnd(text, cursor, symbolItem(":a.b", line = 0, from = 0, to = 2)) shouldBe cursor
    }

    "the popup filters an item by its filterText, the label where it has none" {
        val text = "com.ex\n"
        val cursor = 6
        val segment = CompletionItem("example (package)").apply {
            textEdit = Either.forLeft(TextEdit(Range(Position(0, 4), Position(0, 6)), "example."))
            filterText = "example"
        }
        filterAndSort(listOf(segment), text, cursor).map { it.label } shouldBe listOf("example (package)")
        segment.filterText = "other"
        filterAndSort(listOf(segment), text, cursor) shouldBe emptyList()
    }

    "subsequence is case-insensitive and empty-needle-true" {
        subsequence("", "anything") shouldBe true
        subsequence("hrl", "hotReload") shouldBe true
        subsequence("HRL", "hotreload") shouldBe true
        subsequence("xyz", "hotReload") shouldBe false
    }

    "spliceCaret preserves a caret outside the changed region" {
        // A caret in the common prefix.
        spliceCaret("aaa  bbb", "aaa bbb", 2).newCaret shouldBe 2
        // A caret in the common suffix.
        spliceCaret("aaa  bbb", "aaa bbb", 7).newCaret shouldBe 6
        // A caret at the start of the changed text, whose replacement is empty.
        spliceCaret("aaa  bbb", "aaa bbb", 4).newCaret shouldBe 4
    }

    "indentAt returns the leading whitespace of the caret's line" {
        indentAt("a {\n    b\n}", 8) shouldBe "    "
        indentAt("a {\n\tb\n}", 5) shouldBe "\t"
        indentAt("top", 2) shouldBe ""
        // A caret in the middle of the indent.
        indentAt("a {\n    b\n}", 6) shouldBe "  "
    }

    "highlight segments cut at token and diagnostic boundaries, error outranking warning" {
        val text = "abcdefgh"
        val tokens = listOf(SemanticTokenSpan(0, 4, "keyword", 0))
        val diags = listOf(
            Diagnostic("warning", "w", 2, 6),
            Diagnostic("error", "e", 3, 5),
        )
        val segments = highlightSegments(text, tokens, diags)
        segments.joinToString("") { it.text } shouldBe text
        // `d` is in the token, the warning and the error.
        segments.first { it.text == "d" }.classes shouldBe listOf("tok-kw", "pg-sq-error")
        // `c` is in the token and the warning.
        segments.first { it.text == "c" }.classes shouldBe listOf("tok-kw", "pg-sq-warn")
        // `gh` is in none of them.
        segments.first { it.text == "gh" }.classes shouldBe emptyList()
    }

    "zero-width diagnostics squiggle one character" {
        val segments = highlightSegments("abc", emptyList(), listOf(Diagnostic("error", "e", 1, 1)))
        segments.first { it.text == "b" }.classes shouldBe listOf("pg-sq-error")
    }

    "doc comments upgrade to tok-doc via the modifier bit" {
        val segments = highlightSegments(
            "/// doc",
            listOf(SemanticTokenSpan(0, 7, "comment", 2)),
            emptyList(),
        )
        segments.first { it.text == "/// doc" }.classes shouldBe listOf("tok-doc")
    }

    "snippet sessions adjust, advance, and retarget" {
        val session = SnippetSession(listOf(TabStop(1, 5, 9), TabStop(0, 12, 12)), base = 10)
        session.current.start shouldBe 15
        session.current.end shouldBe 19
        session.adjust(changeAt = 16, delta = 2)
        session.current.end shouldBe 21
        session.advance(1) shouldBe true
        session.current.start shouldBe 24 // 10 + 12, shifted by 2
        session.retarget(16) shouldBe true // in the first stop
        session.current.end shouldBe 21
        session.retarget(0) shouldBe false // outside every stop
        session.advance(1) shouldBe true
        session.advance(1) shouldBe false // past the last stop
    }

    "choice stops cycle their alternatives, wrapping both ways" {
        // The stop over `fast` in `mode fast`, as `parseSnippet` gives it.
        val session = SnippetSession(listOf(TabStop(1, 5, 9, listOf("fast", "slow", "off"))), base = 0)
        session.cycle(1) shouldBe "slow"
        session.cycle(1) shouldBe "off"
        session.cycle(1) shouldBe "fast" // past the last alternative
        session.cycle(-1) shouldBe "off" // before the first alternative
        // `off` written over `fast`, with the change at the end of `fast`.
        session.adjust(changeAt = 9, delta = "off".length - "fast".length)
        session.current.start shouldBe 5
        session.current.end shouldBe 8
    }

    "non-choice stops do not cycle" {
        val session = SnippetSession(listOf(TabStop(1, 0, 4)), base = 0)
        session.cycle(1) shouldBe null
        val single = SnippetSession(listOf(TabStop(1, 0, 4, listOf("only"))), base = 0)
        single.cycle(1) shouldBe null
    }
})
