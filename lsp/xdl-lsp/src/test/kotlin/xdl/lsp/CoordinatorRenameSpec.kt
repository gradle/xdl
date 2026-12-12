package xdl.lsp

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.eclipse.lsp4j.MessageActionItem
import org.eclipse.lsp4j.MessageParams
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.PublishDiagnosticsParams
import org.eclipse.lsp4j.ShowMessageRequestParams
import org.eclipse.lsp4j.TextDocumentItem
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException
import org.eclipse.lsp4j.jsonrpc.messages.ResponseError
import org.eclipse.lsp4j.jsonrpc.messages.ResponseErrorCode
import org.eclipse.lsp4j.services.LanguageClient
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The confirmation that a rename asks for when a document that mentions the renamed name has no effective tree,
 * which the rename cannot edit (`confirmPartialRename` in `Coordinator.kt`).
 */
class CoordinatorRenameSpec : FunSpec({

    class RecordingClient(private val choose: String?) : LanguageClient {
        @Volatile var lastRequest: ShowMessageRequestParams? = null
        override fun showMessageRequest(p: ShowMessageRequestParams): CompletableFuture<MessageActionItem> {
            lastRequest = p
            return CompletableFuture.completedFuture(choose?.let { MessageActionItem(it) })
        }
        override fun publishDiagnostics(p: PublishDiagnosticsParams?) {}
        override fun showMessage(m: MessageParams?) {}
        override fun logMessage(m: MessageParams?) {}
        override fun telemetryEvent(o: Any?) {}
    }

    class Fixture(client: LanguageClient) {
        val pool = DocumentPool()
        val contexts = ContextSet(pool)
        val store = DocumentStore()
        val coordinator =
            Coordinator(store, pool, contexts, DiagnosticsPublisher { client }, window = WindowClient { client })
        fun openSchema(uri: String, text: String) = coordinator.onDidOpen(TextDocumentItem(uri, "xdls", 1, text))
        fun openConfig(uri: String, text: String) = coordinator.onDidOpen(TextDocumentItem(uri, "xdl", 1, text))
        fun awaitIdle() = check(coordinator.awaitIdle()) { "coordinator did not go idle" }
    }

    val schema = "root Lib {\n  lib {\n    version: String\n  }\n}\n"
    val sUri = "file:///s.xdls"
    val cleanUri = "file:///clean.xdl"

    /** Two top-level bodies, which give no effective tree. */
    val noTree = "lib {\n}\napp {\n}\n"
    val noTreeUri = "file:///broken.xdl"

    /** A position on the block name `lib`. */
    val onLibRoot = Position(1, 2)

    fun fixtureWith(choose: String?, configs: Map<String, String>): Pair<Fixture, RecordingClient> {
        val client = RecordingClient(choose)
        val fx = Fixture(client)
        fx.openSchema(sUri, schema)
        fx.awaitIdle()
        configs.forEach { (uri, text) -> fx.openConfig(uri, text) }
        fx.awaitIdle()
        return fx to client
    }

    test("rename skips a no-tree doc that references the symbol, prompts, and applies on Apply") {
        val (fx, client) = fixtureWith(
            choose = "Apply",
            configs = mapOf(cleanUri to "lib {\n  version \"1\"\n}\n", noTreeUri to noTree),
        )

        val edit = fx.coordinator.computeRename(sUri, onLibRoot, "library").get()

        client.lastRequest.shouldNotBeNull()
        client.lastRequest!!.message shouldContain "broken.xdl"
        // The block name in the schema and the head of the config with a tree, and nothing in `broken.xdl`.
        edit.changes.keys shouldContainExactlyInAnyOrder listOf(sUri, cleanUri)
    }

    test("rename returns an empty edit on Cancel") {
        val (fx, client) = fixtureWith(
            choose = "Cancel",
            configs = mapOf(cleanUri to "lib {\n  version \"1\"\n}\n", noTreeUri to noTree),
        )

        val edit = fx.coordinator.computeRename(sUri, onLibRoot, "library").get()

        client.lastRequest.shouldNotBeNull() // the prompt was shown
        edit.changes shouldBe emptyMap()
    }

    test("rename with every referencing doc walkable applies without prompting") {
        val (fx, client) = fixtureWith(
            choose = null,
            configs = mapOf(cleanUri to "lib {\n  version \"1\"\n}\n"),
        )

        val edit = fx.coordinator.computeRename(sUri, onLibRoot, "library").get()

        client.lastRequest.shouldBeNull() // no document skipped, so no prompt
        edit.changes.keys shouldContainExactlyInAnyOrder listOf(sUri, cleanUri)
    }

    /**
     * A position on the head of the clean config. From there, the rename rewrites the block name `lib`, and not the
     * declared name `Lib`. The name it reports and asks about is the block name too, which the skipped documents spell.
     */
    val onCleanHead = Position(0, 1)

    /**
     * Asserts that the clean config has a cached tree, from which its head is resolved. A head resolved from the text
     * gives the block name in any case.
     */
    fun headResolvesOffTheCachedTree(fx: Fixture) = withClue("precondition: the clean config has a cached tree") {
        fx.coordinator.getEffectiveDefinition(cleanUri).shouldNotBeNull()
    }

    test("a rename from a config head names the block name it rewrites") {
        val (fx, _) = fixtureWith(choose = null, configs = mapOf(cleanUri to "lib {\n  version \"1\"\n}\n"))
        headResolvesOffTheCachedTree(fx)

        fx.coordinator.computePrepareRename(cleanUri, onCleanHead).shouldNotBeNull().currentName shouldBe "lib"
        // `Lib` is not the current block name, so the rename is not a no-op.
        fx.coordinator.computeRename(cleanUri, onCleanHead, "Lib").get()
            .changes.keys shouldContainExactlyInAnyOrder listOf(sUri, cleanUri)
    }

    test("a rename from a config head asks about a skipped doc that spells the block name") {
        val (fx, client) = fixtureWith(
            choose = "Apply",
            configs = mapOf(cleanUri to "lib {\n  version \"1\"\n}\n", noTreeUri to noTree),
        )
        headResolvesOffTheCachedTree(fx)

        val edit = fx.coordinator.computeRename(cleanUri, onCleanHead, "library").get()

        client.lastRequest.shouldNotBeNull().message shouldContain "broken.xdl"
        edit.changes.keys shouldContainExactlyInAnyOrder listOf(sUri, cleanUri)
    }

    test("a rename from a config head asks about an unparsable doc that spells the block name") {
        val unparsableUri = "file:///unparsable.xdl"
        val (fx, client) = fixtureWith(
            choose = "Apply",
            configs = mapOf(cleanUri to "lib {\n  version \"1\"\n}\n", unparsableUri to "lib {\n  version\n"),
        )
        headResolvesOffTheCachedTree(fx)

        fx.coordinator.computeRename(cleanUri, onCleanHead, "library").get()

        client.lastRequest.shouldNotBeNull().message shouldContain "unparsable.xdl"
    }

    /**
     * A client that answers `showMessageRequest` only when a test completes [lastFuture], as a client that hides the
     * dialog, or is slow to answer, does. [lastFuture] is the future it returned, which a test completes or checks
     * for its cancellation.
     */
    class PendingClient : LanguageClient {
        @Volatile var lastRequest: ShowMessageRequestParams? = null
        @Volatile var lastFuture: CompletableFuture<MessageActionItem>? = null
        val shown = CountDownLatch(1)
        override fun showMessageRequest(p: ShowMessageRequestParams): CompletableFuture<MessageActionItem> {
            lastRequest = p
            val future = CompletableFuture<MessageActionItem>()
            lastFuture = future
            shown.countDown()
            return future
        }
        override fun publishDiagnostics(p: PublishDiagnosticsParams?) {}
        override fun showMessage(m: MessageParams?) {}
        override fun logMessage(m: MessageParams?) {}
        override fun telemetryEvent(o: Any?) {}
    }

    test("an unanswered confirmation dialog times out to an empty edit and cancels the dialog request") {
        val client = PendingClient()
        val fx = Fixture(client)
        fx.coordinator.renameConfirmTimeoutMillis = 100
        fx.openSchema(sUri, schema)
        fx.awaitIdle()
        fx.openConfig(cleanUri, "lib {\n  version \"1\"\n}\n")
        fx.openConfig(noTreeUri, noTree)
        fx.awaitIdle()

        val edit = fx.coordinator.computeRename(sUri, onLibRoot, "library").get(5, TimeUnit.SECONDS)

        edit.changes shouldBe emptyMap()
        // The rename cancels the dialog's request in a callback of its own future, which can run after `get`
        // returns, so the test polls for the cancel.
        val future = client.lastFuture.shouldNotBeNull()
        val deadline = System.currentTimeMillis() + 2_000
        while (!future.isCancelled && System.currentTimeMillis() < deadline) Thread.sleep(10)
        future.isCancelled shouldBe true
    }

    test("a confirmation dialog that fails declines the rename instead of failing the request") {
        // The dialog fails as it does for a client that does not implement it (see `confirmPartialRename`).
        val client = PendingClient()
        val fx = Fixture(client)
        fx.openSchema(sUri, schema)
        fx.awaitIdle()
        fx.openConfig(cleanUri, "lib {\n  version \"1\"\n}\n")
        fx.openConfig(noTreeUri, noTree)
        fx.awaitIdle()

        val editFuture = fx.coordinator.computeRename(sUri, onLibRoot, "library")
        check(client.shown.await(5, TimeUnit.SECONDS)) { "confirmation dialog never shown" }
        client.lastFuture!!.completeExceptionally(
            ResponseErrorException(
                ResponseError(ResponseErrorCode.MethodNotFound, "Unhandled method window/showMessageRequest", null),
            ),
        )

        val edit = editFuture.get(5, TimeUnit.SECONDS)

        edit.changes shouldBe emptyMap()
    }

    test("the confirmation message truncates a long skipped list to a bounded prefix plus a count") {
        // Seven skipped documents, two more than the message names (`RENAME_SKIPPED_NAMES_SHOWN`).
        val broken = (1..7).associate { "file:///broken$it.xdl" to noTree }
        val (fx, client) = fixtureWith(
            choose = "Cancel",
            configs = broken + (cleanUri to "lib {\n  version \"1\"\n}\n"),
        )

        fx.coordinator.computeRename(sUri, onLibRoot, "library").get()

        val message = client.lastRequest.shouldNotBeNull().message
        message shouldContain "7 document(s)"              // the total count
        message shouldContain "broken1.xdl"               // the first names, sorted
        message shouldContain "broken5.xdl"
        message shouldNotContain "broken6.xdl"            // a name past the first five
        message shouldNotContain "broken7.xdl"
        message shouldContain "… and 2 more"
    }

    test("partial-rename Apply carries the edit's COMPUTE-time version, not one from later in the dialog") {
        val client = PendingClient()
        val fx = Fixture(client)
        fx.coordinator.setVersionedRenameEdits(true)
        fx.openSchema(sUri, schema)
        fx.awaitIdle()
        fx.openConfig(cleanUri, "lib {\n  version \"1\"\n}\n")
        fx.openConfig(noTreeUri, noTree)
        fx.awaitIdle()

        val editFuture = fx.coordinator.computeRename(sUri, onLibRoot, "library")
        check(client.shown.await(5, TimeUnit.SECONDS)) { "confirmation dialog never shown" }
        // An edit of the config while the dialog is open (see `versionedRenameEdit`).
        fx.coordinator.onDidChange(cleanUri, 2, "lib {\n  version \"2\"\n}\n")
        fx.awaitIdle()
        client.lastFuture!!.complete(MessageActionItem("Apply"))

        val edit = editFuture.get(5, TimeUnit.SECONDS)

        val cleanEdit = edit.documentChanges.orEmpty().mapNotNull { it.left }
            .first { it.textDocument.uri == cleanUri }
        cleanEdit.textDocument.version shouldBe 1
    }
})
