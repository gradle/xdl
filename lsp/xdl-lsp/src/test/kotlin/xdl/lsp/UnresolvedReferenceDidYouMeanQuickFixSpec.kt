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
import xdl.eval.DiagnosticData
import xdl.eval.EvalError
import xdl.lsp.support.LspDoc
import xdl.lsp.support.buildIndex
import xdl.text.SourceMap

/**
 * The actions on an unresolved reference of a schema ([DiagnosticCodes.R_UNRESOLVED_REFERENCE]) whose payload
 * carries suggestions: a `Replace with '<candidate>'` of [DidYouMeanQuickFix] for each suggestion, beside the
 * `Add import` of [AddImportQuickFix]. Each fix reads the code and the payload, not the message, and neither depends
 * on the other.
 */
class UnresolvedReferenceDidYouMeanQuickFixSpec : FunSpec({

    val uri = "file:///app.xdls"
    val range = Range(Position(1, 16), Position(1, 35))

    fun diag(
        name: String,
        suggestions: List<String>,
        message: String = "unresolved reference '$name'" +
            (if (suggestions.isEmpty()) "" else "; did you mean '${suggestions.first()}'?"),
        source: String = Diagnostics.SOURCE_XDL_EVAL,
        severity: DiagnosticSeverity = DiagnosticSeverity.Error,
        code: String? = DiagnosticCodes.R_UNRESOLVED_REFERENCE,
    ): Diagnostic =
        Diagnostic(range, message, severity, source).apply {
            code?.let { setCode(it) }
            data = buildMap<String, Any> {
                put("kind", "unresolved-reference")
                put("name", name)
                if (suggestions.isNotEmpty()) put("suggestions", suggestions)
            }
        }

    test("a with-clause typo offers Replace with the suggested trait over the reference's range") {
        val d = diag("DefaultsContributor", listOf("Defaults"))

        val actions = DidYouMeanQuickFix.actionsFor(uri, d)

        actions.size shouldBe 1
        val a = actions.single()
        a.title shouldBe "Replace with 'Defaults'"
        a.kind shouldBe CodeActionKind.QuickFix
        a.diagnostics shouldBe listOf(d)
        a.edit.changes[uri]!!.single() shouldBe TextEdit(range, "Defaults")
    }

    test("several suggestions produce one action each, in the message's order") {
        val actions = DidYouMeanQuickFix.actionsFor(uri, diag("Componet", listOf("Component", "Compound")))
        actions.map { it.title } shouldBe listOf("Replace with 'Component'", "Replace with 'Compound'")
    }

    test("an unresolved reference with no suggestions offers no Replace-with action") {
        DidYouMeanQuickFix.actionsFor(uri, diag("NotARealType", emptyList())) shouldBe emptyList()
    }

    test("a name that is both importable and a near miss offers Add import AND Replace with") {
        // `Libary` is a near miss of the document's `Library`, and the name of a record of `org.other`.
        val text = "package org.app\nrecord Config {\n  lib: Libary\n}\nrecord Library {\n  name: String\n}\n"
        val producer = LspDoc("file:///other.xdls", "package org.other\nrecord Libary {\n  name: String\n}\n")
        val d = diag("Libary", listOf("Library"))

        val addImport = AddImportQuickFix.actionsFor(uri, d, buildIndex(listOf(producer)), text)
        val replaceWith = DidYouMeanQuickFix.actionsFor(uri, d)

        addImport.map { it.title } shouldBe listOf("Add import org.other")
        replaceWith.map { it.title } shouldBe listOf("Replace with 'Library'")
    }

    test("AddImportQuickFix still reads the name off a payload that also carries suggestions") {
        val producer = LspDoc("file:///other.xdls", "package org.other\nrecord Library {\n  name: String\n}\n")
        Diagnostics.readUnresolvedReference(diag("Library", listOf("Librari")).data) shouldBe "Library"
        AddImportQuickFix.actionsFor(
            uri, diag("Library", listOf("Librari")), buildIndex(listOf(producer)),
            "package org.app\nrecord Config {\n  lib: Library\n}\n",
        ).map { it.title } shouldBe listOf("Add import org.other")
    }

    test("no Replace-with action for a warning-severity or foreign-source unresolved reference") {
        DidYouMeanQuickFix.actionsFor(uri, diag("X", listOf("Y"), severity = DiagnosticSeverity.Warning)) shouldBe emptyList()
        DidYouMeanQuickFix.actionsFor(uri, diag("X", listOf("Y"), source = Diagnostics.SOURCE_XDLS_PARSE)) shouldBe emptyList()
        DidYouMeanQuickFix.actionsFor(uri, diag("X", listOf("Y"), code = null)) shouldBe emptyList()
    }

    test("the published payload carries name plus suggestions, and omits the key when there are none") {
        val sourceMap = SourceMap.build("root T with DefaultsContributor {\n}\n")
        fun payloadFor(data: DiagnosticData): Map<*, *> =
            Diagnostics.fromEvalError(
                EvalError(
                    loc = 16,
                    endLoc = 35,
                    documentName = "app.xdls",
                    message = "unresolved reference 'DefaultsContributor'",
                    code = DiagnosticCodes.R_UNRESOLVED_REFERENCE,
                    data = data,
                ),
                sourceMap,
            ).data as Map<*, *>

        payloadFor(DiagnosticData.UnresolvedReference("DefaultsContributor", listOf("Defaults"))) shouldBe
            mapOf("kind" to "unresolved-reference", "name" to "DefaultsContributor", "suggestions" to listOf("Defaults"))
        payloadFor(DiagnosticData.UnresolvedReference("DefaultsContributor")) shouldBe
            mapOf("kind" to "unresolved-reference", "name" to "DefaultsContributor")
    }
})
