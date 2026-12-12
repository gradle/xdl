package xdl.lsp

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import org.eclipse.lsp4j.ClientCapabilities
import org.eclipse.lsp4j.DidOpenTextDocumentParams
import org.eclipse.lsp4j.FileChangeType
import org.eclipse.lsp4j.FileEvent
import org.eclipse.lsp4j.InitializeParams
import org.eclipse.lsp4j.InitializedParams
import org.eclipse.lsp4j.SemanticTokensParams
import org.eclipse.lsp4j.SemanticTokensWorkspaceCapabilities
import org.eclipse.lsp4j.TextDocumentIdentifier
import org.eclipse.lsp4j.TextDocumentItem
import org.eclipse.lsp4j.WorkspaceClientCapabilities
import xdl.lsp.support.CoordinatorFixture
import xdl.lsp.support.ManualScheduler
import xdl.lsp.support.ServerFixture
import xdl.lsp.support.pluginSourcesManifest
import xdl.lsp.support.uriOf
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * The `workspace/semanticTokens/refresh` request after a rebuild of the universe of an open `.xdls` document, or after
 * the document's move to another universe (`refreshSemanticTokensAfterRebuild` in [Coordinator]), and the cache of the
 * tokens of a schema. The server sends the request only with the semantic tokens option on, to a client that declares
 * `workspace.semanticTokens.refreshSupport`, and not when only configurations are open.
 */
class SemanticTokensRefreshSpec : FunSpec({

    val referring = "/// See [Other].\nrecord Referring {\n  name: String\n}\n"
    val other = "record Other {\n  name: String\n}\n"

    fun fixture(enabled: Boolean = true, refreshSupported: Boolean = true, timers: ManualScheduler? = null) =
        autoClose(CoordinatorFixture(timerScheduler = timers)).apply {
            coordinator.setSemanticTokensEnabled(enabled)
            coordinator.setSemanticTokensRefreshSupported(refreshSupported)
        }

    /** A plugin-sources context over [dir], with [files] as its members. */
    fun sourcesContext(id: String, dir: File, vararg files: File) =
        pluginSourcesManifest(dir, id = id, globs = listOf("*.xdls"), members = files.toList())

    test("an open schema is highlighted again after another schema changes what its doc reference resolves to") {
        val fx = fixture()
        val referringUri = "file:///refresh/referring.xdls"
        fx.openSchema(referringUri, referring)
        fx.awaitIdle()
        val before = fx.coordinator.computeSemanticTokens(referringUri).toList()
        val refreshesBefore = fx.client.semanticTokensRefreshes.get()

        fx.openSchema("file:///refresh/other.xdls", other)
        fx.awaitIdle()

        // `[Other]` resolves now, and the tokens of the document change with no edit to it.
        fx.coordinator.computeSemanticTokens(referringUri).toList() shouldNotBe before
        // One refresh, for the rebuild.
        fx.client.semanticTokensRefreshes.get() shouldBe refreshesBefore + 1
    }

    test("the tokens of a schema are computed again only when its text or its universe has changed") {
        // After a refresh, a client asks for the tokens of each visible document, those that a rebuild left as
        // they were among them.
        val fx = fixture()
        val referringUri = "file:///refresh/cached/referring.xdls"
        fx.openSchema(referringUri, referring)
        fx.awaitIdle()
        val first = fx.coordinator.computeSemanticTokens(referringUri).toList()
        val computed = fx.coordinator.semanticTokensComputedCount

        fx.coordinator.computeSemanticTokens(referringUri).toList() shouldBe first
        withClue("asked again, unchanged") { fx.coordinator.semanticTokensComputedCount shouldBe computed }

        fx.openSchema("file:///refresh/cached/other.xdls", other)
        fx.awaitIdle()
        fx.coordinator.computeSemanticTokens(referringUri).toList() shouldNotBe first
        withClue("its universe rebuilt") { fx.coordinator.semanticTokensComputedCount shouldBe computed + 1 }

        fx.change(referringUri, "\n" + referring, version = 2)
        fx.awaitIdle()
        fx.coordinator.computeSemanticTokens(referringUri)
        withClue("its text edited") { fx.coordinator.semanticTokensComputedCount shouldBe computed + 2 }
    }

    test("a schema without the `.xdls` suffix causes no refresh: it is never given tokens") {
        // An untitled schema buffer, with the language `xdls` and no `.xdls` suffix. The server gives tokens by
        // the suffix of a document.
        val fx = fixture()
        fx.openSchema("untitled:Untitled-1", referring)
        fx.awaitIdle()

        fx.coordinator.computeSemanticTokens("untitled:Untitled-1").size shouldBe 0
        fx.client.semanticTokensRefreshes.get() shouldBe 0
    }

    test("a schema changed on disk refreshes the open schemas of its own universe only") {
        val ws = tempdir().realpathed()
        val aDir = File(ws, "a").apply { mkdirs() }
        val bDir = File(ws, "b").apply { mkdirs() }
        val referringFile = File(aDir, "referring.xdls").apply { writeText(referring) }
        val sameUniverse = File(aDir, "other.xdls").apply { writeText("record Unrelated {\n}\n") }
        val otherUniverse = File(bDir, "b.xdls").apply { writeText("record B {\n}\n") }
        val fx = fixture()
        fx.coordinator.commitManifests(
            "gradle",
            listOf(
                sourcesContext("schemas:a", aDir, referringFile, sameUniverse),
                sourcesContext("schemas:b", bDir, otherUniverse),
            ),
        )
        fx.openSchema(uriOf(referringFile), referring)
        fx.awaitIdle()
        val refreshesBefore = fx.client.semanticTokensRefreshes.get()
        val rebuildsBefore = fx.coordinator.rebuildBatchCount

        otherUniverse.writeText("record B {\n  name: String\n}\n")
        fx.coordinator.onDidChangeWatchedFiles(listOf(FileEvent(uriOf(otherUniverse), FileChangeType.Changed)))
        fx.awaitIdle()
        withClue("precondition: the other universe was rebuilt") {
            fx.coordinator.rebuildBatchCount shouldBeGreaterThan rebuildsBefore
        }
        fx.client.semanticTokensRefreshes.get() shouldBe refreshesBefore

        sameUniverse.writeText(other)
        fx.coordinator.onDidChangeWatchedFiles(listOf(FileEvent(uriOf(sameUniverse), FileChangeType.Changed)))
        fx.awaitIdle()
        fx.client.semanticTokensRefreshes.get() shouldBe refreshesBefore + 1
    }

    test("a burst of rebuilds sends one refresh") {
        // The test fires the refresh after the burst.
        val timers = ManualScheduler()
        val fx = fixture(timers = timers)
        fx.openSchema("file:///refresh/burst/referring.xdls", referring)
        fx.awaitQueuedWork()
        val rebuildsBefore = fx.coordinator.rebuildBatchCount

        repeat(5) {
            fx.openSchema("file:///refresh/burst/s$it.xdls", "record S$it {\n}\n")
            // The open rebuilds at once, and the follow-up of the rebuild arms the refresh.
            fx.awaitQueuedWork()
            fx.awaitQueuedWork()
        }

        withClue("precondition: every open rebuilt") { fx.coordinator.rebuildBatchCount shouldBe rebuildsBefore + 5 }
        withClue("one refresh is armed for them all") { timers.pendingCount() shouldBe 1 }
        fx.client.semanticTokensRefreshes.get() shouldBe 0
        timers.runDue()
        fx.client.semanticTokensRefreshes.get() shouldBe 1
    }

    test("an open schema whose home moves to a universe left as it was is highlighted again") {
        // Two builds claim the schema's directory, and a sync of the build that is its home drops the claim. Its
        // home is then the universe of the other build, which the sync does not rebuild.
        val ws = tempdir().realpathed()
        val referringFile = File(ws, "referring.xdls").apply { writeText(referring) }
        val fx = fixture()
        fx.coordinator.commitManifests("first", listOf(sourcesContext("schemas:first", ws)))
        fx.coordinator.commitManifests("second", listOf(sourcesContext("schemas:second", ws)))
        fx.openSchema(uriOf(referringFile), referring)
        fx.awaitIdle()
        val home = fx.contexts.home(uriOf(referringFile)).id
        val refreshesBefore = fx.client.semanticTokensRefreshes.get()

        fx.coordinator.commitManifests(if (home == "schemas:first") "first" else "second", emptyList())
        fx.awaitIdle()
        withClue("precondition: the schema moved to the other universe") {
            fx.contexts.home(uriOf(referringFile)).id shouldNotBe home
        }

        fx.client.semanticTokensRefreshes.get() shouldBe refreshesBefore + 1
    }

    test("a manifest committed again unchanged sends no refresh") {
        // As at a sync that changes nothing, or at `xdl.refreshSchemas`. The commit rebuilds no universe and moves
        // no document, and evaluates the open configurations again.
        val ws = tempdir().realpathed()
        val referringFile = File(ws, "referring.xdls").apply { writeText(referring) }
        val fx = fixture()
        fx.coordinator.commitManifests("gradle", listOf(sourcesContext("schemas:s", ws, referringFile)))
        fx.openSchema(uriOf(referringFile), referring)
        fx.open(uriOf(File(ws, "app.xdl")), "app {\n}\n")
        fx.awaitIdle()
        val refreshesBefore = fx.client.semanticTokensRefreshes.get()

        fx.coordinator.commitManifests("gradle", listOf(sourcesContext("schemas:s", ws, referringFile)))
        fx.awaitIdle()

        fx.client.semanticTokensRefreshes.get() shouldBe refreshesBefore
    }

    test("no refresh is sent when only configs are open") {
        val ws = tempdir().realpathed()
        val schemaFile = File(ws, "s.xdls").apply { writeText(other) }
        val fx = fixture()
        fx.open(uriOf(File(ws, "app.xdl")), "app {\n}\n")
        fx.awaitIdle()

        fx.coordinator.commitManifests("gradle", listOf(sourcesContext("schemas:s", ws, schemaFile)))
        fx.awaitIdle()

        fx.client.semanticTokensRefreshes.get() shouldBe 0
    }

    test("no refresh is sent to a client that does not advertise refreshSupport") {
        val fx = fixture(refreshSupported = false)
        fx.openSchema("file:///refresh/no-support/referring.xdls", referring)
        fx.openSchema("file:///refresh/no-support/other.xdls", other)
        fx.awaitIdle()

        fx.client.semanticTokensRefreshes.get() shouldBe 0
    }

    test("no refresh is sent when semantic tokens are not enabled") {
        val fx = fixture(enabled = false)
        fx.openSchema("file:///refresh/disabled/referring.xdls", referring)
        fx.openSchema("file:///refresh/disabled/other.xdls", other)
        fx.awaitIdle()

        fx.client.semanticTokensRefreshes.get() shouldBe 0
    }

    test("the server reads refreshSupport from the client's capabilities") {
        for (advertised in listOf(true, false, null)) {
            ServerFixture().use { fx ->
                val params = InitializeParams().apply {
                    initializationOptions = mapOf("semanticTokens" to true)
                    capabilities = ClientCapabilities().apply {
                        workspace = WorkspaceClientCapabilities().apply {
                            semanticTokens = advertised?.let { SemanticTokensWorkspaceCapabilities(it) }
                        }
                    }
                }
                fx.serverProxy.initialize(params).get(5, TimeUnit.SECONDS)
                fx.serverProxy.initialized(InitializedParams())
                val referringUri = "file:///refresh/server/referring.xdls"
                for ((uri, text) in listOf(referringUri to referring, "file:///refresh/server/other.xdls" to other)) {
                    fx.serverProxy.textDocumentService.didOpen(DidOpenTextDocumentParams(TextDocumentItem(uri, "xdls", 1, text)))
                }
                // Each side handles the other's messages in order. A round trip before the wait for idle returns
                // after the server has dispatched the two opens, since a notification returns at once. One after the
                // wait returns after the client has handled a refresh sent during it.
                fun roundTrip() = fx.serverProxy.textDocumentService
                    .semanticTokensFull(SemanticTokensParams(TextDocumentIdentifier(referringUri)))
                    .get(5, TimeUnit.SECONDS)
                roundTrip()
                check(fx.awaitIdle()) { "server did not go idle" }
                roundTrip()

                val refreshed = fx.client.semanticTokensRefreshCount() > 0
                refreshed shouldBe (advertised == true)
            }
        }
    }
})
