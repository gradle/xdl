package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldNotBeEmpty
import org.eclipse.lsp4j.Position
import xdl.lsp.support.CoordinatorFixture
import xdl.lsp.support.buildManifest
import xdl.lsp.support.uriOf
import java.io.File
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * The three structures that `Coordinator.pluginContributions` writes on a request thread, under a storm of hovers
 * and manifest commits: [CoordinatorCaches.lastPrunedLiveIds], [CoordinatorCaches.lastMaterializedBody] and
 * `staleAuthorityWarned` in `CoordinatorCaches.kt`. Their doc comments say why each is a concurrent structure.
 *
 * The test asserts that no hover throws and that the writer still publishes. A plain `HashMap` under such a race can
 * lose an entry and throw nothing, so a pass does not show that a structure is safe.
 */
class CoordinatorOverlayConcurrencySpec : FunSpec({

    test("a hover storm racing a manifest-commit storm corrupts nothing and leaves the coordinator alive") {
        // TODO: Race the three structures, with commits that clear the two maps and the memo
        // `CoordinatorCaches.defaults`, and hovers that add to `staleAuthorityWarned`. Today each re-commit of the
        // same manifest takes the quiet path of `applyManifestsOnWriter`, every hover finds its context in the memo,
        // and the test passes whatever the types of the three structures.
        val schema = "root T {\n  t {\n    version: Int\n  }\n}\n"
        val ws = tempdir().realpathed()
        val fx = CoordinatorFixture()
        val schemaFile = File(ws, "schemas/s.xdls").apply { parentFile.mkdirs(); writeText(schema) }

        // `buildManifest` declares `settings.gradle.xdl` as the defaults host. No file of the workspace is the live
        // descriptor of `p1`, so a recompute of `pluginContributions` materializes the wire text of `p1`.
        val manifest = buildManifest(ws, schemaFile, listOf(PluginDefault("p1", "x 1", emptyList())))
        fx.coordinator.commitManifests("gradle", listOf(manifest))
        fx.awaitIdle()

        // The suffix homes the configuration to the context of the manifest (`FileSelector.ConfigScripts`). The
        // fallback context has no defaults host, and `contextResolutionFor` reads no plugin contribution there.
        val uri = uriOf(File(ws, "app.gradle.xdl"))
        fx.open(uri, "t {\n  version 1\n}\n")
        fx.awaitIdle()

        val errors = ConcurrentLinkedQueue<Throwable>()
        val hoverThread = Thread {
            try {
                repeat(400) {
                    // The root head, whose hover reads the defaults in effect.
                    fx.coordinator.computeHover(uri, Position(0, 0))
                }
            } catch (t: Throwable) {
                errors += t
            }
        }.apply { isDaemon = true }
        hoverThread.start()
        try {
            repeat(200) { fx.coordinator.commitManifests("gradle", listOf(manifest)) }
        } finally {
            hoverThread.join(20_000)
        }
        fx.awaitIdle()

        errors.toList().shouldBeEmpty()

        // A writer thread that a corrupted structure stopped would publish no diagnostic for this edit.
        fx.change(uri, "t {\n  version \"x\"\n}\n", version = 2)
        fx.awaitIdle()
        fx.client.latestDiagnostics(uri).shouldNotBeEmpty()
    }
})
