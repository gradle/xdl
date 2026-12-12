package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import xdl.eval.EffectiveDefinitionDumper
import xdl.lsp.support.CoordinatorFixture
import xdl.lsp.support.ManualExecutor
import xdl.lsp.support.buildManifest
import xdl.lsp.support.uriOf
import java.io.File

/**
 * The gate that refuses the commit of a stale evaluation of a config across the config's close and reopen
 * ([CoordinatorCaches.commitIfCurrent], over the generations of `genClock` in `CoordinatorCaches.kt`).
 *
 * [ManualExecutor] holds each dispatched evaluation until the test runs it, in the order that the test chooses.
 */
class CoordinatorEvalLifecycleSpec : FunSpec({

    val schema = "root T {\n  t {\n    version: Int\n  }\n}\n"
    val schemaUri = "file:///s.xdls"
    val bad = "t {\n  version \"x\"\n}\n"
    val clean = "t {\n  version 1\n}\n"
    val uri = "file:///app.xdl"

    test("a stale in-flight eval from before a close cannot override the reopened document's publish") {
        val exec = ManualExecutor()
        val fx = CoordinatorFixture(evalExecutor = exec)
        // No config is open yet, so the rebuild dispatches no evaluation to `exec`.
        fx.openSchema(schemaUri, schema)
        fx.awaitIdle()

        // Version 1, with a type error. Its evaluation is queued and does not run yet.
        fx.open(uri, bad, version = 1)
        fx.awaitIdle()
        exec.pending shouldBe 1

        // A close before that evaluation runs, which removes the gate state of the config
        // (`CoordinatorCaches.onConfigClosed`).
        fx.coordinator.onDidClose(uri)
        fx.awaitIdle()

        // A reopen at version 2, with clean text, which creates new gate state and queues a second evaluation.
        fx.open(uri, clean, version = 2)
        fx.awaitIdle()
        exec.pending shouldBe 2

        // The evaluations run in the reverse order of their dispatch, as a work-stealing pool can run them.
        exec.runLast() shouldBe true // version 2, clean
        exec.runNext() shouldBe true // version 1, with the error, which the gate refuses
        exec.pending shouldBe 0

        fx.client.latestDiagnostics(uri).shouldBeEmpty()
        val def = fx.coordinator.getEffectiveDefinition(uri)
        def.shouldNotBeNull()
        EffectiveDefinitionDumper.dump(def) shouldContain "version: Int = 1 (config)"
    }

    test("an eval still in flight when its document closes publishes nothing and caches nothing") {
        // The close of a config through the coordinator, end to end: `onDidClose` removes the gate state of the config
        // (`CoordinatorCaches.onConfigClosed`). `CoordinatorCachesCommitGateSpec` asserts the gate itself.
        val exec = ManualExecutor()
        val fx = CoordinatorFixture(evalExecutor = exec)
        fx.openSchema(schemaUri, schema)
        fx.awaitIdle()

        fx.open(uri, bad, version = 1)
        fx.awaitIdle()
        exec.pending shouldBe 1

        fx.coordinator.onDidClose(uri)
        fx.awaitIdle()
        val publishesAtClose = fx.client.published[uri]?.size ?: 0
        fx.client.latestDiagnostics(uri).shouldBeEmpty()

        // The evaluation from before the close runs and finds the type error. Only the gate keeps it from the client.
        exec.runNext() shouldBe true
        exec.pending shouldBe 0

        (fx.client.published[uri]?.size ?: 0) shouldBe publishesAtClose
        fx.client.latestDiagnostics(uri).shouldBeEmpty()
        fx.coordinator.getEffectiveDefinition(uri).shouldBeNull()
    }

    test("eager: a close-time republish outranks the open buffer's still-in-flight eval") {
        // At the close, the eager pass dispatches an evaluation of the text on disk (`republishClosedConfigEagerly`),
        // while the evaluation of the buffer is still queued. The buffer has a type error and the disk text is clean,
        // so the diagnostics show which commit is last. The generation comparison of
        // `CoordinatorCaches.commitIfCurrent` refuses the evaluation of the buffer.
        val ws = tempdir().realpathed()
        val exec = ManualExecutor()
        val fx = CoordinatorFixture(evalExecutor = exec)
        fx.coordinator.setEagerDiagnostics(true)
        val schemaFile = File(ws, "schemas/s.xdls").apply { parentFile.mkdirs(); writeText(schema) }
        val configFile = File(ws, "app.gradle.xdl").apply { writeText(clean) }
        val configUri = uriOf(configFile)
        fx.coordinator.commitManifests("gradle", listOf(buildManifest(ws, schemaFile, defaultsHosts = emptyList())))
        fx.awaitIdle()
        exec.runAll() // the eager pass of the commit, over the closed config

        fx.open(configUri, bad, version = 1)
        fx.awaitIdle()
        exec.pending shouldBe 1

        fx.coordinator.onDidClose(configUri)
        fx.awaitIdle()
        exec.pending shouldBe 2

        exec.runLast() shouldBe true // the evaluation of the clean text on disk, from the close
        exec.runNext() shouldBe true // the evaluation of the buffer from before the close, which the gate refuses
        exec.pending shouldBe 0

        fx.client.latestDiagnostics(configUri).shouldBeEmpty()
    }

    test("eager: a reopened buffer outranks the close-time republish still in flight") {
        // The user reopens the config while the evaluation of the text on disk, from the close, is still queued. That
        // evaluation caches no tree (`cacheDefinition = false`). Had it committed, it would publish the errors of the
        // disk text and drop the tree of the reopened config, and the test asserts both.
        //
        // Two gates refuse it, each on its own: `CoordinatorCaches.EvalTicket.superseded` before it parses, and
        // `CoordinatorCaches.commitIfCurrent`.
        val ws = tempdir().realpathed()
        val exec = ManualExecutor()
        val fx = CoordinatorFixture(evalExecutor = exec)
        fx.coordinator.setEagerDiagnostics(true)
        val schemaFile = File(ws, "schemas/s.xdls").apply { parentFile.mkdirs(); writeText(schema) }
        val configFile = File(ws, "app.gradle.xdl").apply { writeText(bad) }
        val configUri = uriOf(configFile)
        fx.coordinator.commitManifests("gradle", listOf(buildManifest(ws, schemaFile, defaultsHosts = emptyList())))
        fx.awaitIdle()
        exec.runAll()

        fx.open(configUri, clean, version = 1)
        fx.awaitIdle()
        exec.runAll()

        fx.coordinator.onDidClose(configUri)
        fx.awaitIdle()
        exec.pending shouldBe 1 // the evaluation of the disk text, with its type error, from the close

        fx.open(configUri, clean, version = 2)
        fx.awaitIdle()
        exec.pending shouldBe 2

        exec.runLast() shouldBe true // the reopened buffer, clean
        exec.runNext() shouldBe true // the evaluation of the disk text, which the gates refuse
        exec.pending shouldBe 0

        fx.client.latestDiagnostics(configUri).shouldBeEmpty()
        val def = fx.coordinator.getEffectiveDefinition(configUri)
        def.shouldNotBeNull()
        EffectiveDefinitionDumper.dump(def) shouldContain "version: Int = 1 (config)"
    }

    test("supersession within one open lifetime still skips the older eval") {
        val exec = ManualExecutor()
        val fx = CoordinatorFixture(evalExecutor = exec)
        fx.openSchema(schemaUri, schema)
        fx.awaitIdle()

        // Two versions in one open lifetime, with no close between them. The gate refuses the older evaluation when
        // it runs last, with no close involved.
        fx.open(uri, bad, version = 1)
        fx.change(uri, clean, version = 2)
        fx.awaitIdle()
        exec.pending shouldBe 2

        exec.runLast() shouldBe true // version 2, clean
        exec.runNext() shouldBe true // version 1, with the error, which the gate refuses

        fx.client.latestDiagnostics(uri).shouldBeEmpty()
    }
})
