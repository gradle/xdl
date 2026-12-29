package xdl.lsp

import com.google.gson.JsonObject
import org.eclipse.lsp4j.DidChangeWatchedFilesRegistrationOptions
import org.eclipse.lsp4j.FileSystemWatcher
import org.eclipse.lsp4j.InitializeParams
import org.eclipse.lsp4j.InitializeResult
import org.eclipse.lsp4j.InitializedParams
import org.eclipse.lsp4j.Registration
import org.eclipse.lsp4j.RegistrationParams
import org.eclipse.lsp4j.ServerInfo
import org.eclipse.lsp4j.WorkspaceFolder
import org.eclipse.lsp4j.jsonrpc.messages.Either
import java.io.File
import java.net.URI
import org.eclipse.lsp4j.services.LanguageClient
import org.eclipse.lsp4j.services.LanguageClientAware
import org.eclipse.lsp4j.services.LanguageServer
import org.eclipse.lsp4j.services.TextDocumentService
import org.eclipse.lsp4j.services.WorkspaceService
import java.util.Properties
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The XDL language server, which LSP4J's launcher serves over stdio (`main`) or over the socket of
 * [SocketServer]. It builds the [Coordinator] and the two services, reads the initialization options, and
 * answers `initialize` with the capabilities of [Capabilities.build].
 */
class XdlLanguageServer(
    /** What the server calls with the exit code when it stops the process, at `exit` or when its parent ends. */
    private val onExit: (Int) -> Unit = { System.exit(it) },
    /** The deployment of the server ([ServerEnvironment]); [SocketServer] passes [ServerEnvironment.Socket]. */
    private val environment: ServerEnvironment = ServerEnvironment.Stdio,
    /**
     * The log file that the user asked for ([FileLog.resolvePath]), or null for none. [LogPublisher] and
     * [WindowClient] write to it beside the client.
     */
    private val fileLog: FileLog? = null,
    /**
     * The features that this server carries beyond those of the language ([xdl.lsp.extension.ServerExtension]),
     * by default those on the classpath. The regular `xdl-lsp` package carries one, the edit planner of
     * `:xdl-lsp-planner`.
     */
    extensions: List<xdl.lsp.extension.ServerExtension> = xdl.lsp.extension.ServerExtension.discover(),
) : LanguageServer, LanguageClientAware {

    private val shutdownReceived = AtomicBoolean(false)
    private val watchdogStarted = AtomicBoolean(false)

    /**
     * The client, connected after the server is built ([connect]). [DiagnosticsPublisher], [LogPublisher] and
     * [WindowClient] read it through a function for that reason.
     */
    @Volatile
    private var client: LanguageClient? = null

    @Volatile
    private var pendingWorkspaceFolders: List<WorkspaceFolder> = emptyList()

    @Volatile
    private var watchdogThread: Thread? = null

    private val documentStore = DocumentStore()
    private val documentPool = DocumentPool()
    private val contexts = ContextSet(documentPool)
    private val publisher = DiagnosticsPublisher { client }
    private val logger = LogPublisher(fileLog) { client }
    private val window = WindowClient(fileLog) { client }
    private val serverExtensions = ServerExtensions(extensions)
    private val coordinator = Coordinator(
        documentStore, documentPool, contexts, publisher, logger, window, environment = environment,
        extensions = serverExtensions,
    )

    private val textDocumentService = XdlTextDocumentService(coordinator)
    private val workspaceService = XdlWorkspaceService(coordinator)

    override fun initialize(params: InitializeParams): CompletableFuture<InitializeResult> {
        // The scan of the folders, which publishes diagnostics, runs at `initialized`. Before the client has the
        // answer to `initialize`, LSP 3.17 lets the server send only messages, logs and telemetry.
        //
        // Each option and capability below sets a field of `Coordinator`. The field's doc comment states what it
        // gates, where the name of the field does not.
        pendingWorkspaceFolders = resolveWorkspaceFolders(params)
        if (environment.watchesParentProcess) {
            params.processId?.toLong()?.takeIf { it > 0 }?.let { startParentWatchdog(it) }
        }
        val semanticTokensEnabled = readBooleanOption(params.initializationOptions, "semanticTokens")
        coordinator.setSemanticTokensEnabled(semanticTokensEnabled)
        val inlayHintsOptions = readNestedOption(params.initializationOptions, "inlayHints")
        val inlayHintClasses = readInlayHintClasses(inlayHintsOptions)
        coordinator.setInlayHintClasses(inlayHintClasses)
        val inlayHintPreserveLocations = readBooleanOption(inlayHintsOptions, "preserveLocations")
        coordinator.setInlayHintPreserveLocations(inlayHintPreserveLocations)
        val inlayHintTooltipFormat = readInlayHintTooltipFormat(inlayHintsOptions)
        coordinator.setInlayHintTooltipFormat(inlayHintTooltipFormat)
        coordinator.setInlayRefreshSupported(
            params.capabilities?.workspace?.inlayHint?.refreshSupport != false
        )
        coordinator.setSemanticTokensRefreshSupported(
            params.capabilities?.workspace?.semanticTokens?.refreshSupport == true
        )
        // The "Add Reaction" action creates a file with a `CreateFile` operation, which only a client that
        // advertises `documentChanges` and the `create` operation applies.
        coordinator.setCreateFileSupported(
            params.capabilities?.workspace?.workspaceEdit?.let { we ->
                we.documentChanges == true &&
                    we.resourceOperations?.contains(org.eclipse.lsp4j.ResourceOperationKind.Create) == true
            } == true
        )
        // A rename's edits carry the version of each document, which needs only `documentChanges`, and not the
        // `create` operation of the gate above.
        coordinator.setVersionedRenameEdits(
            params.capabilities?.workspace?.workspaceEdit?.documentChanges == true
        )
        coordinator.setSuppressReadOnlySchemaDiagnostics(
            readBooleanOption(params.initializationOptions, "suppressReadOnlySchemaDiagnostics", default = true)
        )
        val eagerDiagnostics = readBooleanOption(params.initializationOptions, "eagerDiagnostics", default = false)
        coordinator.setEagerDiagnostics(eagerDiagnostics)
        val syncMayBeStale = readBooleanOption(params.initializationOptions, SyncStaleness.OPTION, default = false)
        coordinator.setSyncMayBeStaleNotification(syncMayBeStale)
        val provenanceOptions = readNestedOption(params.initializationOptions, "provenance")
        val compositionCodeLensEnabled = readBooleanOption(provenanceOptions, "codeLens")
        coordinator.setCompositionCodeLensEnabled(compositionCodeLensEnabled)
        val documentEffectiveDefinitionLensEnabled = readBooleanOption(provenanceOptions, "documentLens")
        coordinator.setDocumentEffectiveDefinitionLensEnabled(documentEffectiveDefinitionLensEnabled)
        // The extensions are initialized before the answer, so that each can send a notification from the first
        // request on.
        serverExtensions.initialize(params.initializationOptions, window)
        logger.info(
            "init: semanticTokens=$semanticTokensEnabled, " +
                "eagerDiagnostics=$eagerDiagnostics, " +
                "syncMayBeStale=$syncMayBeStale, " +
                "inlayHints=${formatInlayHintClasses(inlayHintClasses)}" +
                formatInlayHintDetails(inlayHintPreserveLocations, inlayHintTooltipFormat) + ", " +
                "provenance.codeLens=$compositionCodeLensEnabled, " +
                "provenance.documentLens=$documentEffectiveDefinitionLensEnabled, " +
                "extensions=${serverExtensions.names()}, " +
                "features=${serverExtensions.features.toSortedMap()}, " +
                "workspaceFolders=${pendingWorkspaceFolders.size}" +
                if (pendingWorkspaceFolders.isEmpty()) " (none supplied — will infer from first .xdl open)" else ""
        )
        return CompletableFuture.completedFuture(
            InitializeResult(
                Capabilities.build(
                    semanticTokensEnabled = semanticTokensEnabled,
                    inlayHintClasses = inlayHintClasses,
                    pullDiagnostics = environment.advertisesPullDiagnostics,
                    extensionCommands = serverExtensions.commands,
                    extensionFeatures = serverExtensions.features,
                ),
                ServerInfo(SERVER_NAME, SERVER_VERSION),
            )
        )
    }

    // region Initialization options

    private fun formatInlayHintClasses(classes: Set<InlayHintProvider.Class>): String =
        if (classes.isEmpty()) "off" else classes.map { it.key }.sorted().joinToString(",", "[", "]")

    /** The suffix of the `init:` log line that names the inlay-hint settings not at their defaults. */
    private fun formatInlayHintDetails(
        preserveLocations: Boolean,
        tooltipFormat: InlayHintProvider.TooltipFormat,
    ): String {
        val parts = buildList {
            if (preserveLocations) add("preserveLocations")
            if (tooltipFormat != InlayHintProvider.TooltipFormat.PlainText) {
                add("tooltipFormat=${tooltipFormat.key}")
            }
        }
        return if (parts.isEmpty()) "" else parts.joinToString(", ", " (", ")")
    }

    private fun readInlayHintClasses(inlayHintsOptions: Any?): Set<InlayHintProvider.Class> =
        InlayHintProvider.Class.entries
            .filter { readBooleanOption(inlayHintsOptions, it.key) }
            .toSet()

    private fun readInlayHintTooltipFormat(inlayHintsOptions: Any?): InlayHintProvider.TooltipFormat {
        val raw = readStringOption(inlayHintsOptions, "tooltipFormat") ?: return InlayHintProvider.TooltipFormat.PlainText
        return InlayHintProvider.TooltipFormat.fromKey(raw) ?: InlayHintProvider.TooltipFormat.PlainText
    }

    private fun readNestedOption(options: Any?, key: String): Any? = when (options) {
        is JsonObject -> options.get(key)?.takeIf { it.isJsonObject }?.asJsonObject
        is Map<*, *> -> options[key]
        else -> null
    }

    /**
     * The boolean [key] of [options], or [default] when it is absent or not a boolean. LSP4J gives the options as a
     * gson `JsonObject` when they come over the wire, and a client in the same process passes a `Map`.
     */
    private fun readBooleanOption(options: Any?, key: String, default: Boolean = false): Boolean = when (options) {
        is JsonObject -> options.get(key)?.takeIf { it.isJsonPrimitive }
            ?.asJsonPrimitive?.takeIf { it.isBoolean }?.asBoolean ?: default
        is Map<*, *> -> options[key] as? Boolean ?: default
        else -> default
    }

    /** The string [key] of [options], in either shape of [readBooleanOption]. */
    private fun readStringOption(options: Any?, key: String): String? = when (options) {
        is JsonObject -> options.get(key)?.takeIf { it.isJsonPrimitive }
            ?.asJsonPrimitive?.takeIf { it.isString }?.asString
        is Map<*, *> -> options[key] as? String
        else -> null
    }

    // endregion

    /**
     * The workspace folders of [params], from the first of `workspaceFolders`, `rootUri` and `rootPath` that gives
     * one, or empty when none does.
     */
    @Suppress("DEPRECATION") // LSP4J deprecates `rootUri` and `rootPath`, which a client may send in their place.
    private fun resolveWorkspaceFolders(params: InitializeParams): List<WorkspaceFolder> {
        params.workspaceFolders?.takeIf { it.isNotEmpty() }?.let { return it }
        params.rootUri?.takeIf { it.isNotBlank() }?.let { return listOf(WorkspaceFolder(it, "(rootUri)")) }
        params.rootPath?.takeIf { it.isNotBlank() }?.let { rootPath ->
            val uri = runCatching { File(rootPath).toURI().toString() }.getOrNull()
                ?: runCatching { URI(rootPath).toString() }.getOrNull()
            if (uri != null) return listOf(WorkspaceFolder(uri, "(rootPath)"))
        }
        return emptyList()
    }

    /**
     * Starts the thread that calls [onExit] with 0 after the process [pid] ends, such as an editor that crashed. A
     * second call starts nothing.
     */
    private fun startParentWatchdog(pid: Long) {
        if (!watchdogStarted.compareAndSet(false, true)) return
        val thread = Thread({
            try {
                while (!Thread.currentThread().isInterrupted) {
                    if (!ProcessHandle.of(pid).isPresent) {
                        onExit(0)
                        return@Thread
                    }
                    Thread.sleep(WATCHDOG_POLL_MS)
                }
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }, "xdl-lsp-watchdog").apply { isDaemon = true }
        watchdogThread = thread
        thread.start()
    }

    override fun initialized(params: InitializedParams) {
        coordinator.initializeWorkspaces(pendingWorkspaceFolders)
        if (environment.registersFileWatchers) registerFileWatchers()
    }

    private fun registerFileWatchers() {
        val c = client ?: return
        val watchers = WATCHED_GLOBS.map { FileSystemWatcher(Either.forLeft(it), null) }
        val opts = DidChangeWatchedFilesRegistrationOptions(watchers)
        val registration = Registration(
            UUID.randomUUID().toString(),
            "workspace/didChangeWatchedFiles",
            opts,
        )
        c.registerCapability(RegistrationParams(listOf(registration)))
        logger.info("watchers: registered ${WATCHED_GLOBS.joinToString(", ")}")
    }

    override fun shutdown(): CompletableFuture<Any> {
        shutdownReceived.set(true)
        return CompletableFuture.completedFuture(null)
    }

    override fun exit() {
        if (!environment.exitStopsProcess) return
        watchdogThread?.interrupt()
        coordinator.shutdown()
        onExit(if (shutdownReceived.get()) 0 else 1)
    }

    /** A new [Connection] over this server, for one connection of [SocketServer]. */
    internal fun openConnection(): Connection = Connection()

    /**
     * One connection of the socket server, which LSP4J's launcher serves in place of the server. It forwards every
     * message to the shared server, `initialize` included, and the state that stays built from one connection to the
     * next is in the [Coordinator].
     *
     * It adds a text document service of its own, which records the documents of this connection in a
     * [ConnectionScope]. [closeOpenDocuments] then closes the documents that the client left open. The stdio server
     * is served without one, since its only connection ends with the process.
     */
    internal inner class Connection : LanguageServer {

        private val scope = ConnectionScope()

        private val documents = XdlTextDocumentService(coordinator, scope)

        override fun initialize(params: InitializeParams): CompletableFuture<InitializeResult> =
            this@XdlLanguageServer.initialize(params)

        override fun initialized(params: InitializedParams) = this@XdlLanguageServer.initialized(params)

        override fun shutdown(): CompletableFuture<Any> = this@XdlLanguageServer.shutdown()

        override fun exit() = this@XdlLanguageServer.exit()

        override fun getTextDocumentService(): TextDocumentService = documents

        override fun getWorkspaceService(): WorkspaceService = this@XdlLanguageServer.workspaceService

        /**
         * The URIs of the documents that this connection left open. Closes each as its `didClose` would have
         * ([Coordinator.onDidClose]). The list is empty when the client closed each document it opened, and on a
         * second call ([ConnectionScope.drain]).
         */
        fun closeOpenDocuments(): List<String> =
            scope.drain().onEach { coordinator.onDidClose(it) }
    }

    /**
     * Whether the server became idle within [timeoutMillis] ([Coordinator.awaitIdle]). It is not part of the protocol,
     * for a test that sends notifications and then reads the state.
     */
    fun awaitIdle(timeoutMillis: Long = 5_000): Boolean = coordinator.awaitIdle(timeoutMillis)

    // region Test accessors

    internal val coordinatorForTests: Coordinator get() = coordinator

    internal fun openDocumentUris(): Set<String> = coordinator.openDocumentUris()

    internal fun cachedEffectiveDefinitionFor(uri: String): xdl.eval.EffectiveDefinition? =
        coordinator.getEffectiveDefinition(uri)

    /** The rebuilds run so far; see [Coordinator.rebuildBatchCount]. */
    internal fun rebuildBatchCount(): Int = coordinator.rebuildBatchCount

    /** The `.xdl` evaluations run so far; see [Coordinator.xdlEvalCount]. */
    internal fun xdlEvalCount(): Int = coordinator.xdlEvalCount

    // endregion

    /** Shuts down the coordinator's executors ([Coordinator.shutdown]). */
    fun shutdownExecutors() {
        coordinator.shutdown()
    }

    override fun getTextDocumentService(): TextDocumentService = textDocumentService

    override fun getWorkspaceService(): WorkspaceService = workspaceService

    override fun connect(client: LanguageClient) {
        this.client = client
    }

    private companion object {
        const val SERVER_NAME = "xdl-lsp"
        const val VERSION_RESOURCE = "xdl-lsp.properties"
        const val WATCHDOG_POLL_MS = 2_000L

        /**
         * The version in the answer to `initialize`: the property `version` of the resource [VERSION_RESOURCE] in the
         * package of [XdlLanguageServer]. The build of this module writes the resource from the Gradle property
         * `xdlVersion`.
         *
         * Deliberate: a resource that the build writes, and not a constant of the source. The version then has one
         * home, `xdlVersion`, and a release edits no second copy of it.
         *
         * Deliberate: a resource, and not the `Implementation-Version` of the jar's manifest. A server that runs from
         * class directories, as in the tests of this module, has no manifest.
         *
         * Deliberate: a lazy read, and not a read in the initialization of [XdlLanguageServer]. A missing resource then
         * fails [XdlLanguageServer.initialize] with a message that names the resource, and not the initialization of
         * the class.
         */
        val SERVER_VERSION: String by lazy {
            val stream = XdlLanguageServer::class.java.getResourceAsStream(VERSION_RESOURCE)
                ?: error("The resource xdl/lsp/$VERSION_RESOURCE is not on the classpath of the server")
            val properties = Properties()
            stream.use(properties::load)
            properties.getProperty("version")
                ?: error("The resource xdl/lsp/$VERSION_RESOURCE has no property `version`")
        }

        /** The files whose changes [registerFileWatchers] asks the client to report. */
        val WATCHED_GLOBS = listOf(
            "**/*.xdls",
            "**/*.xdl",
            // The manifests of a sync, in the directory and with the suffix of `ManifestLayout`. A new one makes the
            // coordinator load the universes again. The server also watches the directory itself; see
            // `ManifestWatcher`.
            "**/.gradle/xdl/lsp/*.manifest",
        )
    }
}
