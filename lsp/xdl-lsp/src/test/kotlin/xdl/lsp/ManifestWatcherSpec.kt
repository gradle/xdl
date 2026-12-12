package xdl.lsp

import io.kotest.assertions.fail
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.shouldBe
import org.eclipse.lsp4j.WorkspaceFolder
import xdl.lsp.manifest.KIND_BUILD_SCRIPTS
import xdl.lsp.manifest.ManifestLayout
import xdl.lsp.manifest.ManifestWriter
import xdl.lsp.manifest.Member
import xdl.lsp.manifest.ROLE_CONFIG
import xdl.lsp.manifest.ROLE_SOURCE
import xdl.lsp.manifest.SELECTOR_CONFIG_SCRIPTS
import xdl.lsp.manifest.Selector
import xdl.lsp.manifest.Universe
import xdl.lsp.manifest.UniverseFiles
import xdl.lsp.support.CoordinatorFixture
import xdl.lsp.support.uriOf
import java.io.File
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * The server's watch of the manifest directory of each workspace folder, which reloads the universes after a sync
 * with no event from the client (see [ManifestWatcher]).
 *
 * A test that the watch calls waits on a queue, with a timeout of several seconds, and never sleeps before an
 * assertion. A test that the watch does not call waits for a bounded time, and the same test checks a call of the
 * watch before or after, so that a watch that was not running fails it.
 */
class ManifestWatcherSpec : FunSpec({

    /** Short, so that a test ends soon, and long enough that the debounce takes effect. */
    val fast = ManifestWatcher.Intervals(pollMillis = 25, debounceMillis = 50)

    /** Long, since a busy CI machine can delay a watch of the file system for seconds. */
    val awaitMillis = 15_000L

    /** The wait of a test that the watch does not call. */
    val graceMillis = 1_500L

    val logger = LogPublisher { null }

    fun lspDirOf(root: File): File = ManifestLayout.lspDir(root)

    /** Writes the manifest of generation [version] under [root], as a sync does, and creates its directory. */
    fun writeManifest(root: File, version: Int = 1) {
        val dir = lspDirOf(root).apply { mkdirs() }
        File(dir, ManifestLayout.fileNameFor(version)).writeText("deadbeefdeadbeef\n")
    }

    fun LinkedBlockingQueue<Unit>.awaitFire(what: String) {
        if (poll(awaitMillis, TimeUnit.MILLISECONDS) == null) fail("no watch hit within ${awaitMillis}ms: $what")
    }

    fun LinkedBlockingQueue<Unit>.expectNoFire(what: String) {
        if (poll(graceMillis, TimeUnit.MILLISECONDS) != null) fail("unexpected watch hit: $what")
    }

    test("a manifest written into an EXISTING watch directory fires the callback") {
        val ws = tempdir().realpathed()
        lspDirOf(ws).mkdirs()
        val fires = LinkedBlockingQueue<Unit>()
        val watcher = ManifestWatcher(logger, fast) { fires.put(Unit) }
        try {
            watcher.watch(listOf(ws.toPath()))
            writeManifest(ws, 1)
            fires.awaitFire("manifest written into an existing .gradle/xdl/lsp")
        } finally {
            watcher.close()
        }
    }

    test("a watch directory that does not exist yet is picked up when the first sync creates it") {
        val ws = tempdir().realpathed()
        // The test starts before the first sync, when `.gradle/xdl/lsp` does not exist (see `ManifestWatcher`).
        lspDirOf(ws).exists() shouldBe false
        val fires = LinkedBlockingQueue<Unit>()
        val watcher = ManifestWatcher(logger, fast) { fires.put(Unit) }
        try {
            watcher.watch(listOf(ws.toPath()))
            writeManifest(ws, 1)
            fires.awaitFire("first sync created .gradle/xdl/lsp and wrote a manifest")
        } finally {
            watcher.close()
        }
    }

    test("a non-manifest file in the watch directory does not fire (positive control after)") {
        val ws = tempdir().realpathed()
        val dir = lspDirOf(ws).apply { mkdirs() }
        val fires = LinkedBlockingQueue<Unit>()
        val watcher = ManifestWatcher(logger, fast) { fires.put(Unit) }
        try {
            watcher.watch(listOf(ws.toPath()))
            File(dir, "foo.txt").writeText("not a manifest")
            File(dir, "universes.json").writeText("{}")
            fires.expectNoFire("foo.txt / universes.json are not manifests")
            // The watch was running, and a manifest makes it call.
            writeManifest(ws, 1)
            fires.awaitFire("positive control after the ignored writes")
        } finally {
            watcher.close()
        }
    }

    test("close() stops the watch (positive control before)") {
        val ws = tempdir().realpathed()
        lspDirOf(ws).mkdirs()
        val fires = LinkedBlockingQueue<Unit>()
        val watcher = ManifestWatcher(logger, fast) { fires.put(Unit) }
        try {
            watcher.watch(listOf(ws.toPath()))
            writeManifest(ws, 1)
            fires.awaitFire("positive control before close()")
            watcher.close()
            writeManifest(ws, 2)
            fires.expectNoFire("a manifest written after close()")
        } finally {
            watcher.close()
        }
    }

    test("re-configuring the roots drops the old directory and picks up the new one") {
        val a = tempdir().realpathed()
        val b = tempdir().realpathed()
        lspDirOf(a).mkdirs()
        lspDirOf(b).mkdirs()
        val fires = LinkedBlockingQueue<Unit>()
        val watcher = ManifestWatcher(logger, fast) { fires.put(Unit) }
        try {
            watcher.watch(listOf(a.toPath()))
            writeManifest(a, 1)
            fires.awaitFire("A is watched")

            watcher.watch(listOf(b.toPath()))
            // The call for B shows that `ManifestWatcher.watch` replaced the watched set, so the check that A makes no
            // call runs after the change.
            writeManifest(b, 1)
            fires.awaitFire("B is watched after re-configuration")

            writeManifest(a, 2)
            fires.expectNoFire("A was dropped from the watched set")
        } finally {
            watcher.close()
        }
    }

    test("the coordinator reloads a manifest written after init, with no didChangeWatchedFiles") {
        val ws = tempdir().realpathed()
        val schema = File(ws, "schemas/s.xdls").apply {
            parentFile.mkdirs()
            writeText("package p\nroot T {\n  name: String\n}\n")
        }
        val fx = CoordinatorFixture(manifestWatchIntervals = fast)
        try {
            // The server starts before any sync. The load finds no manifest, and the build script is in the fallback
            // context, as for a user who runs a sync next.
            fx.coordinator.initializeWorkspaces(listOf(WorkspaceFolder(uriOf(ws), "ws")))
            fx.awaitIdle()
            val configUri = uriOf(File(ws, "settings.gradle.xdl"))
            fx.contexts.home(configUri).isFallback shouldBe true

            // The sync writes its universe and its manifest, and nothing notifies the server, neither
            // `didChangeWatchedFiles` nor `xdl.refreshSchemas`.
            val addresses = UniverseFiles(ws).write(
                listOf(
                    Universe(
                        kind = KIND_BUILD_SCRIPTS, buildPath = ":", buildRootDir = ws, projectPath = null,
                        selectors = listOf(
                            Selector(SELECTOR_CONFIG_SCRIPTS, ws, listOf("**/*.gradle.xdl"), ROLE_CONFIG),
                        ),
                        members = listOf(
                            Member(
                                documentName = "s.xdls", path = schema, role = ROLE_SOURCE, readOnly = false,
                                owner = null, owningBuildPath = null, owningProjectPath = null,
                            ),
                        ),
                    ),
                ),
            )
            ManifestWriter(ws).write(addresses)

            val deadline = System.currentTimeMillis() + awaitMillis
            while (System.currentTimeMillis() < deadline) {
                if (fx.contexts.home(configUri).id == addresses.single()) break
                Thread.sleep(20)
            }
            fx.contexts.home(configUri).id shouldBe addresses.single()
        } finally {
            fx.coordinator.shutdown()
        }
    }
})
