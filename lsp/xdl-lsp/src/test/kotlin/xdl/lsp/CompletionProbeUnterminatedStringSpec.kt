package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf

/**
 * The completion probes, [CompletionContext.probe] and [SchemaCompletionContext.probe], at an unterminated string
 * literal. The probes read where the literal ends from [xdl.text.skipStringLiteral], and whether the cursor is in it
 * from [xdl.lsp.internal.cursorInStringLiteral].
 */
class CompletionProbeUnterminatedStringSpec : FunSpec({

    test("xdl: an unterminated string on an earlier line does not swallow the lines after it") {
        val q = "\""
        val lines = listOf(
            "javaLib {",
            "  path ${q}oops",
            "  version ",
            "}",
            "",
        )
        val text = lines.joinToString("\n")
        val marker = "version "
        val cursor = text.indexOf(marker) + marker.length

        val ctx = CompletionContext.probe(text, cursor)
        val valuePosition = ctx.shouldBeInstanceOf<CompletionContext.ValuePosition>()
        valuePosition.propertyName shouldBe "version"
        val body = valuePosition.body.shouldBeInstanceOf<CompletionContext.TopLevelBody>()
        body.blockName shouldBe "javaLib"
    }

    test("xdls: an unterminated string on an earlier line does not swallow the lines after it") {
        val q = "\""
        val lines = listOf(
            "record Foo {",
            "  bar: String = ${q}oops",
            "}",
            "type U = ",
            "",
        )
        val text = lines.joinToString("\n")
        val marker = "type U = "
        val cursor = text.indexOf(marker) + marker.length

        SchemaCompletionContext.probe(text, cursor).shouldBeInstanceOf<SchemaCompletionContext.TypePosition>()
    }

    test("xdl: the cursor at the end of an unterminated string is still inside it") {
        val q = "\""
        val text = "javaLib {\n  path $q"
        CompletionContext.probe(text, text.length) shouldBe CompletionContext.NotInBody
    }

    test("xdl: the cursor at the newline ending an unterminated string is still inside it") {
        val q = "\""
        val text = "javaLib {\n  path ${q}oops\n  version 1\n}\n"
        val cursor = text.indexOf("oops") + "oops".length  // the offset of the newline that ends the literal

        CompletionContext.probe(text, cursor) shouldBe CompletionContext.NotInBody
    }

    test("xdls: the cursor at the end of an unterminated string is still inside it") {
        val q = "\""
        val text = "type X = $q"

        SchemaCompletionContext.probe(text, text.length) shouldBe SchemaCompletionContext.NotInBody
    }

    test("xdl: the cursor just past a CLOSED string is outside it") {
        val q = "\""
        val text = "javaLib {\n  path ${q}ok$q\n}\n"
        val cursor = text.indexOf("${q}ok$q") + "${q}ok$q".length

        CompletionContext.probe(text, cursor).shouldBeInstanceOf<CompletionContext.TopLevelBody>()
    }
})
