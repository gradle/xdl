package xdl.lsp

/**
 * The deployment that an [XdlLanguageServer] runs in: the process of one editor over stdio ([Stdio]), or the warm
 * shared process behind [SocketServer] ([Socket]). Each member is a behavior of the server in which the two
 * deployments differ. The interface states what each member gates, and each object states why it takes its value, at
 * its override.
 *
 * A test builds another environment by delegation, such as a stdio server that advertises pull diagnostics:
 * ```kotlin
 * object : ServerEnvironment by ServerEnvironment.Stdio {
 *     override val advertisesPullDiagnostics: Boolean get() = true
 * }
 * ```
 */
interface ServerEnvironment {

    /**
     * Whether `initialize` watches the process of the client's `processId`, and the server exits when it ends
     * (`startParentWatchdog` in `XdlLanguageServer.kt`).
     */
    val watchesParentProcess: Boolean

    /**
     * Whether `initialized` registers the `workspace/didChangeWatchedFiles` watchers of the schemas, the
     * configurations and the manifests.
     */
    val registersFileWatchers: Boolean

    /**
     * Whether the `exit` notification shuts the server down and calls its `onExit`. When false, `exit` does nothing,
     * and the connection that sent it ends when its socket closes.
     */
    val exitStopsProcess: Boolean

    /**
     * Whether the answer to `initialize` advertises `textDocument/diagnostic`. The server answers the request in
     * either case, and a client pulls the diagnostics when the answer advertises them ([Capabilities.build]).
     */
    val advertisesPullDiagnostics: Boolean

    /**
     * Whether the pull that follows a `didOpen` or a `didChange` of a `.xdl` is the only evaluation of the document.
     * The open or the change then dispatches no evaluation, and the pull commits its result to the caches
     * (`evaluateForPull` in `Coordinator.kt`). When false, the evaluation that the open or the change dispatches
     * owns the cache and the publish, and a pull evaluates the document again as one more reader.
     */
    val pullOwnsEvaluation: Boolean

    /** The deployment of one editor: one process, with one connection that ends with the process. */
    object Stdio : ServerEnvironment {

        /** The editor is the parent process, and the server must not outlive it when it crashes or is killed. */
        override val watchesParentProcess: Boolean get() = true

        /** An editor holds its files open while they change on disk, and its events report the changes. */
        override val registersFileWatchers: Boolean get() = true

        /** The only connection's `exit` ends the process, as LSP 3.17 specifies for the `exit` notification. */
        override val exitStopsProcess: Boolean get() = true

        /**
         * Deliberate: the stdio server pushes its diagnostics, and does not advertise the pull. An editor given the
         * capability can pull after each edit. Each pull of a `.xdl` evaluates the document again on the writer,
         * and never reads the evaluation cache. The pulls would then hold up the writer, which every request that
         * reads the server's state waits for ([CoordinatorGate]).
         */
        override val advertisesPullDiagnostics: Boolean get() = false

        /**
         * The evaluation that an open or a change dispatches owns the cache and the publish.
         *
         * Deliberate: a pull does not write the cache. An editor's pull can race with the dispatched evaluation, and
         * the cache would then hold the result of whichever of the two ended last.
         */
        override val pullOwnsEvaluation: Boolean get() = false
    }

    /**
     * The deployment behind [SocketServer]: one shared server, which serves short-lived clients one connection at a
     * time. Its registries and its `UniverseCache` stay built from one connection to the next, and no connection
     * stops the process.
     */
    object Socket : ServerEnvironment {

        /**
         * A client that exits after its validation must not stop the shared server. A client of the socket sends no
         * `processId` either, and the value here covers another client that sends one.
         */
        override val watchesParentProcess: Boolean get() = false

        /**
         * A client of the socket watches no file, and may not take a dynamic registration. Each connection's
         * `initialized` scans the workspace again ([Coordinator.initializeWorkspaces]), which reads the edits made on
         * disk between two connections.
         */
        override val registersFileWatchers: Boolean get() = false

        /**
         * Deliberate: a connection's `exit` does not stop the shared executors, which would stop the server for every
         * later connection. The process stops at a `SIGTERM`, whose shutdown hook in [SocketServer.run] calls
         * [XdlLanguageServer.shutdownExecutors].
         */
        override val exitStopsProcess: Boolean get() = false

        /**
         * A client of the socket validates a document with one pull in its connection, and no editor pulls after
         * each edit here.
         */
        override val advertisesPullDiagnostics: Boolean get() = true

        /**
         * A validation costs one evaluation. A client of the socket reads its diagnostics from the pull, and not
         * from the `publishDiagnostics` that a dispatched evaluation would send. The pull fills the cache that the
         * later requests of the connection read, such as hover, goto and find-references.
         */
        override val pullOwnsEvaluation: Boolean get() = true
    }
}
