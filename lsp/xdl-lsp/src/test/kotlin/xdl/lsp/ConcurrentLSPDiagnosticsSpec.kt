package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import org.eclipse.lsp4j.Diagnostic
import org.eclipse.lsp4j.DiagnosticSeverity
import org.eclipse.lsp4j.DidOpenTextDocumentParams
import org.eclipse.lsp4j.InitializeParams
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.TextDocumentItem
import xdl.lsp.support.ServerFixture
import java.util.concurrent.TimeUnit

/**
 * The diagnostics of many configurations opened at once against one schema. The evaluation pool evaluates them in
 * parallel against one registry, which no evaluation changes ([xdl.eval.SchemaRegistry]).
 */
class ConcurrentLSPDiagnosticsSpec : FunSpec({

    test("N parallel didOpens against one server publish correct diagnostics per URI") {
        ServerFixture().use { fx ->
            fx.serverProxy.initialize(InitializeParams()).get(5, TimeUnit.SECONDS)

            val schemaUri = "file:///s.xdls"
            fx.serverProxy.textDocumentService.didOpen(
                DidOpenTextDocumentParams(
                    TextDocumentItem(
                        schemaUri,
                        "xdls",
                        1,
                        "root JavaLibrary {\n  javaLib {\n    version: Int\n  }\n}\n",
                    )
                )
            )
            fx.client.awaitPublishCount(schemaUri, 1) shouldBe emptyList()

            val n = 30
            val docs = (0 until n).map { i ->
                val uri = "file:///app$i.xdl"
                val isClean = i % 2 == 0
                val text = if (isClean) "javaLib {\n  version 17\n}\n"
                           else "javaLib {\n  version \"x\"\n}\n"
                Triple(uri, text, isClean)
            }

            // The `didOpen` notifications come from several threads at once.
            docs.parallelStream().forEach { (uri, text, _) ->
                fx.serverProxy.textDocumentService.didOpen(
                    DidOpenTextDocumentParams(TextDocumentItem(uri, "xdl", 1, text))
                )
            }

            fx.awaitIdle() shouldBe true

            val typeMismatchDiag = Diagnostic(
                Range(Position(1, 10), Position(1, 13)),
                "type mismatch: expected Int, got String",
                DiagnosticSeverity.Error,
                "xdl-eval",
            )

            docs.forEach { (uri, _, isClean) ->
                val expected = if (isClean) emptyList() else listOf(typeMismatchDiag)
                fx.client.awaitFinalDiagnostics(uri, expected)
            }

            // A configuration with an error has a cached tree too, which lacks `version` and keeps its block name.
            docs.forEach { (uri, _, _) ->
                val cached = fx.server.cachedEffectiveDefinitionFor(uri)
                check(cached != null) { "expected cached EffectiveDefinition for $uri" }
                cached.blockName shouldBe "javaLib"
            }
        }
    }
})
