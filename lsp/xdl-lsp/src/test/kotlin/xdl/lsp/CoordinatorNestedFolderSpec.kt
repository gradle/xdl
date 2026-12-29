package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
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
 * The routing of the scripts of a build whose root is below a workspace folder. See `loadManifestsOnWriter` in
 * `Coordinator.kt` for the directories in which the server loads a manifest.
 */
class CoordinatorNestedFolderSpec : FunSpec({

    test("the manifest of a build below a workspace folder routes only when the build is a folder too") {
        val parent = tempdir().realpathed()
        val build = File(parent, "build").apply { mkdirs() }
        val addresses = UniverseFiles(build).write(
            listOf(
                Universe(
                    KIND_BUILD_SCRIPTS, ":", build, null,
                    listOf(Selector(SELECTOR_CONFIG_SCRIPTS, build, listOf("**/*.gradle.xdl"), ROLE_CONFIG)),
                    emptyList(),
                ),
            ),
        )
        ManifestWriter(build).write(addresses)
        val script = uriOf(File(build, "settings.gradle.xdl"))
        val fx = autoClose(CoordinatorFixture())
        fx.coordinator.initializeWorkspaces(listOf(WorkspaceFolder(uriOf(parent), "parent")))
        fx.awaitIdle()
        fx.contexts.home(script).isFallback shouldBe true

        fx.coordinator.onDidChangeWorkspaceFolders(
            added = listOf(WorkspaceFolder(uriOf(build), "build")),
            removed = emptyList(),
        )
        fx.awaitIdle()

        fx.contexts.home(script).id shouldBe addresses.single()
    }
})
