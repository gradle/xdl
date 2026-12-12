package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.Range

/**
 * The header that [SchemaEditContext] reads from a schema's text, and the place of its import edit. A client applies
 * the edit as it is, so each test asserts the exact range and text. The completion scenarios assert which import an
 * item adds.
 */
class SchemaEditContextSpec : FunSpec({

    test("package only: import is inserted after the package line") {
        val ctx = SchemaEditContext.from("package org.app\nroot T {\n}\n")
        ctx.currentPackage shouldBe "org.app"
        ctx.isForeign("org.lib") shouldBe true
        ctx.isForeign("org.app") shouldBe false
        val edit = ctx.importEdit("org.lib")
        // The end of `package org.app`.
        edit.range shouldBe Range(Position(0, 15), Position(0, 15))
        edit.newText shouldBe "\nimport org.lib"
    }

    test("existing imports: new import goes after the last import line") {
        val ctx = SchemaEditContext.from("package org.app\nimport org.a\nimport org.b\nroot T {\n}\n")
        ctx.isImported("org.a") shouldBe true
        ctx.isImported("org.b") shouldBe true
        ctx.isImported("org.c") shouldBe false
        val edit = ctx.importEdit("org.c")
        edit.range shouldBe Range(Position(2, 12), Position(2, 12)) // the end of `import org.b`
        edit.newText shouldBe "\nimport org.c"
    }

    test("no package and no imports: import is inserted at the top of the file") {
        val ctx = SchemaEditContext.from("record R {\n  x: String\n}\n")
        ctx.currentPackage shouldBe ""
        val edit = ctx.importEdit("org.lib")
        edit.range shouldBe Range(Position(0, 0), Position(0, 0))
        edit.newText shouldBe "import org.lib\n"
    }

    test("leading blank lines and comments are skipped when scanning the header") {
        val ctx = SchemaEditContext.from("\n// a comment\n/// a doc comment\npackage org.app\nimport org.a\n\nrecord R {\n}\n")
        ctx.currentPackage shouldBe "org.app"
        ctx.isImported("org.a") shouldBe true
        ctx.importEdit("org.b").range shouldBe Range(Position(4, 12), Position(4, 12)) // the end of `import org.a`
    }

    test("keyword tolerates tabs / extra whitespace, matching the lexer") {
        val ctx = SchemaEditContext.from("package\torg.app\nimport   org.a\nroot T {\n}\n")
        ctx.currentPackage shouldBe "org.app"
        ctx.isImported("org.a") shouldBe true
        // A word that starts with a keyword is not a header line.
        SchemaEditContext.from("packaged X\n").currentPackage shouldBe ""
    }

    test("whitespace around dots in qualified names is normalized") {
        val ctx = SchemaEditContext.from("package org . app\nimport org . lib\nrecord R {\n}\n")
        ctx.currentPackage shouldBe "org.app"
        ctx.isImported("org.lib") shouldBe true   // otherwise completion adds a second import of `org.lib`
    }

    test("CRLF document: anchor column excludes the CR and the inserted import uses CRLF") {
        val ctx = SchemaEditContext.from("package org.app\r\nroot T {\r\n}\r\n")
        ctx.currentPackage shouldBe "org.app"
        val edit = ctx.importEdit("org.lib")
        edit.range shouldBe Range(Position(0, 15), Position(0, 15)) // the end of `package org.app`, before the CR
        edit.newText shouldBe "\r\nimport org.lib"
    }
})
