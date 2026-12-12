package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.eclipse.lsp4j.ApplyWorkspaceEditParams
import org.eclipse.lsp4j.ApplyWorkspaceEditResponse
import org.eclipse.lsp4j.CodeActionContext
import org.eclipse.lsp4j.CodeActionKind
import org.eclipse.lsp4j.MessageActionItem
import org.eclipse.lsp4j.MessageParams
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.PublishDiagnosticsParams
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.ShowDocumentParams
import org.eclipse.lsp4j.ShowDocumentResult
import org.eclipse.lsp4j.ShowMessageRequestParams
import org.eclipse.lsp4j.TextDocumentItem
import org.eclipse.lsp4j.WorkspaceEdit
import org.eclipse.lsp4j.services.LanguageClient
import xdl.lsp.manifest.KIND_PLUGIN_SOURCES
import xdl.lsp.support.applyTextEdits
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The "Add Reaction" action as the coordinator offers it (`addReactionActions` and `wantsKind` in
 * `Coordinator.kt`), and the command that binds the reaction it creates ([ReactionCommands.BIND]).
 */
class AddReactionCoordinatorSpec : FunSpec({

    class NoopClient : LanguageClient {
        override fun telemetryEvent(o: Any?) {}
        override fun publishDiagnostics(p: PublishDiagnosticsParams?) {}
        override fun showMessage(m: MessageParams?) {}
        override fun showMessageRequest(p: ShowMessageRequestParams?): CompletableFuture<MessageActionItem> =
            CompletableFuture.completedFuture(null)
        override fun logMessage(m: MessageParams?) {}
    }

    /** A client that records the prompt it is shown, the edits it applies, the documents it opens and its messages. */
    class RecordingClient(
        private val choose: String?,
        /** The reply to the prompt, which the test completes, when given. Without it, [choose] answers at once. */
        private val heldReply: CompletableFuture<MessageActionItem>? = null,
        /** The client's reply to the edit it is asked to apply. */
        private val applyReply: () -> CompletableFuture<ApplyWorkspaceEditResponse> =
            { CompletableFuture.completedFuture(ApplyWorkspaceEditResponse(true)) },
    ) : LanguageClient {
        val applied = mutableListOf<WorkspaceEdit>()
        val shownDocuments = mutableListOf<String>()
        var lastRequest: ShowMessageRequestParams? = null
        var lastMessage: String? = null
        override fun showMessageRequest(p: ShowMessageRequestParams): CompletableFuture<MessageActionItem> {
            lastRequest = p
            return heldReply ?: CompletableFuture.completedFuture(choose?.let { MessageActionItem(it) })
        }
        override fun applyEdit(p: ApplyWorkspaceEditParams): CompletableFuture<ApplyWorkspaceEditResponse> {
            applied += p.edit
            return applyReply()
        }
        override fun showDocument(p: ShowDocumentParams): CompletableFuture<ShowDocumentResult> {
            shownDocuments += p.uri
            return CompletableFuture.completedFuture(ShowDocumentResult(true))
        }
        override fun showMessage(m: MessageParams) { lastMessage = m.message }
        override fun telemetryEvent(o: Any?) {}
        override fun publishDiagnostics(p: PublishDiagnosticsParams?) {}
        override fun logMessage(m: MessageParams?) {}
    }

    /** A coordinator with its pool, contexts and store, which sends to [client]. */
    class Fixture(client: LanguageClient = NoopClient()) {
        val pool = DocumentPool()
        val contexts = ContextSet(pool)
        val store = DocumentStore()
        val coordinator = Coordinator(store, pool, contexts, DiagnosticsPublisher { client }, window = WindowClient { client })
        fun openSchema(uri: String, text: String) = coordinator.onDidOpen(TextDocumentItem(uri, "xdls", 1, text))
        fun awaitIdle() = check(coordinator.awaitIdle()) { "coordinator did not go idle" }
    }

    fun uriOf(f: File): String = f.toPath().toUri().toString()
    val schemaText = "root Foo {\n  foo {\n    name: String\n  }\n}\n"
    fun schemaSourcesManifest(schemasDir: File) = ContextManifest(
        id = "schemas:lib", displayName = "schemas:lib", kind = KIND_PLUGIN_SOURCES,
        selectors = listOf(FileSelector.SchemaSources(schemasDir.toPath(), listOf("*.xdls", "*.xdl"))),
    )

    /** A cursor in the declaration of `Foo`, at the end of its first line. */
    val onFoo = Range(Position(0, 10), Position(0, 10))

    fun sourceSchema(): Triple<Fixture, String, File> {
        val ws = tempdir().realpathed()
        val fx = Fixture()
        val schemasDir = File(ws, "src/main/xdl").apply { mkdirs() }
        fx.coordinator.commitManifests("gradle", listOf(schemaSourcesManifest(schemasDir)))
        val schemaUri = uriOf(File(schemasDir, "s.xdls"))
        fx.openSchema(schemaUri, schemaText)
        fx.awaitIdle()
        return Triple(fx, schemaUri, ws)
    }

    test("offers Add Reaction on a source schema in a plugin-sources universe (capability present)") {
        val (fx, uri, _) = sourceSchema()
        fx.coordinator.setCreateFileSupported(true)
        fx.coordinator.computeCodeActions(uri, CodeActionContext(emptyList()), onFoo)
            .map { it.title } shouldBe listOf("Add Reaction")
    }

    test("suppressed when the client cannot apply CreateFile resource operations") {
        val (fx, uri, _) = sourceSchema()
        // The client has not declared that it can create a file.
        fx.coordinator.computeCodeActions(uri, CodeActionContext(emptyList()), onFoo) shouldBe emptyList()
    }

    test("offers Go to reaction for an already-authored reaction even without create capability") {
        val (fx, uri, ws) = sourceSchema()
        // The client has not declared that it can create a file.
        val existing = File(ws, "src/main/java/FooReaction.java") // `root Foo`, no package
        existing.parentFile.mkdirs()
        existing.writeText("// authored\n")
        fx.coordinator.computeCodeActions(uri, CodeActionContext(emptyList()), onFoo)
            .map { it.title } shouldBe listOf("Go to reaction")
    }

    test("not offered for a lone .xdls in the fallback universe (no plugin-sources routing)") {
        val ws = tempdir().realpathed()
        val fx = Fixture()
        fx.coordinator.setCreateFileSupported(true)
        val uri = uriOf(File(ws, "loose.xdls"))
        fx.openSchema(uri, schemaText)
        fx.awaitIdle()
        fx.coordinator.computeCodeActions(uri, CodeActionContext(emptyList()), onFoo) shouldBe emptyList()
    }

    test("not offered when the client requests only quickfixes (off the error lightbulb)") {
        val (fx, uri, _) = sourceSchema()
        fx.coordinator.setCreateFileSupported(true)
        val onlyQuickFix = CodeActionContext(emptyList(), listOf(CodeActionKind.QuickFix))
        fx.coordinator.computeCodeActions(uri, onlyQuickFix, onFoo) shouldBe emptyList()
    }

    /** [uri] spelled otherwise, as a client may spell the URI of the same file. */
    fun respelled(uri: String): String = uri.substringBeforeLast("/") + "/./" + uri.substringAfterLast("/")

    val unsaved = "// one\n// two\nplugin {\n  displayName \"B\"\n}\n"

    context("the bindReaction command") {
        test("bind command with no descriptor notifies the reaction is unbound and opens it") {
            val client = RecordingClient(choose = null)
            val fx = Fixture(client)
            val javaUri = "file:///ws/src/main/java/FooReaction.java"
            fx.coordinator.executeCommand(
                ReactionCommands.BIND, ReactionCommands.bindArgs(javaUri, 0, ":a.b.FooReaction", emptyList()),
            ).get()
            client.lastMessage!! shouldContain "won't be bound"
            client.shownDocuments shouldContain javaUri
            client.applied shouldBe emptyList()
        }

        test("bind command with many descriptors prompts and applies the chosen plugin's append edit") {
            val dir = tempdir().realpathed()
            val a = File(dir, "com.example.a.xdl").apply { writeText("plugin {\n  displayName \"A\"\n}\n") }
            val b = File(dir, "com.example.b.xdl").apply { writeText("plugin {\n}\n") }
            val client = RecordingClient(choose = "com.example.b")
            val fx = Fixture(client)
            val javaUri = "file:///ws/FooReaction.java"
            fx.coordinator.executeCommand(
                ReactionCommands.BIND, ReactionCommands.bindArgs(javaUri, 0, ":a.b.FooReaction", listOf(uriOf(a), uriOf(b))),
            ).get()

            client.lastRequest!!.actions.map { it.title } shouldBe listOf("com.example.a", "com.example.b", "Don't bind")
            client.applied shouldHaveSize 1
            client.applied.single().changes[uriOf(b)]!!.single().newText shouldContain ":a.b.FooReaction"
            client.shownDocuments shouldContain javaUri
        }

        test("bind command 'Don't bind' applies nothing but still opens the reaction") {
            val dir = tempdir().realpathed()
            val a = File(dir, "com.example.a.xdl").apply { writeText("plugin {\n}\n") }
            val b = File(dir, "com.example.b.xdl").apply { writeText("plugin {\n}\n") }
            val client = RecordingClient(choose = "Don't bind")
            val fx = Fixture(client)
            val javaUri = "file:///ws/FooReaction.java"
            fx.coordinator.executeCommand(
                ReactionCommands.BIND, ReactionCommands.bindArgs(javaUri, 0, ":a.b.FooReaction", listOf(uriOf(a), uriOf(b))),
            ).get()
            client.applied shouldBe emptyList()
            client.shownDocuments shouldContain javaUri
        }

        context("bind command tells when the reaction was not bound, and still opens it") {
            val replies: List<Pair<String, () -> CompletableFuture<ApplyWorkspaceEditResponse>>> = listOf(
                "an edit the client refuses" to { CompletableFuture.completedFuture(ApplyWorkspaceEditResponse(false)) },
                "an edit the client fails to apply" to { CompletableFuture.failedFuture(IllegalStateException("version mismatch")) },
            )
            for ((name, reply) in replies) {
                test(name) {
                    val dir = tempdir().realpathed()
                    val a = File(dir, "com.example.a.xdl").apply { writeText("plugin {\n}\n") }
                    val b = File(dir, "com.example.b.xdl").apply { writeText("plugin {\n}\n") }
                    val client = RecordingClient(choose = "com.example.b", applyReply = reply)
                    val fx = Fixture(client)
                    val javaUri = "file:///ws/FooReaction.java"
                    fx.coordinator.executeCommand(
                        ReactionCommands.BIND, ReactionCommands.bindArgs(javaUri, 0, ":a.b.FooReaction", listOf(uriOf(a), uriOf(b))),
                    ).get(20, TimeUnit.SECONDS)

                    client.applied shouldHaveSize 1
                    client.lastMessage.shouldNotBeNull() shouldContain ":a.b.FooReaction"
                    client.shownDocuments shouldContain javaUri
                }
            }
            test("a descriptor it cannot read a binding from") {
                val dir = tempdir().realpathed()
                val a = File(dir, "com.example.a.xdl").apply { writeText("plugin {\n}\n") }
                val b = File(dir, "com.example.b.xdl").apply { writeText("plugin {\n") }
                val client = RecordingClient(choose = "com.example.b")
                val fx = Fixture(client)
                val javaUri = "file:///ws/FooReaction.java"
                fx.coordinator.executeCommand(
                    ReactionCommands.BIND, ReactionCommands.bindArgs(javaUri, 0, ":a.b.FooReaction", listOf(uriOf(a), uriOf(b))),
                ).get(20, TimeUnit.SECONDS)

                client.applied shouldBe emptyList()
                client.lastMessage.shouldNotBeNull() shouldContain ":a.b.FooReaction"
                client.shownDocuments shouldContain javaUri
            }
        }

        test("the bind edit of a descriptor open under another spelling is computed from its buffer") {
            val dir = tempdir().realpathed()
            val a = File(dir, "com.example.a.xdl").apply { writeText("plugin {\n}\n") }
            val b = File(dir, "com.example.b.xdl").apply { writeText("plugin {\n}\n") }
            val client = RecordingClient(choose = "com.example.b")
            val fx = Fixture(client)
            val openUri = respelled(uriOf(b))
            fx.coordinator.onDidOpen(TextDocumentItem(openUri, "xdl", 1, unsaved))
            fx.awaitIdle()

            fx.coordinator.executeCommand(
                ReactionCommands.BIND,
                ReactionCommands.bindArgs("file:///ws/FooReaction.java", 0, ":a.b.FooReaction", listOf(uriOf(a), uriOf(b))),
            ).get(20, TimeUnit.SECONDS)

            val edits = client.applied.single().changes.getValue(openUri)
            val expected = ReactionBinding.appendEdit(ReactionBinding.parse(openUri, unsaved)!!, ":a.b.FooReaction")!!
            applyTextEdits(unsaved, edits) shouldBe applyTextEdits(unsaved, listOf(expected))
        }

        test("the bind edit of an open descriptor carries its version where the client checks versions") {
            val dir = tempdir().realpathed()
            val a = File(dir, "com.example.a.xdl").apply { writeText("plugin {\n}\n") }
            val b = File(dir, "com.example.b.xdl").apply { writeText("plugin {\n}\n") }
            val client = RecordingClient(choose = "com.example.b")
            val fx = Fixture(client)
            fx.coordinator.setVersionedRenameEdits(true)
            fx.coordinator.onDidOpen(TextDocumentItem(uriOf(b), "xdl", 7, unsaved))
            fx.awaitIdle()

            fx.coordinator.executeCommand(
                ReactionCommands.BIND,
                ReactionCommands.bindArgs("file:///ws/FooReaction.java", 0, ":a.b.FooReaction", listOf(uriOf(a), uriOf(b))),
            ).get(20, TimeUnit.SECONDS)

            val change = client.applied.single().documentChanges.single().left
            change.textDocument.uri shouldBe uriOf(b)
            change.textDocument.version shouldBe 7
        }

        test("the bind edit is computed from the descriptor as edited before the user picked a plugin") {
            val dir = tempdir().realpathed()
            val a = File(dir, "com.example.a.xdl").apply { writeText("plugin {\n}\n") }
            val b = File(dir, "com.example.b.xdl").apply { writeText("plugin {\n}\n") }
            val reply = CompletableFuture<MessageActionItem>()
            val client = RecordingClient(choose = null, heldReply = reply)
            val fx = Fixture(client)
            fx.coordinator.onDidOpen(TextDocumentItem(uriOf(b), "xdl", 1, "plugin {\n}\n"))
            fx.awaitIdle()
            val bound = fx.coordinator.executeCommand(
                ReactionCommands.BIND,
                ReactionCommands.bindArgs("file:///ws/FooReaction.java", 0, ":a.b.FooReaction", listOf(uriOf(a), uriOf(b))),
            )

            // The client sends an edit of the descriptor, then the user's pick. The writer is still busy with the edit
            // when the pick arrives.
            val release = CountDownLatch(1)
            fx.coordinator.lifecycleTaskHook = {
                fx.coordinator.lifecycleTaskHook = null
                release.await(20, TimeUnit.SECONDS)
            }
            try {
                fx.coordinator.onDidChange(uriOf(b), 2, unsaved)
                reply.complete(MessageActionItem("com.example.b"))
            } finally {
                release.countDown()
            }
            bound.get(20, TimeUnit.SECONDS)

            val edits = client.applied.single().changes.getValue(uriOf(b))
            val expected = ReactionBinding.appendEdit(ReactionBinding.parse(uriOf(b), unsaved)!!, ":a.b.FooReaction")!!
            applyTextEdits(unsaved, edits) shouldBe applyTextEdits(unsaved, listOf(expected))
        }

        test("a request sent while the client has not answered a bind's prompt or its edit is answered") {
            // See `docs/specs/language-server.md` §3.5, on a writer task that waits for a client's reply.
            val dir = tempdir().realpathed()
            val a = File(dir, "com.example.a.xdl").apply { writeText("plugin {\n}\n") }
            val b = File(dir, "com.example.b.xdl").apply { writeText("plugin {\n}\n") }
            val reply = CompletableFuture<MessageActionItem>()
            val applied = CompletableFuture<ApplyWorkspaceEditResponse>()
            val client = RecordingClient(choose = null, heldReply = reply, applyReply = { applied })
            val fx = Fixture(client)
            val bound = fx.coordinator.executeCommand(
                ReactionCommands.BIND,
                ReactionCommands.bindArgs("file:///ws/FooReaction.java", 0, ":a.b.FooReaction", listOf(uriOf(a), uriOf(b))),
            )

            fx.coordinator.onWriterAfterQueuedWork { "answered" }.get(10, TimeUnit.SECONDS) shouldBe "answered"
            reply.complete(MessageActionItem("com.example.b"))
            fx.awaitIdle()
            fx.coordinator.onWriterAfterQueuedWork { "answered" }.get(10, TimeUnit.SECONDS) shouldBe "answered"
            applied.complete(ApplyWorkspaceEditResponse(true))

            bound.get(20, TimeUnit.SECONDS)
            client.applied shouldHaveSize 1
        }
    }

    test("Add Reaction binds a descriptor open under another spelling in its buffer") {
        // The descriptor on disk does not parse, and its buffer does.
        val (fx, uri, ws) = sourceSchema()
        fx.coordinator.setCreateFileSupported(true)
        val descriptor = File(ws, "src/main/xdl/com.example.b.xdl").apply { writeText("plugin {\n") }
        val openUri = respelled(uriOf(descriptor))
        fx.coordinator.onDidOpen(TextDocumentItem(openUri, "xdl", 3, unsaved))
        fx.awaitIdle()

        val action = fx.coordinator.computeCodeActions(uri, CodeActionContext(emptyList()), onFoo).single()

        // The binding is the first change of the edit, with the version of the buffer; see `createFileEdit` in
        // `AddReactionAction.kt`.
        val change = action.edit.documentChanges.first().left
        change.textDocument.uri shouldBe openUri
        change.textDocument.version shouldBe 3
        val expected = ReactionBinding.appendEdit(ReactionBinding.parse(openUri, unsaved)!!, ":FooReaction")!!
        applyTextEdits(unsaved, change.edits.map { it.left }) shouldBe applyTextEdits(unsaved, listOf(expected))
    }
})
