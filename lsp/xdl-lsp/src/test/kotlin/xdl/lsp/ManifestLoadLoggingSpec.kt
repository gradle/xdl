package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.eclipse.lsp4j.InitializeParams
import org.eclipse.lsp4j.InitializedParams
import org.eclipse.lsp4j.WorkspaceFolder
import xdl.lsp.manifest.KIND_BUILD_SCRIPTS
import xdl.lsp.manifest.KIND_PLUGIN_SOURCES
import xdl.lsp.manifest.ManifestWriter
import xdl.lsp.manifest.PluginDefault
import xdl.lsp.manifest.Universe
import xdl.lsp.manifest.UniverseFiles
import java.io.File
import java.nio.file.Path

/**
 * The summary that the server logs for a manifest load, which names the plugins whose defaults each universe applies,
 * so that a user tells a new set of plugins from an old one. The tests read the [FileLog], and not a recording client,
 * since the log file is written with no client connected.
 */
class ManifestLoadLoggingSpec : FunSpec({

    fun coordinatorLoggingTo(path: Path): Pair<Coordinator, ContextSet> {
        val pool = DocumentPool()
        val contexts = ContextSet(pool)
        return Coordinator(
            DocumentStore(), pool, contexts, DiagnosticsPublisher { null },
            LogPublisher(FileLog.open(path)!!) { null }, WindowClient { null },
        ) to contexts
    }

    fun syncedWorkspace(pluginDefaults: List<PluginDefault>): File {
        val ws = tempdir().realpathed()
        val addresses = UniverseFiles(ws).write(
            listOf(
                Universe(KIND_BUILD_SCRIPTS, ":", ws, null, emptyList(), emptyList(), pluginDefaults),
                Universe(KIND_PLUGIN_SOURCES, ":lib", File(ws, "lib"), ":", emptyList(), emptyList()),
            ),
        )
        ManifestWriter(ws).write(addresses)
        return ws
    }

    fun load(ws: File, logPath: Path) {
        val (coordinator, _) = coordinatorLoggingTo(logPath)
        coordinator.initializeWorkspaces(listOf(WorkspaceFolder(ws.toPath().toUri().toString(), ws.name)))
        coordinator.awaitIdle() shouldBe true
    }

    test("a universe carrying plugin defaults names the roster on its summary line") {
        val ws = syncedWorkspace(
            listOf(
                PluginDefault("com.example.alpha", "defaults [ ]", emptyList()),
                PluginDefault("com.example.beta", "defaults [ ]", listOf("com.example.alpha")),
            ),
        )
        val logPath = File(tempdir(), "xdl-lsp.log").toPath()

        load(ws, logPath)

        val summary = logPath.toFile().readLines().single { it.contains(KIND_BUILD_SCRIPTS) }
        summary shouldContain "pluginDefaults=[com.example.alpha, com.example.beta]"
    }

    test("the server threads its sink all the way through, with no client connected") {
        // With no client connected, the server passes its log file to the coordinator through `LogPublisher`, and the
        // file is the only place where the line shows.
        val ws = tempdir().realpathed()
        val logPath = File(tempdir(), "xdl-lsp.log").toPath()
        val server = XdlLanguageServer(onExit = {}, fileLog = FileLog.open(logPath)!!)
        try {
            server.initialize(
                InitializeParams().apply {
                    workspaceFolders = listOf(WorkspaceFolder(ws.toPath().toUri().toString(), ws.name))
                },
            ).get()
            server.initialized(InitializedParams())
            server.awaitIdle() shouldBe true
        } finally {
            server.shutdownExecutors()
        }

        logPath.toFile().readText() shouldContain "workspace: scanned 1 folder(s)"
    }

    test("a roster-less universe's summary line is unchanged") {
        val ws = syncedWorkspace(emptyList())
        val logPath = File(tempdir(), "xdl-lsp.log").toPath()

        load(ws, logPath)

        val lines = logPath.toFile().readLines()
        lines.single { it.contains(KIND_BUILD_SCRIPTS) } shouldNotContain "pluginDefaults"
        lines.single { it.contains(KIND_PLUGIN_SOURCES) } shouldNotContain "pluginDefaults"
    }
})
