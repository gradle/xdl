package xdl.lsp.support

import org.eclipse.lsp4j.CompletionItem
import org.eclipse.lsp4j.CompletionParams
import org.eclipse.lsp4j.ExecuteCommandParams
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.TextDocumentIdentifier
import org.eclipse.lsp4j.MessageActionItem
import org.eclipse.lsp4j.MessageParams
import org.eclipse.lsp4j.PublishDiagnosticsParams
import org.eclipse.lsp4j.ShowMessageRequestParams
import org.eclipse.lsp4j.TextDocumentItem
import org.eclipse.lsp4j.jsonrpc.Endpoint
import org.eclipse.lsp4j.services.LanguageClient
import xdl.annotations.StableContract
import xdl.lsp.ContextManifest
import xdl.lsp.ContextSet
import xdl.lsp.Coordinator
import xdl.lsp.DefaultsHost
import xdl.lsp.DiagnosticsPublisher
import xdl.lsp.DocumentPool
import xdl.lsp.DocumentStore
import xdl.lsp.FileSelector
import xdl.lsp.MemberRef
import xdl.lsp.ServerExtensions
import xdl.lsp.WindowClient
import xdl.lsp.XdlTextDocumentService
import xdl.lsp.XdlWorkspaceService
import xdl.lsp.extension.ServerExtension
import xdl.lsp.internal.Uris
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The coordinator of the server with [ServerExtension]s, driven in process, for the test of an extension in another
 * module. Its surface uses only public types. A document is opened and changed as a client sends it. A command is
 * executed through the routing of the server, which includes the wait for the writer. The fixture records the
 * notifications that an extension sends.
 *
 * A test makes it with [withSchema], over a workspace that [withSchema] writes.
 */
@StableContract
class ExtensionFixture private constructor(
    extensions: List<ServerExtension>,
    /** Called on the thread that sends each notification, as a client reacts to it. */
    onNotification: ((method: String, params: Any?) -> Unit)?,
) : AutoCloseable {

    /** The notifications sent so far, in order, each with its params as the extension passed them. */
    val notifications = CopyOnWriteArrayList<Pair<String, Any?>>()

    private val client = RecordingEndpointClient { method, params ->
        notifications += method to params
        onNotification?.invoke(method, params)
    }
    private val serverExtensions = ServerExtensions(extensions)
    private val window = WindowClient { client }
    private val pool = DocumentPool()
    private val coordinator = Coordinator(
        DocumentStore(), pool, ContextSet(pool), DiagnosticsPublisher { client },
        window = window, extensions = serverExtensions,
    )
    private val workspaceService = XdlWorkspaceService(coordinator)
    private val textDocumentService = XdlTextDocumentService(coordinator)

    /** The extensions initialized with [options], as the server does at `initialize`. */
    fun initialize(options: Map<String, Any?>) = serverExtensions.initialize(options, window)

    /** The features that the server announces with the extensions, each mapped to its version, as at `initialize`. */
    val features: Map<String, Int> get() = serverExtensions.features

    fun open(uri: String, text: String, version: Int = 1, languageId: String = "xdl") {
        coordinator.onDidOpen(TextDocumentItem(uri, languageId, version, text))
    }

    fun openSchema(uri: String, text: String) = open(uri, text, languageId = "xdls")

    fun change(uri: String, text: String, version: Int) = coordinator.onDidChange(uri, version, text)

    /**
     * Waits until the coordinator becomes idle (`Coordinator.awaitIdle`).
     *
     * @throws IllegalStateException when the coordinator does not become idle within its default timeout.
     */
    fun awaitIdle() = check(coordinator.awaitIdle()) { "coordinator did not go idle" }

    /** `textDocument/completion` at [line]:[character] of [uri], answered as the server answers it. */
    fun complete(uri: String, line: Int, character: Int): List<CompletionItem> =
        textDocumentService.completion(CompletionParams(TextDocumentIdentifier(uri), Position(line, character))).get().left

    /** `workspace/executeCommand`, routed as the server routes it. */
    fun executeCommand(name: String, arguments: List<Any?>): CompletableFuture<Any?> =
        workspaceService.executeCommand(ExecuteCommandParams(name, arguments))

    /**
     * Commits one build-scripts context over [rootDir] with [schemaFile] and the bootstrap stand-in beside
     * it, if any, as its members. Then waits until the coordinator is idle. With [withDefaultsHost], the
     * context declares `settings.gradle.xdl` under [rootDir] its defaults host.
     */
    fun commitBuildManifest(rootDir: File, schemaFile: File, withDefaultsHost: Boolean = true) {
        val members = listOf(schemaFile) + listOfNotNull(bootstrapFileBeside(schemaFile).takeIf { it.isFile })
        val manifest = ContextManifest(
            id = "build:root", displayName = "build:root", kind = "buildScripts",
            selectors = listOf(FileSelector.ConfigScripts(rootDir.toPath())),
            members = members.map { MemberRef(uriOf(it), readOnly = false) },
            defaultsHosts = if (withDefaultsHost) listOf(DefaultsHost(rootDir.toPath(), "settings.gradle.xdl")) else emptyList(),
        )
        coordinator.commitManifests("gradle", listOf(manifest))
        awaitIdle()
    }

    override fun close() = coordinator.shutdown()

    companion object {

        /**
         * A fixture over a workspace in [dir], with the real path of [dir], under which the fixture names its files.
         * Writes [schema] to `schemas/s.xdls` under [dir]. Writes [bootstrap], when given, to a sibling
         * `bootstrap.xdls` in package `xdl.gradle.bootstrap`, where a synced universe has the real bootstrap schema.
         * Then commits a build-scripts context over them, and waits until the coordinator is idle.
         */
        fun withSchema(
            dir: File,
            schema: String,
            extensions: List<ServerExtension>,
            bootstrap: String? = null,
            withDefaultsHost: Boolean = true,
            onNotification: ((method: String, params: Any?) -> Unit)? = null,
        ): Pair<ExtensionFixture, File> {
            val ws = dir.toPath().toRealPath().toFile()
            val schemaFile = File(ws, "schemas/s.xdls").apply { parentFile.mkdirs(); writeText(schema) }
            if (bootstrap != null) bootstrapFileBeside(schemaFile).writeText("package xdl.gradle.bootstrap\n\n$bootstrap")
            val fixture = ExtensionFixture(extensions, onNotification)
            fixture.commitBuildManifest(ws, schemaFile, withDefaultsHost)
            return fixture to ws
        }

        /** The `file:` URI of [file], as the server spells it. */
        fun uriOf(file: File): String = Uris.toUri(file.toPath())

        private fun bootstrapFileBeside(schemaFile: File): File = File(schemaFile.parentFile, "bootstrap.xdls")
    }
}

/**
 * A client that is also an [Endpoint], to which the server sends an extension's notifications
 * ([WindowClient.notify]). [onNotify] records them, and the client drops the standard messages.
 */
private class RecordingEndpointClient(private val onNotify: (String, Any?) -> Unit) : LanguageClient, Endpoint {
    override fun notify(method: String, parameter: Any?) = onNotify(method, parameter)
    override fun request(method: String, parameter: Any?): CompletableFuture<*> = CompletableFuture.completedFuture(null)
    override fun telemetryEvent(o: Any?) {}
    override fun publishDiagnostics(p: PublishDiagnosticsParams?) {}
    override fun showMessage(m: MessageParams?) {}
    override fun showMessageRequest(p: ShowMessageRequestParams?): CompletableFuture<MessageActionItem> =
        CompletableFuture.completedFuture(null)
    override fun logMessage(m: MessageParams?) {}
}
