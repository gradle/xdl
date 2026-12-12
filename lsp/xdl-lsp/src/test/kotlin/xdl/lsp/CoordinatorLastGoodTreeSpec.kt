package xdl.lsp

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.maps.shouldBeEmpty
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.eclipse.lsp4j.CodeActionContext
import org.eclipse.lsp4j.MessageActionItem
import org.eclipse.lsp4j.MessageParams
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.PublishDiagnosticsParams
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.ShowMessageRequestParams
import org.eclipse.lsp4j.TextDocumentItem
import org.eclipse.lsp4j.services.LanguageClient
import xdl.lsp.support.CoordinatorFixture
import xdl.lsp.support.ManualExecutor
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The last good tree of an open `.xdl` document, which the cache keeps through a text that does not parse
 * (`effectiveCache` in `CoordinatorCaches.kt`). Hover and goto read it. A quick fix whose edit comes from the tree,
 * rename and find-references read only a tree current at the document's version (`docs/specs/language-server.md`
 * §4.4).
 */
class CoordinatorLastGoodTreeSpec : FunSpec({

    class RecordingClient : LanguageClient {
        override fun publishDiagnostics(p: PublishDiagnosticsParams?) {}
        override fun showMessage(m: MessageParams?) {}
        override fun showMessageRequest(p: ShowMessageRequestParams?): CompletableFuture<MessageActionItem> =
            CompletableFuture.completedFuture(null)
        override fun logMessage(m: MessageParams?) {}
        override fun telemetryEvent(o: Any?) {}
    }

    class Fixture {
        val client = RecordingClient()
        val pool = DocumentPool()
        val contexts = ContextSet(pool)
        val store = DocumentStore()
        val coordinator =
            Coordinator(store, pool, contexts, DiagnosticsPublisher { client }, window = WindowClient { client })

        fun openSchema(uri: String, text: String) = coordinator.onDidOpen(TextDocumentItem(uri, "xdls", 1, text))
        fun openConfig(uri: String, text: String, version: Int = 1) =
            coordinator.onDidOpen(TextDocumentItem(uri, "xdl", version, text))
        fun change(uri: String, text: String, version: Int) = coordinator.onDidChange(uri, version, text)
        fun awaitIdle() = check(coordinator.awaitIdle()) { "coordinator did not go idle" }
    }

    val schema = "root LibA {\n  liba {\n    version: Int\n  }\n}\n"
    val sUri = "file:///s.xdls"
    val cfgUri = "file:///app.xdl"

    val clean = "liba {\n  version 17\n}\n"

    /** A text in the middle of an edit, which does not parse. It has the offsets of `clean` up to `version 17`. */
    val broken = "liba {\n  version 17\n"
    val cursorOnVersion = Position(1, 4) // inside `version`

    fun freshFixture(): Fixture {
        val fx = Fixture()
        fx.openSchema(sUri, schema)
        fx.awaitIdle()
        fx.openConfig(cfgUri, clean, version = 1)
        fx.awaitIdle()
        return fx
    }

    test("hover keeps serving the last-good tree through a parse-broken buffer") {
        val fx = freshFixture()

        val cleanHover = fx.coordinator.computeHover(cfgUri, cursorOnVersion)
        cleanHover.shouldNotBeNull()
        (if (cleanHover.contents.isRight) cleanHover.contents.right.value else "") shouldContain "Int"

        // The cursor is still on `version` in the broken text.
        fx.change(cfgUri, broken, version = 2)
        fx.awaitIdle()

        val brokenHover = fx.coordinator.computeHover(cfgUri, cursorOnVersion)
        brokenHover.shouldNotBeNull()
        (if (brokenHover.contents.isRight) brokenHover.contents.right.value else "") shouldContain "Int"
    }

    test("a quick fix whose edit comes from the tree is not offered from the tree of another text") {
        // The evaluation of the edit is held past the wait for it.
        val evals = ManualExecutor()
        val fx = autoClose(CoordinatorFixture(evalExecutor = evals))
        fx.coordinator.currentEvalTimeoutMillis = 50
        fx.openSchema(sUri, "root LibA {\n  liba {\n    version: Int\n    name: String\n  }\n}\n")
        fx.open(cfgUri, clean)
        fx.awaitIdle()
        evals.runAll()
        val onHead = Range(Position(0, 2), Position(0, 2))
        withClue("precondition: from the current text's tree, the missing property is offered") {
            fx.coordinator.computeCodeActions(cfgUri, CodeActionContext(emptyList()), onHead).map { it.title } shouldContain
                "Add missing 'name'"
        }

        // The edit writes `name`, with the closing brace at its old offset. The old tree would add `name` there a
        // second time.
        fx.change(cfgUri, "liba {\n  name \"abc\"\n}\n", version = 2)
        fx.awaitQueuedWork()

        fx.coordinator.computeCodeActions(cfgUri, CodeActionContext(emptyList()), onHead).map { it.title } shouldNotContain
            "Add missing 'name'"
    }

    test("a quick fix whose edit comes from the tree is not offered from the tree of the universe before a schema edit") {
        // The schema edit evaluates the configuration again at the version of its tree. That evaluation is held
        // past the wait for it.
        val evals = ManualExecutor()
        val fx = autoClose(CoordinatorFixture(evalExecutor = evals))
        fx.coordinator.currentEvalTimeoutMillis = 50
        fx.openSchema(sUri, "root LibA {\n  liba {\n    version: Int\n    name: String\n  }\n}\n")
        fx.open(cfgUri, clean)
        fx.awaitIdle()
        evals.runAll()
        val onHead = Range(Position(0, 2), Position(0, 2))
        withClue("precondition: the missing property is offered") {
            fx.coordinator.computeCodeActions(cfgUri, CodeActionContext(emptyList()), onHead).map { it.title } shouldContain
                "Add missing 'name'"
        }

        // `name` is optional now. The tree of the old universe would still add it.
        fx.change(sUri, "root LibA {\n  liba {\n    version: Int\n    name: String?\n  }\n}\n", version = 2)
        fx.awaitIdle()

        fx.coordinator.computeCodeActions(cfgUri, CodeActionContext(emptyList()), onHead).map { it.title } shouldNotContain
            "Add missing 'name'"
    }

    test("a quick fix from the tree of an edit is offered once the edit is evaluated") {
        val evals = ManualExecutor()
        val fx = autoClose(CoordinatorFixture(evalExecutor = evals))
        fx.coordinator.currentEvalTimeoutMillis = 60_000
        fx.openSchema(sUri, "root LibA {\n  liba {\n    version: Int\n    name: String\n  }\n}\n")
        fx.open(cfgUri, "liba {\n  version 17\n  name \"abc\"\n}\n")
        fx.awaitIdle()
        evals.runAll()
        val onHead = Range(Position(0, 2), Position(0, 2))

        // The edit removes `name`. Only the tree of the edit offers to add it.
        fx.change(cfgUri, clean, version = 2)
        fx.awaitQueuedWork()
        val waiting = CountDownLatch(1)
        fx.coordinator.currentEvalWaitHook = { waiting.countDown() }
        val actions = CompletableFuture<List<String>>()
        Thread {
            runCatching { fx.coordinator.computeCodeActions(cfgUri, CodeActionContext(emptyList()), onHead).map { it.title } }
                .fold(actions::complete, actions::completeExceptionally)
        }.apply { isDaemon = true; start() }
        try {
            withClue("the code actions did not wait for the edit's evaluation") { waiting.await(10, TimeUnit.SECONDS) shouldBe true }
        } finally {
            evals.runAll()
        }

        actions.get(20, TimeUnit.SECONDS) shouldContain "Add missing 'name'"
    }

    test("goto-definition also keeps serving the last-good tree through a parse-broken buffer") {
        val fx = freshFixture()

        fx.coordinator.computeDefinition(cfgUri, cursorOnVersion).shouldNotBeNull()

        fx.change(cfgUri, broken, version = 2)
        fx.awaitIdle()

        fx.coordinator.computeDefinition(cfgUri, cursorOnVersion).shouldNotBeNull()
    }

    test("rename does not use the stale last-good tree while the buffer is broken, and resumes once fixed") {
        val fx = freshFixture()

        fx.change(cfgUri, broken, version = 2)
        fx.awaitIdle()

        val brokenEdit = fx.coordinator.computeRename(cfgUri, cursorOnVersion, "ver").get()
        brokenEdit.changes.shouldBeEmpty()

        val brokenRefs = fx.coordinator.computeReferences(cfgUri, cursorOnVersion, includeDeclaration = true)
        brokenRefs.shouldBeEmpty()

        fx.change(cfgUri, clean, version = 3)
        fx.awaitIdle()

        val fixedEdit = fx.coordinator.computeRename(cfgUri, cursorOnVersion, "ver").get()
        fixedEdit.changes.keys shouldBe setOf(sUri, cfgUri)

        val fixedRefs = fx.coordinator.computeReferences(cfgUri, cursorOnVersion, includeDeclaration = true)
        fixedRefs.isNotEmpty() shouldBe true
    }
})
