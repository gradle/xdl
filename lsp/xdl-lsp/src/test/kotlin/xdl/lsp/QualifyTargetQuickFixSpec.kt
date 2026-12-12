package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import org.eclipse.lsp4j.CodeAction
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
 * [QualifyTargetQuickFix], the fix of an ambiguous head, which reads [DiagnosticCodes.C_AMBIGUOUS_TARGET] and its
 * [xdl.eval.DiagnosticData.Suggestions] payload. [DidYouMeanQuickFixSpec] tests the checks of the source and the
 * severity, which the two fixes share.
 */
class QualifyTargetQuickFixSpec : FunSpec({

    fun diagnostic(
        candidates: List<String>,
        range: Range = Range(Position(2, 4), Position(2, 10)),
        code: String? = DiagnosticCodes.C_AMBIGUOUS_TARGET,
        withData: Boolean = true,
    ): Diagnostic =
        Diagnostic(
            range,
            "ambiguous target 'widget' in a defaults rule; it matches " +
                candidates.joinToString(", ") + " — qualify the name to disambiguate",
            DiagnosticSeverity.Error,
            Diagnostics.SOURCE_XDL_EVAL,
        ).apply {
            code?.let { setCode(it) }
            if (withData) data = mapOf("kind" to "suggestions", "suggestions" to candidates)
        }

    test("one action per matched declaration, replacing the diagnostic's own range with its qname") {
        val range = Range(Position(5, 6), Position(5, 12))
        val diag = diagnostic(listOf("x.widget", "x.widgetE", "x.widgetT"), range)

        val actions = QualifyTargetQuickFix.actionsFor("file:///s.xdl", diag)

        actions.map { it.title } shouldBe listOf(
            "Qualify as 'x.widget'", "Qualify as 'x.widgetE'", "Qualify as 'x.widgetT'",
        )
        actions.map { it.kind }.distinct() shouldBe listOf(CodeActionKind.QuickFix)
        actions.forEach { it.diagnostics shouldBe listOf(diag) }
        actions.map { it.edit.changes["file:///s.xdl"]!!.single() } shouldBe listOf(
            TextEdit(range, "x.widget"), TextEdit(range, "x.widgetE"), TextEdit(range, "x.widgetT"),
        )
    }

    test("a diagnostic this fix does not own, or one with no candidate, yields no actions") {
        val declined = mapOf(
            "a did-you-mean" to diagnostic(listOf("javaLib"), code = DiagnosticCodes.C_DID_YOU_MEAN),
            "no code" to diagnostic(listOf("a.Dup"), code = null),
            "no payload" to diagnostic(listOf("a.Dup"), withData = false),
            "no candidates" to diagnostic(emptyList()),
        )

        declined.mapValues { (_, diag) -> QualifyTargetQuickFix.actionsFor("file:///s.xdl", diag) } shouldBe
            declined.mapValues { emptyList<CodeAction>() }
    }

    test("the server's own ambiguity diagnostic offers one Qualify-as action per candidate") {
        // Over the LSP connection, for two facts that a hand-built diagnostic does not show. The server publishes the
        // code and the payload, and `Coordinator.computeCodeActions` calls this fix.
        ServerFixture().use { fx ->
            fx.serverProxy.initialize(InitializeParams()).get(5, TimeUnit.SECONDS)

            // Two packages that declare one simple name, `Dep`.
            for ((uri, text) in listOf(
                "file:///a.xdls" to "package a\n\nrecord Dep {\n  version: String?\n}\n",
                "file:///b.xdls" to "package b\n\nrecord Dep {\n  version: String?\n}\n",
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
                    TextDocumentItem(xdlUri, "xdl", 1, "host {\n  defaults [\n    Dep { version \"1\" }\n  ]\n}\n")
                )
            )
            val ambiguous = fx.client.awaitPublishCount(xdlUri, 1)
                .single { it.code?.left == DiagnosticCodes.C_AMBIGUOUS_TARGET }

            val actions = fx.serverProxy.textDocumentService.codeAction(
                CodeActionParams(TextDocumentIdentifier(xdlUri), ambiguous.range, CodeActionContext(listOf(ambiguous)))
            ).get(5, TimeUnit.SECONDS)

            // The range also offers refactors, such as `Compose as 'append'`, which the filter leaves out.
            actions.map { it.right.title }.filter { it.startsWith("Qualify as ") } shouldBe
                listOf("Qualify as 'a.Dep'", "Qualify as 'b.Dep'")
        }
    }

    test("an ambiguous compound component offers only the trait the head does not already name") {
        // `a.Dup`, which the other component names, is not a candidate. `a.Dup & a.Dup` would repeat a trait, which a
        // head may not do (`docs/specs/defaults-as-typed-data.md` §3.1).
        ServerFixture().use { fx ->
            fx.serverProxy.initialize(InitializeParams()).get(5, TimeUnit.SECONDS)

            for ((uri, text) in listOf(
                "file:///a.xdls" to "package a\n\ntrait Dup {\n  da: Bool?\n}\n",
                "file:///b.xdls" to "package b\n\ntrait Dup {\n  db: Bool?\n}\n",
                "file:///host.xdls" to "root Host with a.Dup & b.Dup {\n  host {\n    defaults: [default]?\n  }\n}\n",
            )) {
                fx.serverProxy.textDocumentService.didOpen(
                    DidOpenTextDocumentParams(TextDocumentItem(uri, "xdls", 1, text))
                )
                fx.client.awaitPublishCount(uri, 1) shouldBe emptyList()
            }

            val xdlUri = "file:///app.xdl"
            fx.serverProxy.textDocumentService.didOpen(
                DidOpenTextDocumentParams(
                    TextDocumentItem(xdlUri, "xdl", 1, "host {\n  defaults [\n    a.Dup & Dup { da true }\n  ]\n}\n")
                )
            )
            val ambiguous = fx.client.awaitPublishCount(xdlUri, 1)
                .single { it.code?.left == DiagnosticCodes.C_AMBIGUOUS_TARGET }
            // The message names both declarations that the bare name matches.
            ambiguous.message.left shouldBe
                "ambiguous target 'Dup' in a defaults rule; it matches a.Dup, b.Dup — qualify the name to disambiguate"

            val actions = fx.serverProxy.textDocumentService.codeAction(
                CodeActionParams(TextDocumentIdentifier(xdlUri), ambiguous.range, CodeActionContext(listOf(ambiguous)))
            ).get(5, TimeUnit.SECONDS).map { it.right }.filter { it.title.startsWith("Qualify as ") }
            actions.map { it.title } shouldBe listOf("Qualify as 'b.Dup'")

            actions.single().edit.changes[xdlUri]!!.single() shouldBe
                TextEdit(Range(Position(2, 12), Position(2, 15)), "b.Dup")
            fx.serverProxy.textDocumentService.didChange(
                DidChangeTextDocumentParams(
                    VersionedTextDocumentIdentifier(xdlUri, 2),
                    listOf(TextDocumentContentChangeEvent("host {\n  defaults [\n    a.Dup & b.Dup { da true }\n  ]\n}\n")),
                )
            )
            fx.client.awaitPublishCount(xdlUri, 2) shouldBe emptyList()
        }
    }

    test("a shared root block name at top level offers each qualified block name, and the rewrite evaluates") {
        // The error at a top-level head written as a block name of two roots has the same code and payload. Its
        // candidates are the qualified block names (`docs/specs/root-block-names.md` §4.2).
        ServerFixture().use { fx ->
            fx.serverProxy.initialize(InitializeParams()).get(5, TimeUnit.SECONDS)

            for ((uri, text) in listOf(
                "file:///a.xdls" to "package a\n\nroot App {\n  app {\n    fromA: Int?\n  }\n}\n",
                "file:///b.xdls" to "package b\n\nroot App {\n  app {\n    fromB: Int?\n  }\n}\n",
            )) {
                fx.serverProxy.textDocumentService.didOpen(
                    DidOpenTextDocumentParams(TextDocumentItem(uri, "xdls", 1, text))
                )
            }
            // The warning of the registry build reaches the declaring schema with its code.
            fx.client.awaitPublishCount("file:///b.xdls", 1)
                .map { it.code?.left } shouldBe listOf(DiagnosticCodes.W_ROOT_BLOCK_NAME_SHARED)

            val xdlUri = "file:///app.xdl"
            fx.serverProxy.textDocumentService.didOpen(
                DidOpenTextDocumentParams(TextDocumentItem(xdlUri, "xdl", 1, "app {\n  fromA 1\n}\n"))
            )
            val ambiguous = fx.client.awaitPublishCount(xdlUri, 1)
                .single { it.code?.left == DiagnosticCodes.C_AMBIGUOUS_TARGET }
            ambiguous.range shouldBe Range(Position(0, 0), Position(0, 3))

            val actions = fx.serverProxy.textDocumentService.codeAction(
                CodeActionParams(TextDocumentIdentifier(xdlUri), ambiguous.range, CodeActionContext(listOf(ambiguous)))
            ).get(5, TimeUnit.SECONDS).map { it.right }.filter { it.title.startsWith("Qualify as ") }
            actions.map { it.title } shouldBe listOf("Qualify as 'a.app'", "Qualify as 'b.app'")

            val edit = actions.first().edit.changes[xdlUri]!!.single()
            edit shouldBe TextEdit(Range(Position(0, 0), Position(0, 3)), "a.app")
            fx.serverProxy.textDocumentService.didChange(
                DidChangeTextDocumentParams(
                    VersionedTextDocumentIdentifier(xdlUri, 2),
                    listOf(TextDocumentContentChangeEvent("a.app {\n  fromA 1\n}\n")),
                )
            )
            fx.client.awaitPublishCount(xdlUri, 2) shouldBe emptyList()
        }
    }
})
