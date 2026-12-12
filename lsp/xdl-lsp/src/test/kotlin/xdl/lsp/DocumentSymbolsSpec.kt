package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import org.eclipse.lsp4j.DocumentSymbol
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.SymbolKind
import xdl.lsp.support.LspDoc
import xdl.lsp.support.buildIndex
import xdl.schema.ParseResult
import xdl.schema.Parser

/** The outline of a `.xdls` document, with a group for each `with`-clause trait ([SchemaDocumentSymbols]). */
class DocumentSymbolsSpec : FunSpec({

    val mainUri = "file:///s.xdls"

    /**
     * The outline of [uri], with an index built from every document of [docs]. A `with`-clause trait can be declared
     * in another document of the universe.
     */
    fun outline(docs: List<LspDoc>, uri: String = docs.first().uri): List<DocumentSymbol> {
        val index = buildIndex(docs)
        val text = docs.first { it.uri == uri }.text
        val parsed = Parser.parse(uri, text)
        check(parsed is ParseResult.Valid) { "test source must parse cleanly" }
        return SchemaDocumentSymbols.build(parsed.file, parsed.sourceMap, index)
    }

    fun build(text: String): List<DocumentSymbol> = outline(listOf(LspDoc(mainUri, text)))

    test("root with one property") {
        val symbols = build("root JavaLibrary {\n  javaLib {\n    version: Int\n  }\n}\n")

        symbols.size shouldBe 1
        val root = symbols.single()
        root.name shouldBe "JavaLibrary"
        root.kind shouldBe SymbolKind.Class
        root.range shouldBe Range(Position(0, 0), Position(4, 1))
        root.selectionRange shouldBe Range(Position(0, 5), Position(0, 16))
        root.children.size shouldBe 1

        val version = root.children.single()
        version.name shouldBe "version"
        version.kind shouldBe SymbolKind.Property
        version.detail shouldBe "Int"
        version.selectionRange shouldBe Range(Position(2, 4), Position(2, 11))
    }

    test("optional property gets ? in detail") {
        val symbols = build("root T {\n  t {\n    maybe: Int?\n  }\n}\n")
        symbols.single().children.single().detail shouldBe "Int?"
    }

    test("record with multiple properties") {
        val symbols = build(
            "record Library {\n  group: String\n  name: String\n  version: String\n}\n"
        )

        val record = symbols.single()
        record.name shouldBe "Library"
        record.kind shouldBe SymbolKind.Struct
        record.children.map { it.name } shouldBe listOf("group", "name", "version")
        record.children.map { it.detail } shouldBe listOf("String", "String", "String")
    }

    test("trait with properties is rendered as Interface") {
        val symbols = build("trait JvmLibrary {\n  jvmTarget: Int\n}\n")

        val trait = symbols.single()
        trait.kind shouldBe SymbolKind.Interface
        trait.children.single().name shouldBe "jvmTarget"
    }

    test("extension is rendered as Class with body properties") {
        val symbols = build(
            "trait T\n" +
            "extension Dependencies for T {\n" +
            "  dependencies {\n" +
            "    api: String?\n" +
            "  }\n" +
            "}\n"
        )

        symbols.size shouldBe 2
        val ext = symbols[1]
        ext.name shouldBe "Dependencies"
        ext.kind shouldBe SymbolKind.Class
        ext.children.single().name shouldBe "api"
        ext.children.single().detail shouldBe "String?"
    }

    test("type alias has no children") {
        val symbols = build("type LibraryNotation = String | Int\n")

        val alias = symbols.single()
        alias.name shouldBe "LibraryNotation"
        alias.kind shouldBe SymbolKind.TypeParameter
        alias.children shouldBe emptyList()
    }

    test("multi-decl file produces an entry per top-level decl in source order") {
        val symbols = build(
            "root T {\n  t {}\n}\n" +
            "record R { x: Int }\n" +
            "trait Tr\n" +
            "extension E for Tr { e {} }\n" +
            "type A = String\n"
        )

        symbols.map { it.name } shouldBe listOf("T", "R", "Tr", "E", "A")
        symbols.map { it.kind } shouldBe listOf(
            SymbolKind.Class,
            SymbolKind.Struct,
            SymbolKind.Interface,
            SymbolKind.Class,
            SymbolKind.TypeParameter,
        )
    }

    test("root's with-clause trait becomes a group after its own properties") {
        val symbols = build(
            "trait Named {\n" +
            "  name: String\n" +
            "}\n" +
            "root Server with Named {\n" +
            "  server {\n" +
            "    port: Int\n" +
            "  }\n" +
            "}\n"
        )

        val root = symbols[1]
        root.name shouldBe "Server"
        root.children.map { it.name } shouldBe listOf("port", "Named")

        val port = root.children[0]
        port.kind shouldBe SymbolKind.Property
        port.detail shouldBe "Int"
        port.selectionRange shouldBe Range(Position(5, 4), Position(5, 8))

        val refRange = Range(Position(3, 17), Position(3, 22))
        val group = root.children[1]
        group.kind shouldBe SymbolKind.Interface
        group.detail shouldBe null
        group.range shouldBe refRange
        group.selectionRange shouldBe refRange

        val refStart = Range(Position(3, 17), Position(3, 17))
        val inherited = group.children.single()
        inherited.name shouldBe "name"
        inherited.kind shouldBe SymbolKind.Property
        inherited.detail shouldBe "String"
        inherited.range shouldBe refStart
        inherited.selectionRange shouldBe refStart
    }

    test("cross-package trait group carries the declaring package as detail") {
        val symbols = outline(
            listOf(
                LspDoc(
                    "file:///base.xdls",
                    "package com.acme.base\n\ntrait Tagged {\n  tag: String\n}\n",
                ),
                LspDoc(
                    "file:///app.xdls",
                    "package com.acme.app\n\n" +
                    "import com.acme.base\n\n" +
                    "record Endpoint with Tagged {\n" +
                    "  path: String\n" +
                    "}\n",
                ),
            ),
            uri = "file:///app.xdls",
        )

        val record = symbols.single()
        record.name shouldBe "Endpoint"
        record.children.map { it.name } shouldBe listOf("path", "Tagged")

        val refRange = Range(Position(4, 21), Position(4, 27))
        val group = record.children[1]
        group.kind shouldBe SymbolKind.Interface
        group.detail shouldBe "com.acme.base"
        group.range shouldBe refRange
        group.selectionRange shouldBe refRange
        group.children.map { it.name } shouldBe listOf("tag")
        group.children.single().range shouldBe Range(Position(4, 21), Position(4, 21))
    }

    test("trait intersection yields one group per ref, in clause order") {
        val symbols = build(
            "trait A {\n" +
            "  a: Int\n" +
            "}\n" +
            "trait B {\n" +
            "  b: String\n" +
            "}\n" +
            "record R with A & B {\n" +
            "  own: Bool\n" +
            "}\n"
        )

        val record = symbols[2]
        record.children.map { it.name } shouldBe listOf("own", "A", "B")
        record.children[1].range shouldBe Range(Position(6, 14), Position(6, 15))
        record.children[1].children.map { it.name } shouldBe listOf("a")
        record.children[1].children.first().range shouldBe Range(Position(6, 14), Position(6, 14))
        record.children[2].range shouldBe Range(Position(6, 18), Position(6, 19))
        record.children[2].children.map { it.name } shouldBe listOf("b")
        record.children[2].children.first().range shouldBe Range(Position(6, 18), Position(6, 18))
    }

    test("extension groups its with-clause trait but never its for target") {
        val symbols = build(
            "trait Named {\n" +
            "  n: String\n" +
            "}\n" +
            "trait Tagged {\n" +
            "  tag: String\n" +
            "}\n" +
            "extension Metrics with Tagged for Named {\n" +
            "  metrics {\n" +
            "    enabled: Bool\n" +
            "  }\n" +
            "}\n"
        )

        val ext = symbols[2]
        ext.name shouldBe "Metrics"
        ext.children.map { it.name } shouldBe listOf("enabled", "Tagged")
        ext.children[1].range shouldBe Range(Position(6, 23), Position(6, 29))
        ext.children[1].children.map { it.name } shouldBe listOf("tag")
        ext.children[1].children.first().range shouldBe Range(Position(6, 23), Position(6, 23))
    }

    test("inherited properties carry an empty range at the reference start so only the group contains a caret inside the name") {
        val symbols = build(
            "trait Named {\n" +
            "  name: String\n" +
            "  alias: String\n" +
            "}\n" +
            "record R with Named {\n" +
            "  own: Int\n" +
            "}\n"
        )

        val group = symbols[1].children[1]
        group.name shouldBe "Named"
        group.range shouldBe Range(Position(4, 14), Position(4, 19))

        val empty = Range(Position(4, 14), Position(4, 14))
        group.children.map { it.name } shouldBe listOf("name", "alias")
        group.children.map { it.range } shouldBe listOf(empty, empty)
        group.children.map { it.selectionRange } shouldBe listOf(empty, empty)
        group.range.start shouldBe empty.start
        group.range.end.line shouldBe empty.start.line
        (group.range.end.character > empty.start.character) shouldBe true
    }

    test("unresolved with-clause ref yields no group") {
        val symbols = build("record R with Nope {\n  x: Int\n}\n")

        symbols.single().children.map { it.name } shouldBe listOf("x")
    }

    test("with-clause ref naming a non-trait yields no group") {
        val symbols = build(
            "record Base {\n" +
            "  b: Int\n" +
            "}\n" +
            "record R with Base {\n" +
            "  x: Int\n" +
            "}\n"
        )

        symbols[1].children.map { it.name } shouldBe listOf("x")
    }

    test("property-less trait still yields a childless group") {
        val symbols = build(
            "trait Marker\n" +
            "root T with Marker {\n" +
            "  t {\n" +
            "    x: Int\n" +
            "  }\n" +
            "}\n"
        )

        val group = symbols[1].children[1]
        group.name shouldBe "Marker"
        group.kind shouldBe SymbolKind.Interface
        group.range shouldBe Range(Position(1, 12), Position(1, 18))
        group.children shouldBe emptyList()
    }

    test("own properties precede groups and the trait's own outline is unchanged") {
        val symbols = build(
            "trait Named {\n" +
            "  name: String\n" +
            "}\n" +
            "record R with Named {\n" +
            "  first: Int\n" +
            "  second: Bool\n" +
            "}\n"
        )

        val trait = symbols[0]
        trait.children.map { it.name } shouldBe listOf("name")
        trait.children.single().selectionRange shouldBe Range(Position(1, 2), Position(1, 6))

        symbols[1].children.map { it.name } shouldBe listOf("first", "second", "Named")
    }

    test("empty file yields empty list") {
        build("").shouldBe(emptyList())
    }
})
