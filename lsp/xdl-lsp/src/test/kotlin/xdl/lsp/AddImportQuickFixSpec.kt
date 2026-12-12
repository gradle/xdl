package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import org.eclipse.lsp4j.CodeActionKind
import org.eclipse.lsp4j.Diagnostic
import org.eclipse.lsp4j.DiagnosticSeverity
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.TextEdit
import xdl.eval.DiagnosticCodes
import xdl.eval.NamedSchema
import xdl.eval.RegistryBuildResult
import xdl.eval.SchemaRegistry
import xdl.lsp.support.LspDoc
import xdl.lsp.support.buildIndex
import xdl.schema.ParseResult as SchemaParseResult
import xdl.schema.Parser as SchemaParser

/**
 * The "Add import" action of [AddImportQuickFix] on an unresolved reference in a schema. The fix reads the name from
 * the payload of the diagnostic, never from its message.
 */
class AddImportQuickFixSpec : FunSpec({

    val uri = "file:///app.xdls"
    val range = Range(Position(2, 7), Position(2, 14))

    fun diag(
        name: String,
        message: String = "unresolved reference '$name'",
        source: String = Diagnostics.SOURCE_XDL_EVAL,
        severity: DiagnosticSeverity = DiagnosticSeverity.Error,
        code: String? = DiagnosticCodes.R_UNRESOLVED_REFERENCE,
    ): Diagnostic =
        Diagnostic(range, message, severity, source).apply {
            code?.let { setCode(it) }
            data = mapOf("kind" to "unresolved-reference", "name" to name)
        }

    val producer = LspDoc("file:///other.xdls", "package org.other\nrecord Library {\n  name: String\n}\n")
    fun indexWith(vararg docs: LspDoc) = buildIndex(docs.toList())

    test("offers Add import for an unresolved name found in exactly one foreign package") {
        val text = "package org.app\nrecord Config {\n  lib: Library\n}\n"
        val d = diag("Library")
        val actions = AddImportQuickFix.actionsFor(uri, d, indexWith(producer), text)

        actions.size shouldBe 1
        val a = actions.single()
        a.title shouldBe "Add import org.other"
        a.kind shouldBe CodeActionKind.QuickFix
        a.diagnostics shouldBe listOf(d)
        // Column 15 is the end of the `package` line.
        a.edit.changes[uri]!!.single() shouldBe TextEdit(Range(Position(0, 15), Position(0, 15)), "\nimport org.other")
    }

    test("no action when the name is unknown everywhere") {
        AddImportQuickFix.actionsFor(uri, diag("Nope"), indexWith(producer), "package org.app\n") shouldBe emptyList()
    }

    test("no action when the simple name is ambiguous across packages") {
        val a = LspDoc("file:///a.xdls", "package a\nrecord Dup {\n  x: String\n}\n")
        val b = LspDoc("file:///b.xdls", "package b\nrecord Dup {\n  x: String\n}\n")
        AddImportQuickFix.actionsFor(uri, diag("Dup"), indexWith(a, b), "package app\n") shouldBe emptyList()
    }

    test("no action when the decl is in the default (empty) package") {
        val d = LspDoc("file:///d.xdls", "record Bare {\n  x: String\n}\n")
        AddImportQuickFix.actionsFor(uri, diag("Bare"), indexWith(d), "package app\n") shouldBe emptyList()
    }

    test("no action for a qualified unresolved reference") {
        AddImportQuickFix.actionsFor(
            uri, diag("org.other.Library", message = "unresolved reference 'org.other.Library'"),
            indexWith(producer), "package app\n",
        ) shouldBe emptyList()
    }

    test("no action when the package is already imported") {
        val text = "package org.app\nimport org.other\nrecord Config {\n  lib: Library\n}\n"
        AddImportQuickFix.actionsFor(uri, diag("Library"), indexWith(producer), text) shouldBe emptyList()
    }

    test("no action for a non-eval-source diagnostic") {
        AddImportQuickFix.actionsFor(
            uri, diag("Library", source = Diagnostics.SOURCE_XDLS_PARSE), indexWith(producer), "package org.app\n",
        ) shouldBe emptyList()
    }

    test("no action for a warning-severity diagnostic") {
        AddImportQuickFix.actionsFor(
            uri, diag("Library", severity = DiagnosticSeverity.Warning), indexWith(producer), "package org.app\n",
        ) shouldBe emptyList()
    }

    test("no action without the code") {
        AddImportQuickFix.actionsFor(uri, diag("Library", code = null), indexWith(producer), "package org.app\n") shouldBe emptyList()
    }

    test("no action when the code is present but data is absent") {
        val d = Diagnostic(range, "unresolved reference 'Library'", DiagnosticSeverity.Error, Diagnostics.SOURCE_XDL_EVAL)
            .apply { setCode(DiagnosticCodes.R_UNRESOLVED_REFERENCE) }
        AddImportQuickFix.actionsFor(uri, d, indexWith(producer), "package org.app\n") shouldBe emptyList()
    }

    test("a `for` target naming a foreign-package EXTENSION offers Add import, and applying it builds clean") {
        // With the import, the registry resolves the declared name of an extension as it resolves a record's
        // (`docs/specs/extension-targets.md` §2.2).
        val libUri = "file:///lib.xdls"
        val libText = """
            package org.lib

            trait Anchor

            extension Dependencies for Anchor {
              dependencies {
                api: Int
              }
            }
        """.trimIndent() + "\n"
        val appUri = "file:///app.xdls"
        val appText = """
            package org.app

            extension Snapshots for Dependencies {
              snapshots {
                repo: String
              }
            }
        """.trimIndent() + "\n"

        fun buildErrors(app: String): List<Diagnostic> {
            val result = SchemaRegistry.build(listOf(NamedSchema(libUri, libText), NamedSchema(appUri, app)))
            val sourceMap = (SchemaParser.parse(appUri, app) as SchemaParseResult.Valid).sourceMap
            return when (result) {
                is RegistryBuildResult.Built -> emptyList()
                is RegistryBuildResult.Errors ->
                    result.errors.map { Diagnostics.fromEvalError(it, sourceMap) }
            }
        }

        val d = buildErrors(appText).single()
        Diagnostics.messageText(d) shouldBe "unresolved reference 'Dependencies'"

        val action = AddImportQuickFix
            .actionsFor(appUri, d, indexWith(LspDoc(libUri, libText), LspDoc(appUri, appText)), appText)
            .single()
        action.title shouldBe "Add import org.lib"

        val edit = action.edit.changes[appUri]!!.single()
        // The end of the `package` line.
        edit.range shouldBe Range(Position(0, 15), Position(0, 15))
        val lines = appText.lines().toMutableList()
        lines[0] = lines[0].substring(0, edit.range.start.character) + edit.newText +
            lines[0].substring(edit.range.end.character)
        val fixed = lines.joinToString("\n")

        fixed shouldBe "package org.app\nimport org.lib\n\nextension Snapshots for Dependencies {\n" +
            "  snapshots {\n    repo: String\n  }\n}\n"
        buildErrors(fixed) shouldBe emptyList()
    }
})
