package xdl.lsp.support

import io.kotest.core.TestConfiguration
import io.kotest.engine.spec.tempdir
import org.eclipse.lsp4j.ApplyWorkspaceEditParams
import org.eclipse.lsp4j.ApplyWorkspaceEditResponse
import org.eclipse.lsp4j.Diagnostic
import org.eclipse.lsp4j.FileChangeType
import org.eclipse.lsp4j.FileEvent
import org.eclipse.lsp4j.MessageActionItem
import org.eclipse.lsp4j.MessageParams
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.PublishDiagnosticsParams
import org.eclipse.lsp4j.ShowDocumentParams
import org.eclipse.lsp4j.ShowDocumentResult
import org.eclipse.lsp4j.ShowMessageRequestParams
import org.eclipse.lsp4j.TextDocumentItem
import org.eclipse.lsp4j.TextEdit
import org.eclipse.lsp4j.WorkspaceEdit
import org.eclipse.lsp4j.WorkspaceFolder
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.eclipse.lsp4j.services.LanguageClient
import xdl.lsp.ContextManifest
import xdl.lsp.ContextSet
import xdl.lsp.Coordinator
import xdl.lsp.DefaultsHost
import xdl.lsp.DiagnosticsPublisher
import xdl.lsp.DocumentPool
import xdl.lsp.DocumentStore
import xdl.lsp.ExplainCommands
import xdl.lsp.executeCommand
import xdl.lsp.FileSelector
import xdl.lsp.GeneratedRoot
import xdl.lsp.ManifestWatcher
import xdl.lsp.MemberRef
import xdl.lsp.PluginDefault
import xdl.lsp.Positions
import xdl.lsp.WindowClient
import xdl.lsp.internal.Uris
import xdl.lsp.manifest.KIND_PLUGIN_SOURCES
import xdl.lsp.offsetOfLspPosition
import xdl.lsp.realpathed
import xdl.text.SourceMap

/**
 * The client of a [CoordinatorFixture], which records what the coordinator sends to the client for a spec to
 * assert. A spec that drives the server over an LSP connection uses `ServerFixture` and `InProcessClient` instead.
 */
internal class RecordingClient(
    /** The result of each [applyEdit]. With null, [applyEdit] throws, so that a spec can drive a request that fails. */
    private val applyEditResult: Boolean? = true,
    /** The button that answers each `window/showMessageRequest`, or null for a dismissed dialog. */
    private val messageRequestChoice: String? = null,
    /**
     * The callback that [publishDiagnostics] runs on the publishing thread, when a client receives the diagnostics.
     * With it, a spec sends a request at that moment instead of racing the publish.
     */
    private val onPublish: ((String, List<Diagnostic>) -> Unit)? = null,
) : LanguageClient {
    val published = ConcurrentHashMap<String, CopyOnWriteArrayList<List<Diagnostic>>>()
    val inlayRefreshes = AtomicInteger(0)
    val semanticTokensRefreshes = AtomicInteger(0)
    val shownDocuments = CopyOnWriteArrayList<String>()
    val appliedEdits = CopyOnWriteArrayList<WorkspaceEdit>()
    val shownMessages = CopyOnWriteArrayList<MessageParams>()
    val messageRequests = CopyOnWriteArrayList<ShowMessageRequestParams>()

    override fun publishDiagnostics(params: PublishDiagnosticsParams) {
        val diagnostics = params.diagnostics.toList()
        published.getOrPut(params.uri) { CopyOnWriteArrayList() }.add(diagnostics)
        onPublish?.invoke(params.uri, diagnostics)
    }

    override fun refreshInlayHints(): CompletableFuture<Void> {
        inlayRefreshes.incrementAndGet()
        return CompletableFuture.completedFuture(null)
    }

    override fun refreshSemanticTokens(): CompletableFuture<Void> {
        semanticTokensRefreshes.incrementAndGet()
        return CompletableFuture.completedFuture(null)
    }

    override fun showDocument(params: ShowDocumentParams): CompletableFuture<ShowDocumentResult> {
        shownDocuments += params.uri
        return CompletableFuture.completedFuture(ShowDocumentResult(true))
    }

    override fun applyEdit(params: ApplyWorkspaceEditParams): CompletableFuture<ApplyWorkspaceEditResponse> {
        appliedEdits += params.edit
        if (applyEditResult == null) throw IllegalStateException("simulated request failure")
        return CompletableFuture.completedFuture(ApplyWorkspaceEditResponse(applyEditResult))
    }

    override fun telemetryEvent(o: Any?) {}
    override fun logMessage(m: MessageParams?) {}
    override fun showMessage(m: MessageParams?) {
        m?.let { shownMessages += it }
    }
    override fun showMessageRequest(p: ShowMessageRequestParams?): CompletableFuture<MessageActionItem> {
        p?.let { messageRequests += it }
        return CompletableFuture.completedFuture(messageRequestChoice?.let { MessageActionItem(it) })
    }

    fun lastMessageRequest(): ShowMessageRequestParams? = messageRequests.lastOrNull()

    fun latestDiagnostics(uri: String): List<Diagnostic> = published[uri]?.lastOrNull() ?: emptyList()

    fun warnings(): List<String> = shownMessages.filter { it.type == org.eclipse.lsp4j.MessageType.Warning }.map { it.message }
}

/**
 * A [Coordinator] with its document pool, context set and document store, for a spec that drives the coordinator
 * directly, with no LSP connection. A spec opens or changes documents, waits with [awaitIdle], then calls
 * [coordinator]. Closing the fixture shuts the coordinator down. A spec that sets a workspace folder
 * ([useWorkspaceFolder]) closes the fixture with `autoClose`, which stops the thread of the manifest watch.
 *
 * The parameters other than [client] and [extensions] are the seams of [Coordinator] of the same names. With null
 * or the default, the coordinator keeps its own pool, scheduler and clock, and production's timings. A spec passes
 * [evalExecutor] to hold evaluations in flight, and a [ManualScheduler] to fire delayed work itself. [extensions] is
 * empty by default, as in the regular package of the server.
 */
internal class CoordinatorFixture(
    val client: RecordingClient = RecordingClient(),
    evalExecutor: Executor? = null,
    manifestWatchIntervals: ManifestWatcher.Intervals = ManifestWatcher.Intervals.PRODUCTION,
    closedSchemaEvictionDelayMillis: Long = Coordinator.CLOSED_SCHEMA_EVICTION_DELAY_MS,
    timerScheduler: ManualScheduler? = null,
    evictionScheduler: ManualScheduler? = null,
    clockMillis: () -> Long = { Coordinator.monotonicMillis() },
    extensions: List<xdl.lsp.extension.ServerExtension> = emptyList(),
) : AutoCloseable {
    val pool = DocumentPool()
    val contexts = ContextSet(pool)
    val store = DocumentStore()
    val coordinator = Coordinator(
        store, pool, contexts, DiagnosticsPublisher { client },
        window = WindowClient { client }, evalExecutor = evalExecutor,
        manifestWatchIntervals = manifestWatchIntervals,
        closedSchemaEvictionDelayMillis = closedSchemaEvictionDelayMillis,
        timerScheduler = timerScheduler, evictionScheduler = evictionScheduler, clockMillis = clockMillis,
        extensions = xdl.lsp.ServerExtensions(extensions),
    )

    override fun close() = coordinator.shutdown()

    fun open(uri: String, text: String, version: Int = 1, languageId: String = "xdl") {
        coordinator.onDidOpen(TextDocumentItem(uri, languageId, version, text))
    }

    fun openSchema(uri: String, text: String) = open(uri, text, languageId = "xdls")

    fun change(uri: String, text: String, version: Int) {
        coordinator.onDidChange(uri, version, text)
    }

    fun awaitIdle() = check(coordinator.awaitIdle()) { "coordinator did not go idle" }

    /**
     * Waits until the writer has run what is queued, as a request does. Unlike [awaitIdle], it leaves debounced and
     * delayed work pending.
     */
    fun awaitQueuedWork() = check(coordinator.awaitWriter()) { "the writer did not run what was queued" }

    /**
     * Evicts the closed schemas that wait out their delay before they leave the pool, as if the delay had passed. Then
     * waits until the coordinator is idle.
     */
    fun evictClosedSchemasNow() = check(coordinator.evictClosedSchemasNow()) { "coordinator did not go idle" }

    /** Makes [folder] the only workspace folder, which the coordinator scans. Then waits until it is idle. */
    fun useWorkspaceFolder(folder: File) {
        coordinator.initializeWorkspaces(listOf(WorkspaceFolder(uriOf(folder), folder.name)))
        awaitIdle()
    }

    /** Reports [file] as created on disk, as a client that watches schema files does after a save. */
    fun reportCreated(file: File) {
        coordinator.onDidChangeWatchedFiles(listOf(FileEvent(uriOf(file), FileChangeType.Created)))
    }

    fun explainValue(uri: String, position: Position): String =
        coordinator.executeCommand(ExplainCommands.EXPLAIN_VALUE, ExplainCommands.explainValueArgs(uri, position))
            .get() as String

    fun showEffectiveDefinition(uri: String): String =
        coordinator.executeCommand(
            ExplainCommands.SHOW_EFFECTIVE_DEFINITION,
            ExplainCommands.showEffectiveDefinitionArgs(uri),
        ).get() as String
}

internal fun uriOf(file: File): String = Uris.toUri(file.toPath())

/**
 * The file `schemas/s.xdls` under [ws], with [schema] written in it. Writes the declarations of [bootstrap], when
 * given, to a `bootstrap.xdls` beside it, which [buildManifest] adds as a member.
 *
 * The stand-in for the bootstrap schema is in package `xdl.gradle.bootstrap`, as the bootstrap of a synced universe
 * is. The coordinator reads a binary plugin's defaults under the qualified block name `xdl.gradle.bootstrap.plugin`
 * (`PLUGIN_REHOST_HEAD` in `Coordinator.kt`), and so reads no stand-in of another package. A bare `plugin { … }`
 * resolves to the stand-in too, while no other root declares the block name `plugin`.
 */
internal fun writeSchemaFiles(ws: File, schema: String, bootstrap: String? = null): File {
    val schemaFile = File(ws, "schemas/s.xdls").apply { parentFile.mkdirs(); writeText(schema) }
    if (bootstrap != null) bootstrapFileBeside(schemaFile).writeText("package xdl.gradle.bootstrap\n\n$bootstrap")
    return schemaFile
}

private fun bootstrapFileBeside(schemaFile: File): File = File(schemaFile.parentFile, "bootstrap.xdls")

/**
 * A build-scripts [ContextManifest] whose members are [schemaFile] and the bootstrap stand-in that [writeSchemaFiles]
 * wrote beside it, if any, with [pluginDefaults] at the plugin layer. Its defaults host is the settings file of
 * [rootDir] by default.
 */
internal fun buildManifest(
    rootDir: File,
    schemaFile: File,
    pluginDefaults: List<PluginDefault> = emptyList(),
    defaultsHosts: List<DefaultsHost> = listOf(DefaultsHost(rootDir.toPath(), "settings.gradle.xdl")),
): ContextManifest = ContextManifest(
    id = "build:root", displayName = "build:root", kind = "buildScripts",
    selectors = listOf(FileSelector.ConfigScripts(rootDir.toPath())),
    members = (listOf(schemaFile) + listOfNotNull(bootstrapFileBeside(schemaFile).takeIf { it.isFile }))
        .map { MemberRef(uriOf(it), readOnly = false) },
    defaultsHosts = defaultsHosts,
    pluginDefaults = pluginDefaults,
)

/**
 * A plugin-sources [ContextManifest] whose selector claims the files of [dir] that [globs] match, by default its
 * schemas and its plugin descriptors. It declares [members], and marks [generatedRoots] as the output of codegen.
 */
internal fun pluginSourcesManifest(
    dir: File,
    id: String = "ss",
    globs: List<String> = listOf("*.xdls", "*.xdl"),
    members: List<File> = emptyList(),
    generatedRoots: List<File> = emptyList(),
): ContextManifest = ContextManifest(
    id = id, displayName = id, kind = KIND_PLUGIN_SOURCES,
    selectors = listOf(FileSelector.SchemaSources(dir.toPath(), globs)),
    members = members.map { MemberRef(uriOf(it), readOnly = false) },
    generatedRoots = generatedRoots.map { GeneratedRoot(it.toPath()) },
)

/**
 * An idle [CoordinatorFixture] and its new temporary workspace, where [schema] and the [bootstrap] stand-in are
 * written ([writeSchemaFiles]) and committed as one build-scripts context ([buildManifest]). With [withDefaultsHost]
 * false, the context declares no defaults host.
 *
 * Deliberate: it is an extension on [TestConfiguration], and not a top-level function, since [tempdir] is one. Kotest
 * deletes the workspace after the spec.
 */
internal fun TestConfiguration.fixtureWithSchema(
    schema: String,
    pluginDefaults: List<PluginDefault> = emptyList(),
    withDefaultsHost: Boolean = true,
    client: RecordingClient = RecordingClient(),
    bootstrap: String? = null,
    extensions: List<xdl.lsp.extension.ServerExtension> = emptyList(),
): Pair<CoordinatorFixture, File> {
    val ws = tempdir().realpathed()
    val fx = CoordinatorFixture(client, extensions = extensions)
    val schemaFile = writeSchemaFiles(ws, schema, bootstrap)
    val defaultsHosts = if (withDefaultsHost) listOf(DefaultsHost(ws.toPath(), "settings.gradle.xdl")) else emptyList()
    fx.coordinator.commitManifests("gradle", listOf(buildManifest(ws, schemaFile, pluginDefaults, defaultsHosts)))
    fx.awaitIdle()
    return fx to ws
}

/** The LSP [Position] of the UTF-16 [offset] in [text]. */
internal fun offsetToPosition(text: String, offset: Int): Position =
    Positions.toLspPosition(SourceMap.build(text).resolve(offset))

/**
 * The text of [text] after [edits], all computed against [text], applied as a client applies one `WorkspaceEdit` to
 * one document. Two edits at one offset apply in the order of [edits].
 */
internal fun applyTextEdits(text: String, edits: List<TextEdit>): String {
    val sourceMap = SourceMap.build(text)
    return edits
        .map { Triple(sourceMap.offsetOfLspPosition(it.range.start), sourceMap.offsetOfLspPosition(it.range.end), it.newText) }
        .withIndex()
        // The later of two edits at one offset is spliced in first, which puts the earlier edit's text first.
        .sortedWith(compareByDescending<IndexedValue<Triple<Int, Int, String>>> { it.value.first }.thenByDescending { it.index })
        .fold(text) { acc, (_, edit) -> acc.substring(0, edit.first) + edit.third + acc.substring(edit.second) }
}
