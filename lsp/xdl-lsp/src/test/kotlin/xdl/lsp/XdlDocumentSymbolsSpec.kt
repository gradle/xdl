package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import org.eclipse.lsp4j.DocumentSymbol
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.SymbolKind
import xdl.data.ParseResult
import xdl.data.Parser

/** The outline of a `.xdl` document, which [XdlDocumentSymbols] builds from its AST. */
class XdlDocumentSymbolsSpec : FunSpec({

    fun build(text: String): List<DocumentSymbol> {
        val parsed = Parser.parse("file:///app.xdl", text)
        check(parsed is ParseResult.Valid) { "test source must parse cleanly" }
        return XdlDocumentSymbols.build(parsed.file, parsed.sourceMap)
    }

    test("top-level body shows as a single Class symbol containing its properties") {
        val symbols = build("javaLib {\n  version 17\n  jvmTarget 21\n}\n")

        val body = symbols.single()
        body.name shouldBe "javaLib"
        body.kind shouldBe SymbolKind.Class
        body.children.map { it.name } shouldBe listOf("version", "jvmTarget")
        body.children.forEach { it.kind shouldBe SymbolKind.Property }
    }

    test("primitive properties carry the literal in the detail field") {
        val symbols = build(
            "t {\n" +
            "  i 17\n" +
            "  s \"hello\"\n" +
            "  b true\n" +
            "  sym :tag\n" +
            "}\n"
        )

        val children = symbols.single().children
        children.map { it.name to it.detail } shouldBe listOf(
            "i" to "17",
            "s" to "\"hello\"",
            "b" to "true",
            "sym" to ":tag",
        )
    }

    test("anonymous-block property flattens into children") {
        val symbols = build(
            "t {\n" +
            "  inner {\n" +
            "    a 1\n" +
            "    b 2\n" +
            "  }\n" +
            "}\n"
        )

        val inner = symbols.single().children.single()
        inner.name shouldBe "inner"
        inner.detail shouldBe null
        inner.children.map { it.name } shouldBe listOf("a", "b")
    }

    test("typed-record value flattens into children with type name in detail") {
        val symbols = build(
            "t {\n" +
            "  p Pizza {\n" +
            "    name \"x\"\n" +
            "  }\n" +
            "}\n"
        )

        val prop = symbols.single().children.single()
        prop.name shouldBe "p"
        prop.detail shouldBe "Pizza"
        prop.children.single().name shouldBe "name"
    }

    test("map value emits one Field child per entry, named by the key text") {
        val symbols = build(
            "versionCatalog {\n" +
            "  libraries [\n" +
            "    groovy-core: { group \"a\" }\n" +
            "    spring-boot: { group \"b\" }\n" +
            "  ]\n" +
            "}\n"
        )

        val libraries = symbols.single().children.single()
        libraries.name shouldBe "libraries"
        libraries.children.map { it.name to it.kind } shouldBe listOf(
            "groovy-core" to SymbolKind.Field,
            "spring-boot" to SymbolKind.Field,
        )
        libraries.children.forEach { it.children.single().name shouldBe "group" }
    }

    test("deep-nest version-catalog example produces a navigable breadcrumb path") {
        // The breadcrumb of a cursor in `ref "groovy"`.
        val text =
            "versionCatalog {\n" +
            "  libraries [\n" +
            "    groovy-core: {\n" +
            "      version { ref \"groovy\" }\n" +
            "    }\n" +
            "  ]\n" +
            "}\n"
        val symbols = build(text)

        fun deepestPath(s: DocumentSymbol): List<String> {
            val first = s.children?.firstOrNull() ?: return listOf(s.name)
            return listOf(s.name) + deepestPath(first)
        }
        deepestPath(symbols.single()) shouldBe listOf(
            "versionCatalog", "libraries", "groovy-core", "version", "ref",
        )
    }

    test("list of records emits indexed Field children; primitive elements are dropped") {
        val symbols = build(
            "t {\n" +
            "  items [\n" +
            "    { id 1 }\n" +
            "    { id 2 }\n" +
            "  ]\n" +
            "  numbers [1, 2, 3]\n" +
            "}\n"
        )

        val items = symbols.single().children[0]
        items.name shouldBe "items"
        items.children.map { it.name } shouldBe listOf("[0]", "[1]")
        items.children.forEach { it.kind shouldBe SymbolKind.Field }

        val numbers = symbols.single().children[1]
        numbers.name shouldBe "numbers"
        numbers.children shouldBe emptyList()
    }

    test("symbol ranges cover the full assignment span; selectionRange covers just the name") {
        val symbols = build("javaLib {\n  version 17\n}\n")

        val body = symbols.single()
        body.range shouldBe Range(Position(0, 0), Position(2, 1))
        body.selectionRange shouldBe Range(Position(0, 0), Position(0, 7))

        val version = body.children.single()
        version.range shouldBe Range(Position(1, 2), Position(1, 12))
        version.selectionRange shouldBe Range(Position(1, 2), Position(1, 9))
    }

    test("a qualified head is named, selected and detailed as written") {
        // See `headRange` in `XdlDocumentSymbols`. The document has a qualified head at each of its two sites, a
        // top-level body and a typed record.
        val body = build("a.T & b.U {\n  special c.Pizza {\n    name \"x\"\n  }\n}\n").single()

        body.name shouldBe "a.T & b.U"
        body.selectionRange shouldBe Range(Position(0, 0), Position(0, 9))
        val special = body.children.single()
        special.detail shouldBe "c.Pizza"
        special.children.map { it.name } shouldBe listOf("name")
    }

    test("empty file yields empty symbol list") {
        build("") shouldBe emptyList()
    }
})
