package xdl.lsp

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import org.eclipse.lsp4j.WorkspaceFolder
import xdl.lsp.manifest.KIND_BUILD_SCRIPTS
import xdl.lsp.manifest.ManifestWriter
import xdl.lsp.manifest.ROLE_CONFIG
import xdl.lsp.manifest.SELECTOR_CONFIG_SCRIPTS
import xdl.lsp.manifest.Selector
import xdl.lsp.manifest.Universe
import xdl.lsp.manifest.UniverseFiles
import xdl.lsp.support.CoordinatorFixture
import xdl.lsp.support.uriOf
import java.io.File

/**
 * The removal of a workspace folder. Its schemas leave the pool, those of a sibling whose name extends its name stay,
 * and its manifest stops routing. See `removeFolder` in `Coordinator.kt` for why a folder is compared by its path.
 */
class CoordinatorRemoveFolderSpec : FunSpec({

    /** `foo` and `foobar` siblings, each with one schema, folder-scanned into the pool. */
    fun setup(): Triple<CoordinatorFixture, File, File> {
        val ws = tempdir().realpathed()
        val fooDir = File(ws, "foo").apply { mkdirs() }
        val foobarDir = File(ws, "foobar").apply { mkdirs() }
        File(fooDir, "s.xdls").writeText("root Foo { foo {} }\n")
        File(foobarDir, "s.xdls").writeText("root Foobar { foobar {} }\n")

        val fx = CoordinatorFixture()
        fx.coordinator.initializeWorkspaces(
            listOf(WorkspaceFolder(uriOf(fooDir), "foo"), WorkspaceFolder(uriOf(foobarDir), "foobar")),
        )
        fx.awaitIdle()
        check(fx.pool.contains(uriOf(File(fooDir, "s.xdls")))) { "precondition: foo's schema must be pooled" }
        check(fx.pool.contains(uriOf(File(foobarDir, "s.xdls")))) { "precondition: foobar's schema must be pooled" }
        return Triple(fx, fooDir, foobarDir)
    }

    test("removing foo (trailing-slash spelling, as captured while the dir still existed) spares sibling foobar") {
        val (fx, fooDir, foobarDir) = setup()
        // The spelling of the folder's URI that a client takes while the folder exists.
        val fooUri = fooDir.toPath().toUri().toString()
        fooUri.endsWith("/") shouldBe true

        fooDir.deleteRecursively()
        fx.coordinator.onDidChangeWorkspaceFolders(added = emptyList(), removed = listOf(WorkspaceFolder(fooUri, "foo")))
        fx.awaitIdle()

        fx.pool.contains(uriOf(File(foobarDir, "s.xdls"))) shouldBe true
        fx.pool.contains(uriOf(File(fooDir, "s.xdls"))) shouldBe false
    }

    test("removing foo (slashless spelling) spares sibling foobar") {
        val (fx, fooDir, foobarDir) = setup()
        // A client may spell the removed folder with no trailing `/`. Its URI is then a string prefix of the URI of
        // `foobar`.
        val fooUri = uriOf(fooDir).removeSuffix("/")

        fooDir.deleteRecursively()
        fx.coordinator.onDidChangeWorkspaceFolders(added = emptyList(), removed = listOf(WorkspaceFolder(fooUri, "foo")))
        fx.awaitIdle()

        fx.pool.contains(uriOf(File(foobarDir, "s.xdls"))) shouldBe true
        fx.pool.contains(uriOf(File(fooDir, "s.xdls"))) shouldBe false
    }

    test("a removed folder's manifest stops routing its build scripts") {
        val ws = tempdir().realpathed()
        val addresses = UniverseFiles(ws).write(
            listOf(
                Universe(
                    KIND_BUILD_SCRIPTS, ":", ws, null,
                    listOf(Selector(SELECTOR_CONFIG_SCRIPTS, ws, listOf("**/*.gradle.xdl"), ROLE_CONFIG)),
                    emptyList(),
                ),
            ),
        )
        ManifestWriter(ws).write(addresses)
        val other = tempdir().realpathed()
        val script = uriOf(File(ws, "settings.gradle.xdl"))
        val fx = autoClose(CoordinatorFixture())
        fx.coordinator.initializeWorkspaces(listOf(WorkspaceFolder(uriOf(ws), "ws"), WorkspaceFolder(uriOf(other), "other")))
        fx.awaitIdle()
        withClue("precondition: the manifest routes the script") { fx.contexts.home(script).id shouldBe addresses.single() }

        fx.coordinator.onDidChangeWorkspaceFolders(added = emptyList(), removed = listOf(WorkspaceFolder(uriOf(ws), "ws")))
        fx.awaitIdle()

        fx.contexts.home(script).isFallback shouldBe true
        fx.contexts.all().filterNot { it.isFallback }.flatMap { it.manifest?.selectors.orEmpty() }.shouldBeEmpty()
    }
})
