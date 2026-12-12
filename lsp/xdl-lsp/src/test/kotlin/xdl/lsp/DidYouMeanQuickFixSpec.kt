package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import org.eclipse.lsp4j.CodeActionContext
import org.eclipse.lsp4j.CodeActionKind
import org.eclipse.lsp4j.CodeActionParams
import org.eclipse.lsp4j.Diagnostic
import org.eclipse.lsp4j.DiagnosticSeverity
import org.eclipse.lsp4j.DidChangeTextDocumentParams
import org.eclipse.lsp4j.DidOpenTextDocumentParams
import org.eclipse.lsp4j.InitializeParams
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.TextDocumentContentChangeEvent
import org.eclipse.lsp4j.TextDocumentIdentifier
import org.eclipse.lsp4j.TextDocumentItem
import org.eclipse.lsp4j.TextEdit
import org.eclipse.lsp4j.VersionedTextDocumentIdentifier
import xdl.eval.DiagnosticCodes
import xdl.lsp.support.ServerFixture
import java.util.concurrent.TimeUnit

/**
 * The actions of [DidYouMeanQuickFix] on a diagnostic of code [DiagnosticCodes.C_DID_YOU_MEAN], read from its code and
 * its payload, never from its message. One test runs over the wire, on the payload of a rule head that the server
 * reports.
 */
class DidYouMeanQuickFixSpec : FunSpec({

    fun diagnostic(
        message: String,
        suggestions: List<String>,
        range: Range = Range(Position(0, 0), Position(0, 7)),
        source: String = Diagnostics.SOURCE_XDL_EVAL,
        severity: DiagnosticSeverity = DiagnosticSeverity.Error,
        code: String? = DiagnosticCodes.C_DID_YOU_MEAN,
    ): Diagnostic =
        Diagnostic(range, message, severity, source).apply {
            code?.let { setCode(it) }
            data = mapOf("kind" to "suggestions", "suggestions" to suggestions)
        }

    test("single suggestion produces one quickfix replacing the diagnostic range") {
        val diag = diagnostic(
            "'javaLibrary' is not a valid root; did you mean 'javaLib'?",
            listOf("javaLib"),
            Range(Position(0, 0), Position(0, 11)),
        )

        val actions = DidYouMeanQuickFix.actionsFor("file:///app.xdl", diag)

        actions.size shouldBe 1
        val action = actions.single()
        action.title shouldBe "Replace with 'javaLib'"
        action.kind shouldBe CodeActionKind.QuickFix
        action.diagnostics shouldBe listOf(diag)
        action.edit.changes shouldBe mapOf(
            "file:///app.xdl" to listOf(TextEdit(Range(Position(0, 0), Position(0, 11)), "javaLib"))
        )
    }

    test("multiple suggestions produce one quickfix per candidate") {
        val diag = diagnostic("unknown property 'a'; did you mean one of 'b', 'c'?", listOf("b", "c"))

        val actions = DidYouMeanQuickFix.actionsFor("file:///app.xdl", diag)

        actions.map { it.title } shouldBe listOf("Replace with 'b'", "Replace with 'c'")
        actions.map { it.kind }.distinct() shouldBe listOf(CodeActionKind.QuickFix)
    }

    test("diagnostic without the code yields no actions") {
        val diag = diagnostic("type mismatch: expected Int, got String", emptyList(), code = null)
        DidYouMeanQuickFix.actionsFor("file:///app.xdl", diag) shouldBe emptyList()
    }

    test("diagnostic with the code but no data yields no actions") {
        val diag = Diagnostic(
            Range(Position(0, 0), Position(0, 7)),
            "'javaLibrary' is not a valid root; did you mean 'javaLib'?",
            DiagnosticSeverity.Error,
            Diagnostics.SOURCE_XDL_EVAL,
        ).apply { setCode(DiagnosticCodes.C_DID_YOU_MEAN) }
        DidYouMeanQuickFix.actionsFor("file:///app.xdl", diag) shouldBe emptyList()
    }

    test("non-eval-source diagnostics produce no actions even with matching code and data") {
        val diag = diagnostic(
            "made-up error; did you mean 'foo'?", listOf("foo"),
            Range(Position(1, 2), Position(1, 9)), source = "some-other-source",
        )
        DidYouMeanQuickFix.actionsFor("file:///x.xdl", diag) shouldBe emptyList()
    }

    test("warning-severity diagnostics produce no actions even with matching code and data") {
        val diag = diagnostic(
            "unknown property 'a'; did you mean 'b'?", listOf("b"),
            severity = DiagnosticSeverity.Warning,
        )
        DidYouMeanQuickFix.actionsFor("file:///app.xdl", diag) shouldBe emptyList()
    }

    test("quickfix edit uses the diagnostic's range exactly") {
        val range = Range(Position(3, 14), Position(3, 21))
        val diag = diagnostic("unknown property 'verzion'; did you mean 'version'?", listOf("version"), range)

        val edit = DidYouMeanQuickFix.actionsFor("file:///app.xdl", diag).single().edit
        val textEdits = edit.changes["file:///app.xdl"]!!
        textEdits.single().range shouldBe range
        textEdits.single().newText shouldBe "version"
    }

    test("range-bound refinement suggestion produces a quickfix that replaces the literal") {
        val range = Range(Position(1, 7), Position(1, 12))
        val diag = diagnostic(
            "value does not satisfy refinement 'Port': expected it in 1..65535; did you mean '65535'?",
            listOf("65535"), range,
        )
        val action = DidYouMeanQuickFix.actionsFor("file:///app.xdl", diag).single()
        action.title shouldBe "Replace with '65535'"
        action.edit.changes["file:///app.xdl"]!!.single() shouldBe TextEdit(range, "65535")
    }

    test("symbol-set refinement suggestion preserves the leading colon when replacing") {
        val range = Range(Position(3, 7), Position(3, 10))
        val diag = diagnostic(
            "value does not satisfy refinement 'Mode': expected it in [:on, :off, :auto]; did you mean ':on'?",
            listOf(":on"), range,
        )
        val action = DidYouMeanQuickFix.actionsFor("file:///app.xdl", diag).single()
        action.title shouldBe "Replace with ':on'"
        action.edit.changes["file:///app.xdl"]!!.single() shouldBe TextEdit(range, ":on")
    }

    test("a qualified block name at a rule head is replaced by the declared name, which resolves") {
        // The server reports the head through `unknownAbsolute` in `DefaultsEntryResolver.kt` of `:xdl-defaults`.
        ServerFixture().use { fx ->
            fx.serverProxy.initialize(InitializeParams()).get(5, TimeUnit.SECONDS)

            for ((uri, text) in listOf(
                "file:///a.xdls" to "package a\n\nroot JavaLibrary {\n  javaLib {\n    version: String?\n  }\n}\n",
                "file:///host.xdls" to "root Host {\n  host {\n    defaults: [default]?\n  }\n}\n",
            )) {
                fx.serverProxy.textDocumentService.didOpen(
                    DidOpenTextDocumentParams(TextDocumentItem(uri, "xdls", 1, text))
                )
                fx.client.awaitPublishCount(uri, 1) shouldBe emptyList()
            }

            val xdlUri = "file:///app.xdl"
            fx.serverProxy.textDocumentService.didOpen(
                DidOpenTextDocumentParams(
                    TextDocumentItem(xdlUri, "xdl", 1, "host {\n  defaults [\n    a.javaLib { version \"1\" }\n  ]\n}\n")
                )
            )
            val unknown = fx.client.awaitPublishCount(xdlUri, 1)
                .single { it.code?.left == DiagnosticCodes.C_DID_YOU_MEAN }
            Diagnostics.messageText(unknown) shouldBe
                "unknown target 'a.javaLib' in a defaults rule; a qualified rule head names a declaration by its declared name; did you mean 'a.JavaLibrary'?"

            val actions = fx.serverProxy.textDocumentService.codeAction(
                CodeActionParams(TextDocumentIdentifier(xdlUri), unknown.range, CodeActionContext(listOf(unknown)))
            ).get(5, TimeUnit.SECONDS).map { it.right }.filter { it.title.startsWith("Replace with ") }
            actions.map { it.title } shouldBe listOf("Replace with 'a.JavaLibrary'")

            actions.single().edit.changes[xdlUri]!!.single() shouldBe
                TextEdit(Range(Position(2, 4), Position(2, 13)), "a.JavaLibrary")
            fx.serverProxy.textDocumentService.didChange(
                DidChangeTextDocumentParams(
                    VersionedTextDocumentIdentifier(xdlUri, 2),
                    listOf(TextDocumentContentChangeEvent("host {\n  defaults [\n    a.JavaLibrary { version \"1\" }\n  ]\n}\n")),
                )
            )
            fx.client.awaitPublishCount(xdlUri, 2) shouldBe emptyList()
        }
    }
})
