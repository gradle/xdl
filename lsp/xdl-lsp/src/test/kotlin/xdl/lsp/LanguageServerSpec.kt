package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import org.eclipse.lsp4j.ClientCapabilities
import org.eclipse.lsp4j.CodeActionContext
import org.eclipse.lsp4j.CodeActionKind
import org.eclipse.lsp4j.CodeActionParams
import org.eclipse.lsp4j.CompletionItemKind
import org.eclipse.lsp4j.CompletionOptions
import org.eclipse.lsp4j.CompletionParams
import org.eclipse.lsp4j.DefinitionParams
import org.eclipse.lsp4j.Diagnostic
import org.eclipse.lsp4j.DiagnosticSeverity
import org.eclipse.lsp4j.HoverParams
import org.eclipse.lsp4j.MarkupKind
import org.eclipse.lsp4j.DidChangeTextDocumentParams
import org.eclipse.lsp4j.DidChangeWatchedFilesParams
import org.eclipse.lsp4j.DidCloseTextDocumentParams
import org.eclipse.lsp4j.DidOpenTextDocumentParams
import org.eclipse.lsp4j.FileChangeType
import org.eclipse.lsp4j.FileEvent
import org.eclipse.lsp4j.InitializeParams
import org.eclipse.lsp4j.InitializedParams
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.PositionEncodingKind
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.SymbolKind
import org.eclipse.lsp4j.TextDocumentContentChangeEvent
import org.eclipse.lsp4j.TextDocumentIdentifier
import org.eclipse.lsp4j.TextDocumentItem
import org.eclipse.lsp4j.TextDocumentSyncKind
import org.eclipse.lsp4j.VersionedTextDocumentIdentifier
import org.eclipse.lsp4j.WorkspaceFolder
import org.eclipse.lsp4j.WorkspaceSymbolParams
import xdl.eval.DiagnosticCodes
import xdl.lsp.support.ServerFixture
import xdl.lsp.internal.Uris
import java.nio.file.Files
import java.nio.file.Path
import java.util.Comparator
import java.util.concurrent.TimeUnit

/**
 * The label parts of the only inlay hint of a configuration that leaves `javaVersion` at its schema default, with
 * [inlayHintOptions] as the client's inlay hint options.
 */
private fun openDefaultedHintParts(
    inlayHintOptions: Map<String, Any>,
): List<org.eclipse.lsp4j.InlayHintLabelPart> {
    val fx = ServerFixture()
    fx.use {
        val params = InitializeParams().apply {
            initializationOptions = mapOf("inlayHints" to inlayHintOptions)
        }
        fx.serverProxy.initialize(params).get(5, TimeUnit.SECONDS)

        val schemaUri = "file:///s.xdls"
        fx.serverProxy.textDocumentService.didOpen(
            DidOpenTextDocumentParams(
                TextDocumentItem(
                    schemaUri, "xdls", 1,
                    "root T {\n  t {\n    javaVersion: Int = 17\n  }\n}\n",
                )
            )
        )
        fx.client.awaitPublishCount(schemaUri, 1) shouldBe emptyList()

        val xdlUri = "file:///app.xdl"
        fx.serverProxy.textDocumentService.didOpen(
            DidOpenTextDocumentParams(TextDocumentItem(xdlUri, "xdl", 1, "t {\n}\n"))
        )
        fx.client.awaitPublishCount(xdlUri, 1) shouldBe emptyList()

        val hints = fx.serverProxy.textDocumentService.inlayHint(
            org.eclipse.lsp4j.InlayHintParams(
                TextDocumentIdentifier(xdlUri),
                Range(Position(0, 0), Position(2, 0)),
            )
        ).get(5, TimeUnit.SECONDS)

        hints.size shouldBe 1
        hints[0].position shouldBe Position(1, 0)
        return hints[0].label.right
    }
}

/**
 * The label parts of the `+ext` chip of an extension that applies to the body of a configuration and is not activated
 * there. The extension names the root `Service` as its target, so the chip's tooltip holds a target that is not a
 * trait.
 */
private fun openExtensionHintParts(): List<org.eclipse.lsp4j.InlayHintLabelPart> {
    val fx = ServerFixture()
    fx.use {
        val params = InitializeParams().apply {
            initializationOptions = mapOf("inlayHints" to mapOf("extensions" to true))
        }
        fx.serverProxy.initialize(params).get(5, TimeUnit.SECONDS)

        val schemaUri = "file:///s.xdls"
        fx.serverProxy.textDocumentService.didOpen(
            DidOpenTextDocumentParams(
                TextDocumentItem(
                    schemaUri, "xdls", 1,
                    "root Service {\n  service {\n    port: Int\n  }\n}\n" +
                        "extension Metrics for Service {\n  metrics {\n    interval: Int = 10\n  }\n}\n",
                )
            )
        )
        fx.client.awaitPublishCount(schemaUri, 1) shouldBe emptyList()

        val xdlUri = "file:///app.xdl"
        fx.serverProxy.textDocumentService.didOpen(
            DidOpenTextDocumentParams(TextDocumentItem(xdlUri, "xdl", 1, "service {\n  port 8080\n}\n"))
        )
        fx.client.awaitPublishCount(xdlUri, 1) shouldBe emptyList()

        val hints = fx.serverProxy.textDocumentService.inlayHint(
            org.eclipse.lsp4j.InlayHintParams(
                TextDocumentIdentifier(xdlUri),
                Range(Position(0, 0), Position(3, 0)),
            )
        ).get(5, TimeUnit.SECONDS)

        hints.size shouldBe 1
        return hints[0].label.right
    }
}

/**
 * Waits until the writer has run every notification sent before this call. A request on [requestUri] is answered
 * after those notifications (see [Coordinator.afterQueuedWork]), and [ServerFixture.awaitIdle] then waits for the
 * writer. By itself, [ServerFixture.awaitIdle] waits only for the work queued already.
 */
private fun ServerFixture.awaitNotificationsIngested(requestUri: String) {
    serverProxy.textDocumentService.definition(
        DefinitionParams(TextDocumentIdentifier(requestUri), Position(0, 0))
    ).get(5, TimeUnit.SECONDS)
    awaitIdle() shouldBe true
}

/** The answers of the server to the requests and the notifications of the protocol, through a [ServerFixture]. */
class LanguageServerSpec : FunSpec({

    test("initialize advertises name, position encoding, sync mode, and workspace folders") {
        ServerFixture().use { fx ->
            val params = InitializeParams().apply {
                processId = ProcessHandle.current().pid().toInt()
                capabilities = ClientCapabilities()
            }

            val result = fx.serverProxy.initialize(params).get(5, TimeUnit.SECONDS)

            result.serverInfo.name shouldBe "xdl-lsp"
            result.capabilities.positionEncoding shouldBe PositionEncodingKind.UTF16

            val sync = result.capabilities.textDocumentSync.right.shouldNotBeNull()
            sync.openClose shouldBe true
            sync.change shouldBe TextDocumentSyncKind.Full

            val wsFolders = result.capabilities.workspace.workspaceFolders.shouldNotBeNull()
            wsFolders.supported shouldBe true
            wsFolders.changeNotifications.right shouldBe true
        }
    }

    test("initialized notification is accepted without error") {
        ServerFixture().use { fx ->
            fx.serverProxy.initialize(InitializeParams()).get(5, TimeUnit.SECONDS)
            fx.serverProxy.initialized(InitializedParams())
        }
    }

    test("shutdown returns null result") {
        ServerFixture().use { fx ->
            fx.serverProxy.initialize(InitializeParams()).get(5, TimeUnit.SECONDS)
            val result = fx.serverProxy.shutdown().get(5, TimeUnit.SECONDS)
            result shouldBe null
        }
    }

    test("exit after shutdown invokes exit hook with code 0") {
        ServerFixture().use { fx ->
            fx.serverProxy.initialize(InitializeParams()).get(5, TimeUnit.SECONDS)
            fx.serverProxy.shutdown().get(5, TimeUnit.SECONDS)
            fx.serverProxy.exit()
            fx.awaitExit() shouldBe 0
        }
    }

    test("exit without prior shutdown invokes exit hook with code 1") {
        ServerFixture().use { fx ->
            fx.serverProxy.initialize(InitializeParams()).get(5, TimeUnit.SECONDS)
            fx.serverProxy.exit()
            fx.awaitExit() shouldBe 1
        }
    }

    test("rapid didChanges of an .xdl converge to the latest version's diagnostics") {
        ServerFixture().use { fx ->
            fx.serverProxy.initialize(InitializeParams()).get(5, TimeUnit.SECONDS)

            val schemaUri = "file:///s.xdls"
            fx.serverProxy.textDocumentService.didOpen(
                DidOpenTextDocumentParams(
                    TextDocumentItem(
                        schemaUri,
                        "xdls",
                        1,
                        "root JavaLibrary {\n  javaLib {\n    version: Int = 8\n  }\n}\n",
                    )
                )
            )
            fx.client.awaitPublishCount(schemaUri, 1) shouldBe emptyList()

            val uri = "file:///rapid.xdl"
            // Version 1, with a string where the schema takes an `Int`.
            fx.serverProxy.textDocumentService.didOpen(
                DidOpenTextDocumentParams(
                    TextDocumentItem(uri, "xdl", 1, "javaLib {\n  version \"a\"\n}\n")
                )
            )
            // Version 2, with another string.
            fx.serverProxy.textDocumentService.didChange(
                DidChangeTextDocumentParams(
                    VersionedTextDocumentIdentifier(uri, 2),
                    listOf(TextDocumentContentChangeEvent("javaLib {\n  version \"b\"\n}\n"))
                )
            )
            // Version 3, valid.
            fx.serverProxy.textDocumentService.didChange(
                DidChangeTextDocumentParams(
                    VersionedTextDocumentIdentifier(uri, 3),
                    listOf(TextDocumentContentChangeEvent("javaLib {\n  version 17\n}\n"))
                )
            )

            fx.awaitIdle() shouldBe true

            // An evaluation of version 1 or 2 that ends after version 3's is not published (see
            // `CoordinatorCaches.commitIfCurrent`).
            fx.client.awaitFinalDiagnostics(uri, emptyList())
        }
    }

    test("completion request returns root properties for cursor inside top-level body") {
        ServerFixture().use { fx ->
            fx.serverProxy.initialize(InitializeParams()).get(5, TimeUnit.SECONDS)

            val schemaUri = "file:///s.xdls"
            fx.serverProxy.textDocumentService.didOpen(
                DidOpenTextDocumentParams(
                    TextDocumentItem(
                        schemaUri,
                        "xdls",
                        1,
                        "root JavaLibrary {\n  javaLib {\n    version: Int\n    debug: Bool = true\n  }\n}\n",
                    )
                )
            )
            fx.client.awaitPublishCount(schemaUri, 1) shouldBe emptyList()

            val xdlUri = "file:///app.xdl"
            fx.serverProxy.textDocumentService.didOpen(
                DidOpenTextDocumentParams(TextDocumentItem(xdlUri, "xdl", 1, "javaLib {\n  \n}\n"))
            )
            // The diagnostic of the missing property shows that the server has the document.
            fx.client.awaitPublishCount(xdlUri, 1).size shouldBe 1

            val result = fx.serverProxy.textDocumentService.completion(
                CompletionParams(TextDocumentIdentifier(xdlUri), Position(1, 2))
            ).get(5, TimeUnit.SECONDS)
            val items = result.left.sortedBy { it.label }
            items.map { it.label } shouldBe listOf("debug", "version")
            items.map { it.kind } shouldBe listOf(CompletionItemKind.Property, CompletionItemKind.Property)
        }
    }

    test("completion inside a symbol literal replaces it from its colon, over the wire") {
        // The range that replaces a symbol literal (see `Completions.replacingSymbol` in `:xdl-lsp-core`), converted
        // with the lines of the request's document. LSP4J carries the `Either<TextEdit, InsertReplaceEdit>` across the
        // pipe as a `textEdit`.
        ServerFixture().use { fx ->
            fx.serverProxy.initialize(InitializeParams()).get(5, TimeUnit.SECONDS)

            val schemaUri = "file:///s.xdls"
            fx.serverProxy.textDocumentService.didOpen(
                DidOpenTextDocumentParams(
                    TextDocumentItem(
                        schemaUri, "xdls", 1,
                        "type Dotted = Symbol where it in [:a.b, :a.c]\nroot T {\n  t {\n    d: Dotted?\n  }\n}\n",
                    )
                )
            )
            fx.client.awaitPublishCount(schemaUri, 1) shouldBe emptyList()

            val xdlUri = "file:///app.xdl"
            fx.serverProxy.textDocumentService.didOpen(
                DidOpenTextDocumentParams(TextDocumentItem(xdlUri, "xdl", 1, "t {\n  d :a.\n}\n"))
            )
            // `:a.` is not a member of the set, and its diagnostic shows that the server has the document.
            fx.client.awaitPublishCount(xdlUri, 1).size shouldBe 1

            val items = fx.serverProxy.textDocumentService.completion(
                CompletionParams(TextDocumentIdentifier(xdlUri), Position(1, 7))
            ).get(5, TimeUnit.SECONDS).left.sortedBy { it.label }
            items.map { it.label } shouldBe listOf(":a.b", ":a.c")
            items.map { it.textEdit.left.range } shouldBe List(2) { Range(Position(1, 4), Position(1, 7)) }
            items.map { it.textEdit.left.newText } shouldBe listOf(":a.b", ":a.c")
        }
    }

    test("completion at a dotted head replaces its last segment to the end of the run, over the wire") {
        // With the cursor in the last segment of a dotted head, the edit replaces that segment past the cursor, to the
        // end of the name, and leaves the package before the dot as written (see `QualifiedContinuation` in
        // `:xdl-lsp-core`).
        ServerFixture().use { fx ->
            fx.serverProxy.initialize(InitializeParams()).get(5, TimeUnit.SECONDS)

            val schemaUri = "file:///a.xdls"
            fx.serverProxy.textDocumentService.didOpen(
                DidOpenTextDocumentParams(
                    TextDocumentItem(schemaUri, "xdls", 1, "package a\nroot App {\n  app {\n    n: Int?\n  }\n}\n")
                )
            )
            fx.client.awaitPublishCount(schemaUri, 1) shouldBe emptyList()

            val xdlUri = "file:///app.xdl"
            fx.serverProxy.textDocumentService.didOpen(
                DidOpenTextDocumentParams(TextDocumentItem(xdlUri, "xdl", 1, "a.ap\n"))
            )
            // A head with no body does not parse, and its diagnostic shows that the server has the document.
            fx.client.awaitPublishCount(xdlUri, 1).size shouldBe 1

            val item = fx.serverProxy.textDocumentService.completion(
                CompletionParams(TextDocumentIdentifier(xdlUri), Position(0, 3))
            ).get(5, TimeUnit.SECONDS).left.single()
            item.label shouldBe "app"
            item.filterText shouldBe "app"
            item.textEdit.left.range shouldBe Range(Position(0, 2), Position(0, 4))
            item.textEdit.left.newText shouldBe "app {\n  \$0\n}"
        }
    }

    test("textDocument/completion populates documentation eagerly on the initial response") {
        ServerFixture().use { fx ->
            fx.serverProxy.initialize(InitializeParams()).get(5, TimeUnit.SECONDS)

            val schemaUri = "file:///s.xdls"
            fx.serverProxy.textDocumentService.didOpen(
                DidOpenTextDocumentParams(
                    TextDocumentItem(
                        schemaUri, "xdls", 1,
                        """
                            /// Catalog of versioned **library** entries.
                            root VersionCatalog {
                              versionCatalog {
                                /// Default version when no library overrides it.
                                version: String
                              }
                            }
                        """.trimIndent() + "\n",
                    )
                )
            )
            fx.client.awaitPublishCount(schemaUri, 1) shouldBe emptyList()

            val xdlUri = "file:///app.xdl"
            fx.serverProxy.textDocumentService.didOpen(
                DidOpenTextDocumentParams(TextDocumentItem(xdlUri, "xdl", 1, ""))
            )
            val items = fx.serverProxy.textDocumentService.completion(
                CompletionParams(TextDocumentIdentifier(xdlUri), Position(0, 0))
            ).get(5, TimeUnit.SECONDS).left
            val root = items.first { it.label == "versionCatalog" }
            val doc = root.documentation.shouldNotBeNull()
            val markup = if (doc.isLeft) doc.left else doc.right.value
            markup shouldBe "Catalog of versioned **library** entries."
        }
    }

    test("initialize advertises completionProvider with resolveProvider=false") {
        ServerFixture().use { fx ->
            val result = fx.serverProxy.initialize(InitializeParams()).get(5, TimeUnit.SECONDS)
            val provider: CompletionOptions = result.capabilities.completionProvider
            provider.resolveProvider shouldBe false
            // The dot of a qualified head opens no completion, and a request after it gets the continuation (see
            // `ServerCapabilities`).
            provider.triggerCharacters shouldBe listOf("{")
        }
    }

    test("initialize advertises hoverProvider and definitionProvider") {
        ServerFixture().use { fx ->
            val result = fx.serverProxy.initialize(InitializeParams()).get(5, TimeUnit.SECONDS)
            result.capabilities.hoverProvider.left shouldBe true
            result.capabilities.definitionProvider.left shouldBe true
        }
    }

    test("initialize without semanticTokens option does not advertise semanticTokensProvider") {
        ServerFixture().use { fx ->
            val result = fx.serverProxy.initialize(InitializeParams()).get(5, TimeUnit.SECONDS)
            result.capabilities.semanticTokensProvider shouldBe null
        }
    }

    test("initialize with semanticTokens option advertises semanticTokensProvider with the legend") {
        ServerFixture().use { fx ->
            val params = InitializeParams().apply {
                initializationOptions = mapOf("semanticTokens" to true)
            }
            val result = fx.serverProxy.initialize(params).get(5, TimeUnit.SECONDS)
            val provider = result.capabilities.semanticTokensProvider.shouldNotBeNull()
            provider.legend.tokenTypes shouldBe SemanticTokensLegend.tokenTypes
            provider.legend.tokenModifiers shouldBe SemanticTokensLegend.tokenModifiers
        }
    }

    test("initialize logs the chosen capability classes and workspaceFolder count") {
        ServerFixture().use { fx ->
            val params = InitializeParams().apply {
                initializationOptions = mapOf(
                    "semanticTokens" to true,
                    "inlayHints" to mapOf("defaults" to true, "extensions" to true),
                )
            }
            fx.serverProxy.initialize(params).get(5, TimeUnit.SECONDS)

            val logs = fx.client.snapshotLogMessages().map { it.message }
            logs.any {
                it.startsWith("init:") &&
                    it.contains("semanticTokens=true") &&
                    it.contains("inlayHints=[defaults,extensions]") &&
                    it.contains("workspaceFolders=0") &&
                    it.contains("(none supplied")
            } shouldBe true
        }
    }

    test("initialize without inlayHints option does not advertise inlayHintProvider") {
        ServerFixture().use { fx ->
            val result = fx.serverProxy.initialize(InitializeParams()).get(5, TimeUnit.SECONDS)
            result.capabilities.inlayHintProvider shouldBe null
        }
    }

    test("initialize with inlayHints.defaults true advertises inlayHintProvider") {
        ServerFixture().use { fx ->
            val params = InitializeParams().apply {
                initializationOptions = mapOf("inlayHints" to mapOf("defaults" to true))
            }
            val result = fx.serverProxy.initialize(params).get(5, TimeUnit.SECONDS)
            result.capabilities.inlayHintProvider.shouldNotBeNull()
        }
    }

    test("inlayHint defaulted-property parts use Command by default (works in LSP4IJ)") {
        val parts = openDefaultedHintParts(inlayHintOptions = mapOf("defaults" to true))
        parts.size shouldBe 1
        parts[0].value shouldBe "javaVersion 17"
        parts[0].location shouldBe null
        val command = parts[0].command.shouldNotBeNull()
        command.command shouldBe "xdl.gotoLocation"
        // After the JSON-RPC pipe, gson gives a `JsonPrimitive` for an argument of type `Object`.
        (command.arguments[0] as com.google.gson.JsonPrimitive).asString shouldBe "file:///s.xdls"
        parts[0].tooltip.left shouldBe "**T.javaVersion**: `Int`"
    }

    test("inlayHint preserveLocations=true uses Location (spec-compliant fast path)") {
        val parts = openDefaultedHintParts(
            inlayHintOptions = mapOf("defaults" to true, "preserveLocations" to true),
        )
        parts.size shouldBe 1
        parts[0].value shouldBe "javaVersion 17"
        parts[0].command shouldBe null
        val location = parts[0].location.shouldNotBeNull()
        location.uri shouldBe "file:///s.xdls"
    }

    test("inlayHint tooltipFormat=markdown wraps tooltip in MarkupContent(MARKDOWN)") {
        val parts = openDefaultedHintParts(
            inlayHintOptions = mapOf("defaults" to true, "tooltipFormat" to "markdown"),
        )
        parts.size shouldBe 1
        val tooltip = parts[0].tooltip.shouldNotBeNull()
        tooltip.isLeft shouldBe false
        val markup = tooltip.right
        markup.kind shouldBe MarkupKind.MARKDOWN
        markup.value shouldBe "**T.javaVersion**: `Int`"
    }

    test("inlayHint tooltipFormat unknown value falls back to plain text default") {
        val parts = openDefaultedHintParts(
            inlayHintOptions = mapOf("defaults" to true, "tooltipFormat" to "bogus"),
        )
        parts.size shouldBe 1
        parts[0].tooltip.left shouldBe "**T.javaVersion**: `Int`"
    }

    test("inlayHint extension chip tooltip carries the extension's for and applies-to lines") {
        // The tooltip is the extension's hover in its schema (`SchemaDecls.formatExtensionHover` in `:xdl-lsp-core`).
        val parts = openExtensionHintParts()
        parts.size shouldBe 1
        parts[0].value shouldBe "+metrics"
        parts[0].tooltip.left shouldBe "**Metrics** (extension)\n\n- for `Service`\n- applies to: `service`"
    }

    test("workspace/executeCommand goto fires window/showDocument back to the client") {
        ServerFixture().use { fx ->
            fx.serverProxy.initialize(InitializeParams()).get(5, TimeUnit.SECONDS)
            val target = "file:///s.xdls"
            val params = org.eclipse.lsp4j.ExecuteCommandParams(
                "xdl.gotoLocation",
                listOf(target, 0, 4, 0, 11),
            )
            fx.serverProxy.workspaceService.executeCommand(params).get(5, TimeUnit.SECONDS)

            val shown = fx.client.awaitShowDocument(1).single()
            shown.uri shouldBe target
            shown.takeFocus shouldBe true
            shown.selection shouldBe Range(Position(0, 4), Position(0, 11))
        }
    }

    test("hover request returns markdown for top-level body name") {
        ServerFixture().use { fx ->
            fx.serverProxy.initialize(InitializeParams()).get(5, TimeUnit.SECONDS)
            val schemaUri = "file:///s.xdls"
            fx.serverProxy.textDocumentService.didOpen(
                DidOpenTextDocumentParams(
                    TextDocumentItem(
                        schemaUri, "xdls", 1,
                        "root JavaLibrary {\n  javaLib {\n    version: Int = 8\n  }\n}\n",
                    )
                )
            )
            fx.client.awaitPublishCount(schemaUri, 1) shouldBe emptyList()

            val xdlUri = "file:///app.xdl"
            fx.serverProxy.textDocumentService.didOpen(
                DidOpenTextDocumentParams(TextDocumentItem(xdlUri, "xdl", 1, "javaLib {\n}\n"))
            )
            fx.client.awaitPublishCount(xdlUri, 1) shouldBe emptyList()

            val hover = fx.serverProxy.textDocumentService.hover(
                HoverParams(TextDocumentIdentifier(xdlUri), Position(0, 3))
            ).get(5, TimeUnit.SECONDS)

            hover.shouldNotBeNull()
            hover.contents.right.kind shouldBe MarkupKind.MARKDOWN
            hover.contents.right.value shouldBe "**JavaLibrary** (root)"
            hover.range shouldBe Range(Position(0, 0), Position(0, 7))
        }
    }

    test("documentSymbol request returns the .xdls outline") {
        ServerFixture().use { fx ->
            fx.serverProxy.initialize(InitializeParams()).get(5, TimeUnit.SECONDS)
            val schemaUri = "file:///s.xdls"
            fx.serverProxy.textDocumentService.didOpen(
                DidOpenTextDocumentParams(
                    TextDocumentItem(
                        schemaUri, "xdls", 1,
                        "root JavaLibrary {\n  javaLib {\n    version: Int\n  }\n}\nrecord R { x: Int }\n",
                    )
                )
            )
            fx.client.awaitPublishCount(schemaUri, 1) shouldBe emptyList()

            val symbols = fx.serverProxy.textDocumentService.documentSymbol(
                org.eclipse.lsp4j.DocumentSymbolParams(TextDocumentIdentifier(schemaUri))
            ).get(5, TimeUnit.SECONDS)

            symbols.size shouldBe 2
            // The server answers with the `DocumentSymbol` side of each `Either`.
            val root = symbols[0].right
            root.name shouldBe "JavaLibrary"
            root.children.single().name shouldBe "version"
            val record = symbols[1].right
            record.name shouldBe "R"
            record.children.single().name shouldBe "x"
        }
    }

    test("initialize advertises foldingRangeProvider=true") {
        ServerFixture().use { fx ->
            val result = fx.serverProxy.initialize(InitializeParams()).get(5, TimeUnit.SECONDS)
            result.capabilities.foldingRangeProvider.left shouldBe true
        }
    }

    test("foldingRange request returns block ranges for an .xdls document") {
        ServerFixture().use { fx ->
            fx.serverProxy.initialize(InitializeParams()).get(5, TimeUnit.SECONDS)
            val schemaUri = "file:///s.xdls"
            fx.serverProxy.textDocumentService.didOpen(
                DidOpenTextDocumentParams(
                    TextDocumentItem(
                        schemaUri, "xdls", 1,
                        "root JavaLibrary {\n  javaLib {\n    version: Int\n  }\n}\n",
                    )
                )
            )
            fx.client.awaitPublishCount(schemaUri, 1) shouldBe emptyList()

            val ranges = fx.serverProxy.textDocumentService.foldingRange(
                org.eclipse.lsp4j.FoldingRangeRequestParams(TextDocumentIdentifier(schemaUri))
            ).get(5, TimeUnit.SECONDS)

            ranges shouldBe listOf(
                org.eclipse.lsp4j.FoldingRange(1, 3),
                org.eclipse.lsp4j.FoldingRange(0, 4),
            )
        }
    }

    test("references request returns schema decl + block name + xdl body uses for a root") {
        ServerFixture().use { fx ->
            fx.serverProxy.initialize(InitializeParams()).get(5, TimeUnit.SECONDS)
            val schemaUri = "file:///s.xdls"
            fx.serverProxy.textDocumentService.didOpen(
                DidOpenTextDocumentParams(
                    TextDocumentItem(
                        schemaUri, "xdls", 1,
                        "root JavaLibrary {\n  javaLib {\n    version: Int\n  }\n}\n",
                    )
                )
            )
            fx.client.awaitPublishCount(schemaUri, 1) shouldBe emptyList()

            val xdlUri = "file:///app.xdl"
            fx.serverProxy.textDocumentService.didOpen(
                DidOpenTextDocumentParams(TextDocumentItem(xdlUri, "xdl", 1, "javaLib {\n  version 17\n}\n"))
            )
            fx.client.awaitPublishCount(xdlUri, 1) shouldBe emptyList()

            // On the declared name `JavaLibrary`, at line 0, character 9, with the declaration included.
            val params = org.eclipse.lsp4j.ReferenceParams(
                TextDocumentIdentifier(schemaUri),
                Position(0, 9),
                org.eclipse.lsp4j.ReferenceContext(true),
            )
            val locations = fx.serverProxy.textDocumentService.references(params).get(5, TimeUnit.SECONDS)

            locations.map { it.uri to it.range }.toSet() shouldBe setOf(
                schemaUri to Range(Position(0, 5), Position(0, 16)),       // the root's declared name
                schemaUri to Range(Position(1, 2), Position(1, 9)),        // block name declaration
                xdlUri to Range(Position(0, 0), Position(0, 7)),          // the block name of the configuration's body
            )
        }
    }

    test("codeAction missing-required-property quickfix inserts a primitive default") {
        ServerFixture().use { fx ->
            fx.serverProxy.initialize(InitializeParams()).get(5, TimeUnit.SECONDS)
            val schemaUri = "file:///s.xdls"
            fx.serverProxy.textDocumentService.didOpen(
                DidOpenTextDocumentParams(
                    TextDocumentItem(
                        schemaUri, "xdls", 1,
                        "root T {\n  t {\n    port: Int\n  }\n}\n",
                    )
                )
            )
            fx.client.awaitPublishCount(schemaUri, 1) shouldBe emptyList()

            val xdlUri = "file:///app.xdl"
            fx.serverProxy.textDocumentService.didOpen(
                DidOpenTextDocumentParams(TextDocumentItem(xdlUri, "xdl", 1, "t {\n}\n"))
            )
            val diags = fx.client.awaitPublishCount(xdlUri, 1)
            diags.size shouldBe 1

            val params = CodeActionParams(
                TextDocumentIdentifier(xdlUri),
                diags[0].range,
                CodeActionContext(diags),
            )
            val actions = fx.serverProxy.textDocumentService.codeAction(params).get(5, TimeUnit.SECONDS)

            actions.size shouldBe 1
            val action = actions.single().right
            action.title shouldBe "Add missing 'port'"
            action.kind shouldBe CodeActionKind.QuickFix
            val edit = action.edit.changes[xdlUri]!!.single()
            edit.range shouldBe Range(Position(0, 2), Position(1, 1))
            edit.newText shouldBe "{\n  port 0\n}"
        }
    }

    test("codeAction missing-required-property quickfix matches the completion path's final text") {
        ServerFixture().use { fx ->
            fx.serverProxy.initialize(InitializeParams()).get(5, TimeUnit.SECONDS)
            val schemaUri = "file:///s.xdls"
            fx.serverProxy.textDocumentService.didOpen(
                DidOpenTextDocumentParams(
                    TextDocumentItem(
                        schemaUri, "xdls", 1,
                        "root T {\n  t {\n    name: String\n    debug: Bool\n    level: Symbol\n    factor: Float\n  }\n}\n",
                    )
                )
            )
            fx.client.awaitPublishCount(schemaUri, 1) shouldBe emptyList()

            val xdlUri = "file:///app.xdl"
            fx.serverProxy.textDocumentService.didOpen(
                DidOpenTextDocumentParams(TextDocumentItem(xdlUri, "xdl", 1, "t {\n}\n"))
            )
            val diags = fx.client.awaitPublishCount(xdlUri, 1)
            diags.size shouldBe 4

            val params = CodeActionParams(
                TextDocumentIdentifier(xdlUri),
                Range(Position(0, 0), Position(2, 0)),
                CodeActionContext(diags),
            )
            val actions = fx.serverProxy.textDocumentService.codeAction(params).get(5, TimeUnit.SECONDS)

            actions.map { it.right.title } shouldBe listOf(
                "Add missing 'name'",
                "Add missing 'debug'",
                "Add missing 'level'",
                "Add missing 'factor'",
            )
            val newTexts = actions.map { it.right.edit.changes[xdlUri]!!.single().newText }
            newTexts shouldBe listOf(
                "{\n  name \"\"\n}",
                "{\n  debug true\n}",
                "{\n  level :name\n}",
                "{\n  factor 0.0\n}",
            )
        }
    }

    test("codeAction missing-required-property quickfix scaffolds an empty record body") {
        ServerFixture().use { fx ->
            fx.serverProxy.initialize(InitializeParams()).get(5, TimeUnit.SECONDS)
            val schemaUri = "file:///s.xdls"
            fx.serverProxy.textDocumentService.didOpen(
                DidOpenTextDocumentParams(
                    TextDocumentItem(
                        schemaUri, "xdls", 1,
                        "record Inner { x: Int }\nroot T {\n  t {\n    inner: Inner\n  }\n}\n",
                    )
                )
            )
            fx.client.awaitPublishCount(schemaUri, 1) shouldBe emptyList()

            val xdlUri = "file:///app.xdl"
            fx.serverProxy.textDocumentService.didOpen(
                DidOpenTextDocumentParams(TextDocumentItem(xdlUri, "xdl", 1, "t {\n}\n"))
            )
            val diags = fx.client.awaitPublishCount(xdlUri, 1)
            diags.size shouldBe 1

            val params = CodeActionParams(
                TextDocumentIdentifier(xdlUri),
                diags[0].range,
                CodeActionContext(diags),
            )
            val actions = fx.serverProxy.textDocumentService.codeAction(params).get(5, TimeUnit.SECONDS)

            actions.single().right.edit.changes[xdlUri]!!.single().newText shouldBe "{\n  inner {\n  \n}\n}"
        }
    }

    test("codeAction union-branch quickfix disambiguates an ambiguous record value") {
        ServerFixture().use { fx ->
            fx.serverProxy.initialize(InitializeParams()).get(5, TimeUnit.SECONDS)
            val schemaUri = "file:///s.xdls"
            fx.serverProxy.textDocumentService.didOpen(
                DidOpenTextDocumentParams(
                    TextDocumentItem(
                        schemaUri, "xdls", 1,
                        "record Apt {\n  rooms: Int\n}\nrecord Boat {\n  rooms: Int\n}\n" +
                            "type Place = Apt | Boat\nroot T {\n  t {\n    place: Place\n  }\n}\n",
                    )
                )
            )
            fx.client.awaitPublishCount(schemaUri, 1) shouldBe emptyList()

            val xdlUri = "file:///app.xdl"
            //  0: t {
            //  1:   place {
            //  2:     rooms 3
            //  3:   }
            //  4: }
            fx.serverProxy.textDocumentService.didOpen(
                DidOpenTextDocumentParams(TextDocumentItem(xdlUri, "xdl", 1, "t {\n  place {\n    rooms 3\n  }\n}\n"))
            )
            val diags = fx.client.awaitPublishCount(xdlUri, 1)
            val ambiguous = diags.first { Diagnostics.messageText(it).startsWith("ambiguous record value matches branches") }

            val params = CodeActionParams(
                TextDocumentIdentifier(xdlUri),
                ambiguous.range,
                CodeActionContext(listOf(ambiguous)),
            )
            val actions = fx.serverProxy.textDocumentService.codeAction(params).get(5, TimeUnit.SECONDS)

            actions.map { it.right.title } shouldBe listOf("Disambiguate as 'Apt'", "Disambiguate as 'Boat'")
            val edit = actions.first().right.edit.changes[xdlUri]!!.single()
            // an empty insert of `Apt ` at the opening brace of `place`, at line 1, column 8
            edit.range shouldBe Range(Position(1, 8), Position(1, 8))
            edit.newText shouldBe "Apt "
        }
    }

    test("codeAction missing-required-property quickfix picks the first symbol of a refined-set enum") {
        ServerFixture().use { fx ->
            fx.serverProxy.initialize(InitializeParams()).get(5, TimeUnit.SECONDS)
            val schemaUri = "file:///s.xdls"
            fx.serverProxy.textDocumentService.didOpen(
                DidOpenTextDocumentParams(
                    TextDocumentItem(
                        schemaUri, "xdls", 1,
                        "type LogLevel = Symbol where it in [:trace, :debug, :info]\nroot T {\n  t {\n    level: LogLevel\n  }\n}\n",
                    )
                )
            )
            fx.client.awaitPublishCount(schemaUri, 1) shouldBe emptyList()

            val xdlUri = "file:///app.xdl"
            fx.serverProxy.textDocumentService.didOpen(
                DidOpenTextDocumentParams(TextDocumentItem(xdlUri, "xdl", 1, "t {\n}\n"))
            )
            val diags = fx.client.awaitPublishCount(xdlUri, 1)
            diags.size shouldBe 1

            val params = CodeActionParams(
                TextDocumentIdentifier(xdlUri),
                diags[0].range,
                CodeActionContext(diags),
            )
            val actions = fx.serverProxy.textDocumentService.codeAction(params).get(5, TimeUnit.SECONDS)

            actions.single().right.edit.changes[xdlUri]!!.single().newText shouldBe "{\n  level :trace\n}"
        }
    }

    test("codeAction missing-required-property quickfix indents into a nested record body") {
        ServerFixture().use { fx ->
            fx.serverProxy.initialize(InitializeParams()).get(5, TimeUnit.SECONDS)
            val schemaUri = "file:///s.xdls"
            fx.serverProxy.textDocumentService.didOpen(
                DidOpenTextDocumentParams(
                    TextDocumentItem(
                        schemaUri, "xdls", 1,
                        "record Inner { x: Int }\nroot T {\n  t {\n    inner: Inner\n  }\n}\n",
                    )
                )
            )
            fx.client.awaitPublishCount(schemaUri, 1) shouldBe emptyList()

            val xdlUri = "file:///app.xdl"
            fx.serverProxy.textDocumentService.didOpen(
                DidOpenTextDocumentParams(
                    TextDocumentItem(xdlUri, "xdl", 1, "t {\n  inner {\n  }\n}\n")
                )
            )
            val diags = fx.client.awaitPublishCount(xdlUri, 1)
            diags.size shouldBe 1

            val params = CodeActionParams(
                TextDocumentIdentifier(xdlUri),
                diags[0].range,
                CodeActionContext(diags),
            )
            val actions = fx.serverProxy.textDocumentService.codeAction(params).get(5, TimeUnit.SECONDS)

            val edit = actions.single().right.edit.changes[xdlUri]!!.single()
            edit.range shouldBe Range(Position(1, 8), Position(2, 3))
            edit.newText shouldBe "{\n    x 0\n  }"
        }
    }

    test("codeAction missing-required-property quickfix breaks a single-line empty inner block") {
        ServerFixture().use { fx ->
            fx.serverProxy.initialize(InitializeParams()).get(5, TimeUnit.SECONDS)
            val schemaUri = "file:///s.xdls"
            fx.serverProxy.textDocumentService.didOpen(
                DidOpenTextDocumentParams(
                    TextDocumentItem(
                        schemaUri, "xdls", 1,
                        "record Inner { x: Int }\nroot T {\n  t {\n    inner: Inner\n  }\n}\n",
                    )
                )
            )
            fx.client.awaitPublishCount(schemaUri, 1) shouldBe emptyList()

            val xdlUri = "file:///app.xdl"
            fx.serverProxy.textDocumentService.didOpen(
                DidOpenTextDocumentParams(
                    TextDocumentItem(xdlUri, "xdl", 1, "t {\n  inner { }\n}\n")
                )
            )
            val diags = fx.client.awaitPublishCount(xdlUri, 1)
            diags.size shouldBe 1

            val params = CodeActionParams(
                TextDocumentIdentifier(xdlUri),
                diags[0].range,
                CodeActionContext(diags),
            )
            val actions = fx.serverProxy.textDocumentService.codeAction(params).get(5, TimeUnit.SECONDS)

            val edit = actions.single().right.edit.changes[xdlUri]!!.single()
            edit.range shouldBe Range(Position(1, 8), Position(1, 11))
            edit.newText shouldBe "{\n    x 0\n  }"
        }
    }

    test("codeAction does not emit a missing-required-property quickfix for unrelated diagnostics") {
        ServerFixture().use { fx ->
            fx.serverProxy.initialize(InitializeParams()).get(5, TimeUnit.SECONDS)
            val schemaUri = "file:///s.xdls"
            fx.serverProxy.textDocumentService.didOpen(
                DidOpenTextDocumentParams(
                    TextDocumentItem(
                        schemaUri, "xdls", 1,
                        "root T {\n  t {\n    port: Int\n  }\n}\n",
                    )
                )
            )
            fx.client.awaitPublishCount(schemaUri, 1) shouldBe emptyList()

            val xdlUri = "file:///app.xdl"
            fx.serverProxy.textDocumentService.didOpen(
                DidOpenTextDocumentParams(
                    TextDocumentItem(xdlUri, "xdl", 1, "t {\n  port \"oops\"\n}\n")
                )
            )
            val diags = fx.client.awaitPublishCount(xdlUri, 1)
            diags.size shouldBe 1

            val params = CodeActionParams(
                TextDocumentIdentifier(xdlUri),
                diags[0].range,
                CodeActionContext(diags),
            )
            val actions = fx.serverProxy.textDocumentService.codeAction(params).get(5, TimeUnit.SECONDS)

            actions shouldBe emptyList()
        }
    }

    test("codeAction offers an add-import quickfix for an unresolved cross-package type in .xdls") {
        ServerFixture().use { fx ->
            fx.serverProxy.initialize(InitializeParams()).get(5, TimeUnit.SECONDS)
            // The producing schema declares `org.other.Library`.
            val otherUri = "file:///other.xdls"
            fx.serverProxy.textDocumentService.didOpen(
                DidOpenTextDocumentParams(
                    TextDocumentItem(otherUri, "xdls", 1, "package org.other\nrecord Library {\n  name: String\n}\n")
                )
            )
            fx.client.awaitPublishCount(otherUri, 1) shouldBe emptyList()

            // The consuming schema names `Library` and does not import `org.other`, so the reference does not resolve.
            val consumerUri = "file:///app.xdls"
            fx.serverProxy.textDocumentService.didOpen(
                DidOpenTextDocumentParams(
                    TextDocumentItem(consumerUri, "xdls", 1, "package org.app\nrecord Config {\n  lib: Library\n}\n")
                )
            )
            val diags = fx.client.awaitPublishCount(consumerUri, 1)
            diags.size shouldBe 1

            val params = CodeActionParams(
                TextDocumentIdentifier(consumerUri),
                diags[0].range,
                CodeActionContext(diags),
            )
            val actions = fx.serverProxy.textDocumentService.codeAction(params).get(5, TimeUnit.SECONDS)

            actions.size shouldBe 1
            val action = actions.single().right
            action.title shouldBe "Add import org.other"
            action.kind shouldBe CodeActionKind.QuickFix
            val edit = action.edit.changes[consumerUri]!!.single()
            edit.range shouldBe Range(Position(0, 15), Position(0, 15))
            edit.newText shouldBe "\nimport org.other"
        }
    }

    test("codeAction offers both Replace-with and Add-import for an unresolved near miss in .xdls") {
        ServerFixture().use { fx ->
            fx.serverProxy.initialize(InitializeParams()).get(5, TimeUnit.SECONDS)
            // `org.other` declares `Libary`, which an import reaches, and `Libary` is a near miss of the schema's
            // `Library`. The diagnostic carries both fixes, which are independent.
            val otherUri = "file:///other.xdls"
            fx.serverProxy.textDocumentService.didOpen(
                DidOpenTextDocumentParams(
                    TextDocumentItem(otherUri, "xdls", 1, "package org.other\nrecord Libary {\n  name: String\n}\n")
                )
            )
            fx.client.awaitPublishCount(otherUri, 1) shouldBe emptyList()

            val consumerUri = "file:///app.xdls"
            fx.serverProxy.textDocumentService.didOpen(
                DidOpenTextDocumentParams(
                    TextDocumentItem(
                        consumerUri, "xdls", 1,
                        "package org.app\nrecord Config {\n  lib: Libary\n}\nrecord Library {\n  name: String\n}\n",
                    )
                )
            )
            val diags = fx.client.awaitPublishCount(consumerUri, 1)
            diags.size shouldBe 1
            // The range of the diagnostic is the reference, which the replacing edit covers.
            diags[0].range shouldBe Range(Position(2, 7), Position(2, 13))
            diags[0].code.left shouldBe DiagnosticCodes.R_UNRESOLVED_REFERENCE
            // The data carries the candidates of the schema beside `name`.
            Diagnostics.readUnresolvedReference(diags[0].data) shouldBe "Libary"
            Diagnostics.readUnresolvedReferenceSuggestions(diags[0].data) shouldBe listOf("Library")

            val actions = fx.serverProxy.textDocumentService.codeAction(
                CodeActionParams(
                    TextDocumentIdentifier(consumerUri),
                    diags[0].range,
                    CodeActionContext(diags),
                )
            ).get(5, TimeUnit.SECONDS)

            actions.map { it.right.title } shouldBe listOf("Replace with 'Library'", "Add import org.other")
            val replace = actions.first().right
            replace.kind shouldBe CodeActionKind.QuickFix
            replace.edit.changes[consumerUri]!!.single().range shouldBe Range(Position(2, 7), Position(2, 13))
            replace.edit.changes[consumerUri]!!.single().newText shouldBe "Library"
        }
    }

    test("codeAction surfaces a did-you-mean quickfix for the C3 unknown-root diagnostic") {
        ServerFixture().use { fx ->
            fx.serverProxy.initialize(InitializeParams()).get(5, TimeUnit.SECONDS)
            val schemaUri = "file:///s.xdls"
            fx.serverProxy.textDocumentService.didOpen(
                DidOpenTextDocumentParams(
                    TextDocumentItem(
                        schemaUri, "xdls", 1,
                        "root JavaLibrary {\n  javaLib {\n    version: Int\n  }\n}\n",
                    )
                )
            )
            fx.client.awaitPublishCount(schemaUri, 1) shouldBe emptyList()

            val xdlUri = "file:///app.xdl"
            fx.serverProxy.textDocumentService.didOpen(
                DidOpenTextDocumentParams(
                    TextDocumentItem(xdlUri, "xdl", 1, "javaLibrary {\n}\n")
                )
            )
            val diags = fx.client.awaitPublishCount(xdlUri, 1)
            diags.size shouldBe 1

            val context = CodeActionContext(diags)
            val params = CodeActionParams(
                TextDocumentIdentifier(xdlUri),
                diags[0].range,
                context,
            )
            val actions = fx.serverProxy.textDocumentService.codeAction(params).get(5, TimeUnit.SECONDS)

            actions.size shouldBe 1
            val action = actions.single().right
            action.title shouldBe "Replace with 'javaLib'"
            action.kind shouldBe CodeActionKind.QuickFix
            action.edit.changes[xdlUri]!!.single().newText shouldBe "javaLib"
        }
    }

    test("documentSymbol on a .xdl URI returns the structural body outline") {
        ServerFixture().use { fx ->
            fx.serverProxy.initialize(InitializeParams()).get(5, TimeUnit.SECONDS)
            val xdlUri = "file:///app.xdl"
            fx.serverProxy.textDocumentService.didOpen(
                DidOpenTextDocumentParams(
                    TextDocumentItem(
                        xdlUri, "xdl", 1,
                        "javaLib {\n  version 17\n  config { api \"x\" }\n}\n",
                    )
                )
            )
            val symbols = fx.serverProxy.textDocumentService.documentSymbol(
                org.eclipse.lsp4j.DocumentSymbolParams(TextDocumentIdentifier(xdlUri))
            ).get(5, TimeUnit.SECONDS)

            symbols.size shouldBe 1
            val body = symbols.single().right
            body.name shouldBe "javaLib"
            body.children.map { it.name } shouldBe listOf("version", "config")
            body.children[1].children.single().name shouldBe "api"
        }
    }

    test("documentSymbol on an unknown extension URI returns an empty list") {
        ServerFixture().use { fx ->
            fx.serverProxy.initialize(InitializeParams()).get(5, TimeUnit.SECONDS)
            val unknownUri = "file:///a.txt"
            fx.serverProxy.textDocumentService.didOpen(
                DidOpenTextDocumentParams(TextDocumentItem(unknownUri, "plaintext", 1, "anything\n"))
            )

            val symbols = fx.serverProxy.textDocumentService.documentSymbol(
                org.eclipse.lsp4j.DocumentSymbolParams(TextDocumentIdentifier(unknownUri))
            ).get(5, TimeUnit.SECONDS)

            symbols shouldBe emptyList()
        }
    }

    test("initialize advertises workspaceSymbolProvider=true") {
        ServerFixture().use { fx ->
            val result = fx.serverProxy.initialize(InitializeParams()).get(5, TimeUnit.SECONDS)
            result.capabilities.workspaceSymbolProvider.left shouldBe true
        }
    }

    test("workspace/symbol with empty query returns every indexed decl across all open .xdls files") {
        ServerFixture().use { fx ->
            fx.serverProxy.initialize(InitializeParams()).get(5, TimeUnit.SECONDS)
            val aUri = "file:///a.xdls"
            fx.serverProxy.textDocumentService.didOpen(
                DidOpenTextDocumentParams(
                    TextDocumentItem(
                        aUri, "xdls", 1,
                        "root Lib {\n  lib { x: Int }\n}\nrecord R { y: Int }\n",
                    )
                )
            )
            val bUri = "file:///b.xdls"
            fx.serverProxy.textDocumentService.didOpen(
                DidOpenTextDocumentParams(
                    TextDocumentItem(
                        bUri, "xdls", 1,
                        "trait Tr { z: Int }\nextension E for Tr { e { } }\ntype Port = Int where it in 1..65535\n",
                    )
                )
            )
            fx.client.awaitPublishCount(aUri, 1) shouldBe emptyList()
            fx.client.awaitPublishCount(bUri, 1) shouldBe emptyList()

            val symbols = fx.serverProxy.workspaceService
                .symbol(WorkspaceSymbolParams(""))
                .get(5, TimeUnit.SECONDS)
                .right

            symbols.map { it.name }.toSet() shouldBe setOf("Lib", "R", "Tr", "E", "Port")
        }
    }

    test("workspace/symbol filters by case-insensitive substring on the simple name") {
        ServerFixture().use { fx ->
            fx.serverProxy.initialize(InitializeParams()).get(5, TimeUnit.SECONDS)
            val uri = "file:///s.xdls"
            fx.serverProxy.textDocumentService.didOpen(
                DidOpenTextDocumentParams(
                    TextDocumentItem(
                        uri, "xdls", 1,
                        "record JavaLibrary { x: Int }\nrecord JsLib { y: Int }\nrecord Other { z: Int }\n",
                    )
                )
            )
            fx.client.awaitPublishCount(uri, 1) shouldBe emptyList()

            val symbols = fx.serverProxy.workspaceService
                .symbol(WorkspaceSymbolParams("lib"))
                .get(5, TimeUnit.SECONDS)
                .right

            symbols.map { it.name }.toSet() shouldBe setOf("JavaLibrary", "JsLib")
        }
    }

    test("workspace/symbol returns an empty list when nothing matches") {
        ServerFixture().use { fx ->
            fx.serverProxy.initialize(InitializeParams()).get(5, TimeUnit.SECONDS)
            val uri = "file:///s.xdls"
            fx.serverProxy.textDocumentService.didOpen(
                DidOpenTextDocumentParams(
                    TextDocumentItem(uri, "xdls", 1, "record R { x: Int }\n")
                )
            )
            fx.client.awaitPublishCount(uri, 1) shouldBe emptyList()

            val symbols = fx.serverProxy.workspaceService
                .symbol(WorkspaceSymbolParams("zzz"))
                .get(5, TimeUnit.SECONDS)
                .right

            symbols shouldBe emptyList()
        }
    }

    test("workspace/symbol carries SymbolKind, identifier-range Location, and package containerName") {
        ServerFixture().use { fx ->
            fx.serverProxy.initialize(InitializeParams()).get(5, TimeUnit.SECONDS)
            val uri = "file:///s.xdls"
            fx.serverProxy.textDocumentService.didOpen(
                DidOpenTextDocumentParams(
                    TextDocumentItem(
                        uri, "xdls", 1,
                        // Line 0:  package com.foo
                        // Lines 1 to 3:  root T { t { x: Int } }
                        // Line 4:  record Rec { y: Int }
                        // Line 5:  trait Tr { z: Int }
                        // Line 6:  extension Ext for Tr { e { } }
                        // Line 7:  type Port = Int where it in 1..9
                        "package com.foo\nroot T {\n  t { x: Int }\n}\nrecord Rec { y: Int }\ntrait Tr { z: Int }\nextension Ext for Tr { e { } }\ntype Port = Int where it in 1..9\n",
                    )
                )
            )
            fx.client.awaitPublishCount(uri, 1) shouldBe emptyList()

            val symbols = fx.serverProxy.workspaceService
                .symbol(WorkspaceSymbolParams(""))
                .get(5, TimeUnit.SECONDS)
                .right

            val byName = symbols.associateBy { it.name }

            byName["T"]!!.kind shouldBe SymbolKind.Class
            byName["Rec"]!!.kind shouldBe SymbolKind.Struct
            byName["Tr"]!!.kind shouldBe SymbolKind.Interface
            byName["Ext"]!!.kind shouldBe SymbolKind.Class
            byName["Port"]!!.kind shouldBe SymbolKind.TypeParameter

            byName.values.forEach { it.containerName shouldBe "com.foo" }
            val tLocation = byName["T"]!!.location.left
            tLocation.uri shouldBe uri
            // The name of `root T`, at line 1, characters 5 to 6.
            tLocation.range shouldBe Range(Position(1, 5), Position(1, 6))
        }
    }

    test("workspace/symbol omits containerName for decls in the default (empty) package") {
        ServerFixture().use { fx ->
            fx.serverProxy.initialize(InitializeParams()).get(5, TimeUnit.SECONDS)
            val uri = "file:///s.xdls"
            fx.serverProxy.textDocumentService.didOpen(
                DidOpenTextDocumentParams(
                    TextDocumentItem(uri, "xdls", 1, "record R { x: Int }\n")
                )
            )
            fx.client.awaitPublishCount(uri, 1) shouldBe emptyList()

            val symbols = fx.serverProxy.workspaceService
                .symbol(WorkspaceSymbolParams(""))
                .get(5, TimeUnit.SECONDS)
                .right

            symbols.single().containerName shouldBe null
        }
    }

    test("formatting request returns a single whole-document TextEdit for an unformatted xdl") {
        ServerFixture().use { fx ->
            fx.serverProxy.initialize(InitializeParams()).get(5, TimeUnit.SECONDS)
            val xdlUri = "file:///app.xdl"
            // A record on one line stays on one line, and the whitespace inside it is normalized.
            fx.serverProxy.textDocumentService.didOpen(
                DidOpenTextDocumentParams(
                    TextDocumentItem(xdlUri, "xdl", 1, "javaLib {version 17  }\n")
                )
            )
            val params = org.eclipse.lsp4j.DocumentFormattingParams(
                TextDocumentIdentifier(xdlUri),
                org.eclipse.lsp4j.FormattingOptions(2, true),
            )
            val edits = fx.serverProxy.textDocumentService.formatting(params).get(5, TimeUnit.SECONDS)

            edits.size shouldBe 1
            edits.single().newText shouldBe "javaLib { version 17 }\n"
        }
    }

    test("formatting wraps at the line width the client sends") {
        ServerFixture().use { fx ->
            fx.serverProxy.initialize(InitializeParams()).get(5, TimeUnit.SECONDS)
            val xdlUri = "file:///app.xdl"
            // A line shorter than the canonical width and longer than 30 columns.
            val text = "app {\n  tags [\"alpha\", \"beta\", \"gamma\", \"delta\"]\n}\n"
            fx.serverProxy.textDocumentService.didOpen(DidOpenTextDocumentParams(TextDocumentItem(xdlUri, "xdl", 1, text)))

            val options = org.eclipse.lsp4j.FormattingOptions(2, true).apply { putNumber(XdlTextDocumentService.LINE_WIDTH_OPTION, 30) }
            val params = org.eclipse.lsp4j.DocumentFormattingParams(TextDocumentIdentifier(xdlUri), options)
            val edits = fx.serverProxy.textDocumentService.formatting(params).get(5, TimeUnit.SECONDS)

            val narrow = xdl.format.Formatter.format(text, xdl.format.Formatter.Language.Xdl, 30)
            narrow shouldNotBe text
            edits.single().newText shouldBe narrow
        }
    }

    test("formatting request returns no edits when the document is already canonical") {
        ServerFixture().use { fx ->
            fx.serverProxy.initialize(InitializeParams()).get(5, TimeUnit.SECONDS)
            val xdlUri = "file:///app.xdl"
            fx.serverProxy.textDocumentService.didOpen(
                DidOpenTextDocumentParams(
                    TextDocumentItem(xdlUri, "xdl", 1, "javaLib {\n  version 17\n}\n")
                )
            )
            val params = org.eclipse.lsp4j.DocumentFormattingParams(
                TextDocumentIdentifier(xdlUri),
                org.eclipse.lsp4j.FormattingOptions(2, true),
            )
            val edits = fx.serverProxy.textDocumentService.formatting(params).get(5, TimeUnit.SECONDS)

            edits shouldBe emptyList()
        }
    }

    test("initialize advertises on-type formatting on Enter and on the closers") {
        ServerFixture().use { fx ->
            val result = fx.serverProxy.initialize(InitializeParams()).get(5, TimeUnit.SECONDS)
            val options = result.capabilities.documentOnTypeFormattingProvider
            options.firstTriggerCharacter shouldBe "\n"
            options.moreTriggerCharacter shouldBe listOf("}", "]")
        }
    }

    test("onTypeFormatting on Enter between braces indents the caret line and moves the closer") {
        ServerFixture().use { fx ->
            fx.serverProxy.initialize(InitializeParams()).get(5, TimeUnit.SECONDS)
            val xdlUri = "file:///app.xdl"
            // The text after Enter between `{` and `}`, where the editor gave the new line no indent.
            fx.serverProxy.textDocumentService.didOpen(
                DidOpenTextDocumentParams(TextDocumentItem(xdlUri, "xdl", 1, "javaLib {\n}\n"))
            )

            val edits = fx.serverProxy.textDocumentService.onTypeFormatting(
                org.eclipse.lsp4j.DocumentOnTypeFormattingParams(
                    TextDocumentIdentifier(xdlUri),
                    org.eclipse.lsp4j.FormattingOptions(2, true),
                    Position(1, 0),
                    "\n",
                )
            ).get(5, TimeUnit.SECONDS)

            edits.map { it.range to it.newText } shouldBe listOf(
                Range(Position(1, 1), Position(1, 1)) to "\n}",
                Range(Position(1, 0), Position(1, 1)) to "",
                Range(Position(1, 0), Position(1, 0)) to "  ",
            )
        }
    }

    test("onTypeFormatting on Enter in a comment continues the comment on the new line") {
        ServerFixture().use { fx ->
            fx.serverProxy.initialize(InitializeParams()).get(5, TimeUnit.SECONDS)
            val xdlUri = "file:///app.xdl"
            // The text after Enter in `  // some| text`, where the editor gave the new line the indent of the comment.
            fx.serverProxy.textDocumentService.didOpen(
                DidOpenTextDocumentParams(TextDocumentItem(xdlUri, "xdl", 1, "javaLib {\n  // some\n   text\n}\n"))
            )

            val edits = fx.serverProxy.textDocumentService.onTypeFormatting(
                org.eclipse.lsp4j.DocumentOnTypeFormattingParams(
                    TextDocumentIdentifier(xdlUri),
                    org.eclipse.lsp4j.FormattingOptions(2, true),
                    Position(2, 2),
                    "\n",
                )
            ).get(5, TimeUnit.SECONDS)

            edits.map { it.range to it.newText } shouldBe listOf(
                Range(Position(2, 0), Position(2, 3)) to "  // ",
            )
        }
    }

    test("definition request returns Location pointing into the schema") {
        ServerFixture().use { fx ->
            fx.serverProxy.initialize(InitializeParams()).get(5, TimeUnit.SECONDS)
            val schemaUri = "file:///s.xdls"
            fx.serverProxy.textDocumentService.didOpen(
                DidOpenTextDocumentParams(
                    TextDocumentItem(
                        schemaUri, "xdls", 1,
                        "root JavaLibrary {\n  javaLib {\n    version: Int = 8\n  }\n}\n",
                    )
                )
            )
            fx.client.awaitPublishCount(schemaUri, 1) shouldBe emptyList()

            val xdlUri = "file:///app.xdl"
            fx.serverProxy.textDocumentService.didOpen(
                DidOpenTextDocumentParams(TextDocumentItem(xdlUri, "xdl", 1, "javaLib {\n}\n"))
            )
            fx.client.awaitPublishCount(xdlUri, 1) shouldBe emptyList()

            val locations = fx.serverProxy.textDocumentService.definition(
                DefinitionParams(TextDocumentIdentifier(xdlUri), Position(0, 3))
            ).get(5, TimeUnit.SECONDS)

            val list = locations.left
            list.size shouldBe 1
            list[0].uri shouldBe schemaUri
            list[0].range shouldBe Range(Position(0, 5), Position(0, 16))
        }
    }

    test("rapid .xdls didChanges settle to the latest version's diagnostics") {
        ServerFixture().use { fx ->
            fx.serverProxy.initialize(InitializeParams()).get(5, TimeUnit.SECONDS)
            val schemaUri = "file:///s.xdls"

            fx.serverProxy.textDocumentService.didOpen(
                DidOpenTextDocumentParams(
                    TextDocumentItem(
                        schemaUri,
                        "xdls",
                        1,
                        "root Foo {\n  body {\n    x: Int = 1\n  }\n}\n",
                    )
                )
            )
            fx.client.awaitPublishCount(schemaUri, 1) shouldBe emptyList()

            // Versions 2 to 5 are valid, and version 6 does not parse. A rebuild of an earlier version, published last,
            // would leave no diagnostic, and `awaitFinalDiagnostics` would time out.
            for (v in 2..5) {
                fx.serverProxy.textDocumentService.didChange(
                    DidChangeTextDocumentParams(
                        VersionedTextDocumentIdentifier(schemaUri, v),
                        listOf(
                            TextDocumentContentChangeEvent(
                                "root Foo {\n  body {\n    x: Int = $v\n  }\n}\n"
                            )
                        ),
                    )
                )
            }
            fx.serverProxy.textDocumentService.didChange(
                DidChangeTextDocumentParams(
                    VersionedTextDocumentIdentifier(schemaUri, 6),
                    listOf(TextDocumentContentChangeEvent("templat Foo {\n}\n")),
                )
            )

            fx.awaitNotificationsIngested(requestUri = schemaUri)
            // The parse error of version 6, however many rebuilds the debounce merged.
            fx.client.awaitFinalDiagnostics(
                schemaUri,
                listOf(
                    Diagnostic(
                        Range(Position(0, 0), Position(0, 7)),
                        "unexpected 'templat'; expected a top-level declaration",
                        DiagnosticSeverity.Error,
                        "xdls-parse",
                    )
                ),
            )
        }
    }

    test("didClose on an .xdls re-evaluates open dependents against the now-empty registry") {
        ServerFixture().use { fx ->
            fx.serverProxy.initialize(InitializeParams()).get(5, TimeUnit.SECONDS)
            val schemaUri = "file:///s.xdls"
            val xdlUri = "file:///app.xdl"

            fx.serverProxy.textDocumentService.didOpen(
                DidOpenTextDocumentParams(
                    TextDocumentItem(
                        schemaUri,
                        "xdls",
                        1,
                        "root JavaLibrary {\n  javaLib {\n    version: Int = 8\n  }\n}\n",
                    )
                )
            )
            fx.client.awaitPublishCount(schemaUri, 1) shouldBe emptyList()

            fx.serverProxy.textDocumentService.didOpen(
                DidOpenTextDocumentParams(
                    TextDocumentItem(xdlUri, "xdl", 1, "javaLib {\n  version 17\n}\n")
                )
            )
            fx.client.awaitPublishCount(xdlUri, 1) shouldBe emptyList()

            // The edit queues a debounced rebuild. The close cancels it and rebuilds at once with no schema, since the
            // schema's URI has no file on disk.
            fx.serverProxy.textDocumentService.didChange(
                DidChangeTextDocumentParams(
                    VersionedTextDocumentIdentifier(schemaUri, 2),
                    listOf(
                        TextDocumentContentChangeEvent(
                            "root JavaLibrary {\n  javaLib {\n    version: Int = 9\n  }\n}\n"
                        )
                    ),
                )
            )
            fx.serverProxy.textDocumentService.didClose(
                DidCloseTextDocumentParams(TextDocumentIdentifier(schemaUri))
            )

            // The configuration stays open, so the request can name it.
            fx.awaitNotificationsIngested(requestUri = xdlUri)
            // The configuration ends with the error of an unknown root, since no schema declares `javaLib`.
            fx.client.awaitFinalDiagnostics(
                xdlUri,
                listOf(
                    Diagnostic(
                        Range(Position(0, 0), Position(0, 7)),
                        "'javaLib' is not a valid root",
                        DiagnosticSeverity.Error,
                        "xdl-eval",
                    )
                ),
            )
        }
    }

    fun deleteRecursively(dir: Path) {
        if (!Files.exists(dir)) return
        Files.walk(dir).use { stream ->
            stream.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
        }
    }

    test("didOpen on broken .xdl publishes a parse-error diagnostic") {
        ServerFixture().use { fx ->
            fx.serverProxy.initialize(InitializeParams()).get(5, TimeUnit.SECONDS)
            val uri = "file:///broken.xdl"
            val text = "foo {\n  x = 1\n}\n"

            fx.serverProxy.textDocumentService.didOpen(
                DidOpenTextDocumentParams(TextDocumentItem(uri, "xdl", 1, text))
            )

            val diagnostics = fx.client.awaitPublishCount(uri, 1)
            diagnostics shouldBe listOf(
                Diagnostic(
                    Range(Position(1, 4), Position(1, 5)),
                    "unexpected '='; properties are separated from their values by whitespace",
                    DiagnosticSeverity.Error,
                    "xdl-parse",
                )
            )
        }
    }

    test("didOpen on clean .xdl with matching schema publishes empty diagnostics") {
        ServerFixture().use { fx ->
            fx.serverProxy.initialize(InitializeParams()).get(5, TimeUnit.SECONDS)
            val schemaUri = "file:///clean.xdls"
            fx.serverProxy.textDocumentService.didOpen(
                DidOpenTextDocumentParams(
                    TextDocumentItem(
                        schemaUri,
                        "xdls",
                        1,
                        "root JavaLibrary {\n  javaLib {\n    version: Int = 8\n  }\n}\n",
                    )
                )
            )
            fx.client.awaitPublishCount(schemaUri, 1) shouldBe emptyList()

            val uri = "file:///clean.xdl"
            fx.serverProxy.textDocumentService.didOpen(
                DidOpenTextDocumentParams(
                    TextDocumentItem(uri, "xdl", 1, "javaLib {\n  version 17\n}\n")
                )
            )

            fx.client.awaitPublishCount(uri, 1) shouldBe emptyList()
        }
    }

    test("didChange replacing parse-error text with clean clears diagnostics") {
        ServerFixture().use { fx ->
            fx.serverProxy.initialize(InitializeParams()).get(5, TimeUnit.SECONDS)
            val schemaUri = "file:///fixme.xdls"
            fx.serverProxy.textDocumentService.didOpen(
                DidOpenTextDocumentParams(
                    TextDocumentItem(
                        schemaUri,
                        "xdls",
                        1,
                        "root Foo {\n  foo {\n    x: Int = 1\n  }\n}\n",
                    )
                )
            )
            fx.client.awaitPublishCount(schemaUri, 1) shouldBe emptyList()

            val uri = "file:///fixme.xdl"
            fx.serverProxy.textDocumentService.didOpen(
                DidOpenTextDocumentParams(TextDocumentItem(uri, "xdl", 1, "foo {\n  x = 1\n}\n"))
            )
            fx.client.awaitPublishCount(uri, 1).size shouldBe 1

            fx.serverProxy.textDocumentService.didChange(
                DidChangeTextDocumentParams(
                    VersionedTextDocumentIdentifier(uri, 2),
                    listOf(TextDocumentContentChangeEvent("foo {\n  x 1\n}\n"))
                )
            )

            fx.client.awaitPublishCount(uri, 2) shouldBe emptyList()
        }
    }

    test("didClose clears diagnostics") {
        ServerFixture().use { fx ->
            fx.serverProxy.initialize(InitializeParams()).get(5, TimeUnit.SECONDS)
            val uri = "file:///closing.xdl"

            fx.serverProxy.textDocumentService.didOpen(
                DidOpenTextDocumentParams(TextDocumentItem(uri, "xdl", 1, "foo {\n  x = 1\n}\n"))
            )
            fx.client.awaitPublishCount(uri, 1).size shouldBe 1

            fx.serverProxy.textDocumentService.didClose(
                DidCloseTextDocumentParams(TextDocumentIdentifier(uri))
            )

            fx.client.awaitPublishCount(uri, 2) shouldBe emptyList()
        }
    }

    test("didOpen .xdls then .xdl publishes eval diagnostics on the .xdl") {
        ServerFixture().use { fx ->
            fx.serverProxy.initialize(InitializeParams()).get(5, TimeUnit.SECONDS)
            val xdlsUri = "file:///s.xdls"
            val xdlUri = "file:///app.xdl"

            fx.serverProxy.textDocumentService.didOpen(
                DidOpenTextDocumentParams(
                    TextDocumentItem(
                        xdlsUri,
                        "xdls",
                        1,
                        "root JavaLibrary {\n  javaLib {\n    version: Int\n  }\n}\n",
                    )
                )
            )
            // The valid schema is published with no diagnostic.
            fx.client.awaitPublishCount(xdlsUri, 1) shouldBe emptyList()

            fx.serverProxy.textDocumentService.didOpen(
                DidOpenTextDocumentParams(
                    TextDocumentItem(
                        xdlUri,
                        "xdl",
                        1,
                        "javaLib {\n  version \"x\"\n}\n",
                    )
                )
            )

            fx.client.awaitPublishCount(xdlUri, 1) shouldBe listOf(
                Diagnostic(
                    Range(Position(1, 10), Position(1, 13)),
                    "type mismatch: expected Int, got String",
                    DiagnosticSeverity.Error,
                    "xdl-eval",
                )
            )
        }
    }

    test("didOpen broken .xdls publishes a parse-error diagnostic on the .xdls") {
        ServerFixture().use { fx ->
            fx.serverProxy.initialize(InitializeParams()).get(5, TimeUnit.SECONDS)
            val uri = "file:///broken.xdls"

            fx.serverProxy.textDocumentService.didOpen(
                DidOpenTextDocumentParams(
                    TextDocumentItem(uri, "xdls", 1, "templat Foo {\n}\n")
                )
            )

            fx.client.awaitPublishCount(uri, 1) shouldBe listOf(
                Diagnostic(
                    Range(Position(0, 0), Position(0, 7)),
                    "unexpected 'templat'; expected a top-level declaration",
                    DiagnosticSeverity.Error,
                    "xdls-parse",
                )
            )
        }
    }

    test("R-class registry-build error attaches to the originating .xdls URI") {
        ServerFixture().use { fx ->
            fx.serverProxy.initialize(InitializeParams()).get(5, TimeUnit.SECONDS)
            val cleanUri = "file:///clean.xdls"
            val brokenUri = "file:///broken.xdls"

            fx.serverProxy.textDocumentService.didOpen(
                DidOpenTextDocumentParams(
                    TextDocumentItem(
                        cleanUri,
                        "xdls",
                        1,
                        "root Clean {\n  clean {\n    x: Int = 1\n  }\n}\n",
                    )
                )
            )
            fx.client.awaitPublishCount(cleanUri, 1) shouldBe emptyList()

            fx.serverProxy.textDocumentService.didOpen(
                DidOpenTextDocumentParams(
                    TextDocumentItem(
                        brokenUri,
                        "xdls",
                        1,
                        "root Broken {\n  broken {\n    y: NotARealType\n  }\n}\n",
                    )
                )
            )

            val brokenDiags = fx.client.awaitPublishCount(brokenUri, 1)
            brokenDiags.size shouldBe 1
            val brokenDiag = brokenDiags.single()
            brokenDiag.range shouldBe Range(Position(2, 7), Position(2, 19))
            Diagnostics.messageText(brokenDiag) shouldBe "unresolved reference 'NotARealType'"
            brokenDiag.severity shouldBe DiagnosticSeverity.Error
            brokenDiag.source shouldBe "xdl-eval"
            // The diagnostic crosses the JSON-RPC pipe, so its `data` is a gson `JsonElement`, which
            // `readUnresolvedReference` reads as it reads a `Map`.
            Diagnostics.codeOf(brokenDiag) shouldBe DiagnosticCodes.R_UNRESOLVED_REFERENCE
            Diagnostics.readUnresolvedReference(brokenDiag.data) shouldBe "NotARealType"
            // The valid schema gets none of the registry errors of `broken.xdls`.
            fx.client.lastDiagnosticsFor(cleanUri) shouldBe emptyList()
        }
    }

    test("workspace scan picks up .xdls on disk and uses it for .xdl evaluation") {
        val tempDir = Files.createTempDirectory("xdl-lsp-scan")
        try {
            val schemaPath = tempDir.resolve("core.xdls")
            Files.writeString(
                schemaPath,
                "root JavaLibrary {\n  javaLib {\n    version: Int\n  }\n}\n",
            )
            val schemaUri = Uris.toUri(schemaPath)
            val folderUri = Uris.toUri(tempDir)

            ServerFixture().use { fx ->
                val initParams = InitializeParams().apply {
                    processId = ProcessHandle.current().pid().toInt()
                    workspaceFolders = listOf(WorkspaceFolder(folderUri, "test"))
                }
                fx.serverProxy.initialize(initParams).get(5, TimeUnit.SECONDS)
                fx.serverProxy.initialized(InitializedParams())

                // The scan has run when the schema on disk is published with no diagnostic.
                fx.client.awaitPublishCount(schemaUri, 1) shouldBe emptyList()

                val xdlUri = "file:///app.xdl"
                fx.serverProxy.textDocumentService.didOpen(
                    DidOpenTextDocumentParams(
                        TextDocumentItem(
                            xdlUri, "xdl", 1, "javaLib {\n  version \"x\"\n}\n",
                        )
                    )
                )

                fx.client.awaitPublishCount(xdlUri, 1) shouldBe listOf(
                    Diagnostic(
                        Range(Position(1, 10), Position(1, 13)),
                        "type mismatch: expected Int, got String",
                        DiagnosticSeverity.Error,
                        "xdl-eval",
                    )
                )
            }
        } finally {
            deleteRecursively(tempDir)
        }
    }

    test("closing an editor-opened .xdls that exists on disk preserves it in the workspace") {
        val tempDir = Files.createTempDirectory("xdl-lsp-close-xdls")
        try {
            val schemaPath = tempDir.resolve("core.xdls")
            val schemaText = "root JavaLibrary {\n  javaLib {\n    version: Int\n  }\n}\n"
            Files.writeString(schemaPath, schemaText)
            val schemaUri = Uris.toUri(schemaPath)
            val folderUri = Uris.toUri(tempDir)

            ServerFixture().use { fx ->
                val initParams = InitializeParams().apply {
                    processId = ProcessHandle.current().pid().toInt()
                    workspaceFolders = listOf(WorkspaceFolder(folderUri, "test"))
                }
                fx.serverProxy.initialize(initParams).get(5, TimeUnit.SECONDS)
                fx.serverProxy.initialized(InitializedParams())

                // The scan finds the schema on disk, which is valid.
                fx.client.awaitPublishCount(schemaUri, 1) shouldBe emptyList()

                // The configuration is valid against the schema on disk.
                val xdlUri = "file:///app.xdl"
                fx.serverProxy.textDocumentService.didOpen(
                    DidOpenTextDocumentParams(
                        TextDocumentItem(xdlUri, "xdl", 1, "javaLib {\n  version 17\n}\n")
                    )
                )
                fx.client.awaitPublishCount(xdlUri, 1) shouldBe emptyList()

                // The user opens the schema in the editor, as goto-definition does.
                fx.serverProxy.textDocumentService.didOpen(
                    DidOpenTextDocumentParams(TextDocumentItem(schemaUri, "xdls", 1, schemaText))
                )

                // The user closes the schema's tab. The schema stays in the workspace, since it is a file on disk.
                fx.serverProxy.textDocumentService.didClose(
                    DidCloseTextDocumentParams(TextDocumentIdentifier(schemaUri))
                )
                fx.awaitIdle() shouldBe true

                // The configuration still resolves `javaLib`.
                fx.client.awaitFinalDiagnostics(xdlUri, emptyList())
            }
        } finally {
            deleteRecursively(tempDir)
        }
    }

    test("closing an unsaved-edited .xdls reverts the workspace to the on-disk version") {
        val tempDir = Files.createTempDirectory("xdl-lsp-close-drift")
        try {
            val schemaPath = tempDir.resolve("core.xdls")
            val diskSchema = "root JavaLibrary {\n  javaLib {\n    version: Int\n  }\n}\n"
            Files.writeString(schemaPath, diskSchema)
            val schemaUri = Uris.toUri(schemaPath)
            val folderUri = Uris.toUri(tempDir)

            ServerFixture().use { fx ->
                val initParams = InitializeParams().apply {
                    processId = ProcessHandle.current().pid().toInt()
                    workspaceFolders = listOf(WorkspaceFolder(folderUri, "test"))
                }
                fx.serverProxy.initialize(initParams).get(5, TimeUnit.SECONDS)
                fx.serverProxy.initialized(InitializedParams())

                fx.client.awaitPublishCount(schemaUri, 1) shouldBe emptyList()

                val xdlUri = "file:///app.xdl"
                fx.serverProxy.textDocumentService.didOpen(
                    DidOpenTextDocumentParams(
                        TextDocumentItem(xdlUri, "xdl", 1, "javaLib {\n  version 17\n}\n")
                    )
                )
                fx.client.awaitPublishCount(xdlUri, 1) shouldBe emptyList()

                // The editor opens the schema, with the text of its file.
                fx.serverProxy.textDocumentService.didOpen(
                    DidOpenTextDocumentParams(TextDocumentItem(schemaUri, "xdls", 1, diskSchema))
                )

                // The user removes `version: Int` from the buffer and does not save. The property written in the
                // configuration is then unknown, an error of the evaluation.
                val draftSchema = "root JavaLibrary {\n  javaLib {\n  }\n}\n"
                fx.serverProxy.textDocumentService.didChange(
                    DidChangeTextDocumentParams(
                        VersionedTextDocumentIdentifier(schemaUri, 2),
                        listOf(TextDocumentContentChangeEvent(draftSchema)),
                    )
                )
                fx.client.awaitFinalDiagnostics(
                    xdlUri,
                    listOf(
                        Diagnostic(
                            Range(Position(1, 2), Position(1, 9)),
                            "unknown property 'version'",
                            DiagnosticSeverity.Error,
                            "xdl-eval",
                        )
                    ),
                )

                // The user closes the schema with no save. The server reads its file again, which still has
                // `version: Int`, and the configuration is valid again.
                fx.serverProxy.textDocumentService.didClose(
                    DidCloseTextDocumentParams(TextDocumentIdentifier(schemaUri))
                )
                fx.awaitIdle() shouldBe true

                fx.client.awaitFinalDiagnostics(xdlUri, emptyList())
            }
        } finally {
            deleteRecursively(tempDir)
        }
    }

    test("initialize with rootUri (no workspaceFolders) still scans the schema folder") {
        val tempDir = Files.createTempDirectory("xdl-lsp-rooturi")
        try {
            val schemaPath = tempDir.resolve("core.xdls")
            Files.writeString(
                schemaPath,
                "root JavaLibrary {\n  javaLib {\n    version: Int\n  }\n}\n",
            )

            ServerFixture().use { fx ->
                // A client that sends only the deprecated `rootUri`, with no `workspaceFolders`.
                val initParams = InitializeParams().apply {
                    processId = ProcessHandle.current().pid().toInt()
                    rootUri = Uris.toUri(tempDir)
                    workspaceFolders = null
                }
                fx.serverProxy.initialize(initParams).get(5, TimeUnit.SECONDS)
                fx.serverProxy.initialized(InitializedParams())

                val schemaUri = Uris.toUri(schemaPath)
                fx.client.awaitPublishCount(schemaUri, 1) shouldBe emptyList()

                val xdlUri = "file:///app.xdl"
                fx.serverProxy.textDocumentService.didOpen(
                    DidOpenTextDocumentParams(
                        TextDocumentItem(
                            xdlUri, "xdl", 1, "javaLib {\n  version \"x\"\n}\n",
                        )
                    )
                )

                fx.client.awaitPublishCount(xdlUri, 1) shouldBe listOf(
                    Diagnostic(
                        Range(Position(1, 10), Position(1, 13)),
                        "type mismatch: expected Int, got String",
                        DiagnosticSeverity.Error,
                        "xdl-eval",
                    )
                )
            }
        } finally {
            deleteRecursively(tempDir)
        }
    }

    test("didChangeWatchedFiles Created event for .xdls outside open buffers triggers rebuild") {
        val tempDir = Files.createTempDirectory("xdl-lsp-watch")
        try {
            ServerFixture().use { fx ->
                fx.serverProxy.initialize(InitializeParams().apply {
                    processId = ProcessHandle.current().pid().toInt()
                    workspaceFolders = listOf(WorkspaceFolder(Uris.toUri(tempDir), "test"))
                }).get(5, TimeUnit.SECONDS)
                fx.serverProxy.initialized(InitializedParams())
                // The workspace load that `initialized` queues ends in a follow-up that evaluates the open
                // configurations again. A configuration opened during the load is published twice with the same error,
                // and the test would count the second publish as the rebuild's. A request answered after `initialized`
                // shows that the server has it, and `awaitIdle` then waits for the load and its follow-up.
                fx.serverProxy.workspaceService.symbol(WorkspaceSymbolParams("")).get(5, TimeUnit.SECONDS)
                fx.awaitIdle() shouldBe true

                // The folder is empty, so the configuration names an unknown root.
                val xdlUri = "file:///app.xdl"
                fx.serverProxy.textDocumentService.didOpen(
                    DidOpenTextDocumentParams(
                        TextDocumentItem(
                            xdlUri, "xdl", 1, "javaLib {\n  version 17\n}\n",
                        )
                    )
                )
                val initialDiags = fx.client.awaitPublishCount(xdlUri, 1)
                initialDiags.size shouldBe 1
                initialDiags.single().source shouldBe "xdl-eval"

                // A schema written to disk, and the watched-file event that a client sends for it.
                val schemaPath = tempDir.resolve("core.xdls")
                Files.writeString(
                    schemaPath,
                    "root JavaLibrary {\n  javaLib {\n    version: Int = 8\n  }\n}\n",
                )
                fx.serverProxy.workspaceService.didChangeWatchedFiles(
                    DidChangeWatchedFilesParams(
                        listOf(FileEvent(Uris.toUri(schemaPath), FileChangeType.Created))
                    )
                )

                // The configuration, evaluated again against the new schema, is valid.
                fx.client.awaitPublishCount(xdlUri, 2) shouldBe emptyList()
            }
        } finally {
            deleteRecursively(tempDir)
        }
    }

    test("didChange .xdls re-evaluates open .xdl") {
        ServerFixture().use { fx ->
            fx.serverProxy.initialize(InitializeParams()).get(5, TimeUnit.SECONDS)
            val xdlsUri = "file:///s.xdls"
            val xdlUri = "file:///app.xdl"

            // The schema gives `version` a default, and no `version` is written in the configuration.
            fx.serverProxy.textDocumentService.didOpen(
                DidOpenTextDocumentParams(
                    TextDocumentItem(
                        xdlsUri,
                        "xdls",
                        1,
                        "root JavaLibrary {\n  javaLib {\n    version: Int = 8\n  }\n}\n",
                    )
                )
            )
            fx.client.awaitPublishCount(xdlsUri, 1) shouldBe emptyList()

            fx.serverProxy.textDocumentService.didOpen(
                DidOpenTextDocumentParams(
                    TextDocumentItem(xdlUri, "xdl", 1, "javaLib {\n}\n")
                )
            )
            fx.client.awaitPublishCount(xdlUri, 1) shouldBe emptyList()

            // The edit removes the default, and `version` becomes required.
            fx.serverProxy.textDocumentService.didChange(
                DidChangeTextDocumentParams(
                    VersionedTextDocumentIdentifier(xdlsUri, 2),
                    listOf(
                        TextDocumentContentChangeEvent(
                            "root JavaLibrary {\n  javaLib {\n    version: Int\n  }\n}\n"
                        )
                    ),
                )
            )

            // The schema stays valid, and the configuration, evaluated again, reports the missing property.
            val missingDiags = fx.client.awaitPublishCount(xdlUri, 2)
            missingDiags.size shouldBe 1
            val missingDiag = missingDiags.single()
            missingDiag.range shouldBe Range(Position(0, 0), Position(1, 1))
            Diagnostics.messageText(missingDiag) shouldBe "missing required property 'version' on 'javaLib'"
            missingDiag.severity shouldBe DiagnosticSeverity.Error
            missingDiag.source shouldBe "xdl-eval"
            // The diagnostic crosses the JSON-RPC pipe, so its `data` is a gson `JsonElement`, which
            // `readMissingProperty` reads as it reads a `Map`.
            Diagnostics.codeOf(missingDiag) shouldBe DiagnosticCodes.C_MISSING_PROPERTY
            Diagnostics.readMissingProperty(missingDiag.data) shouldBe MissingPropertyInfo("version", "javaLib")
        }
    }
})
