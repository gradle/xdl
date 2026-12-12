package xdl.lsp

import io.kotest.assertions.nondeterministic.eventually
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.eclipse.lsp4j.FileChangeType
import org.eclipse.lsp4j.FileEvent
import org.eclipse.lsp4j.WorkspaceFolder
import xdl.lsp.manifest.KIND_PLUGIN_SOURCES
import xdl.lsp.manifest.ManifestWriter
import xdl.lsp.manifest.ROLE_SOURCE
import xdl.lsp.manifest.SELECTOR_PLUGIN_SOURCES
import xdl.lsp.manifest.Selector
import xdl.lsp.manifest.Universe
import xdl.lsp.manifest.UniverseFiles
import xdl.lsp.support.CoordinatorFixture
import xdl.lsp.support.ManualExecutor
import xdl.lsp.support.ManualScheduler
import xdl.lsp.support.availableOrOnCi
import xdl.lsp.support.buildManifest
import xdl.lsp.support.pluginSourcesManifest
import xdl.lsp.support.uriOf
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Duration.Companion.seconds

/**
 * What the pool entry of a schema becomes when its buffer is closed (`settleClosedSchema` in [Coordinator]), and when
 * a reason to keep a closed schema may have gone, at a sync that drops a claim or at the first folder of a session
 * (`resettleClosedSchemas`). A schema that leaves the pool takes its declarations and its diagnostics with it.
 */
class SchemaClosePoolSpec : FunSpec({

    // Valid, so an open config resolves against it; the unresolved doc reference gives the schema
    // a diagnostic of its own to withdraw.
    val schema = "/// See [Nope].\nroot Loose {\n  loose {\n    x: Int?\n  }\n}\n"
    val edited = "/// See [Nope].\nroot Loose {\n  loose {\n    y: Int?\n  }\n}\n"
    val otherSchema = "root Other {\n  other {\n    x: Int?\n  }\n}\n"

    fun outsideSchema(): File = File(tempdir().realpathed(), "loose.xdls").apply { writeText(schema) }

    test("a schema from outside the workspace leaves the pool when it is closed") {
        val fx = autoClose(CoordinatorFixture())
        fx.useWorkspaceFolder(tempdir().realpathed())
        val looseUri = uriOf(outsideSchema())
        fx.openSchema(looseUri, schema)
        fx.awaitIdle()
        withClue("precondition: open, it is pooled and reports its warning") {
            fx.pool.entry(looseUri).shouldNotBeNull()
            fx.client.latestDiagnostics(looseUri).shouldNotBeEmpty()
        }

        fx.coordinator.onDidClose(looseUri)
        fx.evictClosedSchemasNow()

        fx.pool.entry(looseUri).shouldBeNull()
        fx.client.latestDiagnostics(looseUri).shouldBeEmpty()
    }

    test("a schema from outside the workspace that an open config uses leaves the pool once the config is closed") {
        val fx = autoClose(CoordinatorFixture())
        val ws = tempdir().realpathed()
        fx.useWorkspaceFolder(ws)
        val looseUri = uriOf(outsideSchema())
        val configUri = uriOf(File(ws, "app.xdl").apply { writeText("loose {\n}\n") })
        fx.openSchema(looseUri, schema)
        fx.open(configUri, "loose {\n}\n")
        fx.awaitIdle()
        withClue("precondition: the config resolves against it") { fx.client.latestDiagnostics(configUri).shouldBeEmpty() }

        fx.coordinator.onDidClose(looseUri)
        fx.evictClosedSchemasNow()

        withClue("closed, while the config is open") {
            fx.pool.entry(looseUri).shouldNotBeNull()
            fx.client.latestDiagnostics(looseUri).shouldNotBeEmpty()
            fx.client.latestDiagnostics(configUri).shouldBeEmpty()
        }

        fx.coordinator.onDidClose(configUri)
        fx.evictClosedSchemasNow()

        fx.pool.entry(looseUri).shouldBeNull()
        fx.client.latestDiagnostics(looseUri).shouldBeEmpty()
    }

    test("a schema from outside the workspace whose root an open config with no tree names stays in the pool") {
        // Two top-level bodies, with which the configuration evaluates to no tree from its open on.
        val fx = autoClose(CoordinatorFixture())
        val ws = tempdir().realpathed()
        fx.useWorkspaceFolder(ws)
        val looseUri = uriOf(outsideSchema())
        val configUri = uriOf(File(ws, "app.xdl").apply { writeText("loose {\n}\nloose {\n}\n") })
        fx.openSchema(looseUri, schema)
        fx.open(configUri, "loose {\n}\nloose {\n}\n")
        fx.awaitIdle()

        fx.coordinator.onDidClose(looseUri)
        fx.evictClosedSchemasNow()

        fx.pool.entry(looseUri).shouldNotBeNull()
        withClue("once the config is fixed, its root resolves") {
            fx.change(configUri, "loose {\n}\n", version = 2)
            fx.awaitIdle()
            fx.client.latestDiagnostics(configUri).shouldBeEmpty()
        }
    }

    test("a schema from outside the workspace that a schema an open config uses refers to stays in the pool") {
        // The root of the configuration refers to a record that the configuration does not use. The registry of
        // the root's schema holds the record all the same.
        val fx = autoClose(CoordinatorFixture())
        val ws = tempdir().realpathed()
        fx.useWorkspaceFolder(ws)
        val outside = tempdir().realpathed()
        val rootFile = File(outside, "app.xdls").apply { writeText("root App {\n  app {\n    dep: Dep?\n  }\n}\n") }
        val recordFile = File(outside, "dep.xdls").apply { writeText("record Dep {\n  x: Int?\n}\n") }
        val configUri = uriOf(File(ws, "app.xdl").apply { writeText("app {\n}\n") })
        fx.openSchema(uriOf(rootFile), rootFile.readText())
        fx.openSchema(uriOf(recordFile), recordFile.readText())
        fx.open(configUri, "app {\n}\n")
        fx.awaitIdle()
        withClue("precondition: the config resolves") { fx.client.latestDiagnostics(configUri).shouldBeEmpty() }

        fx.coordinator.onDidClose(uriOf(recordFile))
        fx.coordinator.onDidClose(uriOf(rootFile))
        fx.evictClosedSchemasNow()

        fx.pool.entry(uriOf(rootFile)).shouldNotBeNull()
        fx.pool.entry(uriOf(recordFile)).shouldNotBeNull()
        fx.client.latestDiagnostics(configUri).shouldBeEmpty()
    }

    test("a schema from outside the workspace that an open schema refers to stays in the pool") {
        val fx = autoClose(CoordinatorFixture())
        fx.useWorkspaceFolder(tempdir().realpathed())
        val outside = tempdir().realpathed()
        val rootFile = File(outside, "app.xdls").apply { writeText("root App {\n  app {\n    dep: Dep?\n  }\n}\n") }
        val recordFile = File(outside, "dep.xdls").apply { writeText("record Dep {\n  x: Int?\n}\n") }
        fx.openSchema(uriOf(rootFile), rootFile.readText())
        fx.openSchema(uriOf(recordFile), recordFile.readText())
        fx.awaitIdle()

        fx.coordinator.onDidClose(uriOf(recordFile))
        fx.evictClosedSchemasNow()

        fx.pool.entry(uriOf(recordFile)).shouldNotBeNull()
        fx.client.latestDiagnostics(uriOf(rootFile)).shouldBeEmpty()
    }

    test("a schema from outside the workspace that a defaults rule of an open config uses stays in the pool") {
        // The rule is headed by a record that only it reaches.
        val fx = autoClose(CoordinatorFixture())
        val ws = tempdir().realpathed()
        fx.useWorkspaceFolder(ws)
        val outside = tempdir().realpathed()
        val hostFile = File(outside, "host.xdls").apply { writeText("root Host {\n  host {\n    defaults: [default]?\n  }\n}\n") }
        val recordFile = File(outside, "dep.xdls").apply { writeText("record Dep {\n  x: Int?\n}\n") }
        val config = "host {\n  defaults [\n    Dep {\n      x 1\n    }\n  ]\n}\n"
        val configUri = uriOf(File(ws, "app.xdl").apply { writeText(config) })
        fx.openSchema(uriOf(hostFile), hostFile.readText())
        fx.openSchema(uriOf(recordFile), recordFile.readText())
        fx.open(configUri, config)
        fx.awaitIdle()
        withClue("precondition: the config resolves") { fx.client.latestDiagnostics(configUri).shouldBeEmpty() }

        fx.coordinator.onDidClose(uriOf(recordFile))
        fx.evictClosedSchemasNow()

        fx.pool.entry(uriOf(recordFile)).shouldNotBeNull()
        fx.client.latestDiagnostics(configUri).shouldBeEmpty()
    }

    test("a schema from outside the workspace stays in the pool while an open config that may use it is evaluated") {
        // The configuration is opened after the close, and its evaluation has not run when the eviction is due,
        // so it has no tree yet that shows what it uses.
        val evals = ManualExecutor()
        val fx = autoClose(CoordinatorFixture(evalExecutor = evals))
        val ws = tempdir().realpathed()
        fx.useWorkspaceFolder(ws)
        val looseUri = uriOf(outsideSchema())
        val configUri = uriOf(File(ws, "app.xdl").apply { writeText("loose {\n}\n") })
        fx.openSchema(looseUri, schema)
        fx.awaitIdle()
        fx.coordinator.onDidClose(looseUri)
        fx.open(configUri, "loose {\n}\n")
        fx.awaitQueuedWork()

        fx.evictClosedSchemasNow()
        evals.runAll()
        fx.awaitIdle()
        evals.runAll()

        fx.pool.entry(looseUri).shouldNotBeNull()
        fx.client.latestDiagnostics(configUri).shouldBeEmpty()
    }

    context("a schema from outside the workspace that an open config uses is read again from disk when judged") {
        // No event reports a file outside the workspace, so each judgment of its eviction, after each delay, reads
        // it from disk.
        fun inUse(): Triple<CoordinatorFixture, File, String> {
            val fx = autoClose(CoordinatorFixture())
            val ws = tempdir().realpathed()
            fx.useWorkspaceFolder(ws)
            val loose = outsideSchema()
            val configUri = uriOf(File(ws, "app.xdl").apply { writeText("loose {\n}\n") })
            fx.openSchema(uriOf(loose), schema)
            fx.open(configUri, "loose {\n}\n")
            fx.awaitIdle()
            fx.coordinator.onDidClose(uriOf(loose))
            fx.awaitIdle()
            return Triple(fx, loose, configUri)
        }

        test("edited") {
            val (fx, loose, configUri) = inUse()
            loose.writeText(edited)

            fx.evictClosedSchemasNow()

            fx.pool.entry(uriOf(loose)).shouldNotBeNull().source shouldBe edited
            fx.client.latestDiagnostics(configUri).shouldBeEmpty()
        }

        test("deleted") {
            val (fx, loose, configUri) = inUse()
            loose.delete() shouldBe true

            fx.evictClosedSchemasNow()

            fx.pool.entry(uriOf(loose)).shouldBeNull()
            fx.client.latestDiagnostics(configUri).shouldNotBeEmpty()
        }
    }

    test("a schema closed in a session with no workspace folder goes back to its disk text") {
        // With no folder there is no workspace to judge the schema against, so it is kept.
        val fx = autoClose(CoordinatorFixture())
        val file = outsideSchema()
        val configUri = uriOf(File(file.parentFile, "app.xdl"))
        fx.openSchema(uriOf(file), edited)
        fx.open(configUri, "loose {\n}\n")
        fx.awaitIdle()
        withClue("precondition: the config resolves against the open schema") {
            fx.client.latestDiagnostics(configUri).shouldBeEmpty()
        }

        fx.coordinator.onDidClose(uriOf(file))
        fx.evictClosedSchemasNow()

        fx.pool.entry(uriOf(file)).shouldNotBeNull().source shouldBe schema
        fx.client.latestDiagnostics(configUri).shouldBeEmpty()
    }

    test("a schema the folder scan found goes back to its disk text when it is closed") {
        val ws = tempdir().realpathed()
        val file = File(ws, "s.xdls").apply { writeText(schema) }
        val fx = autoClose(CoordinatorFixture())
        fx.useWorkspaceFolder(ws)
        fx.openSchema(uriOf(file), edited)
        fx.awaitIdle()

        fx.coordinator.onDidClose(uriOf(file))
        fx.evictClosedSchemasNow()

        fx.pool.entry(uriOf(file)).shouldNotBeNull().source shouldBe schema
    }

    test("a schema created in a workspace folder while open goes back to its disk text once the client reports it") {
        val fx = autoClose(CoordinatorFixture())
        val ws = tempdir().realpathed()
        fx.useWorkspaceFolder(ws)
        val file = File(ws, "s.xdls")
        fx.openSchema(uriOf(file), edited)
        fx.awaitIdle()
        file.writeText(schema)
        fx.reportCreated(file)
        fx.awaitIdle()
        // The report made the schema discovered, so its close makes no discoverability query.
        val asked = java.util.concurrent.CopyOnWriteArrayList<String>()
        fx.coordinator.discoverabilityQueryHook = { asked += it }

        fx.coordinator.onDidClose(uriOf(file))
        fx.evictClosedSchemasNow()

        fx.pool.entry(uriOf(file)).shouldNotBeNull().source shouldBe schema
        asked.shouldBeEmpty()
    }

    test("a schema a manifest claims outside the workspace folders goes back to its disk text") {
        val fx = autoClose(CoordinatorFixture())
        fx.useWorkspaceFolder(tempdir().realpathed())
        val file = outsideSchema()
        fx.coordinator.commitManifests(
            "gradle",
            listOf(pluginSourcesManifest(file.parentFile, id = "schemas:lib", globs = listOf("*.xdls"), members = listOf(file))),
        )
        fx.openSchema(uriOf(file), edited)
        fx.awaitIdle()

        fx.coordinator.onDidClose(uriOf(file))
        fx.evictClosedSchemasNow()

        fx.pool.entry(uriOf(file)).shouldNotBeNull().source shouldBe schema
    }

    context("a closed schema an included build outside the workspace folders claims by its path alone is read again at the next load") {
        // No watcher reports a change there, since a warm socket server has no client and an editor may watch
        // only its folders.
        test("deleted") {
            // The build-scripts universe lists the included build's schemas as members, as they are on
            // disk at each load; the included build's own universe claims them by their directory.
            val fx = autoClose(CoordinatorFixture())
            val ws = tempdir().realpathed()
            fx.useWorkspaceFolder(ws)
            val lib = tempdir().realpathed()
            val old = File(lib, "old.xdls").apply { writeText(schema) }
            fx.coordinator.commitManifests(
                "gradle",
                listOf(
                    buildManifest(ws, old, defaultsHosts = emptyList()),
                    pluginSourcesManifest(lib, id = "schemas:lib", globs = listOf("*.xdls")),
                ),
            )
            fx.awaitIdle()
            withClue("precondition: pooled") { fx.pool.entry(uriOf(old)).shouldNotBeNull() }
            // The root moves to another schema of the included build.
            old.delete()
            val moved = File(lib, "new.xdls").apply { writeText(schema) }

            fx.coordinator.commitManifests(
                "gradle",
                listOf(
                    buildManifest(ws, moved, defaultsHosts = emptyList()),
                    pluginSourcesManifest(lib, id = "schemas:lib", globs = listOf("*.xdls")),
                ),
            )
            fx.awaitIdle()

            fx.pool.entry(uriOf(old)).shouldBeNull()
            withClue("no duplicate of the root it declared") {
                fx.client.latestDiagnostics(uriOf(moved)).map { Diagnostics.messageText(it) }.filter { "Loose" in it }.shouldBeEmpty()
            }
        }

        test("edited, at a load that changes no universe") {
            val fx = autoClose(CoordinatorFixture())
            fx.useWorkspaceFolder(tempdir().realpathed())
            val file = outsideSchema()
            val manifests = listOf(pluginSourcesManifest(file.parentFile, id = "schemas:lib", globs = listOf("*.xdls")))
            fx.coordinator.commitManifests("gradle", manifests)
            // Pooled by its open, and kept by the claim after its close.
            fx.openSchema(uriOf(file), schema)
            fx.awaitIdle()
            fx.coordinator.onDidClose(uriOf(file))
            fx.awaitIdle()
            file.writeText(edited)

            fx.coordinator.commitManifests("gradle", manifests)
            fx.awaitIdle()

            fx.pool.entry(uriOf(file)).shouldNotBeNull().source shouldBe edited
        }
    }

    test("a schema found under a root inferred from an opened config goes back to its disk text") {
        // A folder is set, so the inferred root is scanned without becoming a folder.
        val fx = autoClose(CoordinatorFixture())
        fx.useWorkspaceFolder(tempdir().realpathed())
        val other = tempdir().realpathed()
        val file = File(other, "lib.xdls").apply { writeText(schema) }
        val configUri = uriOf(File(other, "app.xdl").apply { writeText("loose {\n}\n") })
        fx.open(configUri, "loose {\n}\n")
        fx.awaitIdle()
        withClue("precondition: the inferred scan pooled the schema") { fx.pool.entry(uriOf(file)).shouldNotBeNull() }
        fx.openSchema(uriOf(file), edited)
        fx.awaitIdle()

        fx.coordinator.onDidClose(uriOf(file))
        fx.evictClosedSchemasNow()

        fx.pool.entry(uriOf(file)).shouldNotBeNull().source shouldBe schema
        fx.client.latestDiagnostics(configUri).shouldBeEmpty()
    }

    test("a schema reached through a workspace symlink goes back to its disk text when it is closed")
        .config(enabled = availableOrOnCi(gitInit(tempdir()))) {
        // Git's scan follows a symlink to a file, and the walk without git does not.
        val ws = tempdir().realpathed()
        check(gitInit(ws))
        val target = outsideSchema()
        val link = File(ws, "loose.xdls")
        Files.createSymbolicLink(link.toPath(), target.toPath())
        val fx = autoClose(CoordinatorFixture())
        fx.useWorkspaceFolder(ws)
        fx.openSchema(uriOf(link), edited)
        fx.awaitIdle()

        fx.coordinator.onDidClose(uriOf(link))
        fx.evictClosedSchemasNow()

        fx.pool.entry(uriOf(link)).shouldNotBeNull().source shouldBe schema
    }

    test("the scan of a workspace folder that is itself a symlink pools its schemas under the folder's spelling") {
        // Without git, where the scan walks the folder.
        val real = File(tempdir().realpathed(), "real").apply { mkdirs() }
        File(real, "s.xdls").writeText(schema)
        val ws = File(real.parentFile, "ws")
        Files.createSymbolicLink(ws.toPath(), real.toPath())
        val fx = autoClose(CoordinatorFixture())
        fx.useWorkspaceFolder(ws)
        val configUri = uriOf(File(ws, "app.xdl").apply { writeText("loose {\n}\n") })
        fx.open(configUri, "loose {\n}\n")
        fx.awaitIdle()

        fx.pool.entry(uriOf(File(ws, "s.xdls"))).shouldNotBeNull().displayUri shouldBe uriOf(File(ws, "s.xdls"))
        fx.client.latestDiagnostics(configUri).shouldBeEmpty()
    }

    test("deleting a symlink to a schema the scan found keeps that schema") {
        // The pool and the discovered schemas key a file by its canonical identity, which for a link
        // is its target's.
        val ws = tempdir().realpathed()
        val real = File(ws, "real.xdls").apply { writeText(schema) }
        val link = File(ws, "link.xdls")
        Files.createSymbolicLink(link.toPath(), real.toPath())
        val fx = autoClose(CoordinatorFixture())
        fx.useWorkspaceFolder(ws)
        val configUri = uriOf(File(ws, "app.xdl").apply { writeText("loose {\n}\n") })
        fx.open(configUri, "loose {\n}\n")
        fx.reportCreated(link)
        fx.awaitIdle()
        withClue("precondition: the config resolves against the schema") { fx.client.latestDiagnostics(configUri).shouldBeEmpty() }

        Files.delete(link.toPath())
        fx.coordinator.onDidChangeWatchedFiles(listOf(FileEvent(uriOf(link), FileChangeType.Deleted)))
        fx.awaitIdle()

        // The report of the link named the entry, and the path of the target names it now.
        fx.pool.entry(uriOf(real)).shouldNotBeNull().displayUri shouldBe uriOf(real)
        fx.client.latestDiagnostics(configUri).shouldBeEmpty()
        // The schema is still discovered, so its close makes no discoverability query.
        val asked = java.util.concurrent.CopyOnWriteArrayList<String>()
        fx.coordinator.discoverabilityQueryHook = { asked += it }
        fx.openSchema(uriOf(real), edited)
        fx.awaitIdle()
        fx.coordinator.onDidClose(uriOf(real))
        fx.evictClosedSchemasNow()
        asked.shouldBeEmpty()
    }

    test("deleting a symlink to a schema a manifest claims keeps that schema, named by its own path") {
        val ws = tempdir().realpathed()
        val target = outsideSchema()
        val link = File(ws, "link.xdls")
        Files.createSymbolicLink(link.toPath(), target.toPath())
        val fx = autoClose(CoordinatorFixture())
        fx.useWorkspaceFolder(ws)
        fx.coordinator.commitManifests(
            "gradle",
            listOf(pluginSourcesManifest(target.parentFile, id = "schemas:lib", globs = listOf("*.xdls"), members = listOf(target))),
        )
        fx.reportCreated(link)
        fx.awaitIdle()
        withClue("precondition: the manifest's member is pooled") { fx.pool.entry(uriOf(target)).shouldNotBeNull() }

        Files.delete(link.toPath())
        fx.coordinator.onDidChangeWatchedFiles(listOf(FileEvent(uriOf(link), FileChangeType.Deleted)))
        fx.awaitIdle()

        fx.pool.entry(uriOf(target)).shouldNotBeNull().displayUri shouldBe uriOf(target)
    }

    test("in a git work tree, deleting the one symlink to a schema outside the workspace drops that schema")
        .config(enabled = availableOrOnCi(gitInit(tempdir()))) {
        val ws = tempdir().realpathed()
        check(gitInit(ws))
        val target = outsideSchema()
        val link = File(ws, "loose.xdls")
        Files.createSymbolicLink(link.toPath(), target.toPath())
        val fx = autoClose(CoordinatorFixture())
        fx.useWorkspaceFolder(ws)
        withClue("precondition: the scan pooled the schema through the link") { fx.pool.entry(uriOf(target)).shouldNotBeNull() }

        Files.delete(link.toPath())
        fx.coordinator.onDidChangeWatchedFiles(listOf(FileEvent(uriOf(link), FileChangeType.Deleted)))
        fx.awaitIdle()

        fx.pool.entry(uriOf(target)).shouldBeNull()
    }

    test("a schema under a folder the scan skips leaves the pool when it is closed") {
        val ws = tempdir().realpathed()
        val file = File(ws, "build/loose.xdls").apply { parentFile.mkdirs(); writeText(schema) }
        val fx = autoClose(CoordinatorFixture())
        fx.useWorkspaceFolder(ws)
        fx.openSchema(uriOf(file), schema)
        fx.awaitIdle()

        fx.coordinator.onDidClose(uriOf(file))
        fx.evictClosedSchemasNow()

        fx.pool.entry(uriOf(file)).shouldBeNull()
    }

    test("in a git work tree, a schema found through a symlink to a file outside the folder leaves the pool with the folder")
        .config(enabled = availableOrOnCi(gitInit(tempdir()))) {
        // Git lists the link by its path, so the schema belongs to the folder, though its file is outside it.
        val ws = tempdir().realpathed()
        check(gitInit(ws))
        val target = outsideSchema()
        Files.createSymbolicLink(File(ws, "link.xdls").toPath(), target.toPath())
        val fx = autoClose(CoordinatorFixture())
        fx.useWorkspaceFolder(ws)
        withClue("precondition: the scan pooled the schema through the link") { fx.pool.entry(uriOf(target)).shouldNotBeNull() }
        fx.coordinator.initializeWorkspaces(listOf(WorkspaceFolder(uriOf(ws), ws.name), WorkspaceFolder(uriOf(tempdir().realpathed()), "other")))
        fx.awaitIdle()

        fx.coordinator.onDidChangeWorkspaceFolders(added = emptyList(), removed = listOf(WorkspaceFolder(uriOf(ws), ws.name)))
        fx.awaitIdle()

        fx.pool.entry(uriOf(target)).shouldBeNull()
    }

    test("a schema whose folder was removed while it was open leaves the pool when it is closed") {
        val ws = tempdir().realpathed()
        val file = File(ws, "s.xdls").apply { writeText(schema) }
        val fx = autoClose(CoordinatorFixture())
        fx.useWorkspaceFolder(ws)
        fx.openSchema(uriOf(file), schema)
        fx.awaitIdle()
        // Another folder stays, or the session would have none.
        val other = tempdir().realpathed()
        fx.coordinator.onDidChangeWorkspaceFolders(
            added = listOf(WorkspaceFolder(uriOf(other), other.name)),
            removed = listOf(WorkspaceFolder(uriOf(ws), ws.name)),
        )
        fx.awaitIdle()

        fx.coordinator.onDidClose(uriOf(file))
        fx.evictClosedSchemasNow()

        fx.pool.entry(uriOf(file)).shouldBeNull()
    }

    test("a schema the manifest of a folder removed while it was open claims leaves the pool when it is closed") {
        val ws = tempdir().realpathed()
        val file = File(ws, "plugin/s.xdls").apply { parentFile.mkdirs(); writeText(schema) }
        val sources = Selector(SELECTOR_PLUGIN_SOURCES, file.parentFile, listOf("*.xdls"), ROLE_SOURCE)
        ManifestWriter(ws).write(
            UniverseFiles(ws).write(listOf(Universe(KIND_PLUGIN_SOURCES, ":", ws, ":plugin", listOf(sources), emptyList()))),
        )
        val other = tempdir().realpathed()
        val fx = autoClose(CoordinatorFixture())
        fx.coordinator.initializeWorkspaces(listOf(WorkspaceFolder(uriOf(ws), ws.name), WorkspaceFolder(uriOf(other), other.name)))
        fx.openSchema(uriOf(file), schema)
        fx.awaitIdle()
        withClue("precondition: the manifest claims it") { fx.contexts.containing(uriOf(file)).shouldNotBeEmpty() }
        fx.coordinator.onDidChangeWorkspaceFolders(added = emptyList(), removed = listOf(WorkspaceFolder(uriOf(ws), ws.name)))
        fx.awaitIdle()

        fx.coordinator.onDidClose(uriOf(file))
        fx.evictClosedSchemasNow()

        fx.pool.entry(uriOf(file)).shouldBeNull()
    }

    context("a schema still open under another URI keeps that buffer's text when one is closed") {
        // `link` and `real` name one directory, so the two URIs name one file.
        fun twins(): Pair<File, File> {
            val ws = tempdir().realpathed()
            val real = File(ws, "real").apply { mkdirs() }
            val link = File(ws, "link")
            Files.createSymbolicLink(link.toPath(), real.toPath())
            File(real, "s.xdls").writeText(schema)
            return File(link, "s.xdls") to File(real, "s.xdls")
        }

        test("in the workspace") {
            val (viaLink, viaReal) = twins()
            val fx = autoClose(CoordinatorFixture())
            fx.useWorkspaceFolder(viaReal.parentFile.parentFile)
            // Opened last, the closed buffer is the buffer whose text the pool holds.
            fx.openSchema(uriOf(viaReal), edited)
            fx.openSchema(uriOf(viaLink), schema)
            fx.awaitIdle()

            fx.coordinator.onDidClose(uriOf(viaLink))
            fx.evictClosedSchemasNow()

            fx.pool.entry(uriOf(viaReal)).shouldNotBeNull().source shouldBe edited
        }

        test("outside the workspace") {
            val (viaLink, viaReal) = twins()
            val fx = autoClose(CoordinatorFixture())
            fx.useWorkspaceFolder(tempdir().realpathed())
            // Opened last, the closed buffer is the buffer whose text the pool holds.
            fx.openSchema(uriOf(viaReal), edited)
            fx.openSchema(uriOf(viaLink), schema)
            fx.awaitIdle()

            fx.coordinator.onDidClose(uriOf(viaLink))
            fx.evictClosedSchemasNow()

            fx.pool.entry(uriOf(viaReal)).shouldNotBeNull().source shouldBe edited
        }
    }

    test("a schema from outside the workspace reopened soon after it was closed costs no rebuild") {
        // The warm server's pattern: each validation opens the schema and closes it again.
        val fx = autoClose(CoordinatorFixture())
        fx.useWorkspaceFolder(tempdir().realpathed())
        val looseUri = uriOf(outsideSchema())
        fx.openSchema(looseUri, schema)
        fx.awaitIdle()
        val rebuilds = fx.coordinator.rebuildBatchCount

        fx.coordinator.onDidClose(looseUri)
        fx.awaitQueuedWork()
        withClue("closed, it waits out its delay in the pool") { fx.pool.entry(looseUri).shouldNotBeNull() }
        fx.openSchema(looseUri, schema)
        fx.awaitQueuedWork()

        fx.coordinator.rebuildBatchCount shouldBe rebuilds
        fx.evictClosedSchemasNow()
        withClue("reopened, it is not evicted") { fx.pool.entry(looseUri).shouldNotBeNull() }
    }

    test("a schema with no file on disk leaves the pool as soon as it is closed") {
        val fx = autoClose(CoordinatorFixture())
        fx.useWorkspaceFolder(tempdir().realpathed())
        val untitled = "untitled:Untitled-1"
        fx.openSchema(untitled, schema)
        fx.awaitIdle()

        fx.coordinator.onDidClose(untitled)
        fx.awaitQueuedWork()

        fx.pool.entry(untitled).shouldBeNull()
    }

    test("a schema closed with an unsaved edit goes back to its disk text while it waits to leave the pool") {
        val fx = autoClose(CoordinatorFixture())
        fx.useWorkspaceFolder(tempdir().realpathed())
        val file = outsideSchema()
        fx.openSchema(uriOf(file), edited)
        fx.awaitIdle()

        fx.coordinator.onDidClose(uriOf(file))
        fx.awaitQueuedWork()

        fx.pool.entry(uriOf(file)).shouldNotBeNull().source shouldBe schema
    }

    test("a schema a manifest claims after it was closed stays in the pool with its disk text") {
        val fx = autoClose(CoordinatorFixture())
        fx.useWorkspaceFolder(tempdir().realpathed())
        val file = outsideSchema()
        fx.openSchema(uriOf(file), edited)
        fx.awaitIdle()
        fx.coordinator.onDidClose(uriOf(file))
        fx.awaitQueuedWork()

        // A selector claims the schema's directory and declares no member, so nothing reads the file again.
        fx.coordinator.commitManifests(
            "gradle",
            listOf(pluginSourcesManifest(file.parentFile, id = "schemas:lib", globs = listOf("*.xdls"))),
        )
        fx.evictClosedSchemasNow()

        fx.pool.entry(uriOf(file)).shouldNotBeNull().source shouldBe schema
    }

    test("each closed schema waits its own delay, whatever is closed after it") {
        // Time is a counter here, and the timer fires when the test says so.
        val timers = ManualScheduler()
        val now = AtomicLong(0)
        val fx = autoClose(
            CoordinatorFixture(closedSchemaEvictionDelayMillis = 1_000, evictionScheduler = timers, clockMillis = now::get),
        )
        fx.useWorkspaceFolder(tempdir().realpathed())
        val first = uriOf(outsideSchema())
        val second = uriOf(File(tempdir().realpathed(), "other.xdls").apply { writeText(otherSchema) })
        fx.openSchema(first, schema)
        fx.openSchema(second, otherSchema)
        fx.awaitIdle()

        fx.coordinator.onDidClose(first)
        fx.awaitQueuedWork()
        now.set(900)
        fx.coordinator.onDidClose(second)
        fx.awaitQueuedWork()
        withClue("the second close leaves the timer the first one armed") { timers.scheduledDelays() shouldBe listOf(1_000L) }

        now.set(1_000)
        timers.runDue()
        fx.awaitQueuedWork()
        withClue("the first schema leaves when it is due, and the second waits out its own delay") {
            fx.pool.entry(first).shouldBeNull()
            fx.pool.entry(second).shouldNotBeNull()
            timers.scheduledDelays() shouldBe listOf(1_000L, 900L)
        }

        now.set(1_900)
        timers.runDue()
        fx.awaitQueuedWork()
        fx.pool.entry(second).shouldBeNull()
    }

    test("a schema saved in a workspace folder after its scan goes back to its disk text when closed") {
        // The client reports nothing, as a client that watches no file.
        val ws = tempdir().realpathed()
        val fx = autoClose(CoordinatorFixture())
        fx.useWorkspaceFolder(ws)
        val file = File(ws, "s.xdls").apply { writeText(schema) }
        fx.openSchema(uriOf(file), edited)
        fx.awaitIdle()

        fx.coordinator.onDidClose(uriOf(file))
        fx.evictClosedSchemasNow()

        fx.pool.entry(uriOf(file)).shouldNotBeNull().source shouldBe schema
    }

    test("in a git work tree, a schema saved after the scan is kept when closed as git would list it")
        .config(enabled = availableOrOnCi(gitInit(tempdir()))) {
        val ws = tempdir().realpathed()
        check(gitInit(ws))
        File(ws, ".gitignore").writeText("ignored/\n")
        val fx = autoClose(CoordinatorFixture())
        fx.useWorkspaceFolder(ws)

        for ((file, kept) in listOf(File(ws, "s.xdls") to true, File(ws, "ignored/s.xdls") to false)) {
            file.parentFile.mkdirs()
            file.writeText(schema)
            fx.openSchema(uriOf(file), edited)
            fx.awaitIdle()

            fx.coordinator.onDidClose(uriOf(file))
            fx.evictClosedSchemasNow()

            withClue(file.name) {
                if (kept) fx.pool.entry(uriOf(file)).shouldNotBeNull().source shouldBe schema
                else fx.pool.entry(uriOf(file)).shouldBeNull()
            }
        }
    }

    test("a schema open while its folder is scanned goes back to its disk text when closed") {
        val ws = tempdir().realpathed()
        val file = File(ws, "s.xdls").apply { writeText(schema) }
        val fx = autoClose(CoordinatorFixture())
        fx.useWorkspaceFolder(tempdir().realpathed())
        fx.openSchema(uriOf(file), edited)
        fx.awaitIdle()
        fx.coordinator.onDidChangeWorkspaceFolders(added = listOf(WorkspaceFolder(uriOf(ws), ws.name)), removed = emptyList())
        fx.awaitIdle()
        // The scan discovered the schema, so its close makes no discoverability query.
        val asked = java.util.concurrent.CopyOnWriteArrayList<String>()
        fx.coordinator.discoverabilityQueryHook = { asked += it }

        fx.coordinator.onDidClose(uriOf(file))
        fx.evictClosedSchemasNow()

        fx.pool.entry(uriOf(file)).shouldNotBeNull().source shouldBe schema
        asked.shouldBeEmpty()
    }

    test("a schema a remaining folder holds stays in the pool when a folder nested in it is removed") {
        val ws = tempdir().realpathed()
        val sub = File(ws, "sub").apply { mkdirs() }
        val file = File(sub, "s.xdls").apply { writeText(schema) }
        val fx = autoClose(CoordinatorFixture())
        fx.coordinator.initializeWorkspaces(listOf(WorkspaceFolder(uriOf(ws), ws.name), WorkspaceFolder(uriOf(sub), sub.name)))
        fx.awaitIdle()
        withClue("precondition: the scan pooled it") { fx.pool.entry(uriOf(file)).shouldNotBeNull() }

        fx.coordinator.onDidChangeWorkspaceFolders(added = emptyList(), removed = listOf(WorkspaceFolder(uriOf(sub), sub.name)))
        fx.awaitIdle()

        fx.pool.entry(uriOf(file)).shouldNotBeNull()
    }

    test("a schema kept for a session with no folder leaves the pool once a folder that does not hold it is added") {
        val fx = autoClose(CoordinatorFixture())
        val file = outsideSchema()
        fx.openSchema(uriOf(file), schema)
        fx.awaitIdle()
        fx.coordinator.onDidClose(uriOf(file))
        fx.evictClosedSchemasNow()
        withClue("precondition: with no folder, the closed schema is kept") { fx.pool.entry(uriOf(file)).shouldNotBeNull() }

        val folder = tempdir().realpathed()
        fx.coordinator.onDidChangeWorkspaceFolders(added = listOf(WorkspaceFolder(uriOf(folder), folder.name)), removed = emptyList())
        fx.evictClosedSchemasNow()

        fx.pool.entry(uriOf(file)).shouldBeNull()
    }

    test("a schema kept while the session had no folder leaves the pool once a folder that does not hold it comes back") {
        // The folder's manifest load commits what it committed before, so it changes no claim.
        val ws = tempdir().realpathed()
        val fx = autoClose(CoordinatorFixture())
        fx.useWorkspaceFolder(ws)
        fx.coordinator.onDidChangeWorkspaceFolders(added = emptyList(), removed = listOf(WorkspaceFolder(uriOf(ws), ws.name)))
        val file = outsideSchema()
        fx.openSchema(uriOf(file), schema)
        fx.awaitIdle()
        fx.coordinator.onDidClose(uriOf(file))
        fx.evictClosedSchemasNow()
        withClue("precondition: with no folder, the closed schema is kept") { fx.pool.entry(uriOf(file)).shouldNotBeNull() }

        fx.coordinator.onDidChangeWorkspaceFolders(added = listOf(WorkspaceFolder(uriOf(ws), ws.name)), removed = emptyList())
        fx.evictClosedSchemasNow()

        fx.pool.entry(uriOf(file)).shouldBeNull()
    }

    test("a schema kept for a session with no folder stays once a folder that holds it is added") {
        val fx = autoClose(CoordinatorFixture())
        val file = outsideSchema()
        fx.openSchema(uriOf(file), schema)
        fx.awaitIdle()
        fx.coordinator.onDidClose(uriOf(file))
        fx.evictClosedSchemasNow()

        val folder = file.parentFile
        fx.coordinator.onDidChangeWorkspaceFolders(added = listOf(WorkspaceFolder(uriOf(folder), folder.name)), removed = emptyList())
        fx.evictClosedSchemasNow()

        fx.pool.entry(uriOf(file)).shouldNotBeNull()
    }

    test("a schema kept for a manifest's claim leaves the pool once a sync drops the claim") {
        val fx = autoClose(CoordinatorFixture())
        fx.useWorkspaceFolder(tempdir().realpathed())
        val file = outsideSchema()
        fx.coordinator.commitManifests(
            "gradle",
            listOf(pluginSourcesManifest(file.parentFile, id = "schemas:lib", globs = listOf("*.xdls"))),
        )
        fx.openSchema(uriOf(file), schema)
        fx.awaitIdle()
        fx.coordinator.onDidClose(uriOf(file))
        fx.evictClosedSchemasNow()
        withClue("precondition: claimed, the closed schema is kept") { fx.pool.entry(uriOf(file)).shouldNotBeNull() }

        fx.coordinator.commitManifests("gradle", emptyList())
        fx.evictClosedSchemasNow()

        fx.pool.entry(uriOf(file)).shouldBeNull()
    }

    test("a schema kept for a manifest's claim stays once a sync drops the claim, saved in a workspace folder after its scan") {
        // The scan's rules find it when its eviction is due.
        val ws = tempdir().realpathed()
        val fx = autoClose(CoordinatorFixture())
        fx.useWorkspaceFolder(ws)
        val file = File(ws, "s.xdls").apply { writeText(schema) }
        fx.coordinator.commitManifests(
            "gradle",
            listOf(pluginSourcesManifest(ws, id = "schemas:lib", globs = listOf("*.xdls"))),
        )
        fx.openSchema(uriOf(file), schema)
        fx.awaitIdle()
        fx.coordinator.onDidClose(uriOf(file))
        fx.evictClosedSchemasNow()
        withClue("precondition: claimed, the closed schema is kept") { fx.pool.entry(uriOf(file)).shouldNotBeNull() }

        fx.coordinator.commitManifests("gradle", emptyList())
        fx.evictClosedSchemasNow()

        fx.pool.entry(uriOf(file)).shouldNotBeNull()
    }

    test("a schema a manifest declared stays once a sync drops the claim, found by the scan of a folder added since") {
        val fx = autoClose(CoordinatorFixture())
        fx.useWorkspaceFolder(tempdir().realpathed())
        val later = tempdir().realpathed()
        val file = File(later, "s.xdls").apply { writeText(schema) }
        // The selector claims another directory, so the schema is only a declared member.
        val elsewhere = tempdir().realpathed()
        fx.coordinator.commitManifests(
            "gradle",
            listOf(pluginSourcesManifest(elsewhere, id = "schemas:lib", globs = listOf("*.xdls"), members = listOf(file))),
        )
        fx.awaitIdle()
        withClue("precondition: the sync pooled it") { fx.pool.entry(uriOf(file)).shouldNotBeNull() }
        fx.coordinator.onDidChangeWorkspaceFolders(added = listOf(WorkspaceFolder(uriOf(later), later.name)), removed = emptyList())
        fx.awaitIdle()

        fx.coordinator.commitManifests("gradle", emptyList())
        fx.evictClosedSchemasNow()

        fx.pool.entry(uriOf(file)).shouldNotBeNull()
    }

    context("a re-scan of a folder, as a warm server's next connection runs, keeps a schema it no longer finds") {
        fun rescan(fx: CoordinatorFixture, vararg folders: File) {
            fx.coordinator.initializeWorkspaces(folders.map { WorkspaceFolder(uriOf(it), it.name) })
            fx.evictClosedSchemasNow()
        }

        test("open, with its file deleted") {
            val ws = tempdir().realpathed()
            val file = File(ws, "s.xdls").apply { writeText(schema) }
            val fx = autoClose(CoordinatorFixture())
            fx.useWorkspaceFolder(ws)
            fx.openSchema(uriOf(file), edited)
            file.delete() shouldBe true

            rescan(fx, ws)

            fx.pool.entry(uriOf(file)).shouldNotBeNull().source shouldBe edited
        }

        test("in a git work tree, claimed by a manifest and ignored since").config(enabled = availableOrOnCi(gitInit(tempdir()))) {
            val ws = tempdir().realpathed()
            check(gitInit(ws))
            val file = File(ws, "plugin/s.xdls").apply { parentFile.mkdirs(); writeText(schema) }
            val fx = autoClose(CoordinatorFixture())
            fx.useWorkspaceFolder(ws)
            fx.coordinator.commitManifests("gradle", listOf(pluginSourcesManifest(file.parentFile, globs = listOf("*.xdls"))))
            fx.awaitIdle()
            File(ws, ".gitignore").writeText("plugin/\n")

            rescan(fx, ws)

            fx.pool.entry(uriOf(file)).shouldNotBeNull()
        }

        test("found by the scan of a folder nested in it") {
            val ws = tempdir().realpathed()
            val nested = File(ws, "build").apply { mkdirs() }
            val file = File(nested, "s.xdls").apply { writeText(schema) }
            val fx = autoClose(CoordinatorFixture())
            rescan(fx, nested, ws)
            withClue("precondition: the nested folder's scan pooled it, where the other skips") {
                fx.pool.entry(uriOf(file)).shouldNotBeNull()
            }

            rescan(fx, nested, ws)

            fx.pool.entry(uriOf(file)).shouldNotBeNull()
        }
    }

    test("a schema waiting to leave the pool stays once the session has no folder") {
        val ws = tempdir().realpathed()
        val fx = autoClose(CoordinatorFixture())
        fx.useWorkspaceFolder(ws)
        val file = outsideSchema()
        fx.openSchema(uriOf(file), schema)
        fx.awaitIdle()
        fx.coordinator.onDidClose(uriOf(file))
        fx.awaitQueuedWork()

        fx.coordinator.onDidChangeWorkspaceFolders(added = emptyList(), removed = listOf(WorkspaceFolder(uriOf(ws), ws.name)))
        fx.evictClosedSchemasNow()

        fx.pool.entry(uriOf(file)).shouldNotBeNull()
    }

    test("a config opened once evictions have emptied the pool infers a workspace while no scan has found a schema") {
        // The schemas the evictions took were opened from where no scan looks, and the config may be next to them.
        val fx = autoClose(CoordinatorFixture())
        fx.useWorkspaceFolder(tempdir().realpathed())
        val loose = outsideSchema()
        fx.openSchema(uriOf(loose), schema)
        fx.awaitIdle()
        fx.coordinator.onDidClose(uriOf(loose))
        fx.evictClosedSchemasNow()
        withClue("precondition: the pool is empty") { fx.pool.knownUris().shouldBeEmpty() }

        val other = tempdir().realpathed()
        val sibling = File(other, "lib.xdls").apply { writeText(otherSchema) }
        val configUri = uriOf(File(other, "app.xdl").apply { writeText("other {\n}\n") })
        fx.open(configUri, "other {\n}\n")
        fx.awaitIdle()

        fx.pool.entry(uriOf(sibling)).shouldNotBeNull()
        fx.client.latestDiagnostics(configUri).shouldBeEmpty()
    }

    context("a schema the client reports where the scan does not look is not pooled") {
        test("under a directory the scan skips") {
            val ws = tempdir().realpathed()
            val fx = autoClose(CoordinatorFixture())
            fx.useWorkspaceFolder(ws)
            val file = File(ws, "build/s.xdls").apply { parentFile.mkdirs(); writeText(schema) }

            fx.reportCreated(file)
            fx.awaitQueuedWork()

            fx.pool.entry(uriOf(file)).shouldBeNull()
        }

        test("in a git work tree, where git ignores it").config(enabled = availableOrOnCi(gitInit(tempdir()))) {
            val ws = tempdir().realpathed()
            check(gitInit(ws))
            File(ws, ".gitignore").writeText("ignored/\n")
            val fx = autoClose(CoordinatorFixture())
            fx.useWorkspaceFolder(ws)
            val file = File(ws, "ignored/s.xdls").apply { parentFile.mkdirs(); writeText(schema) }

            fx.reportCreated(file)
            fx.awaitQueuedWork()

            fx.pool.entry(uriOf(file)).shouldBeNull()
        }
    }

    test("a schema the client reports in a directory the scan skips leaves the pool when it is closed") {
        val ws = tempdir().realpathed()
        val fx = autoClose(CoordinatorFixture())
        fx.useWorkspaceFolder(ws)
        val file = File(ws, "build/s.xdls").apply { parentFile.mkdirs(); writeText(schema) }
        fx.reportCreated(file)
        fx.awaitIdle()
        fx.openSchema(uriOf(file), schema)
        fx.awaitIdle()

        fx.coordinator.onDidClose(uriOf(file))
        fx.evictClosedSchemasNow()

        fx.pool.entry(uriOf(file)).shouldBeNull()
    }

    test("in a git work tree, a schema the client reports where git ignores it leaves the pool when it is closed")
        .config(enabled = availableOrOnCi(gitInit(tempdir()))) {
        val ws = tempdir().realpathed()
        check(gitInit(ws))
        File(ws, ".gitignore").writeText("ignored/\n")
        val fx = autoClose(CoordinatorFixture())
        fx.useWorkspaceFolder(ws)
        val file = File(ws, "ignored/s.xdls").apply { parentFile.mkdirs(); writeText(schema) }
        fx.reportCreated(file)
        fx.awaitIdle()
        fx.openSchema(uriOf(file), schema)
        fx.awaitIdle()

        fx.coordinator.onDidClose(uriOf(file))
        fx.evictClosedSchemasNow()

        fx.pool.entry(uriOf(file)).shouldBeNull()
    }

    test("a schema saved after the scan of a root inferred from an opened config goes back to its disk text when closed") {
        // A folder is set, so the inferred root is scanned without becoming a folder.
        val fx = autoClose(CoordinatorFixture())
        fx.useWorkspaceFolder(tempdir().realpathed())
        val other = tempdir().realpathed()
        val configUri = uriOf(File(other, "app.xdl").apply { writeText("loose {\n}\n") })
        fx.open(configUri, "loose {\n}\n")
        fx.awaitIdle()
        val file = File(other, "lib.xdls").apply { writeText(schema) }
        fx.openSchema(uriOf(file), edited)
        fx.awaitIdle()

        fx.coordinator.onDidClose(uriOf(file))
        fx.evictClosedSchemasNow()

        fx.pool.entry(uriOf(file)).shouldNotBeNull().source shouldBe schema
    }

    test("a schema the folder scan found costs no git call when the client reports it changed") {
        val ws = tempdir().realpathed()
        val file = File(ws, "s.xdls").apply { writeText(schema) }
        val fx = autoClose(CoordinatorFixture())
        fx.useWorkspaceFolder(ws)
        val asked = java.util.concurrent.CopyOnWriteArrayList<String>()
        fx.coordinator.discoverabilityQueryHook = { asked += it }

        file.writeText(edited)
        fx.coordinator.onDidChangeWatchedFiles(listOf(FileEvent(uriOf(file), FileChangeType.Changed)))
        fx.awaitIdle()

        withClue("precondition: the change was taken") { fx.pool.entry(uriOf(file)).shouldNotBeNull().source shouldBe edited }
        asked.shouldBeEmpty()
    }

    test("in a git work tree, a schema closed while git fails is judged again once it answers")
        .config(enabled = availableOrOnCi(gitInit(tempdir()))) {
        // While git fails, the path rules would keep permanently a schema that git ignores.
        val ws = tempdir().realpathed()
        check(gitInit(ws))
        File(ws, ".gitignore").writeText("ignored/\n")
        val fx = autoClose(CoordinatorFixture())
        fx.useWorkspaceFolder(ws)
        val file = File(ws, "ignored/s.xdls").apply { parentFile.mkdirs(); writeText(schema) }
        fx.openSchema(uriOf(file), schema)
        fx.awaitIdle()
        val index = File(ws, ".git/index")
        index.writeText("not an index")

        fx.coordinator.onDidClose(uriOf(file))
        fx.awaitQueuedWork()
        index.delete()
        fx.evictClosedSchemasNow()

        fx.pool.entry(uriOf(file)).shouldBeNull()
    }

    test("in a git work tree, a schema the client reports while git fails is pooled")
        .config(enabled = availableOrOnCi(gitInit(tempdir()))) {
        val ws = tempdir().realpathed()
        check(gitInit(ws))
        val fx = autoClose(CoordinatorFixture())
        fx.useWorkspaceFolder(ws)
        File(ws, ".git/index").writeText("not an index")
        val file = File(ws, "s.xdls").apply { writeText(schema) }

        fx.reportCreated(file)
        fx.awaitQueuedWork()

        fx.pool.entry(uriOf(file)).shouldNotBeNull()
    }

    test("in a git work tree, a schema found through a symlink to a file outside the folder leaves the pool once a re-scan no longer finds the link")
        .config(enabled = availableOrOnCi(gitInit(tempdir()))) {
        // A link deleted between two connections of a warm server, which only the next scan reads.
        val ws = tempdir().realpathed()
        check(gitInit(ws))
        val target = outsideSchema()
        val link = File(ws, "link.xdls")
        Files.createSymbolicLink(link.toPath(), target.toPath())
        val fx = autoClose(CoordinatorFixture())
        fx.useWorkspaceFolder(ws)
        withClue("precondition: the scan pooled the schema through the link") { fx.pool.entry(uriOf(target)).shouldNotBeNull() }
        Files.delete(link.toPath())

        fx.useWorkspaceFolder(ws)
        fx.evictClosedSchemasNow()

        fx.pool.entry(uriOf(target)).shouldBeNull()
    }

    test("in a git work tree, a schema the client reports while git fails is judged again once it answers")
        .config(enabled = availableOrOnCi(gitInit(tempdir()))) {
        // While git fails, the path rules would keep permanently a schema that git ignores.
        val ws = tempdir().realpathed()
        check(gitInit(ws))
        File(ws, ".gitignore").writeText("ignored/\n")
        val fx = autoClose(CoordinatorFixture())
        fx.useWorkspaceFolder(ws)
        val index = File(ws, ".git/index").apply { writeText("not an index") }
        val file = File(ws, "ignored/s.xdls").apply { parentFile.mkdirs(); writeText(schema) }
        fx.reportCreated(file)
        fx.awaitQueuedWork()
        withClue("precondition: pooled while git fails") { fx.pool.entry(uriOf(file)).shouldNotBeNull() }

        index.delete()
        fx.evictClosedSchemasNow()

        fx.pool.entry(uriOf(file)).shouldBeNull()
    }

    test("in a git work tree, a folder scanned while git fails keeps what git ignores only until git answers")
        .config(enabled = availableOrOnCi(gitInit(tempdir()))) {
        // The walk that stands in for git keeps the ignored schema, which git does not list when it answers.
        val ws = tempdir().realpathed()
        check(gitInit(ws))
        File(ws, ".gitignore").writeText("ignored/\n")
        val ignored = File(ws, "ignored/s.xdls").apply { parentFile.mkdirs(); writeText(schema) }
        val kept = File(ws, "kept.xdls").apply { writeText(otherSchema) }
        val index = File(ws, ".git/index").apply { writeText("not an index") }
        val fx = autoClose(CoordinatorFixture())
        fx.useWorkspaceFolder(ws)
        withClue("precondition: the walk pooled both") {
            fx.pool.entry(uriOf(ignored)).shouldNotBeNull()
            fx.pool.entry(uriOf(kept)).shouldNotBeNull()
        }

        index.delete()
        fx.evictClosedSchemasNow()

        fx.pool.entry(uriOf(ignored)).shouldBeNull()
        fx.pool.entry(uriOf(kept)).shouldNotBeNull()
    }

    test("a session whose one workspace folder has no local path is left with none when it is removed") {
        val folder = WorkspaceFolder("vscode-vfs://github/o/r", "r")
        val fx = autoClose(CoordinatorFixture())
        fx.coordinator.initializeWorkspaces(listOf(folder))
        fx.awaitIdle()
        val file = outsideSchema()
        fx.openSchema(uriOf(file), schema)
        fx.awaitIdle()
        fx.coordinator.onDidClose(uriOf(file))
        fx.awaitQueuedWork()

        fx.coordinator.onDidChangeWorkspaceFolders(added = emptyList(), removed = listOf(folder))
        fx.evictClosedSchemasNow()

        // The pool keeps the schema, as in any session with no folder.
        fx.pool.entry(uriOf(file)).shouldNotBeNull()
    }

    test("a config opened in a session with no folder infers a workspace once its last schema has left the pool") {
        // A schema with no file on disk leaves the pool as it is closed, in such a session too.
        val fx = autoClose(CoordinatorFixture())
        fx.openSchema("untitled:Untitled-1", schema)
        fx.awaitIdle()
        fx.coordinator.onDidClose("untitled:Untitled-1")
        fx.evictClosedSchemasNow()
        withClue("precondition: the pool is empty") { fx.pool.knownUris().shouldBeEmpty() }

        val other = tempdir().realpathed()
        val sibling = File(other, "lib.xdls").apply { writeText(otherSchema) }
        val configUri = uriOf(File(other, "app.xdl").apply { writeText("other {\n}\n") })
        fx.open(configUri, "other {\n}\n")
        fx.evictClosedSchemasNow()

        fx.pool.entry(uriOf(sibling)).shouldNotBeNull()
        fx.client.latestDiagnostics(configUri).shouldBeEmpty()
    }

    test("in a git work tree, a schema saved after the scan and opened under another case is kept when closed")
        .config(enabled = availableOrOnCi(gitInit(tempdir())) && caseInsensitive(tempdir())) {
        val ws = tempdir().realpathed()
        check(gitInit(ws))
        val fx = autoClose(CoordinatorFixture())
        fx.useWorkspaceFolder(ws)
        File(ws, "Lib.xdls").writeText(schema)
        val respelled = uriOf(File(ws, "lib.xdls"))
        fx.openSchema(respelled, edited)
        fx.awaitIdle()

        fx.coordinator.onDidClose(respelled)
        fx.evictClosedSchemasNow()

        fx.pool.entry(respelled).shouldNotBeNull().source shouldBe schema
    }

    test("a schema from outside the workspace leaves the pool once its delay has passed") {
        val fx = autoClose(CoordinatorFixture(closedSchemaEvictionDelayMillis = 50))
        fx.useWorkspaceFolder(tempdir().realpathed())
        val looseUri = uriOf(outsideSchema())
        fx.openSchema(looseUri, schema)
        fx.awaitIdle()

        fx.coordinator.onDidClose(looseUri)

        eventually(5.seconds) { fx.pool.entry(looseUri).shouldBeNull() }
    }
})

/** Whether `git init` made [dir] a git work tree, which it does not where git is unavailable. */
private fun gitInit(dir: File): Boolean = runCatching {
    ProcessBuilder("git", "init", "--quiet").directory(dir).redirectErrorStream(true).start().waitFor() == 0
}.getOrDefault(false)

/** Whether [dir]'s file system ignores the case of file names, as macOS's does by default. */
private fun caseInsensitive(dir: File): Boolean = File(dir, "case-probe").apply { writeText("") }.let { File(dir, "CASE-PROBE").exists() }
