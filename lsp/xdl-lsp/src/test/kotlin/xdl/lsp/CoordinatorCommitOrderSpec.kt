package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.eclipse.lsp4j.CodeActionContext
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.Range
import xdl.lsp.support.CoordinatorFixture
import xdl.lsp.support.RecordingClient
import java.util.concurrent.atomic.AtomicReference
import kotlin.time.Duration.Companion.seconds

/**
 * The order of the two statements that commit an evaluation (`commitEvalOutcome` in `Coordinator.kt`), which caches
 * the tree before it publishes the diagnostics.
 *
 * The test reacts to the publish as a client does, with a code action request and a read of the tree. The `onPublish`
 * of [RecordingClient] runs them inside `publishDiagnostics`, on the publishing thread, between the two statements.
 * With the publish first, the test fails on every run.
 *
 * Deliberate: the test does not assert that a close waits for the commit. Both statements are under the commit lock
 * of [CoordinatorCaches.commitIfCurrent] in either order, and `CoordinatorCachesCommitGateSpec` asserts the wait.
 */
class CoordinatorCommitOrderSpec : FunSpec({

    /**
     * The schema of the tests. In `config`, `c {}` is empty in the text, while its tree holds the default of `name`.
     * `version`, from trait `Bar`, is required and missing. With the cursor on `c` and no diagnostic in the request,
     * the quick fix is computed from the cached tree and its diagnostics only.
     */
    val schema = "root T { t { c: C } }\nrecord C with Bar { name: String = \"x\" }\ntrait Bar { version: Int }\n"
    val schemaUri = "file:///s.xdls"
    val uri = "file:///app.xdl"
    val config = "t {\n  c {}\n}\n"
    val cursor = Position(1, 2)

    test("a request issued the instant diagnostics publish already sees the committed tree").config(timeout = 20.seconds) {
        val coordinatorRef = AtomicReference<Coordinator>()
        // The answers of a client that reacts to each publish for the config. The publishing thread, of the
        // evaluation pool, writes them, and the test reads them after `awaitIdle`.
        val treeAtPublish = mutableListOf<Boolean>()
        val actionsAtPublish = mutableListOf<List<String>>()

        val client = RecordingClient(onPublish = { publishedUri, _ ->
            if (publishedUri == uri) {
                val coordinator = coordinatorRef.get()!!
                treeAtPublish += coordinator.getEffectiveDefinition(uri) != null
                actionsAtPublish += coordinator
                    .computeCodeActions(uri, CodeActionContext(emptyList()), Range(cursor, cursor))
                    .map { it.title }
            }
        })

        val fx = CoordinatorFixture(client)
        coordinatorRef.set(fx.coordinator)
        // The reaction runs on the thread of the evaluation that its request waits for. With the tree cached first,
        // the wait ends at once. With the publish first, the request would wait this long, past the test's timeout.
        fx.coordinator.currentEvalTimeoutMillis = 60_000
        fx.openSchema(schemaUri, schema)
        fx.awaitIdle()
        fx.open(uri, config)
        fx.awaitIdle()

        // One publish for the config, with the diagnostic of the quick fix. Without it, the assertions below would
        // check nothing.
        val publishes = fx.client.published[uri]?.toList().orEmpty()
        publishes.size shouldBe 1
        publishes.single().count { Diagnostics.messageText(it).contains("version") } shouldBe 1

        // The answers of the reaction, taken between the two statements.
        actionsAtPublish shouldBe listOf(listOf("Add missing 'version'"))
        treeAtPublish shouldBe listOf(true)
    }

    test("the same request one commit later is identical — the mid-commit answer is not a special case") {
        // The answer after the commit, which the answer between the two statements, in the test above, must equal.
        val fx = CoordinatorFixture()
        fx.openSchema(schemaUri, schema)
        fx.awaitIdle()
        fx.open(uri, config)
        fx.awaitIdle()

        fx.coordinator.getEffectiveDefinition(uri).shouldNotBeNull()
        fx.coordinator.computeCodeActions(uri, CodeActionContext(emptyList()), Range(cursor, cursor))
            .map { it.title } shouldBe listOf("Add missing 'version'")
    }
})
