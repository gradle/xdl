package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import org.eclipse.lsp4j.CodeActionKind
import org.eclipse.lsp4j.Diagnostic
import org.eclipse.lsp4j.DiagnosticSeverity
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.TextEdit
import xdl.eval.NamedSchema
import xdl.eval.RegistryBuildResult
import xdl.eval.SchemaRegistry
import xdl.schema.ParseResult as SchemaParseResult
import xdl.schema.Parser as SchemaParser

/**
 * The "Remove duplicate import" action of [DuplicateImportQuickFix] on the warning of a duplicate import, which has no
 * code and which the fix matches by its message.
 */
class DuplicateImportQuickFixSpec : FunSpec({

    val uri = "file:///b.xdls"

    /** The range of the second `import a` of `text`, where a registry build places the warning. */
    val range = Range(Position(3, 0), Position(3, 8))
    val text = "package b\n\nimport a\nimport a\n\nroot T {\n  body {\n    p: Foo\n  }\n}\n"

    fun diag(
        message: String = "duplicate import of package 'a'; first imported at b.xdls:3:1",
        source: String = Diagnostics.SOURCE_XDL_EVAL,
        severity: DiagnosticSeverity = DiagnosticSeverity.Warning,
    ): Diagnostic = Diagnostic(range, message, severity, source)

    test("offers Remove duplicate import, deleting the whole diagnostic line") {
        val d = diag()
        val actions = DuplicateImportQuickFix.actionsFor(uri, d, text)

        actions.size shouldBe 1
        val a = actions.single()
        a.title shouldBe "Remove duplicate import"
        a.kind shouldBe CodeActionKind.QuickFix
        a.diagnostics shouldBe listOf(d)
        a.edit.changes[uri]!!.single() shouldBe TextEdit(Range(Position(3, 0), Position(4, 0)), "")
    }

    test("no action for a non-eval-source diagnostic") {
        DuplicateImportQuickFix.actionsFor(uri, diag(source = Diagnostics.SOURCE_XDLS_PARSE), text) shouldBe emptyList()
    }

    test("no action for an Error-severity diagnostic") {
        DuplicateImportQuickFix.actionsFor(uri, diag(severity = DiagnosticSeverity.Error), text) shouldBe emptyList()
    }

    test("no action for a differently-worded warning") {
        val message = "in root 'T': extensions 'E1' and 'E2' (declared at s.xdls:1:1) both declare block name 'shared'"
        DuplicateImportQuickFix.actionsFor(uri, diag(message = message), text) shouldBe emptyList()
    }

    context("end-to-end: a real duplicate-import warning off SchemaRegistry.build, applied and re-checked") {
        test("end-to-end: fixes a real duplicate-import warning, and re-checking finds none") {
            val aUri = "file:///a.xdls"
            val aText = "package a\n\nrecord Foo {\n  x: Int\n}\n"
            val bUri = "file:///b.xdls"
            val bText = "package b\n\nimport a\nimport a\n\nroot T {\n  body {\n    p: Foo\n  }\n}\n"

            val build = SchemaRegistry.build(listOf(NamedSchema(aUri, aText), NamedSchema(bUri, bText)))
            check(build is RegistryBuildResult.Built) { "registry build failed: $build" }
            val warning = build.registry.warnings().single()
            warning.documentName shouldBe bUri
            warning.message shouldBe "duplicate import of package 'a'; first imported at $bUri:3:1"

            val sourceMap = build.schemaSourceMaps[bUri]!!
            val diagnostic = Diagnostics.fromRegistryWarning(warning, sourceMap)
            diagnostic.severity shouldBe DiagnosticSeverity.Warning
            // The second `import a`.
            diagnostic.range.start.line shouldBe 3

            val actions = DuplicateImportQuickFix.actionsFor(bUri, diagnostic, bText)
            actions.map { it.title } shouldBe listOf("Remove duplicate import")
            val edit = actions.single().edit.changes[bUri]!!.single()

            val applied = bText.substring(0, sourceMap.offsetOfLspPosition(edit.range.start)) +
                edit.newText +
                bText.substring(sourceMap.offsetOfLspPosition(edit.range.end))

            applied shouldBe "package b\n\nimport a\n\nroot T {\n  body {\n    p: Foo\n  }\n}\n"

            val reparsed = SchemaParser.parse(bUri, applied)
            check(reparsed is SchemaParseResult.Valid) { "fixed source failed to parse: $reparsed" }

            val rebuild = SchemaRegistry.build(listOf(NamedSchema(aUri, aText), NamedSchema(bUri, applied)))
            check(rebuild is RegistryBuildResult.Built) { "registry build failed after fix: $rebuild" }
            rebuild.registry.warnings() shouldBe emptyList()
        }

        context("several imports on one line") {
            // A schema can hold several imports on one line; see `DuplicateImportQuickFix`.

            test("end-to-end: shared line, duplicate second — 'import c import a' keeps 'import c'") {
                val aUri = "file:///a.xdls"
                val aText = "package a\n\nrecord Foo {\n  x: Int\n}\n"
                val cUri = "file:///c.xdls"
                val cText = "package c\n\nrecord Bar {\n  y: Int\n}\n"
                val bUri = "file:///b.xdls"
                val bText = "package b\n\nimport a\nimport c import a\n\nroot T {\n  body {\n    p: Foo\n    q: Bar\n  }\n}\n"

                val build = SchemaRegistry.build(listOf(NamedSchema(aUri, aText), NamedSchema(cUri, cText), NamedSchema(bUri, bText)))
                check(build is RegistryBuildResult.Built) { "registry build failed: $build" }
                val warning = build.registry.warnings().single()
                warning.message shouldBe "duplicate import of package 'a'; first imported at $bUri:3:1"

                val sourceMap = build.schemaSourceMaps[bUri]!!
                val diagnostic = Diagnostics.fromRegistryWarning(warning, sourceMap)
                val actions = DuplicateImportQuickFix.actionsFor(bUri, diagnostic, bText)
                val edit = actions.single().edit.changes[bUri]!!.single()

                val applied = bText.substring(0, sourceMap.offsetOfLspPosition(edit.range.start)) +
                    edit.newText +
                    bText.substring(sourceMap.offsetOfLspPosition(edit.range.end))

                applied shouldBe "package b\n\nimport a\nimport c\n\nroot T {\n  body {\n    p: Foo\n    q: Bar\n  }\n}\n"

                val reparsed = SchemaParser.parse(bUri, applied)
                check(reparsed is SchemaParseResult.Valid) { "fixed source failed to parse: $reparsed" }

                val rebuild = SchemaRegistry.build(listOf(NamedSchema(aUri, aText), NamedSchema(cUri, cText), NamedSchema(bUri, applied)))
                check(rebuild is RegistryBuildResult.Built) { "registry build failed after fix: $rebuild" }
                rebuild.registry.warnings() shouldBe emptyList()
            }

            test("end-to-end: shared line, duplicate first — 'import a import d' keeps 'import d'") {
                val aUri = "file:///a.xdls"
                val aText = "package a\n\nrecord Foo {\n  x: Int\n}\n"
                val dUri = "file:///d.xdls"
                val dText = "package d\n\nrecord Baz {\n  z: Int\n}\n"
                val bUri = "file:///b.xdls"
                val bText = "package b\n\nimport a\nimport a import d\n\nroot T {\n  body {\n    p: Foo\n    r: Baz\n  }\n}\n"

                val build = SchemaRegistry.build(listOf(NamedSchema(aUri, aText), NamedSchema(dUri, dText), NamedSchema(bUri, bText)))
                check(build is RegistryBuildResult.Built) { "registry build failed: $build" }
                val warning = build.registry.warnings().single()
                warning.message shouldBe "duplicate import of package 'a'; first imported at $bUri:3:1"

                val sourceMap = build.schemaSourceMaps[bUri]!!
                val diagnostic = Diagnostics.fromRegistryWarning(warning, sourceMap)
                val actions = DuplicateImportQuickFix.actionsFor(bUri, diagnostic, bText)
                val edit = actions.single().edit.changes[bUri]!!.single()

                val applied = bText.substring(0, sourceMap.offsetOfLspPosition(edit.range.start)) +
                    edit.newText +
                    bText.substring(sourceMap.offsetOfLspPosition(edit.range.end))

                applied shouldBe "package b\n\nimport a\nimport d\n\nroot T {\n  body {\n    p: Foo\n    r: Baz\n  }\n}\n"

                val reparsed = SchemaParser.parse(bUri, applied)
                check(reparsed is SchemaParseResult.Valid) { "fixed source failed to parse: $reparsed" }

                val rebuild = SchemaRegistry.build(listOf(NamedSchema(aUri, aText), NamedSchema(dUri, dText), NamedSchema(bUri, applied)))
                check(rebuild is RegistryBuildResult.Built) { "registry build failed after fix: $rebuild" }
                rebuild.registry.warnings() shouldBe emptyList()
            }
        }

        test("end-to-end: duplicate alone on the last line with no trailing newline") {
            val aUri = "file:///a.xdls"
            val aText = "package a\n\nrecord Foo {\n  x: Int\n}\n"
            val bUri = "file:///b.xdls"
            val bText = "package b\n\nimport a\nimport a"

            val build = SchemaRegistry.build(listOf(NamedSchema(aUri, aText), NamedSchema(bUri, bText)))
            check(build is RegistryBuildResult.Built) { "registry build failed: $build" }
            val warning = build.registry.warnings().single()
            warning.message shouldBe "duplicate import of package 'a'; first imported at $bUri:3:1"

            val sourceMap = build.schemaSourceMaps[bUri]!!
            val diagnostic = Diagnostics.fromRegistryWarning(warning, sourceMap)
            val actions = DuplicateImportQuickFix.actionsFor(bUri, diagnostic, bText)
            val edit = actions.single().edit.changes[bUri]!!.single()

            val applied = bText.substring(0, sourceMap.offsetOfLspPosition(edit.range.start)) +
                edit.newText +
                bText.substring(sourceMap.offsetOfLspPosition(edit.range.end))

            applied shouldBe "package b\n\nimport a\n"

            val reparsed = SchemaParser.parse(bUri, applied)
            check(reparsed is SchemaParseResult.Valid) { "fixed source failed to parse: $reparsed" }

            val rebuild = SchemaRegistry.build(listOf(NamedSchema(aUri, aText), NamedSchema(bUri, applied)))
            check(rebuild is RegistryBuildResult.Built) { "registry build failed after fix: $rebuild" }
            rebuild.registry.warnings() shouldBe emptyList()
        }
    }
})
