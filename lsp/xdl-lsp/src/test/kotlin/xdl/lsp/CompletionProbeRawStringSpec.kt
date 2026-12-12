package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf

/**
 * The completion probes, [CompletionContext.probe] and [SchemaCompletionContext.probe], after a raw string that ends
 * in a backslash, such as `r"end\"` (`README.md`, "Raw Strings").
 */
class CompletionProbeRawStringSpec : FunSpec({

    test("xdl: cursor after a property name that follows a backslash-ending raw string value probes ValuePosition") {
        val q = "\""
        val bs = "\\"
        val lines = listOf(
            "javaLib {",
            "  path r$q" + "C:$bs" + "dir$bs$q",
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

    test("xdls: cursor at a type position that follows a backslash-ending raw string default probes TypePosition") {
        val q = "\""
        val bs = "\\"
        val lines = listOf(
            "record Foo {",
            "  bar: String = r$q" + "end$bs$q",
            "}",
            "type U = ",
            "",
        )
        val text = lines.joinToString("\n")
        val marker = "type U = "
        val cursor = text.indexOf(marker) + marker.length

        SchemaCompletionContext.probe(text, cursor).shouldBeInstanceOf<SchemaCompletionContext.TypePosition>()
    }
})
