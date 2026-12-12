package xdl.lsp

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.ints.shouldBeGreaterThanOrEqual
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import org.eclipse.lsp4j.CodeActionContext
import org.eclipse.lsp4j.CodeActionParams
import org.eclipse.lsp4j.CodeLensParams
import org.eclipse.lsp4j.CompletionParams
import org.eclipse.lsp4j.DefinitionParams
import org.eclipse.lsp4j.DidChangeTextDocumentParams
import org.eclipse.lsp4j.DidCloseTextDocumentParams
import org.eclipse.lsp4j.DidOpenTextDocumentParams
import org.eclipse.lsp4j.DocumentDiagnosticParams
import org.eclipse.lsp4j.DocumentFormattingParams
import org.eclipse.lsp4j.DocumentSymbolParams
import org.eclipse.lsp4j.ExecuteCommandParams
import org.eclipse.lsp4j.FoldingRangeRequestParams
import org.eclipse.lsp4j.FormattingOptions
import org.eclipse.lsp4j.Hover
import org.eclipse.lsp4j.HoverParams
import org.eclipse.lsp4j.InitializeParams
import org.eclipse.lsp4j.InitializedParams
import org.eclipse.lsp4j.InlayHintParams
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.ReferenceContext
import org.eclipse.lsp4j.ReferenceParams
import org.eclipse.lsp4j.RenameParams
import org.eclipse.lsp4j.SemanticTokensParams
import org.eclipse.lsp4j.TextDocumentContentChangeEvent
import org.eclipse.lsp4j.TextDocumentIdentifier
import org.eclipse.lsp4j.TextDocumentItem
import org.eclipse.lsp4j.VersionedTextDocumentIdentifier
import org.eclipse.lsp4j.WorkspaceFolder
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException
import org.eclipse.lsp4j.jsonrpc.messages.ResponseErrorCode
import org.eclipse.lsp4j.jsonrpc.services.ServiceEndpoints
import xdl.format.Formatter
import xdl.lsp.internal.Uris
import xdl.lsp.manifest.KIND_BUILD_SCRIPTS
import xdl.lsp.manifest.ManifestWriter
import xdl.lsp.manifest.ROLE_CONFIG
import xdl.lsp.manifest.SELECTOR_CONFIG_SCRIPTS
import xdl.lsp.manifest.Selector
import xdl.lsp.manifest.Universe
import xdl.lsp.manifest.UniverseFiles
import xdl.lsp.support.CoordinatorFixture
import xdl.lsp.support.ManualExecutor
import xdl.lsp.support.RecordingClient
import xdl.lsp.support.applyTextEdits
import xdl.lsp.support.buildManifest
import xdl.lsp.support.pluginSourcesManifest
import xdl.lsp.support.uriOf
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/**
 * The answer of each request against the text of the latest `didOpen` or `didChange` sent before it, however busy the
 * writer is (`docs/specs/language-server.md` §3.1). A request that reads no state of the writer's is answered at once
 * from the text last sent (§3.2).
 */
class RequestOrderingSpec : FunSpec({

    class Server(val fx: CoordinatorFixture = CoordinatorFixture()) : AutoCloseable {
        val documents = XdlTextDocumentService(fx.coordinator)
        val workspace = XdlWorkspaceService(fx.coordinator)

        override fun close() = fx.close()

        fun open(uri: String, text: String, version: Int = 1, languageId: String = "xdl") =
            documents.didOpen(DidOpenTextDocumentParams(TextDocumentItem(uri, languageId, version, text)))

        fun change(uri: String, text: String, version: Int) = documents.didChange(
            DidChangeTextDocumentParams(VersionedTextDocumentIdentifier(uri, version), listOf(TextDocumentContentChangeEvent(text))),
        )

        fun close(uri: String) = documents.didClose(DidCloseTextDocumentParams(TextDocumentIdentifier(uri)))

        fun <T> whileWriterBusy(notifications: () -> Unit, request: () -> CompletableFuture<T>): T =
            fx.coordinator.answerWhileWriterBusy(notifications, request)

        fun <T> answeredWithWriterBusy(notifications: () -> Unit, request: () -> CompletableFuture<T>): T =
            fx.coordinator.answerWithWriterBusy(notifications, request)
    }

    test("formatting requested right after didChange is computed from the changed text, at once, and never corrupts it") {
        val server = autoClose(Server())
        val uri = "file:///ordering/format/app.xdl"
        server.open(uri, "app {\n      name    \"x\"\n}\n")
        server.fx.awaitIdle()

        // A line added, and formatting asked for at once.
        val changed = "app {\n      name    \"x\"\n      port 9090\n}\n"
        val edits = server.answeredWithWriterBusy({ server.change(uri, changed, version = 2) }) {
            server.documents.formatting(DocumentFormattingParams(TextDocumentIdentifier(uri), FormattingOptions(2, true)))
        }

        applyTextEdits(changed, edits) shouldBe Formatter.format(changed, Formatter.Language.Xdl)
    }

    test("a config's semantic tokens requested right after didOpen are computed from the opened text, at once") {
        val server = autoClose(Server())
        val uri = "file:///ordering/open/app.xdl"

        val tokens = server.answeredWithWriterBusy({ server.open(uri, "app {\n  name \"x\"\n}\n") }) {
            server.documents.semanticTokensFull(SemanticTokensParams(TextDocumentIdentifier(uri)))
        }

        tokens.data shouldNotBe emptyList<Int>()
        tokens.data shouldBe server.fx.coordinator.computeSemanticTokens(uri).toList()
    }

    test("a config closed and reopened while the writer is busy has its outline answered from the reopened text, at once") {
        val server = autoClose(Server())
        val uri = "file:///ordering/reopen/app.xdl"
        server.open(uri, "app {\n  name \"before\"\n}\n")
        server.fx.awaitIdle()

        val symbols = server.answeredWithWriterBusy({
            server.close(uri)
            server.open(uri, "other {\n  size 3\n}\n")
        }) {
            server.documents.documentSymbol(DocumentSymbolParams(TextDocumentIdentifier(uri)))
        }

        symbols.map { it.right.name } shouldBe listOf("other")
        server.fx.coordinator.openDocumentUris() shouldContain uri
    }

    test("folding requested right after didChange is computed from the changed text, at once") {
        val server = autoClose(Server())
        val uri = "file:///ordering/folding/s.xdls"
        server.open(uri, "root T {\n  t {\n    a: Int?\n  }\n}\n", languageId = "xdls")
        server.fx.awaitIdle()

        val ranges = server.answeredWithWriterBusy({ server.change(uri, "record R {\n  a: Int?\n}\n", version = 2) }) {
            server.documents.foldingRange(FoldingRangeRequestParams(TextDocumentIdentifier(uri)))
        }

        ranges.map { it.startLine to it.endLine } shouldBe listOf(0 to 2)
    }

    test("a schema's outline, which reads its universe, still waits for the writer") {
        val server = autoClose(Server())
        val uri = "file:///ordering/schema-outline/s.xdls"
        server.open(uri, "record A {\n  a: Int?\n}\n", languageId = "xdls")
        server.fx.awaitIdle()

        val symbols = server.whileWriterBusy({ server.change(uri, "record B {\n  b: Int?\n}\n", version = 2) }) {
            server.documents.documentSymbol(DocumentSymbolParams(TextDocumentIdentifier(uri)))
        }

        symbols.map { it.right.name } shouldBe listOf("B")
    }

    val schema = "root Service {\n  service {\n    port: Int\n  }\n}\n"
    /** [schema] one line further down, where a position means something other than in [schema]. */
    val editedSchema = "// header\n$schema"

    /** The URIs of a schema and a config. Opens both on [server], then waits until it is idle. */
    fun schemaAndConfig(server: Server): Pair<String, String> {
        val ws = tempdir().realpathed()
        val schemaFile = File(ws, "lib.xdls").apply { writeText(schema) }
        val configFile = File(ws, "settings.gradle.xdl").apply { writeText("service {\n  port 8080\n}\n") }
        server.fx.coordinator.commitManifests("gradle", listOf(buildManifest(ws, schemaFile, defaultsHosts = emptyList())))
        server.open(uriOf(schemaFile), schema, languageId = "xdls")
        server.open(uriOf(configFile), configFile.readText())
        server.fx.awaitIdle()
        return uriOf(schemaFile) to uriOf(configFile)
    }

    test("find-references right after an edit to a schema walks the edited text") {
        val server = autoClose(Server())
        val (schemaUri, _) = schemaAndConfig(server)

        val locations = server.whileWriterBusy({ server.change(schemaUri, editedSchema, version = 2) }) {
            // `Service`, on line 1 of version 2.
            server.documents.references(ReferenceParams(TextDocumentIdentifier(schemaUri), Position(1, 9), ReferenceContext(true)))
        }

        locations.filter { it.uri == schemaUri }.map { it.range.start.line to it.range.start.character } shouldContain (1 to 5)
    }

    test("a rename right after an edit to a schema edits the edited text, stamped with its version") {
        val server = autoClose(Server())
        server.fx.coordinator.setVersionedRenameEdits(true)
        val (schemaUri, configUri) = schemaAndConfig(server)

        val edit = server.whileWriterBusy({ server.change(schemaUri, editedSchema, version = 2) }) {
            // `service`, the block name, on line 2 of version 2.
            server.documents.rename(RenameParams(TextDocumentIdentifier(schemaUri), Position(2, 4), "svc"))
        }

        val byUri = edit.documentChanges.orEmpty().mapNotNull { it.left }.associateBy { it.textDocument.uri }
        val schemaEdit = byUri[schemaUri].shouldNotBeNull()
        schemaEdit.textDocument.version shouldBe 2
        applyTextEdits(editedSchema, schemaEdit.edits.mapNotNull { it.left }) shouldBe editedSchema.replace("  service {", "  svc {")
        byUri[configUri].shouldNotBeNull().textDocument.version shouldBe 1
    }

    test("Add Reaction right after an edit to a source schema reads the edited text") {
        val ws = tempdir().realpathed()
        val schemasDir = File(ws, "src/main/xdl").apply { mkdirs() }
        val schemaUri = uriOf(File(schemasDir, "s.xdls"))
        val text = "root Foo {\n  foo {\n    name: String\n  }\n}\n"
        val server = autoClose(Server())
        server.fx.coordinator.setCreateFileSupported(true)
        server.fx.coordinator.commitManifests("gradle", listOf(pluginSourcesManifest(schemasDir, id = "schemas:lib")))
        server.open(schemaUri, text, languageId = "xdls")
        server.fx.awaitIdle()

        // With six lines on top, `Foo` is on line 6 of version 2, past the end of version 1.
        val onFoo = Range(Position(6, 10), Position(6, 10))
        val actions = server.whileWriterBusy({ server.change(schemaUri, "// header\n".repeat(6) + text, version = 2) }) {
            server.documents.codeAction(CodeActionParams(TextDocumentIdentifier(schemaUri), onFoo, CodeActionContext(emptyList())))
        }

        actions.map { it.right.title } shouldBe listOf("Add Reaction")
    }

    context("a request waiting for a rebuild does not wait for the rebuild's follow-up") {
        // The follow-up publishes the diagnostics of every schema and evaluates the open configs again, and none of
        // these requests reads what it changes. Each test parks it until the request is answered. A request computed
        // on the writer runs as its wait, before the follow-up (`Coordinator.onWriterAfterQueuedWork`).
        val requests: List<Pair<String, (Server, String, String) -> CompletableFuture<*>>> = listOf(
            "document symbols" to { server, schemaUri, _ ->
                server.documents.documentSymbol(DocumentSymbolParams(TextDocumentIdentifier(schemaUri)))
            },
            "pull diagnostics" to { server, _, configUri ->
                server.documents.diagnostic(DocumentDiagnosticParams(TextDocumentIdentifier(configUri)))
            },
            "the effective definition export" to { server, _, configUri ->
                server.workspace.executeCommand(ExecuteCommandParams(ExplainCommands.EFFECTIVE_JSON, listOf(configUri)))
            },
            "the contributions export" to { server, _, configUri ->
                server.workspace.executeCommand(ExecuteCommandParams(ExplainCommands.CONTRIBUTIONS_JSON, listOf(configUri)))
            },
        )
        for ((name, request) in requests) {
            test(name) {
                val server = autoClose(Server())
                val (schemaUri, configUri) = schemaAndConfig(server)
                val followUpReached = CompletableFuture<Unit>()
                val followUpRelease = CountDownLatch(1)
                server.fx.coordinator.followUpHook = {
                    server.fx.coordinator.followUpHook = null
                    followUpReached.complete(Unit)
                    followUpRelease.await(60, TimeUnit.SECONDS)
                }
                try {
                    // The open of a new schema rebuilds the universe in its task.
                    val other = "file:///ordering/follow-up/other.xdls"
                    val answer = server.whileWriterBusy({ server.open(other, "record Other {\n}\n", languageId = "xdls") }) {
                        request(server, schemaUri, configUri).thenApply { followUpRelease.countDown(); it }
                    }
                    answer.shouldNotBeNull()
                } finally {
                    followUpRelease.countDown()
                }
                withClue("the rebuild had a follow-up") { followUpReached.isDone shouldBe true }
            }
        }
    }

    test("a request during the eager pass waits for a fill of it, not the whole pass") {
        // The eager pass evaluates every closed build script of the rebuilt universe, one at a time here. A request
        // queued behind the follow-up that starts the pass is answered before the first fill of the pass.
        val evals = ManualExecutor()
        val server = autoClose(Server(CoordinatorFixture(evalExecutor = evals)))
        val coordinator = server.fx.coordinator
        coordinator.setEagerDiagnostics(true)
        coordinator.eagerInFlightLimit = 1
        val ws = tempdir().realpathed()
        val schemaFile = File(ws, "s.xdls").apply { writeText("root App {\n  app {\n    name: String?\n  }\n}\n") }
        val configs = listOf("settings.gradle.xdl", "build.gradle.xdl", "lib/build.gradle.xdl").map {
            File(ws, it).apply { parentFile.mkdirs(); writeText("app {\n  nope 1\n}\n") }
        }
        val dispatchedBeforeAnswer = CompletableFuture<Int>()
        coordinator.followUpHook = {
            coordinator.followUpHook = null
            // On the writer, at the start of the follow-up, so that the request is queued behind it.
            val request = thread(isDaemon = true) {
                runCatching { coordinator.onWriterAfterQueuedWork { evals.pending }.get(20, TimeUnit.SECONDS) }
                    .fold(dispatchedBeforeAnswer::complete, dispatchedBeforeAnswer::completeExceptionally)
            }
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
            while (request.state != Thread.State.TIMED_WAITING) {
                check(System.nanoTime() < deadline) { "the request did not wait for the writer" }
                Thread.onSpinWait()
            }
        }

        coordinator.commitManifests("gradle", listOf(buildManifest(ws, schemaFile, defaultsHosts = emptyList())))

        dispatchedBeforeAnswer.get(20, TimeUnit.SECONDS) shouldBe 0
        // The pass goes on after the request, to every config.
        repeat(configs.size + 1) {
            server.fx.awaitIdle()
            evals.runAll()
        }
        for (config in configs) server.fx.client.latestDiagnostics(uriOf(config)).shouldNotBeEmpty()
    }

    test("an open config's evaluation is queued behind the eager pass's evaluations in flight at most") {
        // The pass has one evaluation in flight at a time here. A request waits for the evaluation of an open config,
        // which is queued behind that one evaluation and not behind the whole pass.
        val evals = ManualExecutor()
        val server = autoClose(Server(CoordinatorFixture(evalExecutor = evals)))
        val coordinator = server.fx.coordinator
        coordinator.setEagerDiagnostics(true)
        coordinator.eagerInFlightLimit = 1
        val ws = tempdir().realpathed()
        val schemaFile = File(ws, "s.xdls").apply { writeText("root App {\n  app {\n    name: String?\n  }\n}\n") }
        val configs = listOf("settings.gradle.xdl", "build.gradle.xdl", "lib/build.gradle.xdl").map {
            File(ws, it).apply { parentFile.mkdirs(); writeText("app {\n  nope 1\n}\n") }
        }

        coordinator.commitManifests("gradle", listOf(buildManifest(ws, schemaFile, defaultsHosts = emptyList())))
        server.fx.awaitIdle()
        withClue("precondition: one evaluation of the pass is in flight") { evals.pending shouldBe 1 }

        // Opened during the pass, a config is evaluated right behind it, before the next.
        val opened = File(ws, "app/build.gradle.xdl").apply { parentFile.mkdirs(); writeText("app {\n  nope 1\n}\n") }
        server.open(uriOf(opened), opened.readText())
        server.fx.awaitQueuedWork()
        evals.pending shouldBe 2
        // The two evaluations dispatched run here, the pass's first, then the opened config's. The end of the first
        // queues the next config of the pass on the writer, which hands it to `evals` with no run.
        //
        // Deliberate: the test runs the two with `runNext`, and not with `runAll`, whose run would race that hand-off
        // and make the counts below vary.
        check(evals.runNext()) { "the in-flight eager config's evaluation did not run" }
        check(evals.runNext()) { "the opened config's evaluation did not run" }
        server.fx.awaitQueuedWork()
        server.fx.client.latestDiagnostics(uriOf(opened)).shouldNotBeEmpty()
        withClue("the next config of the pass is dispatched only once the first is evaluated") {
            evals.pending shouldBe 1
            configs.count { server.fx.client.latestDiagnostics(uriOf(it)).isNotEmpty() } shouldBe 1
        }

        repeat(configs.size) {
            server.fx.awaitIdle()
            evals.runAll()
        }
        for (config in configs) server.fx.client.latestDiagnostics(uriOf(config)).shouldNotBeEmpty()
    }

    test("a request that reads a config's tree leaves the connection free while its evaluation runs") {
        // Code actions, inlay hints and code lenses wait for the evaluation of their text on a thread other than the
        // connection's (`Answers.afterCurrentEval`).
        val evals = ManualExecutor()
        val server = autoClose(Server(CoordinatorFixture(evalExecutor = evals)))
        server.fx.coordinator.currentEvalTimeoutMillis = 10_000
        server.fx.coordinator.setInlayHintClasses(InlayHintProvider.Class.entries.toSet())
        server.fx.coordinator.setDocumentEffectiveDefinitionLensEnabled(true)
        server.open("file:///ordering/decorations/s.xdls", "root LibA {\n  liba {\n    version: Int\n    name: String\n  }\n}\n", languageId = "xdls")
        server.fx.awaitIdle()
        val uri = "file:///ordering/decorations/app.xdl"
        val doc = TextDocumentIdentifier(uri)
        server.open(uri, "liba {\n  version 17\n}\n")
        server.fx.awaitQueuedWork()

        val actions = server.documents.codeAction(CodeActionParams(doc, Range(Position(0, 2), Position(0, 2)), CodeActionContext(emptyList())))
        val hints = server.documents.inlayHint(InlayHintParams(doc, Range(Position(0, 0), Position(3, 0))))
        val lenses = server.documents.codeLens(CodeLensParams(doc))
        withClue("answered once the evaluation has run") {
            listOf(actions, hints, lenses).map { it.isDone } shouldBe listOf(false, false, false)
        }

        evals.runAll()

        actions.get(20, TimeUnit.SECONDS).map { it.right.title } shouldContain "Add missing 'name'"
        hints.get(20, TimeUnit.SECONDS)
        lenses.get(20, TimeUnit.SECONDS)
    }

    test("the connection is left free for hover, and for completion placed in a block only by the tree, while the evaluation runs") {
        val evals = ManualExecutor()
        val server = autoClose(Server(CoordinatorFixture(evalExecutor = evals)))
        server.fx.coordinator.currentEvalTimeoutMillis = 10_000
        server.open("file:///ordering/hover/s.xdls", "root LibA {\n  liba {\n    version: Int\n    name: String\n  }\n}\n", languageId = "xdls")
        server.fx.awaitIdle()
        val uri = "file:///ordering/hover/app.xdl"
        val doc = TextDocumentIdentifier(uri)
        server.open(uri, "liba {\n  name \"x\"\n}\n")
        server.fx.awaitQueuedWork()

        val hover = server.documents.hover(HoverParams(doc, Position(1, 3)))
        // In a string, where the probe of the text places the cursor in no block.
        val inString = server.documents.completion(CompletionParams(doc, Position(1, 8)))
        val inBody = server.documents.completion(CompletionParams(doc, Position(1, 2)))
        withClue("hover and the completion that reads the tree are answered once the evaluation has run") {
            listOf(hover, inString).map { it.isDone } shouldBe listOf(false, false)
        }
        withClue("a completion placed in a block by the text alone is answered at once") { inBody.isDone shouldBe true }

        evals.runAll()

        hover.get(20, TimeUnit.SECONDS).shouldNotBeNull()
        inString.get(20, TimeUnit.SECONDS)
    }

    test("a request that reads a config's tree is answered empty once its text has changed") {
        // An empty answer, for which the client asks again with the new text. The answer is computed only after the
        // change.
        val evals = ManualExecutor()
        val server = autoClose(Server(CoordinatorFixture(evalExecutor = evals)))
        server.fx.coordinator.currentEvalTimeoutMillis = 10_000
        server.open("file:///ordering/stale/s.xdls", "root LibA {\n  liba {\n    version: Int\n    name: String\n  }\n}\n", languageId = "xdls")
        server.fx.awaitIdle()
        val uri = "file:///ordering/stale/app.xdl"
        server.open(uri, "liba {\n  version 17\n}\n")
        server.fx.awaitQueuedWork()
        val changed = CountDownLatch(1)
        server.fx.coordinator.treeReaderHook = { changed.await(20, TimeUnit.SECONDS) }
        val actions = server.documents.codeAction(
            CodeActionParams(TextDocumentIdentifier(uri), Range(Position(0, 2), Position(0, 2)), CodeActionContext(emptyList())),
        )

        server.change(uri, "liba {\n  version 18\n}\n", version = 2)
        server.fx.awaitQueuedWork()
        changed.countDown()
        evals.runAll()

        actions.get(20, TimeUnit.SECONDS).shouldBeEmpty()
    }

    test("the eager pass keeps evaluations in flight with no wait for the slowest") {
        // Each evaluation that ends makes room for the next config, whether or not the others have run.
        val evals = ManualExecutor()
        val server = autoClose(Server(CoordinatorFixture(evalExecutor = evals)))
        val coordinator = server.fx.coordinator
        coordinator.setEagerDiagnostics(true)
        coordinator.eagerInFlightLimit = 2
        val ws = tempdir().realpathed()
        val schemaFile = File(ws, "s.xdls").apply { writeText("root App {\n  app {\n    name: String?\n  }\n}\n") }
        val configs = listOf("settings.gradle.xdl", "a/build.gradle.xdl", "b/build.gradle.xdl", "c/build.gradle.xdl").map {
            File(ws, it).apply { parentFile.mkdirs(); writeText("app {\n  nope 1\n}\n") }
        }
        coordinator.commitManifests("gradle", listOf(buildManifest(ws, schemaFile, defaultsHosts = emptyList())))
        server.fx.awaitIdle()
        withClue("precondition: as many evaluations in flight as allowed") { evals.pending shouldBe 2 }

        evals.runNext()
        server.fx.awaitIdle()

        evals.pending shouldBe 2
        repeat(configs.size) {
            evals.runAll()
            server.fx.awaitIdle()
        }
        for (config in configs) server.fx.client.latestDiagnostics(uriOf(config)).shouldNotBeEmpty()
    }

    test("the eager pass goes on past a config that cannot be prepared") {
        // The preparation of a config, which composes its defaults on the writer, fails for one closed config.
        val evals = ManualExecutor()
        val server = autoClose(Server(CoordinatorFixture(evalExecutor = evals)))
        val coordinator = server.fx.coordinator
        coordinator.setEagerDiagnostics(true)
        coordinator.eagerInFlightLimit = 1
        val ws = tempdir().realpathed()
        val schemaFile = File(ws, "s.xdls").apply { writeText("root App {\n  app {\n    name: String?\n  }\n}\n") }
        val configs = listOf("settings.gradle.xdl", "build.gradle.xdl", "lib/build.gradle.xdl").map {
            File(ws, it).apply { parentFile.mkdirs(); writeText("app {\n  nope 1\n}\n") }
        }
        val failed = AtomicReference<String>()
        coordinator.prepareHook = { doc -> if (failed.compareAndSet(null, Uris.canonicalUri(doc.uri))) error("preparation failed") }

        coordinator.commitManifests("gradle", listOf(buildManifest(ws, schemaFile, defaultsHosts = emptyList())))
        repeat(configs.size + 1) {
            server.fx.awaitIdle()
            evals.runAll()
        }

        val others = configs.map(::uriOf).filter { Uris.canonicalUri(it) != failed.get() }
        others.size shouldBe configs.size - 1
        for (uri in others) server.fx.client.latestDiagnostics(uri).shouldNotBeEmpty()
    }

    test("a rebuild's follow-up evaluates every open config again past one that cannot be prepared") {
        // The preparation of one config fails. The follow-up evaluates the other against the rebuilt universe, and
        // the server answers a hover on it from that evaluation.
        val server = autoClose(Server())
        val coordinator = server.fx.coordinator
        coordinator.currentEvalTimeoutMillis = 60_000
        val schema = "file:///ordering/follow-up-failure/s.xdls"
        server.open(schema, "root T {\n  t {\n    aaa: Int?\n  }\n}\n", languageId = "xdls")
        val configs = listOf("a", "b").map { "file:///ordering/follow-up-failure/$it.xdl" }
        for (config in configs) server.open(config, "t {\n  aaa 1\n}\n")
        server.fx.awaitIdle()
        val failed = AtomicReference<String>()
        coordinator.prepareHook = { doc -> if (failed.compareAndSet(null, doc.uri)) error("preparation failed") }

        // `aaa` is a `String` now, so the follow-up of the rebuild reports the `1` of every config.
        server.change(schema, "root T {\n  t {\n    aaa: String?\n  }\n}\n", version = 2)
        server.fx.awaitIdle()

        val other = configs.single { it != failed.get() }
        server.fx.client.latestDiagnostics(other).shouldNotBeEmpty()
        server.documents.hover(HoverParams(TextDocumentIdentifier(other), Position(1, 3))).get(20, TimeUnit.SECONDS).shouldNotBeNull()
    }

    test("a rebuild's follow-up dispatches the open configs' evaluations before it publishes schema diagnostics") {
        // A request on a config waits for its evaluation, not for the publishes.
        val evals = ManualExecutor()
        val pendingAtSchemaPublish = CopyOnWriteArrayList<Int>()
        val client = RecordingClient(onPublish = { uri, _ -> if (uri.endsWith(".xdls")) pendingAtSchemaPublish += evals.pending })
        val server = autoClose(Server(CoordinatorFixture(client = client, evalExecutor = evals)))
        val schema = "file:///ordering/follow-up-order/s.xdls"
        server.open(schema, "root T {\n  t {\n    aaa: Int?\n  }\n}\n", languageId = "xdls")
        server.open("file:///ordering/follow-up-order/app.xdl", "t {\n  aaa 1\n}\n")
        server.fx.awaitIdle()
        evals.runAll()
        server.fx.awaitIdle()
        pendingAtSchemaPublish.clear()

        // An unresolved doc reference, which changes the diagnostics of the schema at its rebuild.
        server.change(schema, "/// See [Nope].\nroot T {\n  t {\n    aaa: Int?\n  }\n}\n", version = 2)
        server.fx.awaitIdle()

        withClue("the schema's diagnostics were published") { pendingAtSchemaPublish.shouldNotBeEmpty() }
        pendingAtSchemaPublish.first() shouldBe 1
        evals.runAll()
    }

    test("a rebuild sends only the schema diagnostics that changed, and a reopened schema's again") {
        val server = autoClose(Server())
        val clean = "file:///ordering/changed-only/clean.xdls"
        val noisy = "file:///ordering/changed-only/noisy.xdls"
        server.open(clean, "record Clean {\n  x: Int?\n}\n", languageId = "xdls")
        server.open(noisy, "/// See [Nope].\nrecord Noisy {\n  x: Int?\n}\n", languageId = "xdls")
        server.fx.awaitIdle()
        fun sends(uri: String) = server.fx.client.published[uri].orEmpty().size
        val cleanSends = sends(clean)
        val noisySends = sends(noisy)

        server.change(noisy, "/// See [Nope] and [Neither].\nrecord Noisy {\n  x: Int?\n}\n", version = 2)
        server.fx.awaitIdle()

        withClue("the changed diagnostics are sent") { sends(noisy) shouldBe noisySends + 1 }
        withClue("the unchanged ones are not sent again") { sends(clean) shouldBe cleanSends }

        // A client may drop the diagnostics of a file with its buffer. After the file is opened again, the next
        // rebuild sends its diagnostics, though they are unchanged.
        server.close(clean)
        server.fx.awaitIdle()
        server.open(clean, "record Clean {\n  x: Int?\n}\n", languageId = "xdls")
        server.open("file:///ordering/changed-only/other.xdls", "record Other {\n}\n", languageId = "xdls")
        server.fx.awaitIdle()

        sends(clean) shouldBe cleanSends + 1
    }

    test("a rebuild's follow-up publishes no registry error from a text its schema no longer has") {
        // The test edits the schema between its rebuild and the follow-up of the rebuild. Its universe is then a
        // rebuild behind its text, until the rebuild that the edit queues.
        val fx = CoordinatorFixture()
        val uri = "file:///ordering/stale-diagnostics/s.xdls"
        val unresolved = "record S {\n  x: Missing\n}\n"
        val release = CountDownLatch(1)
        fx.coordinator.lifecycleTaskHook = {
            fx.coordinator.lifecycleTaskHook = null
            release.await(20, TimeUnit.SECONDS)
        }
        try {
            // The open rebuilds when the writer is released, and queues its follow-up after the edit.
            fx.openSchema(uri, unresolved)
            fx.change(uri, "\n\n$unresolved", version = 2)
        } finally {
            release.countDown()
        }
        fx.awaitIdle()

        // `Missing`, on line 3 of version 2.
        fx.client.published[uri].orEmpty().flatten().map { it.range.start.line }.toSet() shouldBe setOf(3)
    }

    test("a command sent right after `initialized` reads the manifest of the folders `initialize` named") {
        // The scan of the workspace and the load of the manifest are writer tasks that `initialized` queues, so the
        // command waits for them.
        val ws = tempdir().realpathed()
        val settings = File(ws, "settings.gradle.xdl").apply { writeText("settings {\n}\n") }
        val configSelector = Selector(SELECTOR_CONFIG_SCRIPTS, ws, listOf("**/*.gradle.xdl"), ROLE_CONFIG, paths = listOf(settings))
        ManifestWriter(ws).write(
            UniverseFiles(ws).write(listOf(Universe(KIND_BUILD_SCRIPTS, ":", ws, null, listOf(configSelector), emptyList()))),
        )
        val server = XdlLanguageServer(onExit = {})
        try {
            server.initialize(InitializeParams().apply { workspaceFolders = listOf(WorkspaceFolder(uriOf(ws), ws.name)) })
                .get(20, TimeUnit.SECONDS)

            val scripts = server.coordinatorForTests.answerWhileWriterBusy({
                server.textDocumentService.didOpen(
                    DidOpenTextDocumentParams(TextDocumentItem("file:///ordering/manifest/app.xdl", "xdl", 1, "app {\n}\n")),
                )
                server.initialized(InitializedParams())
            }) {
                server.workspaceService.executeCommand(ExecuteCommandParams(ExplainCommands.LIST_SCRIPTS_JSON, listOf(ws.absolutePath)))
            }

            (scripts as String) shouldContain "settings.gradle.xdl"
        } finally {
            server.shutdownExecutors()
        }
    }

    test("hover right after an edit to a config is answered from the edit's evaluation") {
        // The `didChange` task dispatches the evaluation of the edit, which the test holds until the hover waits for
        // it.
        val evals = ManualExecutor()
        val server = autoClose(Server(CoordinatorFixture(evalExecutor = evals)))
        server.open("file:///ordering/eval/s.xdls", "root T {\n  t {\n    aaa: Int?\n    bbb: Int?\n  }\n}\n", languageId = "xdls")
        val uri = "file:///ordering/eval/app.xdl"
        server.open(uri, "t {\n  aaa 1\n  bbb 2\n}\n")
        server.fx.awaitIdle()
        evals.runAll()
        // The two lines swap: where `aaa` was is `bbb` now.
        server.change(uri, "t {\n  bbb 2\n  aaa 1\n}\n", version = 2)
        server.fx.awaitQueuedWork()
        check(evals.pending == 1) { "precondition: the edit's evaluation is held" }

        val waiting = CountDownLatch(1)
        server.fx.coordinator.currentEvalWaitHook = { waiting.countDown() }
        val hover = CompletableFuture<Hover?>()
        thread(isDaemon = true) {
            runCatching { server.documents.hover(HoverParams(TextDocumentIdentifier(uri), Position(1, 3))).get(20, TimeUnit.SECONDS) }
                .fold(hover::complete, hover::completeExceptionally)
        }
        withClue("the hover did not wait for the edit's evaluation") { waiting.await(10, TimeUnit.SECONDS) shouldBe true }
        hover.isDone shouldBe false
        evals.runAll()

        hover.get(20, TimeUnit.SECONDS).shouldNotBeNull().contents.right.value shouldContain "bbb"
    }

    context("a request that reads the tree of a config waits for the evaluation of its text") {
        // The test holds the evaluation of the edit until the request waits for it.
        val requests: List<Pair<String, (Server, String) -> CompletableFuture<*>>> = listOf(
            "goto" to { server, uri -> server.documents.definition(DefinitionParams(TextDocumentIdentifier(uri), Position(1, 3))) },
            "completion where the text tells nothing, inside a string" to { server, uri ->
                server.documents.completion(CompletionParams(TextDocumentIdentifier(uri), Position(2, 6)))
            },
            "inlay hints" to { server, uri ->
                server.fx.coordinator.setInlayHintClasses(setOf(InlayHintProvider.Class.Defaults))
                server.documents.inlayHint(InlayHintParams(TextDocumentIdentifier(uri), Range(Position(0, 0), Position(4, 0))))
            },
            "the composition lenses" to { server, uri ->
                server.fx.coordinator.setCompositionCodeLensEnabled(true)
                server.documents.codeLens(CodeLensParams(TextDocumentIdentifier(uri)))
            },
            "the effective definition lens" to { server, uri ->
                server.fx.coordinator.setDocumentEffectiveDefinitionLensEnabled(true)
                server.documents.codeLens(CodeLensParams(TextDocumentIdentifier(uri)))
            },
            "code actions" to { server, uri ->
                server.documents.codeAction(
                    CodeActionParams(TextDocumentIdentifier(uri), Range(Position(1, 3), Position(1, 3)), CodeActionContext(emptyList())),
                )
            },
            "references" to { server, uri ->
                server.documents.references(ReferenceParams(TextDocumentIdentifier(uri), Position(1, 3), ReferenceContext(true)))
            },
            "rename" to { server, uri -> server.documents.rename(RenameParams(TextDocumentIdentifier(uri), Position(1, 3), "ccc")) },
            "explain value" to { server, uri ->
                server.workspace.executeCommand(
                    ExecuteCommandParams(ExplainCommands.EXPLAIN_VALUE, ExplainCommands.explainValueArgs(uri, Position(1, 3))),
                )
            },
            "show effective definition" to { server, uri ->
                server.workspace.executeCommand(
                    ExecuteCommandParams(ExplainCommands.SHOW_EFFECTIVE_DEFINITION, ExplainCommands.showEffectiveDefinitionArgs(uri)),
                )
            },
        )
        for ((name, request) in requests) {
            test(name) {
                val evals = ManualExecutor()
                val server = autoClose(Server(CoordinatorFixture(evalExecutor = evals)))
                server.fx.coordinator.currentEvalTimeoutMillis = 60_000
                server.open(
                    "file:///ordering/tree/s.xdls",
                    "root T {\n  t {\n    aaa: Int?\n    bbb: Int?\n    s: String?\n  }\n}\n",
                    languageId = "xdls",
                )
                val uri = "file:///ordering/tree/app.xdl"
                server.open(uri, "t {\n  aaa 1\n  s \"ab\"\n}\n")
                server.fx.awaitIdle()
                evals.runAll()
                server.change(uri, "t {\n  bbb 2\n  s \"ab\"\n}\n", version = 2)
                server.fx.awaitQueuedWork()
                val waiting = CountDownLatch(1)
                server.fx.coordinator.currentEvalWaitHook = { waiting.countDown() }

                val answer = CompletableFuture<Any?>()
                thread(isDaemon = true) {
                    runCatching { request(server, uri).get(20, TimeUnit.SECONDS) }.fold(answer::complete, answer::completeExceptionally)
                }
                try {
                    withClue("the request did not wait for the edit's evaluation") { waiting.await(10, TimeUnit.SECONDS) shouldBe true }
                    answer.isDone shouldBe false
                } finally {
                    evals.runAll()
                }
                answer.get(20, TimeUnit.SECONDS)
            }
        }
    }

    context("a request that reads no tree of a config does not wait for its evaluation") {
        // The test holds the evaluation of the edit, so a wait for it would last until the timeout, raised here.
        val requests: List<Pair<String, (Server, String) -> CompletableFuture<*>>> = listOf(
            "completion inside a body" to { server, uri ->
                server.documents.completion(CompletionParams(TextDocumentIdentifier(uri), Position(1, 2)))
            },
            "code lenses, both lenses off" to { server, uri ->
                server.documents.codeLens(CodeLensParams(TextDocumentIdentifier(uri)))
            },
            "inlay hints, no hint enabled" to { server, uri ->
                server.documents.inlayHint(InlayHintParams(TextDocumentIdentifier(uri), Range(Position(0, 0), Position(3, 0))))
            },
        )
        for ((name, request) in requests) {
            test(name) {
                val evals = ManualExecutor()
                val server = autoClose(Server(CoordinatorFixture(evalExecutor = evals)))
                server.fx.coordinator.currentEvalTimeoutMillis = 60_000
                server.open("file:///ordering/no-tree/s.xdls", "root T {\n  t {\n    aaa: Int?\n  }\n}\n", languageId = "xdls")
                val uri = "file:///ordering/no-tree/app.xdl"
                server.open(uri, "t {\n  aaa 1\n}\n")
                server.fx.awaitIdle()
                evals.runAll()
                server.change(uri, "t {\n  \n}\n", version = 2)
                server.fx.awaitQueuedWork()
                check(evals.pending == 1) { "precondition: the edit's evaluation is held" }

                val answer = CompletableFuture<Any?>()
                thread(isDaemon = true) {
                    runCatching { request(server, uri).get(20, TimeUnit.SECONDS) }.fold(answer::complete, answer::completeExceptionally)
                }
                try {
                    answer.get(5, TimeUnit.SECONDS)
                } finally {
                    evals.runAll()
                }
            }
        }
    }

    test("a config request queued behind a rebuild waits for the config's evaluation against the rebuilt universe") {
        // The rebuild re-evaluates the open configs in its follow-up, queued after the request.
        val evals = ManualExecutor()
        val server = autoClose(Server(CoordinatorFixture(evalExecutor = evals)))
        val coordinator = server.fx.coordinator
        server.open("file:///ordering/rebuild/s.xdls", "root T {\n  t {\n    aaa: Int?\n  }\n}\n", languageId = "xdls")
        val uri = "file:///ordering/rebuild/app.xdl"
        server.open(uri, "t {\n  aaa 1\n}\n")
        server.fx.awaitIdle()
        evals.runAll()
        server.fx.awaitIdle()

        // Counted down at each wait, for the rebuild's entry and then for the evaluation that the follow-up dispatches.
        val requestWaiting = CountDownLatch(1)
        val waitsForReevaluation = CountDownLatch(2)
        coordinator.currentEvalWaitHook = {
            requestWaiting.countDown()
            waitsForReevaluation.countDown()
        }
        // The follow-up runs only after the request waits, so the request does not find its evaluation dispatched
        // already.
        coordinator.followUpHook = {
            coordinator.followUpHook = null
            requestWaiting.await(5, TimeUnit.SECONDS)
        }
        val hover = CompletableFuture<Hover?>()
        val release = CountDownLatch(1)
        coordinator.lifecycleTaskHook = {
            coordinator.lifecycleTaskHook = null
            release.await(20, TimeUnit.SECONDS)
        }
        val queued = CountDownLatch(1)
        coordinator.queuedWorkHook = {
            coordinator.queuedWorkHook = null
            queued.countDown()
        }
        try {
            // The open of a new schema rebuilds the universe in its task.
            server.open("file:///ordering/rebuild/other.xdls", "record Other {\n}\n", languageId = "xdls")
            thread(isDaemon = true) {
                runCatching { server.documents.hover(HoverParams(TextDocumentIdentifier(uri), Position(1, 3))).get(20, TimeUnit.SECONDS) }
                    .fold(hover::complete, hover::completeExceptionally)
            }
            queued.await(20, TimeUnit.SECONDS)
            release.countDown()

            withClue("the request did not wait for the config's evaluation") {
                requestWaiting.await(10, TimeUnit.SECONDS) shouldBe true
            }
            withClue("the request did not go on to wait for the evaluation the follow-up dispatched") {
                waitsForReevaluation.await(10, TimeUnit.SECONDS) shouldBe true
            }
            hover.isDone shouldBe false
            evals.runAll()
            hover.get(20, TimeUnit.SECONDS).shouldNotBeNull()
        } finally {
            release.countDown()
            coordinator.currentEvalWaitHook = null
        }
    }

    test("a config request queued behind two rebuilds waits for the config's evaluation against the second") {
        // The test edits the config between the two rebuilds. The evaluation of the edit is against the first rebuilt
        // universe, and the follow-up of both evaluates the config again against the second. The second rebuild
        // withdraws `aaa`, the property hovered.
        val evals = ManualExecutor()
        val server = autoClose(Server(CoordinatorFixture(evalExecutor = evals)))
        val coordinator = server.fx.coordinator
        coordinator.currentEvalTimeoutMillis = 60_000
        // With no workspace folder, a closed schema goes back to its text on disk.
        val schemaFile = File(tempdir().realpathed(), "s.xdls").apply { writeText("root T {\n  t {\n    bbb: Int?\n  }\n}\n") }
        val schema = uriOf(schemaFile)
        server.open(schema, "root T {\n  t {\n    aaa: Int?\n  }\n}\n", languageId = "xdls")
        val uri = "file:///ordering/two-rebuilds/app.xdl"
        server.open(uri, "t {\n  aaa 1\n}\n")
        server.fx.awaitIdle()
        evals.runAll()
        server.fx.awaitIdle()

        val followUp = CountDownLatch(1)
        coordinator.followUpHook = {
            coordinator.followUpHook = null
            followUp.await(20, TimeUnit.SECONDS)
        }
        // Each wait runs the evaluations dispatched so far, the edit's first.
        val firstWait = CountDownLatch(1)
        coordinator.currentEvalWaitHook = {
            evals.runAll()
            firstWait.countDown()
        }
        val hover = CompletableFuture<Hover?>()
        val release = CountDownLatch(1)
        coordinator.lifecycleTaskHook = {
            coordinator.lifecycleTaskHook = null
            release.await(20, TimeUnit.SECONDS)
        }
        val queued = CountDownLatch(1)
        coordinator.queuedWorkHook = {
            coordinator.queuedWorkHook = null
            queued.countDown()
        }
        try {
            server.open("file:///ordering/two-rebuilds/other.xdls", "record Other {\n}\n", languageId = "xdls")
            server.change(uri, "t {\n  aaa 2\n}\n", version = 2)
            server.close(schema)
            thread(isDaemon = true) {
                runCatching { server.documents.hover(HoverParams(TextDocumentIdentifier(uri), Position(1, 3))).get(20, TimeUnit.SECONDS) }
                    .fold(hover::complete, hover::completeExceptionally)
            }
            queued.await(20, TimeUnit.SECONDS)
            release.countDown()

            firstWait.await(20, TimeUnit.SECONDS) shouldBe true
            withClue("the request was answered from the evaluation against the first rebuilt universe") {
                shouldThrow<TimeoutException> { hover.get(500, TimeUnit.MILLISECONDS) }
            }
            followUp.countDown()
            // The follow-up dispatches its evaluation after the request waits for it.
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
            while (!hover.isDone && System.nanoTime() < deadline) {
                evals.runAll()
                runCatching { hover.get(50, TimeUnit.MILLISECONDS) }
            }
            hover.get(0, TimeUnit.SECONDS)?.contents?.right?.value.orEmpty() shouldNotContain "Int"
        } finally {
            release.countDown()
            followUp.countDown()
            coordinator.currentEvalWaitHook = null
        }
    }

    test("a request whose thread is interrupted while it waits for an evaluation stops waiting and stays interrupted") {
        val evals = ManualExecutor()
        val server = autoClose(Server(CoordinatorFixture(evalExecutor = evals)))
        val coordinator = server.fx.coordinator
        coordinator.currentEvalTimeoutMillis = 60_000
        server.open("file:///ordering/interrupt-eval/s.xdls", "root T {\n  t {\n    aaa: Int?\n  }\n}\n", languageId = "xdls")
        val uri = "file:///ordering/interrupt-eval/app.xdl"
        server.open(uri, "t {\n  aaa 1\n}\n")
        server.fx.awaitIdle()
        evals.runAll()
        server.change(uri, "t {\n  aaa 2\n}\n", version = 2)
        server.fx.awaitQueuedWork()
        val waiting = CountDownLatch(1)
        coordinator.currentEvalWaitHook = { waiting.countDown() }

        val outcome = CompletableFuture<Boolean>()
        val requester = thread(isDaemon = true) {
            runCatching {
                server.documents.definition(DefinitionParams(TextDocumentIdentifier(uri), Position(1, 3)))
                Thread.currentThread().isInterrupted
            }.fold(outcome::complete, outcome::completeExceptionally)
        }
        waiting.await(20, TimeUnit.SECONDS) shouldBe true
        requester.interrupt()

        outcome.get(20, TimeUnit.SECONDS) shouldBe true
        coordinator.currentEvalWaitHook = null
        evals.runAll()
    }

    context("references and rename read every open config they cover after its evaluation") {
        // `aaa` is written in both configs A and B. The test adds a line to B above its `aaa`, which moves to line 2,
        // and holds the evaluation of B. The wait of the request runs that evaluation on the requesting thread. A
        // request that does not wait reads the tree of B before the edit, and the test runs no second thread.
        class Edited(val server: Server, val schema: String, val a: String, val b: String)

        fun editB(dir: String): Edited {
            val evals = ManualExecutor()
            val server = autoClose(Server(CoordinatorFixture(evalExecutor = evals)))
            server.fx.coordinator.currentEvalTimeoutMillis = 60_000
            val schema = "file:///ordering/$dir/s.xdls"
            server.open(schema, "root T {\n  t {\n    aaa: Int?\n  }\n}\n", languageId = "xdls")
            val a = "file:///ordering/$dir/a.xdl"
            val b = "file:///ordering/$dir/b.xdl"
            server.open(a, "t {\n  aaa 1\n}\n")
            server.open(b, "t {\n  aaa 2\n}\n")
            server.fx.awaitIdle()
            evals.runAll()
            server.fx.awaitIdle()
            server.change(b, "t {\n\n  aaa 2\n}\n", version = 2)
            server.fx.awaitQueuedWork()
            check(evals.pending == 1) { "precondition: B's evaluation is held" }
            server.fx.coordinator.currentEvalWaitHook = { evals.runAll() }
            return Edited(server, schema, a, b)
        }

        val origins: List<Triple<String, String, (Edited) -> Pair<String, Position>>> = listOf(
            Triple("from the other config", "config", { e -> e.a to Position(1, 3) }),
            Triple("from the schema", "schema", { e -> e.schema to Position(2, 5) }),
        )
        for ((origin, dir, at) in origins) {
            test("references $origin") {
                val e = editB("fan-references-$dir")
                val (uri, position) = at(e)

                val locations = e.server.documents
                    .references(ReferenceParams(TextDocumentIdentifier(uri), position, ReferenceContext(false)))
                    .get(20, TimeUnit.SECONDS)

                withClue("B's use of 'aaa', where its edit moved it") {
                    locations.map { it.uri to it.range.start } shouldContain (e.b to Position(2, 2))
                }
            }

            test("rename $origin") {
                val e = editB("fan-rename-$dir")
                val (uri, position) = at(e)

                val edit = e.server.documents
                    .rename(RenameParams(TextDocumentIdentifier(uri), position, "ccc"))
                    .get(20, TimeUnit.SECONDS)

                withClue("the user was asked about a config that evaluates") {
                    e.server.fx.client.lastMessageRequest()?.message shouldBe null
                }
                withClue("B's use of 'aaa', where its edit moved it") {
                    edit.changes[e.b]?.map { it.range.start } shouldBe listOf(Position(2, 2))
                }
            }
        }

        // The test holds the evaluation of every config, the cursor's included when the request starts at one. Each
        // wait reports its deadline, and the request has one deadline for all its waits.
        val budgets: List<Triple<String, Pair<String, Position>, (Server, String, Position) -> CompletableFuture<*>>> = listOf(
            Triple("references from the schema", "s.xdls" to Position(2, 5)) { server, uri, position ->
                server.documents.references(ReferenceParams(TextDocumentIdentifier(uri), position, ReferenceContext(false)))
            },
            Triple("references from a config", "c1.xdl" to Position(2, 3)) { server, uri, position ->
                server.documents.references(ReferenceParams(TextDocumentIdentifier(uri), position, ReferenceContext(false)))
            },
            Triple("rename from a config", "c1.xdl" to Position(2, 3)) { server, uri, position ->
                server.documents.rename(RenameParams(TextDocumentIdentifier(uri), position, "ccc"))
            },
        )
        for ((name, at, request) in budgets) {
            test("the wait of $name is bounded by one timeout in all, however many configs it waits for") {
                val evals = ManualExecutor()
                val server = autoClose(Server(CoordinatorFixture(evalExecutor = evals)))
                server.fx.coordinator.currentEvalTimeoutMillis = 50
                val dir = "file:///ordering/fan-deadline-${name.replace(' ', '-')}"
                server.open("$dir/s.xdls", "root T {\n  t {\n    aaa: Int?\n  }\n}\n", languageId = "xdls")
                val configs = (1..5).map { "$dir/c$it.xdl" }
                for (config in configs) server.open(config, "t {\n  aaa 1\n}\n")
                server.fx.awaitIdle()
                evals.runAll()
                server.fx.awaitIdle()
                for (config in configs) server.change(config, "t {\n\n  aaa 1\n}\n", version = 2)
                server.fx.awaitQueuedWork()
                check(evals.pending == configs.size) { "precondition: every config's evaluation is held" }
                val deadlines = CopyOnWriteArrayList<Long>()
                server.fx.coordinator.currentEvalWaitHook = { deadlines += it }

                try {
                    request(server, "$dir/${at.first}", at.second).get(20, TimeUnit.SECONDS)
                } finally {
                    evals.runAll()
                }

                withClue("the request did not wait for every held evaluation") { deadlines.size shouldBeGreaterThanOrEqual configs.size }
                withClue("the waits had deadlines of their own") { deadlines.toSet().size shouldBe 1 }
            }
        }
    }

    test("a code lens request waits for its config's evaluation within one timeout, both lenses on") {
        val evals = ManualExecutor()
        val server = autoClose(Server(CoordinatorFixture(evalExecutor = evals)))
        val coordinator = server.fx.coordinator
        coordinator.currentEvalTimeoutMillis = 50
        coordinator.setDocumentEffectiveDefinitionLensEnabled(true)
        coordinator.setCompositionCodeLensEnabled(true)
        server.open("file:///ordering/lens-deadline/s.xdls", "root T {\n  t {\n    aaa: Int?\n  }\n}\n", languageId = "xdls")
        val uri = "file:///ordering/lens-deadline/app.xdl"
        server.open(uri, "t {\n  aaa 1\n}\n")
        server.fx.awaitIdle()
        evals.runAll()
        server.change(uri, "t {\n  aaa 2\n}\n", version = 2)
        server.fx.awaitQueuedWork()
        val deadlines = CopyOnWriteArrayList<Long>()
        coordinator.currentEvalWaitHook = { deadlines += it }

        try {
            server.documents.codeLens(CodeLensParams(TextDocumentIdentifier(uri))).get(20, TimeUnit.SECONDS)
        } finally {
            evals.runAll()
        }

        withClue("the request did not wait for the held evaluation") { deadlines.shouldNotBeEmpty() }
        withClue("each lens waited to a deadline of its own") { deadlines.toSet().size shouldBe 1 }
    }

    context("a request fails rather than answering from old text when the writer does not catch up") {
        val requests: List<Pair<String, (Server, String) -> CompletableFuture<*>>> = listOf(
            "answered after the wait" to { server, uri ->
                server.documents.definition(DefinitionParams(TextDocumentIdentifier(uri), Position(0, 1)))
            },
            "pull diagnostics, computed on the writer" to { server, uri ->
                server.documents.diagnostic(DocumentDiagnosticParams(TextDocumentIdentifier(uri)))
            },
            "the effective definition export, computed on the writer" to { server, uri ->
                server.workspace.executeCommand(ExecuteCommandParams(ExplainCommands.EFFECTIVE_JSON, listOf(uri)))
            },
        )
        for ((name, request) in requests) {
            test(name) {
                val server = autoClose(Server())
                val uri = "file:///ordering/timeout/app.xdl"
                server.open(uri, "app {\n}\n")
                server.fx.awaitIdle()
                server.fx.coordinator.queuedWorkTimeoutMillis = 50
                val release = CountDownLatch(1)
                server.fx.coordinator.lifecycleTaskHook = {
                    server.fx.coordinator.lifecycleTaskHook = null
                    release.await(20, TimeUnit.SECONDS)
                }
                try {
                    server.change(uri, "app {\n  name \"x\"\n}\n", version = 2)
                    // The failure completes the future, and the call returns.
                    val answer = request(server, uri)
                    val failure = shouldThrow<ExecutionException> { answer.get(20, TimeUnit.SECONDS) }
                    failure.cause.shouldBeInstanceOf<ResponseErrorException>().responseError.code shouldBe
                        ResponseErrorCode.ContentModified.value
                } finally {
                    release.countDown()
                }
                server.fx.awaitIdle()
            }
        }
    }

    context("a request whose thread is interrupted while it waits fails as cancelled") {
        // A socket connection torn down while its reader thread waits for the writer.
        val requests: List<Pair<String, (Server, String) -> CompletableFuture<*>>> = listOf(
            "answered after the wait" to { server, uri ->
                server.documents.definition(DefinitionParams(TextDocumentIdentifier(uri), Position(0, 1)))
            },
            "computed on the writer" to { server, uri ->
                server.documents.diagnostic(DocumentDiagnosticParams(TextDocumentIdentifier(uri)))
            },
        )
        for ((name, request) in requests) {
            test(name) {
                val server = autoClose(Server())
                val uri = "file:///ordering/interrupt/app.xdl"
                server.open(uri, "app {\n}\n")
                server.fx.awaitIdle()
                val release = CountDownLatch(1)
                server.fx.coordinator.lifecycleTaskHook = {
                    server.fx.coordinator.lifecycleTaskHook = null
                    release.await(20, TimeUnit.SECONDS)
                }
                val waiting = CountDownLatch(1)
                server.fx.coordinator.queuedWorkHook = {
                    server.fx.coordinator.queuedWorkHook = null
                    waiting.countDown()
                }
                try {
                    server.change(uri, "app {\n  name \"x\"\n}\n", version = 2)
                    val outcome = CompletableFuture<Pair<CompletableFuture<*>, Boolean>>()
                    val requester = thread(isDaemon = true) {
                        runCatching { request(server, uri) }
                            .fold({ outcome.complete(it to Thread.currentThread().isInterrupted) }, outcome::completeExceptionally)
                    }
                    waiting.await(20, TimeUnit.SECONDS)
                    requester.interrupt()

                    // The call returns, its thread still interrupted for whoever runs it.
                    val (answer, stillInterrupted) = outcome.get(20, TimeUnit.SECONDS)
                    stillInterrupted shouldBe true
                    val failure = shouldThrow<ExecutionException> { answer.get(20, TimeUnit.SECONDS) }
                    failure.cause.shouldBeInstanceOf<ResponseErrorException>().responseError.code shouldBe
                        ResponseErrorCode.RequestCancelled.value
                } finally {
                    release.countDown()
                }
                server.fx.awaitIdle()
            }
        }
    }

    context("a request is seen waiting only once it is queued behind the writer's work") {
        // The tests release a parked writer when a request starts its wait (`Coordinator.queuedWorkHook`). A
        // notification sent then is queued after the request, which is answered from the text before it.

        /** Sends a broken text to [uri] when the request starts its wait, its task held until [answered] or 2 s. */
        fun changeWhenSeenWaiting(server: Server, uri: String, answered: CountDownLatch) {
            val coordinator = server.fx.coordinator
            coordinator.queuedWorkHook = {
                coordinator.queuedWorkHook = null
                coordinator.lifecycleTaskHook = {
                    coordinator.lifecycleTaskHook = null
                    answered.await(2, TimeUnit.SECONDS)
                }
                server.change(uri, "record B {\n", version = 2)
            }
        }

        test("answered after the wait") {
            val server = autoClose(Server())
            val uri = "file:///ordering/seen-waiting/s.xdls"
            server.open(uri, "record A {\n  a: Int?\n}\n", languageId = "xdls")
            server.fx.awaitIdle()
            val answered = CountDownLatch(1)
            changeWhenSeenWaiting(server, uri, answered)

            val symbols = server.documents.documentSymbol(DocumentSymbolParams(TextDocumentIdentifier(uri))).get(20, TimeUnit.SECONDS)
            answered.countDown()

            symbols.map { it.right.name } shouldBe listOf("A")
            server.fx.awaitIdle()
        }

        test("computed on the writer") {
            val server = autoClose(Server())
            val uri = "file:///ordering/seen-waiting/s.xdls"
            server.open(uri, "record A {\n  a: Int?\n}\n", languageId = "xdls")
            server.fx.awaitIdle()
            val answered = CountDownLatch(1)
            changeWhenSeenWaiting(server, uri, answered)

            val report = server.documents.diagnostic(DocumentDiagnosticParams(TextDocumentIdentifier(uri))).get(20, TimeUnit.SECONDS)
            answered.countDown()

            report.relatedFullDocumentDiagnosticReport.items.shouldBeEmpty()
            server.fx.awaitIdle()
        }
    }

    test("a request after the server has shut down fails as the protocol says") {
        // The server shuts the writer down at exit, and the tasks queued before may still be running then.
        val server = autoClose(Server())
        val uri = "file:///ordering/shutdown/app.xdl"
        server.open(uri, "app {\n}\n")
        server.fx.awaitIdle()
        server.fx.coordinator.shutdown()

        val answers = listOf(
            server.documents.definition(DefinitionParams(TextDocumentIdentifier(uri), Position(0, 1))),
            server.documents.diagnostic(DocumentDiagnosticParams(TextDocumentIdentifier(uri))),
        )

        for (answer in answers) {
            val failure = shouldThrow<ExecutionException> { answer.get(20, TimeUnit.SECONDS) }
            failure.cause.shouldBeInstanceOf<ResponseErrorException>().responseError.code shouldBe
                ResponseErrorCode.InvalidRequest.value
        }
    }

    test("the server's own requests are initialize and shutdown alone") {
        // The services reach the coordinator through `CoordinatorGate`, which reads its state only after a wait. The
        // server holds the coordinator itself, so the server takes no request but `initialize` and `shutdown`, which
        // read none of that state. The test reads the requests from the dispatch table of LSP4J (`ServiceEndpoints`).
        val services = listOf(XdlTextDocumentService::class.java, XdlWorkspaceService::class.java)
            .flatMap { ServiceEndpoints.getSupportedMethods(it).keys }
            .toSet()
        listOf(XdlLanguageServer::class.java, XdlLanguageServer.Connection::class.java).forEach { type ->
            val requests = ServiceEndpoints.getSupportedMethods(type).filter { (name, method) -> !method.isNotification && name !in services }
            withClue(type.simpleName) { requests.keys shouldBe setOf("initialize", "shutdown") }
        }
    }
})

/**
 * The answer of [request], sent while the writer is parked at the start of the next lifecycle task
 * ([Coordinator.lifecycleTaskHook]). Runs [notifications], then sends [request] on a thread of its own, as the
 * connection thread of LSP4J does. The test fails unless the answer comes while the writer is parked, as for a
 * request that reads no state of the writer's.
 */
internal fun <T> Coordinator.answerWithWriterBusy(notifications: () -> Unit, request: () -> CompletableFuture<T>): T {
    val release = CountDownLatch(1)
    lifecycleTaskHook = {
        lifecycleTaskHook = null
        release.await(20, TimeUnit.SECONDS)
    }
    try {
        notifications()
        val answer = CompletableFuture<T>()
        thread(isDaemon = true) { runCatching { request().get(20, TimeUnit.SECONDS) }.fold(answer::complete, answer::completeExceptionally) }
        val answered = runCatching { answer.get(5, TimeUnit.SECONDS) }
        withClue("answered while the writer was still busy with the notifications before it") { answered.isSuccess shouldBe true }
        return answered.getOrThrow()
    } finally {
        release.countDown()
        awaitIdle()
    }
}

/**
 * The answer of [request], sent while the writer is parked at the start of the next lifecycle task
 * ([Coordinator.lifecycleTaskHook]). Runs [notifications], sends [request] on a thread of its own, as the connection
 * thread of LSP4J does, and releases the writer when the request waits for it ([Coordinator.queuedWorkHook]).
 *
 * The test fails when the request method returns before the release. LSP4J handles no later message of the
 * connection until the method returns, so a notification sent after the request is not applied before the answer.
 */
internal fun <T> Coordinator.answerWhileWriterBusy(notifications: () -> Unit, request: () -> CompletableFuture<T>): T {
    val release = CountDownLatch(1)
    val waiting = CompletableFuture<Unit>()
    lifecycleTaskHook = {
        lifecycleTaskHook = null
        release.await(20, TimeUnit.SECONDS)
    }
    queuedWorkHook = { waiting.complete(Unit) }
    try {
        notifications()
        val returned = CompletableFuture<CompletableFuture<T>>()
        val connection = Thread {
            runCatching(request).fold(returned::complete, returned::completeExceptionally)
        }.apply { isDaemon = true; start() }
        CompletableFuture.anyOf(returned, waiting).get(20, TimeUnit.SECONDS)
        // The connection thread parks while the request waits for the writer, and ends when the method returns.
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        while (!returned.isDone && connection.state !in setOf(Thread.State.WAITING, Thread.State.TIMED_WAITING)) {
            check(System.nanoTime() < deadline) { "the connection thread neither returned nor waited" }
            Thread.onSpinWait()
        }
        withClue("the request method returned while the writer was still busy with the notifications before it") {
            returned.isDone shouldBe false
        }
        release.countDown()
        return returned.get(20, TimeUnit.SECONDS).get(20, TimeUnit.SECONDS)
    } finally {
        release.countDown()
        queuedWorkHook = null
        // Deliberate: the result is not checked, so that a writer still busy here does not hide the failure that left
        // it busy.
        awaitIdle()
    }
}
