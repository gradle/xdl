package xdl.lsp

import org.eclipse.lsp4j.CompletionItem
import org.eclipse.lsp4j.CompletionItemKind
import org.eclipse.lsp4j.CreateFile
import org.eclipse.lsp4j.CreateFileOptions
import org.eclipse.lsp4j.Diagnostic
import org.eclipse.lsp4j.DiagnosticRelatedInformation
import org.eclipse.lsp4j.FileChangeType
import org.eclipse.lsp4j.FileEvent
import org.eclipse.lsp4j.Hover
import org.eclipse.lsp4j.InlayHint
import org.eclipse.lsp4j.InsertTextFormat
import org.eclipse.lsp4j.Location
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.ResourceOperation
import org.eclipse.lsp4j.SnippetTextEdit
import org.eclipse.lsp4j.TextDocumentEdit
import org.eclipse.lsp4j.TextDocumentItem
import org.eclipse.lsp4j.TextEdit
import org.eclipse.lsp4j.TypeHierarchyItem
import org.eclipse.lsp4j.VersionedTextDocumentIdentifier
import org.eclipse.lsp4j.WorkspaceEdit
import org.eclipse.lsp4j.WorkspaceFolder
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException
import org.eclipse.lsp4j.jsonrpc.messages.Either
import org.eclipse.lsp4j.jsonrpc.messages.ResponseError
import org.eclipse.lsp4j.jsonrpc.messages.ResponseErrorCode
import xdl.data.ParseResult
import xdl.defaults.AuthorityOrder
import xdl.defaults.Contribution
import xdl.defaults.ContributorId
import xdl.defaults.DefaultsComposer
import xdl.defaults.DefaultsResolution
import xdl.defaults.PresetLayer
import xdl.defaults.PresetTable
import xdl.defaults.Layers
import xdl.defaults.LayerId
import xdl.defaults.presetNamesOf
import xdl.defaults.presetResolver
import xdl.eval.ActivationPath
import xdl.eval.DefaultsEnvironment
import xdl.eval.EffectiveDefaultsEntry
import xdl.eval.EffectiveDefinition
import xdl.eval.EffectiveProperty
import xdl.eval.EffectiveRecord
import xdl.eval.EffectiveValue
import xdl.eval.EffectiveViewRenderer
import xdl.eval.EvalError
import xdl.eval.ExtensibleScope
import xdl.format.Formatter
import xdl.eval.Evaluator
import xdl.eval.ListComposedCell
import xdl.eval.MapComposedCell
import xdl.eval.NoPresets
import xdl.eval.PresetResolver
import xdl.eval.ProvenanceSpan
import xdl.eval.QName
import xdl.eval.RegistryWarning
import xdl.eval.RelatedLocation
import xdl.eval.RenderedEffectiveView
import xdl.eval.ResolvedList
import xdl.eval.ResolvedMap
import xdl.eval.ResolvedRefinement
import xdl.eval.ResolvedType
import xdl.eval.ResolvedUnion
import xdl.eval.SchemaRegistry
import xdl.eval.ScopeKey
import xdl.eval.children
import xdl.json.Json
import xdl.lsp.internal.Debounce
import xdl.lsp.internal.SchemaSources
import xdl.lsp.internal.Uris
import xdl.lsp.internal.newDaemonScheduler
import xdl.lsp.json.CatalogJson
import xdl.lsp.json.ContributionsJson
import xdl.lsp.json.EffectiveDefinitionJson
import xdl.lsp.json.exportObj
import xdl.lsp.manifest.LAYER_PROJECT
import xdl.lsp.manifest.LAYER_SETTINGS
import xdl.lsp.manifest.ManifestLayout
import xdl.lsp.manifest.SETTINGS_FILE
import java.lang.ref.WeakReference
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ForkJoinPool
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger

/**
 * The state of one language server, and the threads that read and write it. One thread, the writer, makes every change
 * to the open documents ([documentStore]), the pool of schemas ([documentPool]) and the universes ([contexts]), and
 * dispatches the evaluations. [XdlTextDocumentService] and [XdlWorkspaceService] queue each notification that they act
 * on as a task on the writer, and do not wait for it.
 *
 * Each request is answered against the notifications sent before it, through one of the waits of the [CoordinatorGate]
 * or from [sentText]; see `docs/specs/language-server.md` §3.
 *
 * The evaluations of `.xdl` documents run on a work-stealing pool, several at a time, against registries that no
 * thread changes after their build ([SchemaRegistry]). Their results are cached and published under the generations
 * of `docs/specs/language-server.md` §4.
 *
 * The constructor parameters that are not properties are null or a default in production, and a test passes them:
 *
 * - [evalExecutor] runs the evaluations that [dispatchXdlEval] submits, in place of [evalPool]. A test passes one to
 *   hold an evaluation in flight across a close and a reopen, or while a request or an eviction waits for it.
 * - [evalPoolOverride] and [fanOutPoolOverride] replace [evalPool] and [fanOutPool], so that a test can set their
 *   parallelism and block every worker. [shutdown] shuts the pools that this class holds, injected or not, so a pool
 *   given to two instances stops at the first shutdown.
 * - [manifestWatchIntervals] are the timings of [ManifestWatcher], which a test shortens so that a reload does not wait
 *   for the poll of production.
 * - [timerScheduler] schedules the refresh of the semantic tokens, and [evictionScheduler] the evictions of closed
 *   schemas. A test passes them to fire the timers, with [clockMillis] in place of the time.
 */
internal class Coordinator(
    private val documentStore: DocumentStore,
    private val documentPool: DocumentPool,
    private val contexts: ContextSet,
    private val publisher: DiagnosticsPublisher,
    private val logger: LogPublisher = LogPublisher { null },
    private val window: WindowClient = WindowClient { null },
    evalExecutor: Executor? = null,
    evalPoolOverride: ForkJoinPool? = null,
    fanOutPoolOverride: ForkJoinPool? = null,
    /**
     * The deployment that this class serves. Of its axes, this class reads only [ServerEnvironment.pullOwnsEvaluation],
     * and the server reads the others.
     */
    private val environment: ServerEnvironment = ServerEnvironment.Stdio,
    manifestWatchIntervals: ManifestWatcher.Intervals = ManifestWatcher.Intervals.PRODUCTION,
    /** How long a closed schema that no scan discovered waits before it leaves the pool ([settleClosedSchema]). */
    private val closedSchemaEvictionDelayMillis: Long = CLOSED_SCHEMA_EVICTION_DELAY_MS,
    timerScheduler: ScheduledExecutorService? = null,
    evictionScheduler: ScheduledExecutorService? = null,
    /** The time in milliseconds, on a monotonic clock, by which the evictions of closed schemas are timed. */
    private val clockMillis: () -> Long = { monotonicMillis() },
    /**
     * The [xdl.lsp.extension.ServerExtension]s present. [computeExtensionCommand] answers their commands,
     * [extensionValueItems] asks them for value completions, and [commitEvalOutcome] tells them of a re-evaluation.
     */
    override val extensions: ServerExtensions = ServerExtensions.NONE,
) : CoordinatorGate {
    // region Threads, pools and caches
    private val writer: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "xdl-lsp-writer").apply { isDaemon = true }.also { writerThread = it }
    }

    /** The thread of [writer], null until the first task is queued on [writer], which creates the thread. */
    @Volatile
    private var writerThread: Thread? = null

    /** Fails unless it is called on the writer, the only thread that reads the state confined to it. */
    private fun checkOnWriter() = check(Thread.currentThread() === writerThread) { "writer-thread only" }

    /**
     * The result of [submit], which queues a task on the writer when a timer or a watch fires. A
     * [RejectedExecutionException] from a writer shut down since then is a success, as no state is left for the task.
     */
    private inline fun submitIgnoringShutdown(submit: () -> Unit): Result<Unit> =
        runCatching(submit).recoverCatching { e -> if (e !is RejectedExecutionException) throw e }

    /** The scheduler of this class, which it creates unless the constructor is given both schedulers. */
    private val ownTimers: ScheduledExecutorService? =
        if (timerScheduler == null || evictionScheduler == null) newDaemonScheduler("xdl-lsp-timers") else null
    private val timers: ScheduledExecutorService = timerScheduler ?: ownTimers!!
    private val evictionTimers: ScheduledExecutorService = evictionScheduler ?: ownTimers!!

    private val evalPool: ForkJoinPool = evalPoolOverride ?: newWorkStealingPool()

    /**
     * The pool of the evaluations of the closed configs that find-references and rename read ([assembleFanOut]).
     * [awaitIdle] does not wait for it, since a request joins each of its tasks before it returns.
     *
     * Deliberate: a pool of its own, and not [evalPool]. The request thread joins the fan-out's tasks with no timeout,
     * and the connection handles no other message meanwhile, `$/cancelRequest` included. On [evalPool], a request would
     * wait for the evaluations of a rebuild. It would also wait for a worker blocked on a publish to a full stdout,
     * under a commit lock. The fan-out's tasks publish nothing and take no commit lock, so a request waits only for its
     * own work.
     *
     * Deliberate: not [evalExec] either. An executor that a test passes as `evalExecutor` may hold its queue, and the
     * join would then wait forever.
     */
    private val fanOutPool: ForkJoinPool = fanOutPoolOverride ?: newWorkStealingPool()

    /**
     * The threads on which a request that reads a config's tree waits for its evaluation ([afterCurrentEval]), so that
     * the connection's thread does not wait.
     */
    private val treeReaders = java.util.concurrent.ThreadPoolExecutor(
        TREE_READER_THREADS, TREE_READER_THREADS, TREE_READER_KEEP_ALIVE_SECONDS, TimeUnit.SECONDS,
        java.util.concurrent.LinkedBlockingQueue(),
    ) { r -> Thread(r, "xdl-lsp-tree-reader").apply { isDaemon = true } }.apply { allowCoreThreadTimeOut(true) }

    /**
     * The executor of the evaluations that [dispatchXdlEval] submits. [awaitIdle] and [shutdown] act on [evalPool] also
     * when this is an `evalExecutor` that a test passes, which runs its own queue.
     */
    private val evalExec: Executor = evalExecutor ?: evalPool

    /** Most of the state that this class derives from the documents, with the events that invalidate it. */
    internal val caches = CoordinatorCaches()
    // endregion

    // region Test seams
    // Only the tests of this module change these members. Each hook is null in production, where a call to it costs a
    // null check. A test sets one to park a thread at its point, or to observe that point, with no sleep.

    /** The hook invoked on a [treeReaders] thread as it starts to compute a request's answer ([afterCurrentEval]). */
    @Volatile
    internal var treeReaderHook: (() -> Unit)? = null

    /** The hook invoked with each closed script that find-references or rename evaluates ([assembleFanOut]). */
    @Volatile
    internal var fanOutEvaluationHook: ((Path) -> Unit)? = null

    /** The hook invoked as [projectedResolutionFor] folds the defaults of a project build script over its build's. */
    @Volatile
    internal var projectResolutionHook: (() -> Unit)? = null

    /**
     * The hook invoked as [contextCachedDefaultsFor] starts for a context with a defaults host, before it reads the
     * fingerprint. Hover, explain value and the fan-out of find-references reach it on a request thread, while the
     * writer runs. A manifest commit on the writer meanwhile clears the caches that [pluginContributions] reads and
     * writes. A test parks a request thread here and commits a manifest in that window.
     *
     * The writer reaches the hook too, at each dispatch of an evaluation. A test that parks one thread checks the
     * thread, or clears the hook at its first call.
     */
    @Volatile
    internal var contextResolutionHook: (() -> Unit)? = null

    /**
     * The hook invoked on the writer as it starts the task of [onDidOpen], [onDidChange] or [onDidClose]. A test parks
     * the writer here to stand for a busy writer, whose notification has returned and whose task has not run.
     */
    @Volatile
    internal var lifecycleTaskHook: (() -> Unit)? = null

    /**
     * The hook invoked on the requesting thread by [afterQueuedWork] and [onWriterAfterQueuedWork], after the request
     * has its place in the writer's queue and before it waits. The writer runs the work queued from then on after the
     * request, whether a test queues it or a writer task that the test releases.
     */
    @Volatile
    internal var queuedWorkHook: (() -> Unit)? = null

    /**
     * The hook invoked on the writer as it starts the follow-up of a rebuild ([followUpRebuilds]). A test parks the
     * writer here to show that a request waiting for a rebuild does not wait for its follow-up.
     */
    @Volatile
    internal var followUpHook: (() -> Unit)? = null

    /**
     * The hook invoked on the writer with each config that [prepareXdlEval] prepares for an evaluation. A test throws
     * from it to stand for a config that fails to prepare.
     */
    @Volatile
    internal var prepareHook: ((Document) -> Unit)? = null

    /**
     * The hook invoked on the requesting thread by [awaitCurrentEval] before it waits for an evaluation not yet run,
     * with the deadline of the wait. A test observes whether the waits of one request share one deadline.
     */
    @Volatile
    internal var currentEvalWaitHook: ((deadline: Long) -> Unit)? = null

    /** How long [afterQueuedWork] and [onWriterAfterQueuedWork] wait for the writer before they fail the request. */
    @Volatile
    internal var queuedWorkTimeoutMillis: Long = QUEUED_WORK_TIMEOUT_MS

    /**
     * The hook invoked on the writer with the URIs that [discoverableUnderScannedRoots] asks
     * [SchemaSources.discoverable] about. A test observes the schemas for which git is called.
     */
    @Volatile
    internal var discoverabilityQueryHook: ((Collection<String>) -> Unit)? = null

    /**
     * The most evaluations of the eager pass that are dispatched and not yet run at one time ([runEagerRound]). In
     * production, it is as many as [evalPool] runs at once.
     */
    @Volatile
    internal var eagerInFlightLimit: Int = evalPool.parallelism

    /** How long [awaitCurrentEval] waits for an evaluation. */
    @Volatile
    internal var currentEvalTimeoutMillis: Long = CURRENT_EVAL_TIMEOUT_MS
    // endregion

    // region Waits for the current evaluation
    /**
     * The evaluation last dispatched for each open config, by URI ([dispatchXdlEval]). Each is completed when its task
     * has run, whether or not it committed a tree, or when another takes its place. Between a rebuild and its
     * follow-up, which evaluates the configs of the rebuilt universes again, a config's entry is the follow-up's,
     * completed as the follow-up dispatches ([rebuildDirtyAndReevaluate]).
     */
    private val dispatchedEvals = ConcurrentHashMap<String, CompletableFuture<Unit>>()

    /**
     * Waits, at most [currentEvalTimeoutMillis] in all, for the evaluation of [uri]'s current text against its current
     * universe. A request that reads the cached tree then reads the tree of the text it was sent against. It runs on a
     * request thread.
     *
     * The request runs after the writer has run the tasks queued before it ([afterQueuedWork]). Those tasks hold the
     * `didChange` that dispatches the evaluation of the text, or the rebuild that queues one. The evaluation is then
     * dispatched, or the follow-up of a rebuild dispatches it later. When another evaluation takes the place of the
     * evaluation waited for, the wait follows it, up to the latest ([dispatchedEvals]). A text that does not parse
     * commits no tree, and leaves the last good tree cached, no longer current ([CachedEval.current]). The wait ends at
     * an interrupt, and the thread stays interrupted.
     */
    private fun awaitCurrentEval(uri: String) = awaitCurrentEval(uri, monotonicMillis() + currentEvalTimeoutMillis)

    /**
     * Waits as [awaitCurrentEval] does, until [deadline], which the waits of one request share when it reads several
     * trees.
     */
    private fun awaitCurrentEval(uri: String, deadline: Long) {
        var pending = dispatchedEvals[uri] ?: return
        while (true) {
            if (!pending.isDone) currentEvalWaitHook?.invoke(deadline)
            try {
                pending.get(remaining(deadline), TimeUnit.MILLISECONDS)
            } catch (_: TimeoutException) {
                return
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return
            }
            val latest = dispatchedEvals[uri]
            if (latest == null || latest === pending) return
            pending = latest
        }
    }

    /**
     * Waits as [awaitCurrentEval] does for each of [uris], all to one [deadline]. A request that reads the trees of
     * many configs, as the fan-out of find-references and rename does, then waits [currentEvalTimeoutMillis] in all,
     * not that long per config. It runs on a request thread, and ends at an interrupt as [awaitCurrentEval] does.
     */
    private fun awaitCurrentEvals(uris: Collection<String>, deadline: Long) {
        for (uri in uris) {
            if (Thread.currentThread().isInterrupted) return
            awaitCurrentEval(uri, deadline)
        }
    }

    /**
     * The cached tree of [uri] when it is current ([CachedEval.isCurrentAt]), else null. Find-references and rename
     * read it, and take the live path, on a clean parse only, when it is null. Why they read no other tree is
     * `docs/specs/language-server.md` §4.4.
     */
    private fun freshCachedDefinition(uri: String): EffectiveDefinition? = currentCachedEval(uri)?.definition

    /** The cached evaluation of [uri] when it is current ([CachedEval.isCurrentAt]) at its document's version. */
    private fun currentCachedEval(uri: String): CachedEval? =
        caches.cachedEval(uri)?.takeIf { it.isCurrentAt(documentStore.get(uri)?.version) }

    /** The cached evaluation of [uri] when it is current ([CachedEval.isCurrentAt]) at [version]. */
    private fun currentCachedEval(uri: String, version: Int?): CachedEval? =
        caches.cachedEval(uri)?.takeIf { it.isCurrentAt(version) }
    // endregion

    // region Defaults layers and hosts
    private val pluginLayer = LayerId("plugin")
    private val settingsLayer = LayerId("settings")
    private val projectLayer = LayerId("project")
    // TODO: Fold the defaults of the init scripts at this layer (`docs/specs/composable-defaults-spec.md` §11), which
    // `docs/specs/presets-spec.md` §6.3 ranks highest. Today no source contributes to it.
    private val initLayer = LayerId("init")
    private val settingsAuthor = ContributorId("settings")
    private val projectAuthor = ContributorId("project")

    // The layers of the defaults composition in a Gradle build, lowest first (`docs/specs/composable-defaults-spec.md`
    // §2), with the labels of `GradleLayers.LADDER` in `xdl-provider`. A document's defaults compose alike in a build
    // and in the editor while the two ladders agree.
    //
    // Deliberate: a copy, and not `GradleLayers.LADDER` itself, since this module depends on no project of
    // gradle/gradle (`docs/specs/conventions-charter.md` §2).
    private val gradleLayers: Layers = Layers.of(listOf(pluginLayer, settingsLayer, projectLayer, initLayer))

    /**
     * The canonical URIs of the settings-layer defaults hosts that the manifest declares for [home], in the order of
     * its `defaults` selectors (`docs/specs/multiverse-manifest.md` §4.2). The settings-layer defaults of the context
     * are read from these files only, and from no scan of its configurations. A host absent from disk is still here,
     * and contributes nothing until a file is created there. The list is empty for the fallback context and for a
     * universe with no `defaults` selector, which have no defaults host.
     */
    private fun declaredDefaultsHostUris(home: SchemaContext): List<String> =
        // The project-layer host is left out. Only a project's own script folds it, over its build's resolution
        // (`projectedResolutionFor`).
        home.declaredDefaultsHosts()
            .filter { it.layer == LAYER_SETTINGS }
            .map { Uris.canonicalUri(Uris.toUri(it.root.resolve(it.glob))) }

    /** Whether [uri] is a settings-layer defaults host that the manifest declares for its home context. */
    private fun isDeclaredDefaultsHost(uri: String): Boolean {
        val canonical = Uris.canonicalUri(uri)
        return declaredDefaultsHostUris(contexts.home(uri)).any { it == canonical }
    }
    // endregion

    // region Document classes
    /**
     * The first context with a `generated` root that contains [uri] (`docs/specs/multiverse-manifest.md` §4.2), or
     * null. This function reads the roots of every context, and not only those of [uri]'s home. The plugin-sources
     * context that produced the copies declares the root, while the copy itself is claimed by no selector, and its home
     * is the fallback context.
     *
     * [uri] is normalized as the roots are at a commit (`ContextSet.normalizeManifest`, [Uris.normalize]). A path
     * through a symlink, such as `/tmp` for `/private/tmp`, then matches the prefix of its root, and
     * [GeneratedMatch.path] relativizes against the root.
     */
    private fun generatedCopyMatch(uri: String): GeneratedMatch? {
        val path = Uris.normalizedPath(uri) ?: return null
        for (ctx in contexts.all()) {
            val root = ctx.declaredGeneratedRoots().firstOrNull { path.startsWith(it.root) } ?: continue
            return GeneratedMatch(ctx, root, path)
        }
        return null
    }

    /**
     * The [DocClass] of [uri]. Its checks run from the cheapest. An ordinary file of the workspace contains neither
     * [ScratchArea.MARKER] nor [DERIVED_MARKER], so it costs at most two scans of the URI's text. No `Path` is made for
     * it before [generatedCopyMatch], which reads the roots of every context. [DERIVED_MARKER] is tested apart from
     * [ScratchArea.MARKER], since the sync writes its `derived/` tree in the build's Gradle daemon, outside the scratch
     * area of the server. The four derived classes are directories that exclude each other, so their order is free.
     */
    private fun docClassOf(uri: String): DocClass {
        if (ScratchArea.MARKER in uri) {
            val path = Uris.toPath(uri)
            if (path != null && EffectiveViewFiles.isEffectiveViewPath(path)) return DocClass.EffectiveView
            val normalized = Uris.normalizedPath(uri)
            if (normalized != null && PluginDefaultsScratch.isMaterializedPath(normalized)) return DocClass.PluginScratch
        }
        // In the derived tree, a `.xdl` file is the text of a descriptor member, since the name of a schema member ends
        // in `.xdls` (`docs/specs/multiverse-manifest.md` §4.3). The path is then the only test, with no read of the
        // members of the contexts. Today the name of a schema member that has its owner appended ends in the owner,
        // and such a member reads as a configuration (the `TODO`s at `derivedMembers` in `xdl-tooling-builders`).
        if (uri.endsWith(".xdl") && DERIVED_MARKER in uri) return DocClass.DerivedDescriptor
        generatedCopyMatch(uri)?.let { return DocClass.GeneratedCopy(it) }
        return if (uri.endsWith(".xdls")) DocClass.XdlsSchema else DocClass.XdlConfig
    }

    /** Whether [uri] is a copy under a `generated` root ([DocClass.GeneratedCopy]), with no match returned. */
    private fun isGeneratedCopy(uri: String): Boolean = docClassOf(uri) is DocClass.GeneratedCopy
    // endregion

    // region Discovered schemas and closed-schema eviction
    // What becomes of a schema's pool entry after its buffer closes, which these members decide together, is
    // `docs/specs/language-server.md` §5.

    /**
     * The schemas that discovery found on disk, by canonical URI, each with the path at which the scan names it
     * ([scanPathOf]). Discovery is the scan of a workspace folder or of an inferred root ([addFolder]). It also records
     * a schema that such a scan would find now. It does so when the client's watched-file events report the schema,
     * when the schema is closed ([settleClosedSchema]), or when its eviction is due ([evictClosedSchemas]). A file that
     * the scan skipped because it was open counts too, since it is on disk where discovery looks. Only the writer reads
     * and writes this map.
     *
     * An entry is forgotten with its folder or its file, or by a scan of its folder that no longer finds it
     * ([forgetUnfound]).
     *
     * Deliberate: the folder of an entry is judged by the path at which it was found, and not by the canonical one,
     * since a symlink in a folder may name a file outside it.
     */
    private val discoveredSchemas = HashMap<String, Path>()

    /** Records [uri] as discovered, at the path at which the scan names it. It runs on the writer. */
    private fun recordDiscovered(uri: String) {
        discoveredSchemas[Uris.canonicalUri(uri)] = scanPathOf(uri) ?: Uris.normalizedPath(uri) ?: return
    }

    /** The path by which a folder holds [uri]: the path at which it was found, else its own. It runs on the writer. */
    private fun placeOf(uri: String): Path? = discoveredSchemas[Uris.canonicalUri(uri)] ?: Uris.normalizedPath(uri)

    /**
     * The roots scanned for schemas ([addFolder]): the workspace folders, and each root inferred from an opened config.
     * Only the writer reads and writes this set.
     */
    private val scannedRoots = LinkedHashSet<Path>()

    /**
     * Whether [uri] is a schema that the workspace holds, open or not: one that discovery found ([discoveredSchemas]),
     * or a member of a manifest context, declared or implied by a selector.
     *
     * Deliberate: this test reads how the schema is known, and not its path. A test of the path fails for a symlink,
     * for a root inferred from an opened config, and for a folder that the scan skips.
     */
    private fun discoveredOrClaimed(uri: String): Boolean =
        Uris.canonicalUri(uri) in discoveredSchemas || contexts.containing(uri).isNotEmpty()

    /**
     * Settles the pool entry of [closed], a schema whose buffer was just closed. It runs on the writer.
     *
     * - The same file, still open under another URI, keeps that buffer's text in the pool.
     * - A schema [discoveredOrClaimed], or one that the scan of a root would find now
     *   ([discoverableUnderScannedRoots]), goes back to its disk text. Every open `.xdl` that refers to it then keeps
     *   resolving its root.
     * - In a session with no workspace folder, every schema goes back to its disk text, since there is no workspace to
     *   judge it against.
     * - Any other schema was pooled only because it was open. It leaves the pool ([leavePool]) when no open document
     *   uses it.
     * - A generated copy leaves the pool at once. [handleUpsert] pools it at its open only when its root was not
     *   declared yet.
     */
    private fun settleClosedSchema(closed: Document) {
        val twin = documentStore.byCanonical(Uris.canonicalUri(closed.uri))?.let(documentStore::get)
        when {
            twin != null -> handleUpsert(twin, debounceRebuild = false, isChange = false)
            !docClassOf(closed.uri).evaluable -> if (documentPool.contains(closed.uri)) evict(closed.uri)
            discoveredOrClaimed(closed.uri) || lastWorkspaceFolderUris.isEmpty() -> handBackToDisk(closed.uri)
            closed.uri in discoverableUnderScannedRoots(listOf(closed.uri)).found -> {
                recordDiscovered(closed.uri)
                handBackToDisk(closed.uri)
            }
            else -> leavePool(closed.uri)
        }
    }

    /**
     * Applies the rule of [settleClosedSchema] again to every pooled schema with no open buffer and no pending
     * eviction. It runs on the writer after a manifest commit that moved the claims, and after the first workspace
     * folder of a session that had none, since either can remove a reason to keep such a schema.
     *
     * A schema no longer kept leaves the pool ([leavePool]). Whether the scan would find it now is judged when its
     * eviction is due ([evictClosedSchemas]). A generated copy, which such a commit can make by declaring its root,
     * leaves the pool whether or not its eviction is pending.
     */
    private fun resettleClosedSchemas() {
        for (uri in documentPool.knownUris()) {
            val canonical = Uris.canonicalUri(uri)
            if (documentStore.byCanonical(canonical) != null) continue
            when (docClassOf(uri)) {
                is DocClass.GeneratedCopy -> {
                    pendingEvictions.remove(canonical)
                    evict(uri)
                }
                DocClass.XdlsSchema -> if (canonical !in pendingEvictions && lastWorkspaceFolderUris.isNotEmpty() &&
                    !discoveredOrClaimed(uri)
                ) {
                    leavePool(uri)
                }
                else -> {}
            }
        }
    }

    /**
     * Reads again from disk each closed schema that a context claims by its path only. It runs on the writer, at a
     * manifest load.
     *
     * The load reads a declared member again itself ([applyManifestsOnWriter]), and file events keep a schema that a
     * scan found current. A schema claimed by its path only, such as one of an included build outside the workspace
     * folders, may have no event to report its change. A warm socket server has no client, and an editor may watch
     * only its folders.
     *
     * A deleted schema leaves the pool, so that a declaration moved to another schema is not reported twice. The claim
     * does not show the deletion, since it holds for a path with no file too. A new schema, not saved yet, is routed to
     * its build that way.
     */
    private fun rereadSchemasClaimedByPath() {
        for (uri in documentPool.knownUris().toList()) {
            val canonical = Uris.canonicalUri(uri)
            if (documentStore.byCanonical(canonical) != null || canonical in discoveredSchemas) continue
            if (docClassOf(uri) != DocClass.XdlsSchema || contexts.declaresMember(uri)) continue
            if (contexts.containing(uri).isNotEmpty()) handBackToDisk(uri)
        }
    }

    /**
     * Those of [uris] that the scan of a root ([scannedRoots]) would find now, and those for which git fails to
     * answer. It asks [SchemaSources.discoverable] once per root, and runs on the writer. A schema saved under a root
     * after its scan is part of the workspace, whether or not the client reports the file.
     */
    private fun discoverableUnderScannedRoots(uris: Collection<String>): Discovery {
        if (uris.isEmpty() || scannedRoots.isEmpty()) return Discovery.NONE
        discoverabilityQueryHook?.invoke(uris)
        val byPath = uris.mapNotNull { uri -> scanPathOf(uri)?.let { it to uri } }
        val found = HashSet<String>()
        val unsure = HashSet<String>()
        for (root in scannedRoots) {
            val under = byPath.filter { (path, _) -> path.startsWith(root) }
            if (under.isEmpty()) continue
            val discoverable = SchemaSources.discoverable(root, under.map { it.first })
            under.forEach { (path, uri) -> if (discoverable == null) unsure += uri else if (path in discoverable) found += uri }
        }
        return Discovery(found, unsure - found)
    }

    /**
     * The answer of [discoverableUnderScannedRoots] for some schemas: those that the scan would find, and those for
     * which git failed to answer. Nothing is recorded of an unsure schema. It is judged again when its eviction is due
     * ([evictClosedSchemas]), and is pooled as before when the client reports it.
     */
    private class Discovery(val found: Set<String>, val unsure: Set<String>) {
        companion object {
            val NONE = Discovery(emptySet(), emptySet())
        }
    }

    /** Whether [uri] lies under a root scanned for schemas ([scannedRoots]). It runs on the writer. */
    private fun underScannedRoot(uri: String): Boolean {
        val path = scanPathOf(uri) ?: return false
        return scannedRoots.any(path::startsWith)
    }

    /**
     * The path of [uri] as the scan names it: the directory walked, and the file's own name, also for a link. A file
     * that is not a link takes its name as on disk, where the file system ignores case, since git compares names
     * exactly.
     */
    private fun scanPathOf(uri: String): Path? {
        val spelled = Uris.toPath(uri)?.toAbsolutePath() ?: return null
        val parent = spelled.parent ?: return null
        val path = Uris.normalize(parent).resolve(spelled.fileName)
        if (Files.isSymbolicLink(path)) return path
        return runCatching { path.resolveSibling(path.toRealPath().fileName) }.getOrDefault(path)
    }

    /**
     * Whether [uri], reported deleted, is gone while the file that its canonical URI names is still on disk. [uri] was
     * then a symlink, which [Uris.normalizedPath] resolved to its target before the deletion, and caches.
     */
    private fun outlivedByTarget(uri: String): Boolean {
        val path = Uris.toPath(uri) ?: return false
        if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return false
        return Uris.toPath(Uris.canonicalUri(uri))?.let(Files::isRegularFile) == true
    }

    /**
     * The closed schemas waiting to leave the pool ([leavePool]), by canonical URI, each with the [clockMillis] time at
     * which it is due, in due order. Only the writer reads and writes this map.
     *
     * Each schema waits a delay of its own. A validation through the warm server opens its schema and closes it again.
     * When the schema is validated again within the delay, its pool entry and its universe are still as it left them.
     */
    private val pendingEvictions = LinkedHashMap<String, Long>()

    /**
     * The timer that fires [evictClosedSchemas] when the first of the [pendingEvictions] is due, null when none is
     * armed. Only the writer reads and writes it.
     */
    private var evictionTimer: ScheduledFuture<*>? = null

    /**
     * Hands [uri]'s pool entry, if any, back to its disk text at once, so that an edit closed unsaved leaves every
     * universe. The entry may then leave the pool when [closedSchemaEvictionDelayMillis] pass with no reopen
     * ([evictClosedSchemas]), and leaves it at once when no file is on disk. It runs on the writer.
     */
    private fun leavePool(uri: String) {
        if (!documentPool.contains(uri)) return
        handBackToDisk(uri)
        if (!documentPool.contains(uri)) return
        judgeLater(Uris.canonicalUri(uri))
    }

    /** Makes [canonical], a pooled schema, wait the delay of an eviction, to be judged then. It runs on the writer. */
    private fun judgeLater(canonical: String) {
        // The entry goes last, which keeps the map in due order, since each due time is one delay after it is set.
        pendingEvictions.remove(canonical)
        pendingEvictions[canonical] = clockMillis() + closedSchemaEvictionDelayMillis
        armEvictionTimer()
    }

    /**
     * Whether [uri]'s pool entry changed when this function replaced it with its disk text, or dropped it with the file
     * gone. It marks the contexts of [uri] dirty only then. It runs on the writer.
     *
     * Deliberate: a close of an unmodified buffer gives the same text, and rebuilds nothing. With a rebuild there, each
     * connection to the warm server would rebuild every universe that its validation opened.
     */
    private fun handBackToDisk(uri: String): Boolean {
        val diskSource = readFromDisk(uri)
        if (diskSource != null) {
            if (documentPool.upsert(uri, diskSource) != Upsert.Changed) return false
            markDirtyFor(uri)
            return true
        }
        if (!documentPool.contains(uri)) return false
        evict(uri)
        return true
    }

    /**
     * Drops [uri]'s pool entry, whose declarations and diagnostics the next rebuild withdraws. It runs on the writer.
     */
    private fun evict(uri: String) {
        markDirtyFor(uri)
        documentPool.remove(uri)
    }

    /**
     * Judges the [pendingEvictions] due by [now] that were neither reopened, discovered nor claimed since. It evicts
     * the schemas it does not keep, and arms the timer for the next one due. It rebuilds when it evicted one, or when
     * the disk text of a kept one changed. It runs on the writer.
     *
     * - A schema that the scan would find now is kept, as discovered.
     * - A schema in use by an open document ([schemasOpenDocumentsUse]), or one for which git fails to answer, waits
     *   another delay, to be judged again.
     * - Every other schema waits another delay while an open config of the fallback universe is still being evaluated.
     * - While the session has no workspace folder, every schema is kept, as [settleClosedSchema] keeps it then.
     *
     * Each schema that the first three cases keep is read from disk again.
     */
    private fun evictClosedSchemas(now: Long) {
        val due = mutableListOf<String>()
        val pending = pendingEvictions.entries.iterator()
        while (pending.hasNext()) {
            val (canonical, dueAt) = pending.next()
            if (dueAt > now) break
            pending.remove()
            if (documentStore.byCanonical(canonical) != null || discoveredOrClaimed(canonical)) continue
            if (lastWorkspaceFolderUris.isEmpty()) continue
            due += documentPool.entry(canonical)?.displayUri ?: continue
        }
        var dirty = false
        if (due.isNotEmpty()) {
            val discovery = discoverableUnderScannedRoots(due)
            val used = schemasOpenDocumentsUse()
            // An open config still being evaluated has no tree yet that shows what it uses. Examples are a config
            // opened since the close, and one whose tree a manifest commit dropped until its follow-up.
            val useUnknown = openFallbackConfigs().any { dispatchedEvals[it]?.isDone == false }
            for (uri in due) {
                val canonical = Uris.canonicalUri(uri)
                when {
                    uri in discovery.found -> {
                        recordDiscovered(uri)
                        // Its file may have changed since its close, with no event for it.
                        if (handBackToDisk(uri)) dirty = true
                    }
                    uri in discovery.unsure || useUnknown || canonical in used -> {
                        // Kept with its text as on disk now, since no event reports the edit or the deletion of a
                        // schema outside the workspace.
                        if (handBackToDisk(uri)) dirty = true
                        if (documentPool.contains(uri)) judgeLater(canonical)
                    }
                    else -> {
                        evict(uri)
                        dirty = true
                    }
                }
            }
        }
        armEvictionTimer()
        if (dirty) rebuildDirtyAndReevaluate()
    }

    /**
     * The open configs of the fallback universe, the only universe whose members can leave the pool, since a manifest
     * universe claims its members. It runs on the writer.
     */
    private fun openFallbackConfigs(): List<String> =
        documentStore.openUris().filter { it.endsWith(".xdl") && contexts.home(it).isFallback }

    /**
     * The canonical URIs of the schemas in use by the open documents of the fallback universe. It runs on the writer.
     * They are:
     *
     * - the schemas that declare what the trees of its open configs reach;
     * - the schemas that declare the roots that the top-level heads of those configs name. A config with no tree, such
     *   as one with two top-level bodies, then keeps its schemas too;
     * - its open schemas;
     * - in turn, the schemas that the declarations of all these refer to, since the registry is built from them all.
     */
    private fun schemasOpenDocumentsUse(): Set<String> {
        val configs = openFallbackConfigs()
        val trees = configs.mapNotNull { caches.cachedEval(it)?.definition }
        val heads = configs.flatMap { uri ->
            val parsed = documentStore.get(uri)?.xdlParse as? ParseResult.Valid ?: return@flatMap emptyList()
            parsed.file.bodies.mapNotNull { body -> body.soleName?.parts?.map { it.name } }
        }
        val openSchemas = documentStore.openUris().filter { it.endsWith(".xdls") && contexts.home(it).isFallback }
        if (trees.isEmpty() && heads.isEmpty() && openSchemas.isEmpty()) return emptySet()
        val universe = contexts.fallback.universe
        val index = universe.index
        val files = documentPool.parsedSchemas().associateBy { Uris.canonicalUri(it.uri) }
        val used = HashSet<String>()
        val toWalk = ArrayDeque<String>()
        fun use(decl: IndexedDecl<*>?) {
            val canonical = Uris.canonicalUri(decl?.uri ?: return)
            if (used.add(canonical)) toWalk += canonical
        }
        for (tree in trees) declarationsReachedBy(tree).forEach { use(index.findAnyByQName(it)) }
        for (head in heads) universe.registry.rootsAtTopLevel(head).forEach { use(index.findAnyByQName(it.qname)) }
        for (uri in openSchemas) Uris.canonicalUri(uri).let { if (used.add(it)) toWalk += it }
        while (toWalk.isNotEmpty()) {
            val file = files[toWalk.removeFirst()]?.file ?: continue
            for (ref in AstWalk.typeRefsIn(file)) use(index.resolveFromFile(ref.name.parts.map { it.name }, file, useGlobalFallback = false))
        }
        return used
    }

    /**
     * The declarations that [definition] reaches:
     *
     * - its root, and the extensions it activates;
     * - the records, unions and refinements of its values;
     * - the scope that heads each of its defaults rules, and the declarations that the values of the rule's body reach.
     */
    private fun declarationsReachedBy(definition: EffectiveDefinition): Set<QName> {
        val reached = HashSet<QName>()
        fun reach(type: ResolvedType) {
            when (type) {
                is ExtensibleScope -> reached += type.qname
                is ResolvedUnion -> reached += type.aliasName
                is ResolvedRefinement -> reached += type.aliasName
                is ResolvedList -> reach(type.element)
                is ResolvedMap -> reach(type.value)
                else -> {}
            }
        }
        fun visit(value: EffectiveValue) {
            reach(value.type)
            when (value) {
                is EffectiveRecord -> {
                    value.properties.forEach { reach(it.type); visit(it.value) }
                    value.activeExtensions.forEach { visit(it.record) }
                }
                is EffectiveDefaultsEntry -> {
                    value.ownerScope?.let { reached += it.qname }
                    (value.scope as? ScopeKey.Trait)?.let { reached += it.members.qnames }
                    value.properties.forEach { reach(it.type); visit(it.value) }
                }
                else -> {}
            }
            value.children().forEach(::visit)
        }
        reached += definition.root.qname
        visit(definition.record)
        return reached
    }

    /** Arms [evictionTimer] for the first of the [pendingEvictions], unless it is armed. It runs on the writer. */
    private fun armEvictionTimer() {
        if (evictionTimer != null) return
        val due = pendingEvictions.values.firstOrNull() ?: return
        val fire = Runnable {
            submitIgnoringShutdown { writer.execute { evictionTimer = null; evictClosedSchemas(clockMillis()) } }
        }
        evictionTimer = try {
            evictionTimers.schedule(fire, (due - clockMillis()).coerceAtLeast(0), TimeUnit.MILLISECONDS)
        } catch (_: RejectedExecutionException) {
            null // the server is shutting down, with no eviction left to run
        }
    }
    // endregion

    // region Effective view documents
    /**
     * The session of the effective view at [uri]: its document, read once and shared by hover, definition, inlay hints,
     * code lenses and references, with its sidecar ([EffectiveViewCache]). It is null when the view is neither open nor
     * readable on disk.
     *
     * The open buffer takes precedence over the file, whichever way the view was delivered. When the client writes the
     * view ([deliverEffectiveView]), it may apply the edit to a buffer and not save it. The file is then empty or old,
     * while the buffer holds the text that the sidecar describes.
     */
    private fun effectiveViewSession(uri: String): EffectiveViewSession? {
        val path = Uris.toPath(uri) ?: return null
        val sidecarPath = EffectiveViewFiles.sidecarPathFor(path)
        return caches.effectiveViews.sessionFor(
            uri = uri,
            openDoc = documentStore.get(uri),
            textPath = path,
            sidecarPath = sidecarPath,
            readDisk = { readFromDisk(uri)?.let { closedXdlDocument(uri, it) } },
        )
    }

    /**
     * The universe against which the hover and the goto of the effective view at [uri] resolve the schema, the source
     * document's universe (`docs/specs/effective-view.md` §5). It is the context that [sidecar] names
     * ([EffectiveViewSidecarHeader.contextId]) while that context exists. Else it is [uri]'s home, the fallback
     * context, since no selector claims an effective view.
     */
    private fun effectiveViewUniverse(sidecar: EffectiveViewSidecarDocument?, uri: String): Universe =
        sidecar?.let { doc -> contexts.all().firstOrNull { it.id == doc.header.contextId }?.universe }
            ?: contexts.home(uri).universe

    /**
     * The spans that the hover, the goto and the inlay hints of an effective view read: the sidecar's spans, with the
     * spans of the scalar poisons (`docs/specs/effective-view.md` §3.6). [EffectiveViewPoisonOverlay] places the poison
     * spans from the source document's cached diagnostics ([CachedEval.diagnostics]). This function adds them only
     * when the sidecar's [EffectiveViewSidecarHeader.sourceGeneration] equals the version of the source's cached
     * evaluation, the test of [computeEffectiveViewLens]. An old view then gets no poison of a later evaluation. With
     * no sidecar there are no spans, and with no cached evaluation of the source this function returns the sidecar's
     * spans as they are.
     */
    private fun effectiveViewSurfaceSpans(session: EffectiveViewSession): List<ProvenanceSpan> {
        val sidecar = session.sidecar ?: return emptyList()
        val cached = caches.cachedEval(sidecar.header.sourceUri)
        if (cached == null || cached.version != sidecar.header.sourceGeneration) return sidecar.spans
        val overlay = EffectiveViewPoisonOverlay.synthesize(session.document.text, sidecar.spans, cached.diagnostics)
        return if (overlay.isEmpty()) sidecar.spans else sidecar.spans + overlay
    }
    // endregion

    // region Re-dispatch of open configs
    /**
     * Dispatches again the open configs of the home context of [hostUri], a defaults host, except the host. The
     * defaults of a host reach every configuration of its context.
     */
    private fun redispatchContextConfigs(hostUri: String) =
        redispatchOpenConfigsOf(contexts.home(hostUri).id, except = hostUri)

    /**
     * Dispatches again every open `.xdl` whose home is [contextId], other than [except]. The user edited none of these
     * documents, since the change is in a host, a plugin's source or a defaults overlay. Each evaluation is a
     * re-evaluation, after which the server asks the client to pull its inlay hints again. Without it, they would stay
     * old until the document changes.
     */
    private fun redispatchOpenConfigsOf(contextId: String, except: String? = null) {
        val exceptCanonical = except?.let { Uris.canonicalUri(it) }
        documentStore.openUris().forEach { uri ->
            if (exceptCanonical != null && Uris.canonicalUri(uri) == exceptCanonical) return@forEach
            val d = documentStore.get(uri) ?: return@forEach
            if (isXdl(d) && contexts.home(uri).id == contextId) dispatchXdlEval(d, reevaluation = true)
        }
    }

    /**
     * Evaluates again the open configs that read the live descriptor at [sourceUri], after it was opened, edited,
     * changed on disk or closed. Two kinds of reader are evaluated again:
     *
     * - A context that applies the plugin (`docs/specs/multiverse-manifest.md` §4.4) drops its defaults and evaluates
     *   its open configs again, so that goto and the inlay hints show the edit. Its home is not the descriptor's
     *   plugin-sources context, so [redispatchContextConfigs] does not reach it. This function matches the plugin id,
     *   the file name, against the plugins of each manifest, with no read of a file.
     * - An open descriptor of another plugin whose authoring resolution reaches the directory of [sourceUri]
     *   ([reachesSiblingDirectory]) composes again (`docs/specs/presets-spec.md` §15).
     *
     * The evaluations run on the eval pool, and the generation of each document skips the publish of an evaluation
     * that a later dispatch superseded.
     *
     * It does nothing for a build script, and for a copy that [PluginDefaultsScratch] writes. That copy is named
     * `<plugin-id>.xdl` too, and a watched-file event for its write would otherwise be read as an edit of the source.
     */
    private fun refreshPluginConsumers(sourceUri: String) {
        val path = Uris.normalizedPath(sourceUri) ?: return
        if (PluginDefaultsScratch.isMaterializedPath(path)) return
        val name = path.fileName?.toString() ?: return
        if (!ReactionBinding.isDescriptorName(name)) return
        // Every other descriptor that composes this one reads its memoized readings, which this call drops.
        caches.onPluginDescriptorTouched(Uris.canonicalUri(sourceUri), path.parent)
        val pluginId = ReactionBinding.pluginIdOfFileName(name)
        for (ctx in contexts.all()) {
            if (ctx.declaredPluginDefaults().none { it.pluginId == pluginId }) continue
            caches.onDefaultsHostTouched(ctx.id)
            redispatchOpenConfigsOf(ctx.id)
        }
        // The open descriptors that reach this directory, through a `library` selector or as siblings in one source
        // directory. A descriptor that does not declare this plugin is evaluated again too, since the check of its
        // visibility reads this descriptor's presets (`docs/specs/presets-spec.md` §15.1).
        val changedDir = path.parent ?: return
        for (openUri in documentStore.openUris()) {
            if (Uris.canonicalUri(openUri) == Uris.canonicalUri(sourceUri)) continue
            val openDoc = documentStore.get(openUri) ?: continue
            if (!isXdl(openDoc)) continue
            val otherHome = contexts.home(openUri)
            if (!isPluginSourceDescriptor(openUri, otherHome)) continue
            if (!reachesSiblingDirectory(otherHome, changedDir)) continue
            caches.dropPluginAuthoring(openUri)
            dispatchXdlEval(openDoc, reevaluation = true)
        }
    }

    /**
     * Whether the authoring resolution of a descriptor homed in [otherHome] reaches the descriptors in [dir]. [dir] is
     * then one of these directories:
     *
     * - the directory of a declared member of [otherHome], such as the source directory of a project it depends on;
     * - the directory of a [DescriptorRef], for a binary dependency, or for a dependency with no schema, whose `.xdl`
     *   [MultiverseLoader] lists since no member gives its directory;
     * - a source directory of [otherHome], where the descriptors of one project are siblings
     *   (`docs/specs/presets-spec.md` §15.1).
     */
    private fun reachesSiblingDirectory(otherHome: SchemaContext, dir: Path): Boolean {
        val libDirs = otherHome.manifest?.members.orEmpty()
            .mapNotNull { Uris.normalizedPath(it.uri)?.parent }
        val descriptorDirs = otherHome.declaredDescriptorMembers()
            .mapNotNull { Uris.normalizedPath(it.uri)?.parent }
        return dir in libDirs || dir in descriptorDirs || dir in otherHome.schemaSourceDirs()
    }
    // endregion

    // region Defaults and presets of a context
    /**
     * The defaults and the presets of [home], resolved against [universe]'s registry, or null for a context with no
     * defaults host. They are the `defaults [ … ]` and `presets [ … ]` slots of the hosts that the manifest declares
     * for the context ([declaredDefaultsHostUris]), with those of the plugins that the build applies
     * ([pluginContributions]). They reach every configuration of the context (`docs/specs/presets-spec.md` §9).
     *
     * A context with no defaults host projects nothing. The host names the files and the build to which the two slots
     * apply, and without it they apply to nothing.
     *
     * The result is immutable, and an eval-pool task may read it. [contextDefaultsFor] and [contextPresetsFor] read
     * one of its parts.
     *
     * The memo of [contextCachedDefaultsFor] holds it, and an edit of a configuration that is neither a host nor the
     * descriptor of a plugin does not recompute it. The writer reads it at each dispatch, and the fan-out of
     * find-references and rename reads it too. The request threads of hover and explain value read it while the writer
     * runs. The caches that [pluginContributions] writes then
     * take the writes of a request thread while the writer's [applyManifestsOnWriter] clears them.
     *
     * Deliberate: a [DefaultsResolution], and not only its environment. A caller can then make a
     * [xdl.eval.PresetResolver] of its presets over the [Layers] and the [AuthorityOrder] that folded them
     * ([xdl.defaults.presetResolver]).
     */
    private fun contextResolutionFor(home: SchemaContext, universe: Universe): DefaultsResolution? =
        contextCachedDefaultsFor(home, universe)?.resolution

    /**
     * The memo entry of [contextResolutionFor]: the resolution, with the contributions of the build and the authority
     * order that it folded ([CachedContextDefaults]). The memo is keyed by the context, the identity of [universe] and
     * a fingerprint, and its value is composed again only for another universe or another fingerprint, or after the
     * memo is cleared.
     *
     * Deliberate: the function returns the entry that its own check of freshness gave. With a second read of the memo
     * by key, the read could find an entry that another thread had stored under another [Universe] meanwhile. The
     * caller would then pair the resolution of one universe with the contributions of another. The read could also
     * find nothing after an invalidation, and the guard of a rename against a read-only preset would then find no
     * definition site.
     */
    private fun contextCachedDefaultsFor(home: SchemaContext, universe: Universe): CachedContextDefaults? {
        val hostUris = declaredDefaultsHostUris(home)
        if (hostUris.isEmpty()) return null
        contextResolutionHook?.invoke()

        // The live descriptor of each applied plugin in the build tree, from which its defaults compose, so that a
        // projected default leads to the file that the author edits. A plugin with no source in the workspace has
        // none, and `pluginContributions` reads its text in the manifest. The revisions of the sources are part of
        // the fingerprint, so an edit of one composes the context again.
        val pluginSources = home.declaredPluginDefaults().map { it to pluginSourceUriFor(it.pluginId, home) }
        // The generation of the context leads the fingerprint, and the rest are facts of the files. A manifest commit
        // can change the hosts, the plugins and their defaults in the manifest with no file changed. `Universe` keeps
        // its identity when its members and their revisions are the same (`UniverseCache`). A request thread
        // that computes here with the context from before a commit then stores its entry under the old generation,
        // which no later reader asks for. The commit clearing the memo does not prevent that write, since the request
        // thread can store after the clear.
        val fingerprint = home.gen to (
            hostUris.map { it to revisionStamp(it) } +
                pluginSources.mapNotNull { (_, uri) -> uri?.let { it to revisionStamp(it) } }
            )

        return caches.defaults.getOrCompute(home.id, universe, fingerprint) {
            // The settings layer, from the build's settings scripts. `contributionsFor` reads the `defaults` and the
            // `presets` slots of a host together (`docs/specs/presets-spec.md` §9).
            val settingsContribs = ArrayList<Contribution>()
            for (hostUri in hostUris) {
                val (docName, parsed) = parsedFor(hostUri) ?: continue
                settingsContribs += DefaultsComposer.contributionsFor(docName, parsed.file, universe.registry, settingsLayer, settingsAuthor)
            }

            // The plugin layer, from the defaults of the plugins that the build applies, over the authority order that
            // their declarations give (`docs/specs/presets-spec.md` §15.1), as a build composes them.
            val (pluginContribs, authority) = pluginContributions(home, pluginSources, universe.registry, scratchRootFor(home))

            val contributions = settingsContribs + pluginContribs
            // Deliberate: `resolve`, and not `buildEnvironment`, so that the resolution carries the layers and the
            // authority order that a `PresetResolver` reads. With no contribution, `resolve` returns an empty
            // resolution at once.
            val resolution = DefaultsComposer.resolve(contributions, gradleLayers, authority, universe.registry)
            CachedContextDefaults(resolution, contributions, authority)
        }
    }

    private fun contextDefaultsFor(home: SchemaContext, universe: Universe): DefaultsEnvironment =
        contextResolutionFor(home, universe)?.environment ?: DefaultsEnvironment.EMPTY

    /**
     * The presets of [home] ([contextResolutionFor]), empty for a context with no defaults host or with no `presets`
     * slot.
     */
    private fun contextPresetsFor(home: SchemaContext, universe: Universe): PresetTable =
        contextResolutionFor(home, universe)?.presets ?: PresetTable.EMPTY

    /**
     * The [DefaultsResolution] that the evaluation of [doc] projects. A project-layer host is a `build.gradle.xdl` with
     * `defaults [ … ]` or `presets [ … ]` slots of its own. It folds its slots over the settings and plugin layers of
     * its build, as a build evaluates a project. Every other config takes the resolution of the build
     * ([contextResolutionFor]). The fold reuses the contributions and the authority order of the build, reads only the
     * slots of [doc], and runs once per text ([CoordinatorCaches.projectDefaults]).
     */
    private fun projectedResolutionFor(home: SchemaContext, universe: Universe, doc: Document): DefaultsResolution? {
        val cached = contextCachedDefaultsFor(home, universe) ?: return null
        val buildResolution = cached.resolution
        if (!isProjectHost(doc.uri, home)) return buildResolution
        val parsed = doc.xdlParse as? ParseResult.Valid ?: return buildResolution
        // Hover, completion and goto read again the fold that the evaluation made on the writer.
        return caches.projectDefaults.getOrCompute(doc.uri, universe, cached to doc.text) {
            projectResolutionHook?.invoke()
            val projectContribs = DefaultsComposer.contributionsFor(doc.uri, parsed.file, universe.registry, projectLayer, projectAuthor)
            if (projectContribs.isEmpty()) {
                buildResolution
            } else {
                DefaultsComposer.resolve(cached.buildContribs + projectContribs, gradleLayers, cached.authority, universe.registry)
            }
        }
    }

    private fun projectedDefaultsFor(home: SchemaContext, universe: Universe, doc: Document): DefaultsEnvironment =
        projectedResolutionFor(home, universe, doc)?.environment ?: contextDefaultsFor(home, universe)

    private fun projectedPresetsFor(home: SchemaContext, universe: Universe, doc: Document): PresetTable =
        projectedResolutionFor(home, universe, doc)?.presets ?: contextPresetsFor(home, universe)

    /** Whether [uri] is a project-layer defaults host: a `build.gradle.xdl` under the root of such a host of [home]. */
    private fun isProjectHost(uri: String, home: SchemaContext): Boolean {
        val path = Uris.normalizedPath(uri) ?: return false
        return home.declaredDefaultsHosts().any { host ->
            host.layer == LAYER_PROJECT && path.fileName?.toString() == host.glob && path.startsWith(host.root)
        }
    }

    /**
     * The defaults of only the `defaults [ … ]` and `presets [ … ]` slots of [doc], read for their errors and warnings
     * and never projected. A context with no defaults host projects nothing ([contextResolutionFor]), and the slots of
     * its documents are still checked against the schema, document by document. The errors are those of a head, a
     * key, a property or a closure (`docs/specs/presets-spec.md` §8). The warnings are the conflicts that need no other
     * document, within one slot or between two presets of one name. The environment is empty when [doc] has no slot.
     *
     * Only the diagnostics are read, never a label of the projection, so the settings layer stands for any layer.
     */
    private fun ownDefaults(doc: Document, universe: Universe): DefaultsEnvironment {
        val parsed = doc.xdlParse as? ParseResult.Valid ?: return DefaultsEnvironment.EMPTY
        val inputs = DefaultsComposer.extract(doc.uri, parsed.file, universe.registry)
        val presetInputs = DefaultsComposer.extractPresets(doc.uri, parsed.file, universe.registry)
        if (inputs.isEmpty() && presetInputs.isEmpty()) return DefaultsEnvironment.EMPTY
        return DefaultsComposer.resolve(universe.registry, inputs, settingsLayer.label, presetInputs).environment
    }
    // endregion

    // region Plugin-authoring overlay
    // A plugin's descriptor, edited in its plugin-sources context, has no defaults host. Its defaults compose with
    // those of the plugins it declares, as the plugin's build composes them (`docs/specs/presets-spec.md` §15).

    /** Whether [uri] is the descriptor of a plugin, homed in its plugin-sources context ([DescriptorRole.homedIn]). */
    private fun isPluginSourceDescriptor(uri: String, home: SchemaContext): Boolean =
        DescriptorRole.homedIn(uri, home) != null

    /**
     * The descriptor role of [uri], for the walks that run over every `.xdl` ([AstWalk.ruleListsOf],
     * [AstWalk.presetEntriesOf]). A descriptor homed in its plugin-sources context has one, and so does the descriptor
     * of a binary dependency opened from the derived tree. An ordinary config headed `plugin { … }` has none.
     */
    private fun descriptorRoleOf(uri: String, home: SchemaContext): DescriptorRole? =
        DescriptorRole.homedIn(uri, home) ?: DescriptorRole.derived(docClassOf(uri))

    /**
     * The descriptors that a descriptor homed in [home] can declare, by plugin id, except [ownId]: those of its
     * siblings and those of its dependencies (`docs/specs/presets-spec.md` §15.1). The siblings are in a source
     * directory of [home]. The dependencies are those in the directories of the members of [home], and the
     * [DescriptorRef]s of the binary dependencies and of the dependencies with no schema.
     *
     * The scan of a directory does not recurse, and no dependency's own `library` selectors are read. The producer
     * builds the `library` selectors from the runtime classpath, which Gradle resolves transitively
     * (`SchemaSourcesModelBuilder` in `xdl-tooling-builders`), so the members cover every dependency that the
     * producer resolves into a member.
     *
     * The map holds every such descriptor, declared or not, since the check of visibility reads the names that each
     * defines. [pluginAuthoringResolutionFor] takes the descriptors that it composes from the map. An open buffer takes
     * precedence over its file. A descriptor that does not parse is left out, since the build of its plugin checks it.
     *
     * When two sources give one id, the first wins, in this order: a source directory, the directories of the members,
     * the [DescriptorRef]s. A source directory first is what `docs/specs/presets-spec.md` §15.1 states, and the order
     * of the other two is not recorded.
     */
    private fun reachableSiblingDescriptors(
        home: SchemaContext,
        universe: Universe,
        ownId: String,
        owner: DescriptorRole,
    ): Map<String, PluginAuthoring.SiblingDescriptor> {
        val out = LinkedHashMap<String, PluginAuthoring.SiblingDescriptor>()

        // 1. The siblings in a source directory
        scanXdlSiblingsInto(out, home.schemaSourceDirs().distinct(), ownId, universe, owner)

        // 2. The directories of the members
        val libDirs = home.manifest?.members.orEmpty()
            .mapNotNull { Uris.normalizedPath(it.uri)?.parent }
            .distinct()
        scanXdlSiblingsInto(out, libDirs, ownId, universe, owner)

        // 3. The descriptor references
        // A binary dependency has no directory to scan, and a dependency with no schema has no member that gives one.
        // Each is a file on disk, read through the same memo as a sibling.
        for (ref in home.declaredDescriptorMembers()) {
            if (ref.pluginId == ownId || ref.pluginId in out) continue
            val path = Uris.normalizedPath(ref.uri) ?: continue
            resolveSiblingDescriptor(ref.pluginId, path, universe, DescriptorRole.of(ref))?.let { out[ref.pluginId] = it }
        }
        return out
    }

    /**
     * The revision of a file in the fingerprints of this class: the URI and the version of [openUri] when it is open.
     * Else it is the time [path] was last modified, or null when [path] is unreadable. An edit not saved then changes
     * the fingerprint, as a write does.
     */
    private fun revisionStamp(openUri: String?, path: Path?): Any? =
        if (openUri != null) openUri to documentStore.get(openUri)?.version
        else path?.let { p -> runCatching { Files.getLastModifiedTime(p).toMillis() }.getOrNull() }

    /** [revisionStamp] of [uri], canonical or not, open or not. */
    private fun revisionStamp(uri: String): Any? =
        revisionStamp(documentStore.byCanonical(Uris.canonicalUri(uri)), Uris.toPath(uri))

    /**
     * The document name and the parse of [uri], canonical or not, read from its open buffer, else from disk, or null
     * when no text is read or it does not parse. Every reader in this class that takes a defaults host or a descriptor
     * by its URI reads it here. The document name is the URI under which the buffer is open, else [uri]. A diagnostic
     * then reaches the file that the user has open, and not its canonical form.
     */
    private fun parsedFor(uri: String): Pair<String, ParseResult.Valid>? {
        val openUri = documentStore.byCanonical(Uris.canonicalUri(uri))
        if (openUri != null) {
            val parsed = documentStore.get(openUri)?.xdlParse as? ParseResult.Valid ?: return null
            return openUri to parsed
        }
        val text = readFromDisk(uri) ?: return null
        val parsed = xdl.data.Parser.parse(uri, text) as? ParseResult.Valid ?: return null
        return uri to parsed
    }

    /**
     * The descriptor of [pluginId] at [path], or null when it is unreadable or does not parse
     * ([reachableSiblingDescriptors]). It is read from the open buffer, else from disk, and memoized by its canonical
     * path, the identity of [universe] and its revision ([CoordinatorCaches.siblingDescriptors]). The plugin id is the
     * file name for a descriptor found in a directory. For a [DescriptorRef], the manifest gives it, since the file of
     * a binary dependency's descriptor is named after its mangled document name
     * (`docs/specs/multiverse-manifest.md` §4.3).
     */
    private fun resolveSiblingDescriptor(
        pluginId: String,
        path: Path,
        universe: Universe,
        role: DescriptorRole,
    ): PluginAuthoring.SiblingDescriptor? {
        val canonical = Uris.canonicalUri(Uris.toUri(path))
        val openUri = documentStore.byCanonical(canonical)
        val stamp = revisionStamp(openUri, path)
        return caches.siblingDescriptors.getOrCompute(canonical, universe, stamp) {
            val (docName, parsed) = parsedFor(canonical) ?: return@getOrCompute null
            PluginAuthoring.SiblingDescriptor(
                pluginId = pluginId,
                documentName = docName,
                file = parsed.file,
                sourceMap = parsed.sourceMap,
                presetInputs = DefaultsComposer.extractPresets(
                    docName, parsed.file, universe.registry, ReactionBinding.descriptorHost(role, universe.registry),
                ),
                declaredIds = PluginAuthoring.declaredPluginIds(parsed.file),
            )
        }
    }

    /** The `.xdl` files directly under [dir], memoized by [CoordinatorCaches.siblingListing]. */
    private fun listXdlSiblings(dir: Path): List<Path> =
        caches.siblingListing(dir) {
            runCatching {
                Files.list(dir).use { s ->
                    s.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".xdl") }.toList()
                }
            }.getOrDefault(emptyList())
        }

    /**
     * Adds to [out] the descriptor of each `.xdl` file directly under [dirs], except [ownId] and the ids that [out]
     * holds already, the first source winning ([reachableSiblingDescriptors]). Each file found is a descriptor in the
     * role that [owner] gives its siblings ([DescriptorRole.siblingOf]).
     */
    private fun scanXdlSiblingsInto(
        out: LinkedHashMap<String, PluginAuthoring.SiblingDescriptor>,
        dirs: List<Path>,
        ownId: String,
        universe: Universe,
        owner: DescriptorRole,
    ) {
        for (dir in dirs) {
            for (path in listXdlSiblings(dir)) {
                val id = ReactionBinding.pluginIdOfFileName(path.fileName.toString())
                if (id == ownId || id in out) continue
                resolveSiblingDescriptor(id, path, universe, DescriptorRole.siblingOf(owner))?.let { out[id] = it }
            }
        }
    }

    /** The ids of [reachableSiblingDescriptors], sorted, which completion offers in a `plugins [ … ]` list. */
    private fun reachableSiblingIds(home: SchemaContext, universe: Universe, ownId: String, owner: DescriptorRole): List<String> =
        reachableSiblingDescriptors(home, universe, ownId, owner).keys.sorted()

    /**
     * The open descriptors, other than [definingUri], that depend on the descriptor at [definingUri]: those that reach
     * its directory ([reachesSiblingDirectory]) and declare its plugin id in their `plugins [ … ]` list. A closed
     * descriptor is left out, as in [refreshPluginConsumers].
     *
     * A descriptor that does not declare the plugin is left out, also when its composition holds the plugin's presets
     * through another plugin that it declares. A reference from it is the visibility error of
     * `docs/specs/presets-spec.md` §15.1, and not a reference to the plugin's presets.
     */
    private fun pluginSourceDependentsOf(definingUri: String, definingHome: SchemaContext): List<Document> {
        if (!isPluginSourceDescriptor(definingUri, definingHome)) return emptyList()
        val definingDir = Uris.normalizedPath(definingUri)?.parent ?: return emptyList()
        val ownId = Uris.normalizedPath(definingUri)?.fileName?.toString()?.let(ReactionBinding::pluginIdOfFileName) ?: return emptyList()
        val definingCanonical = Uris.canonicalUri(definingUri)
        val out = mutableListOf<Document>()
        for (openUri in documentStore.openUris()) {
            if (Uris.canonicalUri(openUri) == definingCanonical) continue
            val openDoc = documentStore.get(openUri) ?: continue
            if (!isXdl(openDoc)) continue
            val otherHome = contexts.home(openUri)
            if (!isPluginSourceDescriptor(openUri, otherHome)) continue
            if (!reachesSiblingDirectory(otherHome, definingDir)) continue
            val parsed = openDoc.xdlParse as? ParseResult.Valid ?: continue
            if (PluginAuthoring.declaredPluginIds(parsed.file).none { it.id == ownId }) continue
            out += openDoc
        }
        return out
    }

    /**
     * The references to the preset [name] among the descriptors of plugins, with its definition when
     * [includeDeclaration] is true (`docs/specs/presets-spec.md` §15). Find-references calls it at a preset in the open
     * descriptor [uri] ([PresetSupport.CursorHit]). [uri] may define the preset or refer to it. Either way, the
     * authoring resolution of [uri] ([pluginAuthoringResolutionFor]) gives the [PresetLayer] of [name], whose range is
     * the key that defines it, the target of goto too.
     *
     * The references are those written in [uri], and those written in each dependent of the defining descriptor
     * ([pluginSourceDependentsOf]), other than [uri]. [AstWalk.collectPresetInvocationSites] reads each from the AST,
     * and not from the provenance of the projection, since a rule body that holds only containers leaves no provenance
     * on a property.
     *
     * The result is empty when [uri] is not the descriptor of a plugin or is not open, or when [name] has no live
     * entry in its table. A poisoned entry, for example, has no single definition.
     */
    private fun pluginSourcePresetSites(
        uri: String,
        home: SchemaContext,
        name: String,
        includeDeclaration: Boolean,
    ): List<Location> {
        if (!isPluginSourceDescriptor(uri, home)) return emptyList()
        val doc = documentStore.get(uri) ?: return emptyList()
        val universe = home.universe
        val authoring = pluginAuthoringResolutionFor(doc, home, universe) ?: return emptyList()
        val entry = authoring.resolution.presets[name] as? PresetLayer ?: return emptyList()
        val locations = LocationResolver()
        val out = mutableListOf<Location>()
        if (includeDeclaration) {
            locations(entry.documentName, entry.loc, entry.endLoc)?.let { out += it }
        }
        (doc.xdlParse as? ParseResult.Valid)?.let { parsed ->
            AstWalk.collectPresetInvocationSites(
                parsed.file, descriptorRoleOf(uri, home), name, uri, parsed.sourceMap, universe.registry, universe.index,
                authoring.resolution.presets, out,
            )
        }
        val definingUri = entry.documentName
        val definingHome = contexts.home(definingUri)
        for (dependent in pluginSourceDependentsOf(definingUri, definingHome)) {
            if (Uris.canonicalUri(dependent.uri) == Uris.canonicalUri(uri)) continue // its references are read above
            val depHome = contexts.home(dependent.uri)
            val depAuthoring = pluginAuthoringResolutionFor(dependent, depHome, depHome.universe) ?: continue
            (dependent.xdlParse as? ParseResult.Valid)?.let { depParsed ->
                AstWalk.collectPresetInvocationSites(
                    depParsed.file, descriptorRoleOf(dependent.uri, depHome), name, dependent.uri, depParsed.sourceMap,
                    depHome.universe.registry, depHome.universe.index, depAuthoring.resolution.presets, out,
                )
            }
        }
        return out.distinct()
    }

    /**
     * Whether [ctx] is a value position of the `plugins` property of a top-level body, where completion in a descriptor
     * offers the ids of its siblings and dependencies ([pluginIdCompletionItems]). Only the root body of a descriptor
     * declares its plugins (`docs/specs/presets-spec.md` §15.1), and a property of that name in a nested body is
     * another property.
     *
     * TODO: Offer the ids only at an element of the list. Today the value before the `[` is such a position too. At
     * `plugins |`, completion offers only the quoted ids, and accepting one writes `plugins "q"`, which the
     * `[String]?` property does not take.
     */
    private fun isPluginsListPosition(ctx: CompletionContext): Boolean =
        ctx is CompletionContext.ValuePosition &&
            ctx.propertyName == ReactionBinding.PLUGINS_PROPERTY &&
            ctx.body is CompletionContext.TopLevelBody &&
            ctx.anonChain.isEmpty() &&
            // At a dotted name the position offers nothing, as a value of any plain type does, since a `[String]`
            // takes no qualified name.
            ctx.qualifiedPartial == null

    /** The completion items of the ids of [reachableSiblingIds] from the descriptor [uri], each inserted quoted. */
    private fun pluginIdCompletionItems(home: SchemaContext, universe: Universe, uri: String): List<CompletionItem> {
        val owner = DescriptorRole.homedIn(uri, home) ?: return emptyList()
        val ownId = Uris.normalizedPath(uri)?.fileName?.toString()?.let(ReactionBinding::pluginIdOfFileName) ?: return emptyList()
        return reachableSiblingIds(home, universe, ownId, owner).map { id ->
            CompletionItem(id).apply {
                kind = CompletionItemKind.Value
                insertText = "\"$id\""
                insertTextFormat = InsertTextFormat.PlainText
                detail = "plugin"
            }
        }
    }

    /**
     * The authoring resolution of [doc], a plugin's descriptor homed in its plugin-sources context [home]
     * (`docs/specs/presets-spec.md` §15). For the author of the plugin, no layer is above the plugin layer, so this
     * composition is the author's final table. It is null when [doc] does not parse, or is not homed in a
     * plugin-sources context.
     *
     * It folds, at the plugin layer, the contributions of [doc] and of every plugin in the transitive closure of its
     * `plugins [ … ]` list, as a build does (§15.1). The closure reads only [reachableSiblingDescriptors], which holds
     * the transitive dependencies already. The authority order is the reachability over the declared ids of each
     * descriptor ([AuthorityOrder.reachability]). The check of visibility ([PluginAuthoring.checkPresetVisibility])
     * reads every reachable descriptor, declared or not, and its errors are [CachedPluginAuthoring.visibilityErrors].
     *
     * The memo is keyed by [doc], the identity of [universe] and a fingerprint of the generation of [home] and the
     * revisions of [doc] and of each reachable descriptor. An edit of a descriptor that [home] does not reach then
     * keeps the entry.
     */
    private fun pluginAuthoringResolutionFor(doc: Document, home: SchemaContext, universe: Universe): CachedPluginAuthoring? {
        val ownRole = DescriptorRole.homedIn(doc.uri, home) ?: return null
        val parsed = doc.xdlParse as? ParseResult.Valid ?: return null
        val ownId = Uris.normalizedPath(doc.uri)?.fileName?.toString()?.let(ReactionBinding::pluginIdOfFileName) ?: return null
        val reachable = reachableSiblingDescriptors(home, universe, ownId, ownRole)

        // The generation of the context leads the fingerprint. The rest are facts of the files of `reachable`, so a
        // manifest change that changes which files are reachable changes them. The plugin id of a `DescriptorRef` is
        // not among them, since the manifest gives it beside the path. A commit that gives one file another id
        // changes the keys of `reachable`, which the closure and the check of visibility read. It changes no file, no
        // member and no revision. `Universe` then keeps its identity (`UniverseCache`), and the commit does not
        // clear this memo. With the generation, an entry from before the commit is never read again, also one that a
        // request thread stores after the commit.
        val fingerprint = home.gen to (
            listOf(doc.uri to doc.version) +
                reachable.values.map { it.documentName to revisionStamp(it.documentName) }
            )

        return caches.pluginAuthoring.getOrCompute(doc.uri, universe, fingerprint) {
            val ownHost = ReactionBinding.descriptorHost(ownRole, universe.registry)
            val ownPresetInputs = DefaultsComposer.extractPresets(doc.uri, parsed.file, universe.registry, ownHost)
            val ownDeclared = PluginAuthoring.declaredPluginIds(parsed.file)

            // The transitive closure of the declared ids, read from `reachable` only.
            val closure = LinkedHashMap<String, PluginAuthoring.SiblingDescriptor>()
            val dependsOnGraph = LinkedHashMap<ContributorId, MutableSet<ContributorId>>()
            dependsOnGraph.getOrPut(ContributorId(ownId)) { LinkedHashSet() } +=
                ownDeclared.map { ContributorId(it.id) }
            val queue = ArrayDeque(ownDeclared.map { it.id })
            val visited = LinkedHashSet<String>()
            while (queue.isNotEmpty()) {
                val id = queue.removeFirst()
                if (!visited.add(id)) continue
                val dep = reachable[id] ?: continue
                closure[id] = dep
                dependsOnGraph.getOrPut(ContributorId(id)) { LinkedHashSet() } +=
                    dep.declaredIds.map { ContributorId(it.id) }
                dep.declaredIds.forEach { queue.addLast(it.id) }
            }

            val contributions = ArrayList<Contribution>(1 + closure.size)
            contributions += DefaultsComposer.contributionsFor(
                doc.uri, parsed.file, universe.registry, pluginLayer, ContributorId(ownId), ownHost,
            )
            for (dep in closure.values) {
                contributions += DefaultsComposer.contributionsFor(
                    dep.documentName, dep.file, universe.registry, pluginLayer, ContributorId(dep.pluginId),
                    ReactionBinding.descriptorHost(DescriptorRole.siblingOf(ownRole), universe.registry),
                )
            }
            val resolution = DefaultsComposer.resolve(
                contributions, Layers.single(pluginLayer), AuthorityOrder.reachability(dependsOnGraph), universe.registry,
            )

            // The check of visibility allows the presets of the plugins declared directly, and names the owner of a
            // preset of any reachable descriptor (`docs/specs/presets-spec.md` §15.1).
            val directDependencies = ownDeclared.mapNotNull { d -> reachable[d.id]?.let { d.id to it } }.toMap()
            val ownerByName = LinkedHashMap<String, String>()
            presetNamesOf(ownPresetInputs).forEach { ownerByName.putIfAbsent(it, ownId) }
            for ((id, dep) in reachable) presetNamesOf(dep.presetInputs).forEach { ownerByName.putIfAbsent(it, id) }
            val visibilityErrors = PluginAuthoring.checkPresetVisibility(
                doc.uri, ownId, ownPresetInputs, directDependencies, ownerByName, universe.registry,
            )

            CachedPluginAuthoring(resolution, visibilityErrors)
        }
    }
    // endregion

    // region Plugin-layer defaults
    /**
     * The contributions of the plugins that the build applies, each paired with its live descriptor in [pluginSources],
     * and the authority order over their declarations.
     *
     * A plugin whose live descriptor parses contributes the `defaults [ … ]` and `presets [ … ]` slots of that file
     * ([collectPluginSource]). A projected default then leads to the file that the author edits. Any other plugin
     * contributes the `defaults` text of the manifest (`docs/specs/multiverse-manifest.md` §4.4), under the head
     * [PLUGIN_REHOST_HEAD], resolved against [registry] as a build resolves it. A blank text, or one that does not
     * parse, contributes nothing, since the build of the plugin checked it.
     *
     * [PluginDefaultsScratch.materialize] writes that text to a file under [scratchRoot], whose URI is the document
     * name of the contribution, so that a default from it leads to a file too. With no [scratchRoot], or after a failed
     * write, the document name is a label that leads nowhere, and the evaluation is the same.
     *
     * [PluginDefaultsScratch.pruneStale] first deletes the file of each plugin that the build no longer applies. This
     * function runs at each edit of the context's defaults host, whose revision is in the fingerprint of
     * [contextCachedDefaultsFor]. For that reason, the prune runs only when the set of plugins differs from that of the
     * last prune ([CoordinatorCaches.lastPrunedLiveIds]).
     *
     * A plugin with a live descriptor takes its authority from the `plugins [ … ]` list of that descriptor
     * ([PluginAuthoring.declaredPluginIds]), and any other plugin from the ids of the manifest. A declared id of a
     * plugin that the build does not apply is kept, and [AuthorityOrder.reachability] reads it as a leaf. A plugin
     * whose two sets of ids differ is reported once per context and generation ([warnIfPluginAuthorityMayBeStale]).
     *
     * Deliberate: the list of a live descriptor, and not [PluginDefault.dependsOn], the list at the last sync
     * (`docs/specs/presets-spec.md` §15.1).
     */
    private fun pluginContributions(
        home: SchemaContext,
        pluginSources: List<Pair<PluginDefault, String?>>,
        registry: SchemaRegistry,
        scratchRoot: Path?,
    ): Pair<List<Contribution>, AuthorityOrder> {
        if (pluginSources.isEmpty()) return emptyList<Contribution>() to AuthorityOrder.NONE
        if (scratchRoot != null) {
            val liveIds = pluginSources.mapTo(HashSet()) { (pd, _) -> pd.pluginId }
            if (caches.lastPrunedLiveIds[scratchRoot] != liveIds) {
                PluginDefaultsScratch.pruneStale(scratchRoot, liveIds)
                caches.lastPrunedLiveIds[scratchRoot] = liveIds
            }
        }
        val contribs = ArrayList<Contribution>()
        val graph = LinkedHashMap<ContributorId, MutableSet<ContributorId>>()
        val staleDisagreements = ArrayList<String>()
        for ((pd, sourceUri) in pluginSources) {
            val author = ContributorId(pd.pluginId)
            // A live descriptor that parses takes the place of the manifest's text, also when it holds no slot. A
            // default removed, edited or added since the last sync then shows at once.
            val live = sourceUri?.let { collectPluginSource(it, pd, registry, pluginLayer, author) }
            val fallback = live?.contributions ?: run {
                if (pd.defaults.isBlank()) return@run emptyList<Contribution>()
                val body = "$PLUGIN_REHOST_HEAD {\n${pd.defaults}\n}\n"
                val docName = materializedDocNameFor(scratchRoot, pd.pluginId, body)
                    ?: "${pd.pluginId} (plugin defaults)"
                val parsed = xdl.data.Parser.parse(docName, body) as? ParseResult.Valid
                    ?: return@run emptyList<Contribution>()
                DefaultsComposer.contributionsFor(docName, parsed.file, registry, pluginLayer, author)
            }
            contribs += fallback

            val wireIds = pd.dependsOn.toSet()
            val liveIds = live?.declaredIds?.mapTo(LinkedHashSet<String>()) { it.id }
            graph[author] = (liveIds ?: wireIds).mapTo(LinkedHashSet()) { ContributorId(it) }
            if (liveIds != null && liveIds != wireIds) staleDisagreements += pd.pluginId
        }
        warnIfPluginAuthorityMayBeStale(home, staleDisagreements)
        return contribs to AuthorityOrder.reachability(graph)
    }

    /**
     * Tells the client ([warnSyncMayBeStale]), once per context and generation, of the plugins in [disagreeing], whose
     * live `plugins [ … ]` list holds other ids than the manifest of the last sync
     * (`docs/specs/presets-spec.md` §15.1). The ids are compared as sets, since their order has no meaning.
     * [pluginContributions] orders the defaults by the live lists, but the plugins that the build applies, and those
     * that each implies, may be out of date in the manifest.
     *
     * One message names every such plugin. Every manifest load clears the warned generations
     * ([CoordinatorCaches.clearWarnedGenerations]), and a rebuild keeps only those that are live, as for
     * [warnIfSyncMayBeStale].
     */
    private fun warnIfPluginAuthorityMayBeStale(home: SchemaContext, disagreeing: List<String>) {
        if (disagreeing.isEmpty()) return
        if (!caches.shouldWarnStaleAuthority(home.id, home.gen)) return
        // This report is of a state that the server finds, and not of a change on disk; see
        // `docs/specs/language-server.md` §8.
        warnSyncMayBeStale(
            SyncStaleness.PLUGINS_CHANGED, root = null, uri = null, plugins = disagreeing, onDisk = false,
            first = true,
            "xdl: plugin(s) ${disagreeing.joinToString(", ")} declare a 'plugins [ … ]' list that " +
                "disagrees with the last sync's manifest for '${home.displayName}' — the editor already " +
                "orders their defaults by the live declarations, but the synced plugin roster and " +
                "implication set may be stale. Re-run `xdl-gradle-sync sync` and the server will pick " +
                "the new manifest up automatically.",
        )
    }

    /**
     * The document name that [PluginDefaultsScratch.materialize] gives [body], the text of [pluginId] under
     * [scratchRoot], memoized by [CoordinatorCaches.lastMaterializedBody]. It writes nothing when [body] equals the
     * text of the last write.
     */
    private fun materializedDocNameFor(scratchRoot: Path?, pluginId: String, body: String): String? {
        if (scratchRoot == null) return null
        val key = scratchRoot to pluginId
        caches.lastMaterializedBody[key]?.let { (lastBody, lastDocName) -> if (lastBody == body) return lastDocName }
        val docName = PluginDefaultsScratch.materialize(scratchRoot, pluginId, body)
        caches.lastMaterializedBody[key] = body to docName
        return docName
    }

    /**
     * The root of the build under which [PluginDefaultsScratch] writes the files for [home], or null when its manifest
     * has no `config` selector. It is the root of the first such selector. A manifest that lists the plugins of a build
     * is that of a build-scripts universe (`docs/specs/multiverse-manifest.md` §4.4), which has a `config` selector.
     *
     * Deliberate: the root comes from the manifest, and not from the workspace folder of a document, as for the other
     * overload of this function. [contextCachedDefaultsFor] calls it, where no document of a request gives a URI.
     */
    private fun scratchRootFor(home: SchemaContext): Path? =
        home.manifest?.selectors?.filterIsInstance<FileSelector.ConfigScripts>()?.firstOrNull()?.rootDir

    /**
     * The canonical URI of the live descriptor of [pluginId], which [home] applies, open or on disk, or null for a
     * plugin whose source is not in the workspace. A descriptor lies in the source directory of a plugin-sources
     * context, whose `source` selector claims it (`docs/specs/multiverse-manifest.md` §4.2).
     *
     * The directories of the members of [home] come first. Two builds that ship one plugin id then give the descriptor
     * of the build whose schemas [home] reads. The source directories of every context come next, for a layout that the
     * members do not show. Each lookup of the defaults of [home] calls this function, for the fingerprint, and the
     * first scan reads only the directories of the members.
     */
    private fun pluginSourceUriFor(pluginId: String, home: SchemaContext): String? {
        val fileName = "$pluginId.xdl"
        val openCanonical = documentStore.canonicalOpenUris()
        fun resolveIn(dir: Path): String? {
            val candidate = dir.resolve(fileName)
            val uri = Uris.canonicalUri(Uris.toUri(candidate))
            return if (uri in openCanonical || Files.isRegularFile(candidate)) uri else null
        }
        val homeDirs = home.manifest?.members.orEmpty()
            .mapNotNull { Uris.normalizedPath(it.uri)?.parent }
            .distinct()
        for (dir in homeDirs) resolveIn(dir)?.let { return it }
        for (ctx in contexts.all()) {
            for (dir in ctx.schemaSourceDirs()) resolveIn(dir)?.let { return it }
        }
        return null
    }

    /**
     * What [pluginContributions] reads of the live descriptor of one plugin, from one parse ([collectPluginSource]).
     */
    private class LivePluginSource(
        /** The contributions of the `defaults [ … ]` and `presets [ … ]` slots (`docs/specs/presets-spec.md` §9). */
        val contributions: List<Contribution>,
        /** The ids of the `plugins [ … ]` list, which give the authority order (`docs/specs/presets-spec.md` §15.1). */
        val declaredIds: List<PluginAuthoring.DeclaredPluginId>,
    )

    /**
     * The contributions and the declared plugin ids of the live descriptor of [plugin] at [sourceUri], or null when it
     * is unreadable or does not parse. The descriptor is read from the open buffer, else from disk. The contributions
     * carry the URI under which the descriptor is open, or its path, so that hover and goto lead from a projected
     * default to it.
     *
     * The descriptor is read as a descriptor because it is the source of an applied plugin
     * ([DescriptorRole.appliedSourceOf]), and against the host of that role ([ReactionBinding.descriptorHost]).
     *
     * Deliberate: the slots are read in place, and not under a new head as the text of the manifest is. A root
     * elsewhere that shares the block name `plugin` then takes no rule from it, and no range into the file moves.
     */
    private fun collectPluginSource(
        sourceUri: String,
        plugin: PluginDefault,
        registry: SchemaRegistry,
        layer: LayerId,
        contributor: ContributorId,
    ): LivePluginSource? {
        val (docName, parsed) = parsedFor(sourceUri) ?: return null
        val contributions = DefaultsComposer.contributionsFor(
            docName, parsed.file, registry, layer, contributor,
            ReactionBinding.descriptorHost(DescriptorRole.appliedSourceOf(plugin), registry),
        )
        return LivePluginSource(contributions, PluginAuthoring.declaredPluginIds(parsed.file))
    }
    // endregion

    // region Dirty contexts, counters and withdrawals
    /**
     * The contexts whose universes are older than the pool. Each change of a document marks the contexts that contain
     * it ([markDirtyFor]), and [rebuildDirtyAndReevaluate] rebuilds them in one batch. Only the writer reads and writes
     * this set.
     *
     * Deliberate: a rebuild that does not wait for the debounce rebuilds the whole set, and not only the contexts of
     * its event. Its caller may have cancelled the pending debounce ([rebuildDebouncer]), and a narrower rebuild would
     * then leave the mark of another context with no rebuild to come.
     */
    private val dirtyContexts = LinkedHashSet<String>()

    /**
     * The count of the rebuilds that found dirty contexts, for the tests of this module. A test checks with it that
     * edits reach the rebuild through the debouncer. The writer writes it, and it is `@Volatile` so that a test thread
     * reads the last value after [awaitIdle].
     */
    @Volatile
    internal var rebuildBatchCount: Int = 0
        private set

    /**
     * The count of the evaluations of a `.xdl` that [XdlEvalPrep.evaluate] ran, for the tests of this module. It counts
     * the evaluations on the pool, the synchronous ones of a pull, and those of an export or a server extension. A test
     * checks with it that one validation runs one evaluation ([ServerEnvironment.pullOwnsEvaluation]).
     *
     * Deliberate: an atomic, and not a `@Volatile` as [rebuildBatchCount] is, since the threads of the pool write it as
     * well as the writer.
     */
    private val xdlEvalCounter = AtomicInteger(0)

    internal val xdlEvalCount: Int get() = xdlEvalCounter.get()

    private fun markDirtyFor(uri: String) {
        val containing = contexts.containing(uri)
        if (containing.isEmpty()) dirtyContexts += ContextSet.FALLBACK_ID
        else containing.forEach { dirtyContexts += it.id }
    }

    /**
     * Withdraws what the evaluations of the closed config [uri] left: its state of generations, its cached tree and its
     * published diagnostics. A config claimed no more, a deleted file and a superseded spelling of a URI are withdrawn
     * here.
     */
    private fun withdrawPublished(uri: String) {
        caches.onConfigWithdrawn(uri)
        publisher.clear(uri)
    }

    /**
     * Evicts every pooled document that [drop] accepts and that is not open, with its diagnostics, for a commit that
     * leaves it unclaimed or a folder removed. An open document stays, since its buffer holds its text.
     */
    private inline fun evictPooled(drop: (String) -> Boolean) {
        for (uri in documentPool.knownUris().toList()) {
            if (documentStore.get(uri) != null) continue
            if (!drop(uri)) continue
            markDirtyFor(uri)
            documentPool.remove(uri)
            publisher.clear(uri)
        }
    }
    // endregion

    // region Multiverse manifest transport
    // The universes of the manifest contexts come from the files that the sync writes under each build's `.gradle/xdl/`
    // (`docs/specs/multiverse-manifest.md`). A load reads local files, and runs on the writer before the evaluations it
    // informs, since the scan of the folders runs before the first `didOpen`. With no manifest, the fallback universe
    // of the git or glob scan serves.

    @Volatile
    private var lastWorkspaceFolderUris: List<String> = emptyList()

    /**
     * The server's watch of the manifests ([ManifestWatcher]), which starts its thread when a workspace folder arrives.
     * A reload of the same content rebuilds nothing, so the watch costs a read where the client's watcher works too. It
     * is the only trigger but the `xdl.refreshSchemas` command where that watcher does not work, since IntelliJ reports
     * no write to `.gradle` by another process, and the warm socket server has no client.
     */
    private val manifestWatcher = ManifestWatcher(logger, manifestWatchIntervals) {
        submitIgnoringShutdown { loadManifests() }.getOrThrow()
    }

    /**
     * Sets [lastWorkspaceFolderUris], and the folders that [manifestWatcher] watches with them. No other function sets
     * the folders, so that the watch follows each change. A folder with no local path, of a scheme other than
     * `file`, gives no directory to watch, as [loadManifestsOnWriter] skips it.
     */
    private fun setWorkspaceFolderUris(uris: List<String>) {
        val hadNone = lastWorkspaceFolderUris.isEmpty()
        lastWorkspaceFolderUris = uris
        manifestWatcher.watch(uris.mapNotNull { Uris.toPath(it) })
        // A schema closed with no folder was kept, since no workspace was there to judge it against.
        if (hadNone && uris.isNotEmpty()) resettleClosedSchemas()
    }

    /**
     * Queues [loadManifestsOnWriter] on the writer, for a caller off the writer: the `xdl.refreshSchemas` command and
     * [manifestWatcher].
     */
    fun loadManifests() {
        writer.execute { loadManifestsOnWriter() }
    }

    /**
     * Loads the latest manifest of each workspace folder, and commits its universes as the folder's partition. It runs
     * on the writer. An empty list commits an empty partition, for a manifest gone or a folder removed since the last
     * load, and the routing then falls back to the fallback context. A load of the same content rebuilds nothing, since
     * the fingerprints of the members do not change.
     */
    private fun loadManifestsOnWriter() {
        // The claims of a folder's manifest leave with the folder, since no later load commits its partition again.
        // They are cleared by the id that they were committed under.
        val current = lastWorkspaceFolderUris.mapNotNullTo(HashSet()) { Uris.toPath(it)?.let(::partitionIdFor) }
        for (gone in loadedPartitions - current) {
            loadedPartitions -= gone
            applyManifestsOnWriter(gone, emptyList())
        }
        if (lastWorkspaceFolderUris.isEmpty()) {
            logger.info("multiverse: no workspace folder / inferred root yet — nothing to load")
            // The callers do not rebuild before the load, so the marks they left are rebuilt here. A removed folder
            // that leaves no folder still rebuilds the fallback universe without its schemas. With no mark, the call
            // does nothing.
            rebuildDirtyAndReevaluate()
            return
        }
        var committed = false
        for (folderUri in lastWorkspaceFolderUris) {
            val root = Uris.toPath(folderUri) ?: continue
            var failures = 0
            // The load names the generation it read, so nothing here re-lists the manifest directory.
            val loaded = MultiverseLoader.loadUniverses(root) { failures++; logger.warn(it) }
            if (loaded.manifest == null) {
                logger.info(
                    "multiverse: no manifest under ${ManifestLayout.lspDir(root.toFile())} — serving the " +
                        "git/glob fallback. Run `xdl-gradle-sync sync $root` (the build root must be this folder).",
                )
            } else {
                logger.info(
                    "multiverse: ${loaded.manifest.fileName} → ${loaded.universes.size} universe(s) under $root" +
                        (if (failures > 0) " ($failures failed — see warnings)" else "") +
                        loaded.universes.joinToString("") {
                            "\n  · ${it.kind} '${it.displayName}': ${it.selectors.size} selector(s), " +
                                "${it.members.size} member(s)" +
                                // The applied plugins, so that one line of the log shows both that the server
                                // reloaded and which plugin-layer defaults it serves. Without them, the line of a
                                // reload from an old manifest reads like that of a new one.
                                pluginDefaultsSuffix(it)
                        },
                )
            }
            val partitionId = partitionIdFor(root)
            applyManifestsOnWriter(partitionId, loaded.universes)
            if (loaded.universes.isEmpty()) loadedPartitions -= partitionId else loadedPartitions += partitionId
            committed = true
            // A universe that fails to load, as a missing, malformed or newer file does, leaves no context to carry a
            // diagnostic. One message per load tells of the failures, which only the log would hold otherwise. Each
            // reload shows it again while the failure persists.
            if (failures > 0) {
                window.showMessage(
                    org.eclipse.lsp4j.MessageType.Warning,
                    "xdl: $failures schema universe(s) under $root failed to load — re-run " +
                        "xdl-gradle-sync (or upgrade the LSP for a newer format). See the log for details.",
                )
            }
        }
        // A folder with no local path commits no partition. When no folder has one, no commit ran, and the marks of
        // the caller, such as those of a removed folder's evictions, are rebuilt here, as with no folder above.
        if (!committed) rebuildDirtyAndReevaluate()
    }

    /** `, pluginDefaults=[id, …]` for a universe carrying an applied-plugin roster; empty otherwise. */
    private fun pluginDefaultsSuffix(universe: ContextManifest): String =
        if (universe.pluginDefaults.isEmpty()) ""
        else ", pluginDefaults=[${universe.pluginDefaults.joinToString { it.pluginId }}]"

    private fun partitionIdFor(root: Path): String = "multiverse:$root"

    /**
     * The partitions to which [loadManifestsOnWriter] committed universes, one per workspace folder whose manifest held
     * any. Only the writer reads and writes this set.
     */
    private val loadedPartitions = HashSet<String>()
    // endregion

    // region Client options and capabilities
    @Volatile
    private var semanticTokensEnabled: Boolean = false

    fun setSemanticTokensEnabled(enabled: Boolean) {
        semanticTokensEnabled = enabled
    }

    /**
     * Whether the server publishes none of the diagnostics of a read-only schema that a manifest supplies
     * (`readOnly`, `docs/specs/multiverse-manifest.md` §4.3), parse, R-class and W-class alike. The user did not write
     * such a schema, such as an extract of a plugin or a vendored library, and cannot fix it. An R-class failure
     * rooted in it is still reported, on each evaluated config of its context ([prepareXdlEval]).
     *
     * It depends on the writability of the member and on its supply by a manifest, and not on its role. For example,
     * the source of a substituted included build is a `Library` member of a consumer context. It is the user's own
     * file, and its diagnostics are published.
     */
    @Volatile
    private var suppressReadOnlySchemaDiagnostics: Boolean = true

    fun setSuppressReadOnlySchemaDiagnostics(enabled: Boolean) {
        suppressReadOnlySchemaDiagnostics = enabled
    }

    /**
     * Whether a rebuild also evaluates the closed configs that each rebuilt context claims, a `.gradle.xdl` or a
     * `<plugin-id>.xdl`. Such a config then shows its diagnostics from the load of the workspace on, and again when
     * its schemas change, without being opened. It is off by default, and then only an open config is evaluated. The
     * evaluation of a closed config stores no tree in the evaluation cache, which only the requests on an open document
     * read.
     */
    @Volatile
    private var eagerDiagnostics: Boolean = false

    fun setEagerDiagnostics(enabled: Boolean) {
        eagerDiagnostics = enabled
    }

    /**
     * Whether the server sends [SyncStaleness.SYNC_MAY_BE_STALE] in place of the warning of a stale sync, the
     * initialization option [SyncStaleness.OPTION].
     */
    @Volatile
    private var syncMayBeStaleNotification: Boolean = false

    fun setSyncMayBeStaleNotification(enabled: Boolean) {
        syncMayBeStaleNotification = enabled
    }

    @Volatile
    private var inlayHintClasses: Set<InlayHintProvider.Class> = emptySet()

    fun setInlayHintClasses(classes: Set<InlayHintProvider.Class>) {
        inlayHintClasses = classes
    }

    @Volatile
    private var inlayHintPreserveLocations: Boolean = false

    fun setInlayHintPreserveLocations(enabled: Boolean) {
        inlayHintPreserveLocations = enabled
    }

    @Volatile
    private var inlayHintTooltipFormat: InlayHintProvider.TooltipFormat =
        InlayHintProvider.TooltipFormat.PlainText

    fun setInlayHintTooltipFormat(format: InlayHintProvider.TooltipFormat) {
        inlayHintTooltipFormat = format
    }

    /**
     * Whether the client honors `workspace/inlayHint/refresh`, its `workspace.inlayHint.refreshSupport` capability. The
     * server sends no refresh only to a client that advertises `false`.
     *
     * Deliberate: a client that omits the capability counts as supporting it, unlike for
     * [semanticTokensRefreshSupported]. The reason for this default is not recorded.
     */
    @Volatile
    private var inlayRefreshSupported: Boolean = true

    fun setInlayRefreshSupported(supported: Boolean) {
        inlayRefreshSupported = supported
    }

    /**
     * Whether the client honors `workspace/semanticTokens/refresh`, its `workspace.semanticTokens.refreshSupport`
     * capability. A client that omits the capability counts as not supporting it, since LSP 3.17 allows the request
     * only to a client that advertises it. The refresh is a convenience and not a correction.
     */
    @Volatile
    private var semanticTokensRefreshSupported: Boolean = false

    fun setSemanticTokensRefreshSupported(supported: Boolean) {
        semanticTokensRefreshSupported = supported
    }

    /**
     * Whether the client applies a `create` resource operation in a `WorkspaceEdit`, its
     * `workspace.workspaceEdit.documentChanges` and `resourceOperations` capabilities. A client that omits them counts
     * as not supporting it. The "Add Reaction" action, whose edit creates a file with `CreateFile`, generates a
     * reaction only for a client that supports it. [deliverEffectiveView] has such a client write the text of an
     * effective view.
     */
    @Volatile
    private var createFileSupported: Boolean = false

    fun setCreateFileSupported(supported: Boolean) {
        createFileSupported = supported
    }

    /**
     * Whether the client advertises `workspace.workspaceEdit.documentChanges`. When it does, [versionedRenameEdit]
     * turns the `changes` map of a rename into `documentChanges`, one [TextDocumentEdit] per file. Each carries a
     * [VersionedTextDocumentIdentifier] with the version its document had when the rename read it
     * ([CursorContext.versions]), and not a later one. A client that checks versions then refuses the edit of a
     * document changed since. The confirmation of [confirmPartialRename] can stay open while a document changes, and
     * the version then has the client refuse its edit.
     *
     * A client that omits the capability counts as not supporting it, and gets the `changes` map. The edit that binds
     * a new reaction to a plugin descriptor is versioned under the same flag ([bindEditFor]).
     */
    @Volatile
    private var versionedRenameEdits: Boolean = false

    fun setVersionedRenameEdits(enabled: Boolean) {
        versionedRenameEdits = enabled
    }

    /**
     * Whether [computeCodeLenses] gives the lenses of the composed properties of a `.xdl`, the option
     * `initializationOptions.provenance.codeLens`. Off by default, as the other options of a surface are
     * ([inlayHintClasses], `semanticTokens`). It gates only these lenses. The server advertises `codeLensProvider`
     * whatever its value, since the lenses of the other document classes need it.
     */
    @Volatile
    private var compositionCodeLensEnabled: Boolean = false

    fun setCompositionCodeLensEnabled(enabled: Boolean) {
        compositionCodeLensEnabled = enabled
    }

    /**
     * Whether [computeCodeLenses] gives the "Show Effective Definition" lens at the top of a `.xdl` config, the
     * option `initializationOptions.provenance.documentLens`. The lens shows only while the document's current tree is
     * cached. Off by default.
     *
     * Deliberate: it is an option apart from [compositionCodeLensEnabled], so that a client can enable one lens
     * without the other. LSP4IJ runs the command of a lens, and offers no other way to run a command of a
     * user-defined server. A client built on it can then enable this lens alone, to run `xdl.showEffectiveDefinition`.
     */
    @Volatile
    private var documentEffectiveDefinitionLensEnabled: Boolean = false

    fun setDocumentEffectiveDefinitionLensEnabled(enabled: Boolean) {
        documentEffectiveDefinitionLensEnabled = enabled
    }
    // endregion

    // region Debouncers
    /**
     * The debouncer of the rebuilds that the `didChange` of a `.xdls` asks for. Each schedule cancels the one before,
     * and the rebuild runs [REBUILD_DEBOUNCE_MS] after the last change. The handlers of some events cancel the pending
     * rebuild and rebuild at once. These events include an open or a watched-file event that changes a schema, the
     * close of a schema, a change of the workspace folders and a manifest load. A closed schema that waits to leave the
     * pool is rebuilt away when it leaves, [closedSchemaEvictionDelayMillis] after its close ([leavePool]).
     */
    private val rebuildDebouncer = Debounce(REBUILD_DEBOUNCE_MS) {
        submitIgnoringShutdown { writer.execute { rebuildDirtyAndReevaluate() } }
    }

    /**
     * The debouncer of `workspace/inlayHint/refresh`, an idempotent request that covers the whole workspace. An edit
     * that reaches other files evaluates every open config of its contexts again, and the commit of each evaluation
     * arms this debouncer. It then sends one refresh for a burst of commits, after the last of them, so that the client
     * reads the new trees.
     */
    private val inlayRefreshDebouncer = Debounce(INLAY_REFRESH_DEBOUNCE_MS) { window.refreshInlayHints() }

    /**
     * The debouncer of `workspace/semanticTokens/refresh`, an idempotent request that covers the whole workspace.
     * [refreshSemanticTokensAfterRebuild] arms it at each rebuild that reaches the universe of an open `.xdls`, and it
     * sends one refresh for a burst of rebuilds.
     */
    private val semanticTokensRefreshDebouncer =
        Debounce(SEMANTIC_TOKENS_REFRESH_DEBOUNCE_MS, timers, ownsScheduler = false) { window.refreshSemanticTokens() }
    // endregion

    // region Document and workspace notifications
    /**
     * Each open document as the client last sent it, for the requests answered only from the text ([sentText]).
     * [onDidOpen], [onDidChange] and [onDidClose] write it on the thread that hands the notifications in, before they
     * queue their writer task. Only the writer writes its own store ([documentStore]), with the same [Document]
     * instances, so the two share each text and its parse.
     */
    private val sentDocuments = SentDocuments { uri -> docClassOf(uri).editable }

    override val sentText: SentText get() = sentDocuments

    override fun onDidOpen(item: TextDocumentItem) {
        val doc = Document(item.uri, item.languageId, item.version, item.text)
        sentDocuments.opened(doc)
        writer.execute {
            lifecycleTaskHook?.invoke()
            documentStore.put(doc)
            // The next publish sends the file's diagnostics again, since a client may drop them with its buffer.
            publisher.forget(doc.uri)
            // A client may pass no workspace folder and no root URI at initialization, as LSP4IJ does in its
            // single-file modes. The server then discovers no `.xdls` beside a `.xdl`, and the root of the `.xdl`
            // does not resolve. When a `.xdl` opens while the pool holds no schema, the server infers a workspace
            // root from the file and discovers schemas from there. In a session with a workspace folder, it does so
            // only while no scan has found a schema. A pool emptied by evictions then held only schemas opened from
            // where no scan looks, and the config may be next to them.
            if (isXdl(doc) && documentPool.knownUris().isEmpty() &&
                (lastWorkspaceFolderUris.isEmpty() || discoveredSchemas.isEmpty())
            ) {
                val inferredRoot = inferWorkspaceFromXdl(doc.uri)
                if (inferredRoot != null) {
                    // A session with no workspace folder never ran `initializeWorkspaces`, and loaded no manifest
                    // of the inferred root. The load runs here, before the evaluation of the opened document below,
                    // so that a claimed `.gradle.xdl` resolves against its build's universe and not the fallback.
                    if (lastWorkspaceFolderUris.isEmpty()) {
                        logger.info("workspace: no folders supplied — inferred root $inferredRoot from ${doc.uri}")
                        setWorkspaceFolderUris(listOf(inferredRoot))
                        loadManifestsOnWriter()
                    }
                    rebuildDebouncer.cancel()
                    rebuildDirtyAndReevaluate()
                    // The scan may have found no schema, and then nothing dispatches the opened document. A second
                    // dispatch is harmless, since the generation counter of the document skips a stale publish.
                    dispatchXdlEval(doc)
                    return@execute
                }
            }
            handleUpsert(doc, debounceRebuild = false, isChange = false)
        }
    }

    /**
     * The URI of the workspace root inferred from the `.xdl` [uri]: the git top level of its directory, else its
     * directory. Null when [uri] names no file on disk. Scans the root as it scans a workspace folder ([addFolder]).
     */
    private fun inferWorkspaceFromXdl(uri: String): String? {
        val path = Uris.toPath(uri) ?: return null
        // A URI with no file on disk, such as an in-memory buffer, would make the scan start at `/` or at a temporary
        // directory.
        if (!Files.exists(path)) return null
        val parent = path.parent ?: return null
        val gitRoot = SchemaSources.gitToplevel(parent)
        val root = gitRoot ?: parent
        val source = if (gitRoot != null) "git toplevel" else "parent dir"
        val rootUri = Uris.toUri(root)
        addFolder(WorkspaceFolder(rootUri, "(inferred)"))
        logger.info(
            "workspace: no folders supplied; inferring from $uri → $rootUri ($source) — " +
                "${documentPool.knownUris().size} schema(s) discovered"
        )
        return rootUri
    }

    override fun onDidChange(uri: String, version: Int, newText: String) {
        val doc = sentDocuments.changed(uri, version, newText)
        writer.execute {
            lifecycleTaskHook?.invoke()
            if (doc == null || documentStore.get(uri) == null) return@execute
            documentStore.put(doc)
            handleUpsert(doc, debounceRebuild = true, isChange = true)
        }
    }

    override fun onDidSave(uri: String) {
        // A save changes no document of the server, since the last `didChange` holds the saved text. With the
        // notification, the server reports the save as a change on disk (`docs/specs/language-server.md` §8).
        if (!syncMayBeStaleNotification) return
        writer.execute { warnIfSyncMayBeStale(uri, onDisk = true) }
    }

    override fun onDidClose(uri: String) {
        sentDocuments.closed(uri)
        writer.execute {
            lifecycleTaskHook?.invoke()
            val doc = documentStore.remove(uri) ?: return@execute
            semanticTokensCache.remove(uri)
            when {
                isXdls(doc) -> {
                    rebuildDebouncer.cancel()
                    settleClosedSchema(doc)
                    // The diagnostics of a schema outlive its buffer, and are not cleared. When its pool entry keeps
                    // its text, they still hold. When the text changes or the entry leaves the pool, the rebuild
                    // publishes them again or withdraws them.
                    rebuildDirtyAndReevaluate()
                }
                isXdl(doc) -> {
                    // Deliberate: the caches of the closed config, such as a plugin descriptor's authoring resolution
                    // and an effective view's session, are dropped now, and not when a request finds them stale.
                    // Until then, they would hold memory for a document that is not open.
                    caches.onConfigClosed(doc.uri)
                    dispatchedEvals.remove(doc.uri)?.complete(Unit)
                    publisher.clear(doc.uri)
                    // After the close of a declared defaults host, its defaults come from its disk copy, if any, and
                    // the other open configs of its context are evaluated again. The eviction of the overlay makes
                    // the next evaluation read the disk, whatever the granularity of the modification time.
                    if (isDeclaredDefaultsHost(doc.uri)) {
                        caches.onDefaultsHostTouched(contexts.home(doc.uri).id)
                        redispatchContextConfigs(doc.uri)
                    }
                    // The configs that composed the open buffer of a plugin's `<plugin-id>.xdl` compose its disk
                    // copy again.
                    refreshPluginConsumers(doc.uri)
                    // With `eagerDiagnostics` on, a claimed config keeps the diagnostics of its disk text after its
                    // close. The eager pass runs only at a rebuild of its context, so this config is evaluated from
                    // disk now.
                    republishClosedConfigEagerly(doc.uri)
                }
            }
        }
    }

    /**
     * The URIs of the open documents, read off the writer, for the tests of this module. The store is a concurrent
     * map, whose keys a thread other than the writer may read.
     */
    internal fun openDocumentUris(): Set<String> = documentStore.openUris()

    override fun onDidChangeWatchedFiles(events: List<FileEvent>) {
        writer.execute {
            // On a new or changed manifest, which a sync wrote, the server loads the universes again, besides handling
            // the schemas below.
            if (events.any { it.uri.endsWith(".manifest") && "/.gradle/xdl/lsp/" in it.uri }) {
                logger.info("multiverse: watched manifest changed — reloading universes")
                loadManifestsOnWriter()
            }
            var changed = false
            // One call of `discoverableUnderScannedRoots` covers the whole batch, since codegen and a checkout report a
            // tree of files. A schema discovered already is left out of the call, unless the same batch deletes it,
            // since each save of a workspace schema is reported.
            val deleted = events.filter { it.type == FileChangeType.Deleted }.mapTo(HashSet()) { Uris.canonicalUri(it.uri) }
            val discovery = discoverableUnderScannedRoots(
                events.filter {
                    it.type != FileChangeType.Deleted && it.uri.endsWith(".xdls") &&
                        Uris.canonicalUri(it.uri).let { canonical -> canonical !in discoveredSchemas || canonical in deleted }
                }.map { it.uri },
            )
            // A deleted symlink has its target's canonical identity, by which the pool and the discovered schemas name
            // the target. The target is kept when the scan finds it by its own name or a manifest claims it, as at its
            // close.
            val outlived = events
                .filter { it.type == FileChangeType.Deleted && it.uri.endsWith(".xdls") && outlivedByTarget(it.uri) }
                .map { Uris.canonicalUri(it.uri) }
            val discoveredTargets = discoverableUnderScannedRoots(outlived).found
            val survivingTargets = outlived.filterTo(HashSet()) { it in discoveredTargets || contexts.containing(it).isNotEmpty() }
            for (event in events) {
                if (!event.uri.endsWith(".xdls")) continue
                val canonical = Uris.canonicalUri(event.uri)
                // Recorded before the check of an open buffer below, since an open schema is on disk too. Only a
                // schema that the scan would find counts as discovered, as at the close of a schema.
                if (event.type == FileChangeType.Deleted) {
                    if (canonical in discoveredTargets) recordDiscovered(canonical) else discoveredSchemas -= canonical
                } else if (event.uri in discovery.found) {
                    recordDiscovered(event.uri)
                }
                // An event may spell a URI otherwise than the client's `didOpen`, with a `/./` segment, another
                // percent-encoding or another case of the drive letter. The open buffer takes precedence by canonical
                // identity. A comparison of the strings would let an event replace an open schema's pool entry with
                // its disk text.
                if (documentStore.byCanonical(canonical) != null) continue
                when (event.type) {
                    FileChangeType.Created, FileChangeType.Changed -> {
                        // A generated copy is not pooled, as at its open (`handleUpsert`), since it would duplicate its
                        // source's declarations in the fallback universe.
                        if (!docClassOf(event.uri).evaluable) continue
                        // Nor is a schema that a scanned root holds and its scan skips, unless it is pooled or
                        // claimed already. Such a schema is a packaged copy, one under `build/` or one that git
                        // ignores, and the client watches the files that the scan leaves out on purpose.
                        if (canonical !in discoveredSchemas && event.uri !in discovery.unsure && underScannedRoot(event.uri) &&
                            !documentPool.contains(event.uri) && contexts.containing(event.uri).isEmpty()
                        ) {
                            continue
                        }
                        val source = readFromDisk(event.uri) ?: continue
                        // A watcher reports a `touch`, a save of the same bytes, and the batches of codegen or of a git
                        // checkout that rewrite a tree. Only an event that changes the text asks for a rebuild.
                        val upsert = documentPool.upsert(event.uri, source)
                        // A schema that git could not classify is judged again later, as at its close, and stays pooled
                        // until then.
                        if (event.uri in discovery.unsure && canonical !in discoveredSchemas &&
                            contexts.containing(event.uri).isEmpty()
                        ) {
                            judgeLater(canonical)
                        }
                        if (upsert != Upsert.Changed) continue
                        markDirtyFor(event.uri)
                        changed = true
                    }
                    FileChangeType.Deleted -> {
                        if (canonical in survivingTargets) {
                            // Kept, and named by its own path when the deleted link named its entry.
                            val spelled = documentPool.entry(canonical)?.displayUri ?: continue
                            if (Files.exists(Uris.toPath(spelled) ?: continue, LinkOption.NOFOLLOW_LINKS)) continue
                            when (documentPool.upsert(canonical, readFromDisk(canonical) ?: continue)) {
                                Upsert.Changed -> {
                                    markDirtyFor(canonical)
                                    changed = true
                                }
                                Upsert.Respelled -> republishSchemaDiagnostics(canonical, spelled)
                                Upsert.Unchanged -> {}
                            }
                        } else if (documentPool.contains(event.uri)) {
                            markDirtyFor(event.uri)
                            documentPool.remove(event.uri)
                            publisher.clear(event.uri)
                            changed = true
                        }
                    }
                    null -> {}
                }
            }
            if (changed) {
                rebuildDebouncer.cancel()
                rebuildDirtyAndReevaluate()
            }

            // A change on disk to a declared defaults host that is not open evicts the overlay of its context, and
            // evaluates the context's open configs again. A git checkout, codegen or another editor can make such a
            // change. Defaults apply to the whole context, and an open config would otherwise project the old ones.
            // `onDidChange` handles an open host. A change on disk to another config reaches only that config, which
            // has no overlay. The eviction makes the next evaluation read the disk, whatever the granularity of the
            // modification time.
            val touchedHostEvents = events.filter {
                it.uri.endsWith(".xdl") &&
                    documentStore.byCanonical(Uris.canonicalUri(it.uri)) == null &&
                    isDeclaredDefaultsHost(it.uri)
            }
            if (touchedHostEvents.isNotEmpty()) {
                touchedHostEvents.forEach { caches.onDefaultsHostTouched(contexts.home(it.uri).id) }
                val touchedUris = touchedHostEvents.map { it.uri }.toSet()
                touchedUris.forEach { redispatchContextConfigs(it) }
                // Such a change may leave the last sync stale, as an edit of the open host may.
                touchedUris.forEach { warnIfSyncMayBeStale(it, onDisk = true) }
            }

            // A change on disk to a plugin's `<plugin-id>.xdl` that is not open refreshes the configs that compose its
            // defaults. `onDidChange` handles an open one. `refreshPluginConsumers` ignores a file name that names no
            // descriptor, such as a `.gradle.xdl`, so it takes the event of every closed `.xdl`.
            events.filter { it.uri.endsWith(".xdl") && documentStore.byCanonical(Uris.canonicalUri(it.uri)) == null }
                .map { it.uri }.toSet()
                .forEach { refreshPluginConsumers(it) }

            // With `eagerDiagnostics` on, the deletion of a closed config withdraws the diagnostics that the eager pass
            // published for it. No `didClose` comes for a file that the client never opened. `onDidClose` handles an
            // open config, and the next rebuild publishes the new diagnostics of a changed one.
            if (eagerDiagnostics) {
                for (event in events) {
                    if (event.type != FileChangeType.Deleted || !event.uri.endsWith(".xdl")) continue
                    if (documentStore.byCanonical(Uris.canonicalUri(event.uri)) != null) continue
                    caches.removeEagerPublished(Uris.canonicalUri(event.uri))?.let(::withdrawPublished)
                }
            }
        }
    }

    fun initializeWorkspaces(folders: List<WorkspaceFolder>) {
        if (folders.isEmpty()) return
        writer.execute {
            folders.forEach { addFolder(it) }
            setWorkspaceFolderUris(folders.map { it.uri })
            logger.info(
                "workspace: scanned ${folders.size} folder(s) [${folders.joinToString { it.uri }}] — " +
                    "${documentPool.knownUris().size} schema(s) discovered",
            )
            rebuildDebouncer.cancel()
            // Deliberate: no rebuild runs before the manifest load. `applyManifestsOnWriter`, which the load calls,
            // rebuilds the fallback and every manifest context, the fallback over the schemas that no manifest claims.
            // It also runs with no manifest on disk, where it commits an empty partition. A rebuild here would build
            // the fallback over every schema, the claimed ones included, and the load would replace it at once. In a
            // workspace that a manifest covers, it would publish a duplicate declaration error, and elsewhere publish
            // twice.
            loadManifestsOnWriter()
        }
    }

    override fun onDidChangeWorkspaceFolders(added: List<WorkspaceFolder>, removed: List<WorkspaceFolder>) {
        writer.execute {
            // Folders compare by path, since a client may spell a removed folder otherwise than it added it. A folder
            // with no local path compares by its URI, less a trailing `/`.
            val removedRoots = removed.mapNotNullTo(HashSet()) { folderRoot(it.uri) }
            val removedUris = removed.mapTo(HashSet()) { it.uri.trimEnd('/') }
            val remaining = lastWorkspaceFolderUris.filter { uri ->
                folderRoot(uri)?.let { it !in removedRoots } ?: (uri.trimEnd('/') !in removedUris)
            } + added.map { it.uri }
            val remainingRoots = remaining.mapNotNull(::folderRoot)
            for (folder in removed) removeFolder(folder, remainingRoots)
            for (folder in added) addFolder(folder)
            setWorkspaceFolderUris(remaining)
            rebuildDebouncer.cancel()
            // `loadManifestsOnWriter` runs the rebuild, as in `initializeWorkspaces`, also with no manifest to apply.
            // When every folder is removed, it is the only rebuild.
            loadManifestsOnWriter()
        }
    }
    // endregion

    // region Request waits and answers
    /**
     * [answer], computed on the calling thread from the [Answers] handed in, when the writer has run every task queued
     * before this call. The [Answers] must not be kept (see [Answers]). Every request is answered through this
     * function or [onWriterAfterQueuedWork] ([XdlTextDocumentService], [XdlWorkspaceService]), except those answered
     * from the sent text ([sentText]).
     *
     * The request is answered against the state that the notifications sent before it leave; see
     * `docs/specs/language-server.md` §3.1, and §3.6 for the rebuilds. This wait is why a writer task never waits for
     * a client's reply (§3.5).
     *
     * When the writer does not catch up within [queuedWorkTimeoutMillis], the request fails with `ContentModified`,
     * which a client retries or drops, rather than being answered from old text. After the writer shuts down, at exit,
     * the request fails with `InvalidRequest`, the answer of LSP 3.17 to a request after a shutdown. The tasks queued
     * before may still be running then, and there is no state to answer from. When the waiting thread is interrupted,
     * the request fails with `RequestCancelled`, and the thread stays interrupted. Each failure completes the returned
     * future and is not thrown, for the reason [exportResult] gives.
     */
    override fun <T> afterQueuedWork(answer: Answers.() -> CompletableFuture<T>): CompletableFuture<T> {
        val drained = try {
            drainWriter(monotonicMillis() + queuedWorkTimeoutMillis, onQueued = queuedWorkHook)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            return CompletableFuture.failedFuture(cancelled())
        }
        if (drained) return answers.answer()
        return CompletableFuture.failedFuture(if (writer.isShutdown) shuttingDown() else stillApplyingChanges())
    }

    /** See [Answers.afterCurrentEval]. This function hands [answers] to [compute] on the thread that runs it. */
    private fun <T> afterCurrentEval(
        uri: String,
        empty: T,
        readsTree: Boolean,
        compute: Answers.(evalDeadline: Long) -> T,
    ): CompletableFuture<T> {
        val evalDeadline = monotonicMillis() + currentEvalTimeoutMillis
        if (!readsTree || dispatchedEvals[uri]?.isDone != false) return CompletableFuture.completedFuture(answers.compute(evalDeadline))
        val version = documentStore.get(uri)?.version
        return try {
            CompletableFuture.supplyAsync({
                treeReaderHook?.invoke()
                val answer = answers.compute(evalDeadline)
                if (documentStore.get(uri)?.version == version) answer else empty
            }, treeReaders)
        } catch (_: RejectedExecutionException) {
            CompletableFuture.failedFuture(shuttingDown())
        }
    }

    /**
     * [compute], run on the writer from the [Answers] handed in, which must not be kept (see [Answers]). It runs after
     * every task queued before this call, and before every task queued after it. The tasks queued after it include
     * the follow-up of a rebuild queued before it ([rebuildDirtyAndReevaluate]).
     *
     * It answers a request from state that only the writer may read. The calling thread waits for the answer as in
     * [afterQueuedWork]. The request fails in the same ways when the writer does not catch up or the thread is
     * interrupted, and with what [compute] threw when it throws.
     *
     * Deliberate: such a request does not hop to the writer after [afterQueuedWork], which would queue its answer
     * behind that follow-up.
     */
    override fun <T> onWriterAfterQueuedWork(compute: Answers.() -> T): CompletableFuture<T> {
        val answer = CompletableFuture<T>()
        try {
            writer.execute {
                // Deliberate: it catches a `Throwable` and not only an `Exception`, so that an `Error` completes the
                // answer too.
                try {
                    answer.complete(answers.compute())
                } catch (t: Throwable) {
                    answer.completeExceptionally(t)
                }
            }
        } catch (_: RejectedExecutionException) {
            return CompletableFuture.failedFuture(shuttingDown())
        }
        queuedWorkHook?.invoke()
        try {
            answer.get(queuedWorkTimeoutMillis, TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
            return CompletableFuture.failedFuture(stillApplyingChanges())
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            return CompletableFuture.failedFuture(cancelled())
        } catch (_: ExecutionException) {
            // The answer carries the failure.
        }
        return answer
    }

    /**
     * The [Answers] that the waits hand in ([afterQueuedWork], [onWriterAfterQueuedWork], [afterCurrentEval]). Each
     * member calls a private function of this class, so that the services read the server's state only from here,
     * after a wait.
     */
    private val answers: Answers = object : Answers {
        override fun computeCompletion(uri: String, position: Position, evalDeadline: Long) =
            this@Coordinator.computeCompletion(uri, position, evalDeadline)

        override fun completionReadsTree(uri: String, position: Position) = this@Coordinator.completionReadsTree(uri, position)

        override fun computeHover(uri: String, position: Position, evalDeadline: Long) =
            this@Coordinator.computeHover(uri, position, evalDeadline)

        override fun computeDefinition(uri: String, position: Position) = this@Coordinator.computeDefinition(uri, position)

        override fun computePrepareTypeHierarchy(uri: String, position: Position) =
            this@Coordinator.computePrepareTypeHierarchy(uri, position)

        override fun computeTypeHierarchySupertypes(item: TypeHierarchyItem) = this@Coordinator.computeTypeHierarchySupertypes(item)

        override fun computeTypeHierarchySubtypes(item: TypeHierarchyItem) = this@Coordinator.computeTypeHierarchySubtypes(item)

        override fun computeInlayHints(uri: String, evalDeadline: Long) = this@Coordinator.computeInlayHints(uri, evalDeadline)

        override fun computeCodeActions(
            uri: String,
            context: org.eclipse.lsp4j.CodeActionContext,
            range: Range?,
            evalDeadline: Long,
        ) = this@Coordinator.computeCodeActions(uri, context, range, evalDeadline)

        override fun computeCodeLenses(uri: String, evalDeadline: Long) = this@Coordinator.computeCodeLenses(uri, evalDeadline)

        override fun computeReferences(uri: String, position: Position, includeDeclaration: Boolean) =
            this@Coordinator.computeReferences(uri, position, includeDeclaration)

        override fun computePrepareRename(uri: String, position: Position) = this@Coordinator.computePrepareRename(uri, position)

        override fun computeRename(uri: String, position: Position, newName: String) =
            this@Coordinator.computeRename(uri, position, newName)

        override fun computeWorkspaceSymbols(query: String) = this@Coordinator.computeWorkspaceSymbols(query)

        override fun computeDocumentSymbols(uri: String) = this@Coordinator.computeDocumentSymbols(uri)

        override fun computeSemanticTokens(uri: String) = this@Coordinator.computeSemanticTokens(uri)

        override fun computeDiagnosticReport(uri: String) = this@Coordinator.computeDiagnosticReport(uri)

        override fun computeEffectiveJson(uri: String?) = handleEffectiveJson(uri)

        override fun computeContributionsJson(uri: String?) = handleContributionsJson(uri)

        override fun computeExtensionCommand(name: String, arguments: List<Any?>) =
            this@Coordinator.computeExtensionCommand(name, arguments)

        override fun executeQueuedCommand(name: String?, arguments: List<Any?>) =
            this@Coordinator.executeQueuedCommand(name, arguments)

        override fun <T> afterCurrentEval(
            uri: String,
            empty: T,
            readsTree: Boolean,
            compute: Answers.(evalDeadline: Long) -> T,
        ) = this@Coordinator.afterCurrentEval(uri, empty, readsTree, compute)
    }

    private fun stillApplyingChanges() = ResponseErrorException(
        ResponseError(ResponseErrorCode.ContentModified, "the server is still applying earlier changes; retry the request", null),
    )

    private fun cancelled() = ResponseErrorException(
        ResponseError(ResponseErrorCode.RequestCancelled, "the request was cancelled", null),
    )

    private fun shuttingDown() = ResponseErrorException(
        ResponseError(ResponseErrorCode.InvalidRequest, "the server is shutting down", null),
    )
    // endregion

    // region Idle waits and shutdown
    /**
     * Whether the server became idle within [timeoutMillis]. It waits for these, in this order:
     *
     * - the pending writer tasks;
     * - a debounced rebuild that they scheduled;
     * - the writer task that the debouncer submits;
     * - the follow-up of the rebuild, and the evaluations that it dispatched;
     * - the refreshes of inlay hints and of semantic tokens.
     *
     * Deliberate: it waits for the writer before the debouncer. A wait for the debouncer first would find no rebuild
     * pending while the writer has not yet run the `didChange` task that schedules it.
     */
    fun awaitIdle(timeoutMillis: Long = 5_000): Boolean {
        val deadline = monotonicMillis() + timeoutMillis
        if (!drainWriter(deadline)) return false
        if (!rebuildDebouncer.awaitIdle(remaining(deadline))) return false
        if (!drainWriter(deadline)) return false
        // A rebuild that the waits above ran queued its follow-up after them. The follow-up queues the fills of the
        // eager pass, each as an evaluation of the pass ends.
        do {
            while (followUpQueued || followUpRunning || eagerRoundQueued) if (!drainWriter(deadline)) return false
            // A manifest load runs on the writer, so the wait for the writer above covers it.
            if (!evalPool.awaitQuiescence(remaining(deadline), TimeUnit.MILLISECONDS)) return false
        } while (eagerRoundQueued)
        // `commitEvalOutcome` arms the inlay refresh on the evaluation pool, and the wait for it comes last, so that a
        // caller that reads the client's requests finds it sent. The rebuilds waited for above arm the semantic
        // tokens refresh.
        return inlayRefreshDebouncer.awaitIdle(remaining(deadline)) &&
            semanticTokensRefreshDebouncer.awaitIdle(remaining(deadline))
    }

    /**
     * Whether the server became idle within [timeoutMillis] ([awaitIdle]) after a run of [evictClosedSchemas] over
     * every closed schema that waits out its delay to leave the pool. Runs it now, on the writer, as if each delay had
     * passed. A test of this module then makes an eviction it expects without waiting out the delay.
     */
    internal fun evictClosedSchemasNow(timeoutMillis: Long = 5_000): Boolean {
        try {
            writer.execute {
                if (pendingEvictions.isNotEmpty()) {
                    evictionTimer?.cancel(false)
                    evictionTimer = null
                    evictClosedSchemas(now = Long.MAX_VALUE)
                }
            }
        } catch (_: RejectedExecutionException) {
            return false
        }
        return awaitIdle(timeoutMillis)
    }

    /**
     * Whether the writer ran every task queued before this call within [timeoutMillis], for the tests of this module.
     * It waits for no task queued after.
     */
    internal fun awaitWriter(timeoutMillis: Long = 10_000): Boolean = drainWriter(monotonicMillis() + timeoutMillis)

    /**
     * Whether the writer ran every task queued before this call by [deadline]. Calls [onQueued] after it queues its
     * own task, before the wait.
     */
    private fun drainWriter(deadline: Long, onQueued: (() -> Unit)? = null): Boolean {
        val latch = CountDownLatch(1)
        try {
            writer.execute { latch.countDown() }
        } catch (_: RejectedExecutionException) {
            return false
        }
        onQueued?.invoke()
        return latch.await(remaining(deadline), TimeUnit.MILLISECONDS)
    }

    private fun remaining(deadline: Long): Long =
        (deadline - monotonicMillis()).coerceAtLeast(0)

    fun shutdown() {
        // The watcher stops first, since its callback submits to the writer. The callback tolerates a writer shut down
        // before it, and the order keeps the teardown quiet.
        manifestWatcher.close()
        rebuildDebouncer.shutdown()
        inlayRefreshDebouncer.shutdown()
        semanticTokensRefreshDebouncer.shutdown()
        ownTimers?.let {
            // An eviction still armed has nothing left to rebuild for.
            it.shutdownNow()
            runCatching { it.awaitTermination(SHUTDOWN_AWAIT_SECONDS, TimeUnit.SECONDS) }
        }
        writer.shutdown()
        evalPool.shutdown()
        // Shut down before the waits, as the others are. A request of references or of rename that runs meanwhile then
        // has the rest of its fan-out rejected at once, and `assembleFanOut` gives a partial result.
        fanOutPool.shutdown()
        treeReaders.shutdown()
        runCatching { writer.awaitTermination(SHUTDOWN_AWAIT_SECONDS, TimeUnit.SECONDS) }
        runCatching { evalPool.awaitTermination(SHUTDOWN_AWAIT_SECONDS, TimeUnit.SECONDS) }
        runCatching { fanOutPool.awaitTermination(SHUTDOWN_AWAIT_SECONDS, TimeUnit.SECONDS) }
    }
    // endregion

    // region Completion
    /**
     * The completion items at [position] in [uri]. It runs on the request thread when the writer has caught up
     * ([afterQueuedWork]), or on a [treeReaders] thread where it waits for the tree ([afterCurrentEval]). The registry
     * and the index it reads are immutable after their build.
     *
     * In a `.xdls`, the items are the declaration snippets outside every body, the type names after `:`, `=` or `|`,
     * and the traits of a `with` clause. They are also the declarations that a `for` clause may name, the packages of
     * an `import`, and the names of a `///` doc reference. In a `.xdl`, they are the properties and the extension
     * activations that the schema allows.
     *
     * It offers nothing in a document that is not [DocClass.evaluable]: a [DocClass.GeneratedCopy],
     * [DocClass.EffectiveView], [DocClass.PluginScratch] or [DocClass.DerivedDescriptor]. No context pools or claims
     * such a document.
     *
     * Deliberate: it does not complete such a document against another context's universe, which would offer snippets
     * to insert into a read-only, derived document.
     */
    private fun computeCompletion(
        uri: String,
        position: Position,
        evalDeadline: Long,
    ): List<CompletionItem> {
        if (!docClassOf(uri).evaluable) return emptyList()
        val doc = documentStore.get(uri) ?: return emptyList()
        val home = contexts.home(uri)
        // Read once per request, so that the registry and the index come from one universe. A rebuild between two reads
        // would pair the registry of one universe with the index of another, and a lookup by identity would find
        // nothing.
        val universe = home.universe
        return when {
            uri.endsWith(".xdls") -> {
                val cursor = doc.xdlsParse.sourceMap.offsetOfLspPosition(position)
                val schemaCtx = SchemaCompletionContext.probe(doc.text, cursor)
                // A `///` doc reference resolves in the scope of its run, the enclosing declaration with the
                // document's package and imports, which only the AST holds. The scope is read only at that position
                // and from a clean parse, and with no scope the position offers nothing.
                val docScope = if (schemaCtx is SchemaCompletionContext.DocReferencePosition) {
                    (doc.xdlsParse as? xdl.schema.ParseResult.Valid)
                        ?.let { DocReferences.scopeAt(it.file, cursor) }
                } else null
                Completions.computeForSchema(
                    schemaCtx,
                    universe.index,
                    SchemaEditContext.from(doc.text),
                    docScope,
                    universe.registry,
                )
            }
            uri.endsWith(".xdl") -> {
                val cursor = doc.xdlParse.sourceMap.offsetOfLspPosition(position)
                // The textual probe classifies the cursor first. It follows the brackets of the text, and is right
                // also where the evaluation dropped a construct. An example is the body of a typed record
                // `Pizza { … }` whose head the evaluator rejects. The cached tree is read only where the probe gives
                // `NotInBody`, such as in an anonymous block that no property holds (`x { { … } }`).
                val textCtx = CompletionContext.probe(doc.text, cursor)
                // In the `plugins [ … ]` declaration of a plugin's own descriptor (`docs/specs/presets-spec.md`
                // §15.1), the items are the ids of the plugins that the descriptor can declare
                // (`reachableSiblingIds`), its own id excluded. The schema has no candidate for a `[String]?` value.
                //
                // Deliberate: this override is here and not in `Completions` or `ValuePositionCompletions`, since
                // the siblings come from the manifests and not from the registry.
                if (isPluginSourceDescriptor(uri, home) && isPluginsListPosition(textCtx)) {
                    return pluginIdCompletionItems(home, universe, uri)
                }
                // The evaluation of the text is waited for only where its tree is read.
                //
                // TODO: Offer no completion in a `//` or `///` comment. Today the probe gives `NotInBody` there, and
                // the items are those of the body that `EffectiveCompletionContext.from` gives (see its `TODO`).
                val cached = if (textCtx == CompletionContext.NotInBody) {
                    awaitCurrentEval(uri, evalDeadline)
                    caches.cachedEval(uri)
                } else null
                val effCtx = cached?.let { EffectiveCompletionContext.from(it.definition, cursor) }
                // A context read from the cached tree holds that tree's resolved scopes. A lookup of candidates by
                // identity, a preset layer's `scope` included, then reads the registry that the tree was evaluated
                // against. The index is keyed by `QName`, by value, and its locations are the current ones.
                val effectiveUniverse = if (effCtx != null) cached.universe else universe
                // The presets of a plugin descriptor include those its declared plugins reach transitively; see the
                // `TODO` of `presetTableForHover`.
                val presets = presetTableForHover(doc, home, effectiveUniverse)
                val ctx = effCtx ?: textCtx
                Completions.computeFor(ctx, effectiveUniverse.registry, universe.index, presets, doc.xdlParse.sourceMap) +
                    extensionValueItems(uri, ctx, effectiveUniverse.registry, universe.index, presets, doc.xdlParse.sourceMap)
            }
            else -> emptyList()
        }
    }

    /**
     * The items of the server extensions at a value position ([xdl.lsp.extension.ServerExtension.completeValue]),
     * for the slot that [Completions.computeFor] reads ([Completions.valueSlotAt]). This function asks no extension at
     * a dotted partial outside a symbol literal, since that partial is a head being qualified.
     */
    private fun extensionValueItems(
        uri: String,
        ctx: CompletionContext,
        registry: xdl.eval.SchemaRegistry,
        index: SchemaIndex,
        presets: xdl.defaults.PresetTable,
        sourceMap: xdl.text.SourceMap,
    ): List<CompletionItem> {
        if (extensions.all.isEmpty() || ctx !is CompletionContext.ValuePosition || ctx.qualifiedPartial != null) return emptyList()
        val slot = Completions.valueSlotAt(ctx, registry, index, presets) ?: return emptyList()
        return extensions.completeValue(
            xdl.lsp.extension.ValueCompletion(uri, slot.property, slot.type, registry, index, ctx.symbolPartial?.rangeIn(sourceMap)),
        )
    }

    /**
     * Whether a completion at [position] reads the tree of [uri] ([computeCompletion]). It does only where the probe of
     * the text places the cursor in no block.
     */
    private fun completionReadsTree(uri: String, position: Position): Boolean {
        if (!docClassOf(uri).evaluable || !uri.endsWith(".xdl")) return false
        val doc = documentStore.get(uri) ?: return false
        val cursor = doc.xdlParse.sourceMap.offsetOfLspPosition(position)
        return CompletionContext.probe(doc.text, cursor) == CompletionContext.NotInBody
    }
    // endregion

    // region Hover
    private fun computeHover(
        uri: String,
        position: Position,
        evalDeadline: Long,
    ): Hover? = when (docClassOf(uri)) {
        DocClass.EffectiveView -> computeEffectiveViewHover(uri, position)
        DocClass.XdlConfig, DocClass.PluginScratch, DocClass.DerivedDescriptor -> computeXdlHover(uri, position, evalDeadline)
        DocClass.XdlsSchema -> computeSchemaHover(uri, position)
        // A generated copy, which a client opens read-only, still has a hover. It is routed as an ordinary document of
        // its extension (see `DocClass.GeneratedCopy`).
        is DocClass.GeneratedCopy -> if (uri.endsWith(".xdl")) computeXdlHover(uri, position, evalDeadline) else computeSchemaHover(uri, position)
    }

    /**
     * The hover of the schema element under the cursor in a `.xdls`, an authored one or a generated copy. The element
     * is a declaration, a block name, a property, a type reference, a union branch or a `///` doc reference.
     */
    private fun computeSchemaHover(uri: String, position: Position): Hover? {
        // Read once, so that the registry and the index come from one universe (see `computeCompletion`).
        val universe = contexts.home(uri).universe
        val parsed = parseSchemaForCursor(uri, position, universe.registry)
        return parsed?.let { (element, file) ->
            SchemaHoverProvider.compute(element, file, universe.index, universe.registry)
        }
    }

    /**
     * The hover on an effective view (`docs/specs/effective-view.md` §5): the schema hover of the name under the
     * cursor, followed by the sections of the sidecar spans that hold the cursor. The schema hover resolves against
     * the universe of the sidecar's [EffectiveViewSidecarHeader.contextId], and not against the fallback that an
     * unclaimed `.xdl` reads, unless that context no longer exists. No tree is cached for a view.
     *
     * It is only the schema hover, against the fallback universe, when the sidecar is absent or its hash differs. It
     * is only the spans where the cursor is on no name, as on most positions of a view, such as a literal or the
     * value of a composed element.
     */
    private fun computeEffectiveViewHover(uri: String, position: Position): Hover? {
        val session = effectiveViewSession(uri) ?: return null
        val sourceMap = session.sourceMap
        val cursor = sourceMap.offsetOfLspPosition(position)
        val universe = effectiveViewUniverse(session.sidecar, uri)
        val schemaHover = effectiveViewSchemaElement(session.document, cursor, universe.registry)
            ?.let { HoverProvider.compute(it, universe.registry, universe.index) }
        // The spans of the sidecar and of the poison overlay, none when the sidecar is absent
        // (`effectiveViewSurfaceSpans`).
        val hitSpans = EffectiveViewSpans.at(effectiveViewSurfaceSpans(session), cursor)
        val spanText = EffectiveViewSpans.render(hitSpans)
        return when {
            schemaHover == null && spanText == null -> null
            spanText == null -> schemaHover
            schemaHover == null -> {
                val hitRange = hitSpans.firstOrNull()?.let { Positions.rangeFor(it.start, it.end, sourceMap) }
                markdownHover(spanText, hitRange ?: Positions.rangeFor(cursor, cursor, sourceMap))
            }
            else -> {
                val base = (schemaHover.contents.right as org.eclipse.lsp4j.MarkupContent).value
                markdownHover("$base\n\n---\n$spanText", schemaHover.range)
            }
        }
    }

    /**
     * The [NamedElement] under [cursor] in the effective view [doc], or null when [doc] does not parse or the cursor
     * is on no name. No tree is cached for a view, unlike for a `.xdl` in [cacheFirstXdl]. A view is not a plugin
     * descriptor, and its rules are read with no descriptor role.
     */
    private fun effectiveViewSchemaElement(doc: Document, cursor: Int, registry: xdl.eval.SchemaRegistry): NamedElement? {
        val parsed = doc.xdlParse as? xdl.data.ParseResult.Valid ?: return null
        return NamedElementFinder.find(parsed.file, cursor, parsed.sourceMap, RuleSlots.of(parsed.file, registry, role = null))
    }

    /**
     * The hover on a `.xdl`, read first from the cached tree ([cacheFirstXdl], [EffectiveValueHover]), else from the
     * element under the cursor in the text ([NamedElementFinder]). With the second, the hover on a name works through
     * the errors of an evaluation.
     *
     * Its section "Defaults in effect" reads the defaults of [defaultsEnvironmentForHover]. They are the defaults that
     * [prepareXdlEval] projects, except in a hostless context for a document other than a plugin's own descriptor (the
     * `TODO` of [defaultsEnvironmentForHover]).
     *
     * On the head of a preset invocation (`docs/specs/presets-spec.md` §10), the sections of the preset come first,
     * above a `---`, and the hover of its scope follows. The preset is the more specific part of the hover. Its
     * sections are its title, its doc, its target, its definition site and its bundled defaults.
     * [PresetSupport.invocationLayer] reads a live preset from the cached tree, and gives null for a head that names
     * its scope, whose hover stays the scope's. A poisoned invocation projects no node to find, and only the text
     * lane reaches it ([PresetSupport.liveInvocationEntry]), as it reaches each position the cache does not cover. On
     * the key of a preset's own map entry, the sections of the preset come first in the same way
     * ([presetDeclarationKeyHover]).
     */
    private fun computeXdlHover(uri: String, position: Position, evalDeadline: Long): Hover? {
        awaitCurrentEval(uri, evalDeadline)
        val doc = documentStore.get(uri) ?: return null
        val home = contexts.home(uri)
        // Read once, so that the index and the registry come from one universe (see `computeCompletion`). Read from
        // two universes, they would show a wrong `applies to` line in the hover of an extension.
        val universe = home.universe
        val defaults = defaultsEnvironmentForHover(doc, home, universe)
        val presets = presetTableForHover(doc, home, universe)
        val base = cacheFirstXdl(
            uri, position, home, universe,
            fromCache = { found, sm, index ->
                val base = EffectiveValueHover.compute(found, sm, index, defaults, universe.registry)
                val layer = PresetSupport.invocationLayer(found, doc.text, presets)
                when {
                    layer == null -> base
                    base == null -> markdownHover(PresetSupport.hoverMarkdown(layer), Positions.rangeFor(found.loc, found.endLoc, sm))
                    else -> prependMarkdown(base, PresetSupport.hoverMarkdown(layer))
                }
            },
            fromLive = { element, universe ->
                HoverProvider.compute(element, universe.registry, universe.index, defaults)
                    ?: PresetSupport.liveInvocationEntry(element, universe.registry, universe.index, presets)
                        ?.let { entry -> markdownHover(PresetSupport.hoverMarkdownFor(entry), element.range) }
            },
        )
        return presetDeclarationKeyHover(doc, position, universe, descriptorRoleOf(uri, home), presets, base) ?: base
    }

    /**
     * The hover on the key of a preset's own map entry, at its definition site (`presets [ name: Head { … } ]`), or
     * null when the cursor is on no such key. [computeXdlHover] gives the hover on an invocation head, at a use.
     *
     * The sections of the preset come above [base], the ordinary hover, as on an invocation head. A key evaluates to
     * a value of its own, whose hover through [EffectiveValueFinder] and [EffectiveValueHover] shows its `String`
     * value and nothing of the preset. With no [base], the hover takes the range of the key. [AstWalk.presetEntryKeyAt]
     * finds the entry, as find-references and rename do from a key. The sections are those of an invocation head,
     * from [PresetSupport.hoverMarkdownFor].
     */
    private fun presetDeclarationKeyHover(
        doc: Document,
        position: Position,
        universe: Universe,
        role: DescriptorRole?,
        presets: PresetTable,
        base: Hover?,
    ): Hover? {
        if (presets.isEmpty) return null
        val parsed = doc.xdlParse as? ParseResult.Valid ?: return null
        val cursor = parsed.sourceMap.offsetOfLspPosition(position)
        val entry = AstWalk.presetEntryKeyAt(parsed.file, cursor, universe.registry, role) ?: return null
        val found = presets[entry.name] ?: return null
        val bundle = PresetSupport.hoverMarkdownFor(found)
        return if (base == null) {
            markdownHover(bundle, Positions.rangeFor(entry.keyLoc, entry.keyEndLoc, parsed.sourceMap))
        } else {
            prependMarkdown(base, bundle)
        }
    }

    private fun prependMarkdown(hover: Hover, section: String): Hover {
        val base = (hover.contents.right as org.eclipse.lsp4j.MarkupContent).value
        return markdownHover("$section\n\n---\n$base", hover.range)!!
    }
    // endregion

    // region Defaults and presets for requests
    /**
     * The defaults of [doc] that a request shows as applied, such as hover's section "Defaults in effect". In a
     * hosted context, they are the overlay of the context, folded again with a project's own layer
     * ([projectedDefaultsFor]). For a plugin's own descriptor in a hostless context, they are its authoring
     * resolution over several descriptors ([pluginAuthoringResolutionFor], `docs/specs/presets-spec.md` §15). In both
     * cases, they are the defaults that [prepareXdlEval] projects. The callees read through caches, and a call
     * changes nothing that an evaluation or its diagnostics read.
     *
     * TODO: Show in a hostless context the defaults that the evaluation projects. Today, for a document other than a
     * plugin's own descriptor, this function reads the document's own rules ([ownDefaults]). [prepareXdlEval] projects
     * no defaults there, and reads those rules only for their diagnostics. A hover, `xdl.explainValue`,
     * `xdl.contributionsJson` and find-references then show as applied a default that the tree does not hold.
     */
    private fun defaultsEnvironmentForHover(doc: Document, home: SchemaContext, universe: Universe): DefaultsEnvironment = when {
        home.declaredDefaultsHosts().isNotEmpty() -> projectedDefaultsFor(home, universe, doc)
        isPluginSourceDescriptor(doc.uri, home) -> pluginAuthoringResolutionFor(doc, home, universe)?.resolution?.environment
            ?: DefaultsEnvironment.EMPTY
        else -> ownDefaults(doc, universe)
    }

    /**
     * The presets of [doc] that a request reads, as [defaultsEnvironmentForHover] gives its defaults. In a hosted
     * context, they are the table of the context ([projectedPresetsFor]). For a plugin's own descriptor in a hostless
     * context, they are the table of its authoring resolution ([pluginAuthoringResolutionFor]), in which a reference
     * to another plugin's preset resolves. In another hostless context, the table is empty, as in the evaluation. A
     * presets map with no declared host has no scope to apply in, and [ownDefaults] reports its diagnostics.
     *
     * TODO: Offer in a plugin descriptor only the presets that its `plugins` declaration makes visible
     * (`docs/specs/presets-spec.md` §15.1). Today the table of its authoring resolution holds the presets of every
     * plugin that its declared plugins reach, transitively. Completion offers them at the head of a named rule and in
     * a rule body, and the use of one publishes the visibility error of §15.1.
     *
     * TODO: Offer and resolve no root-headed preset at the top-level head of a settings document, nor of another
     * document that hosts the environment being built (§6.2). Today the table of such a document holds the build's
     * root-headed presets. Completion offers them at the top-level head (the `TODO` of `PresetItems.rootItems`), and
     * hover and goto resolve them. The evaluation of the document reads them too, and publishes no diagnostic for such
     * a head, which §6.2 resolves against roots only.
     */
    private fun presetTableForHover(doc: Document, home: SchemaContext, universe: Universe): PresetTable = when {
        home.declaredDefaultsHosts().isNotEmpty() -> projectedPresetsFor(home, universe, doc)
        isPluginSourceDescriptor(doc.uri, home) -> pluginAuthoringResolutionFor(doc, home, universe)?.resolution?.presets
            ?: PresetTable.EMPTY
        else -> PresetTable.EMPTY
    }

    /**
     * The locations of the map-entry keys that define the preset [name] among the build contributions of [home]
     * (`docs/specs/presets-spec.md` §10). They are read from [CachedContextDefaults.buildContribs], the contributions
     * that [contextResolutionFor] folded into the table, with no further parse. [LocationResolver] resolves each key,
     * as for the goto-definition of a [PresetLayer]. The definition site of a binary plugin, written to a scratch
     * file, then resolves too, and [docClassOf] reports that file as not editable, which rename reads to refuse it.
     *
     * Deliberate: only the settings and plugin layers count. A preset that a project declares, which only a plugin
     * schema that puts the `Presets` trait on a project root allows (§9), is not among the results. The reason for
     * this scope is not recorded.
     */
    private fun presetDefinitionSitesFor(home: SchemaContext, universe: Universe, name: String): List<Location> {
        val cached = contextCachedDefaultsFor(home, universe) ?: return emptyList()
        val locations = LocationResolver()
        return cached.buildContribs.flatMap { c ->
            c.presetRules.filter { it.name == name }.mapNotNull { rule -> locations(c.documentName, rule.keyLoc, rule.keyEndLoc) }
        }
    }
    // endregion

    // region Definition and type hierarchy
    private fun computeDefinition(uri: String, position: Position): Location? = when (docClassOf(uri)) {
        DocClass.EffectiveView -> computeEffectiveViewDefinition(uri, position)
        DocClass.XdlConfig, DocClass.PluginScratch, DocClass.DerivedDescriptor -> computeXdlDefinition(uri, position)
        DocClass.XdlsSchema -> computeSchemaDefinition(uri, position)
        // Routed by its extension, as in `computeHover`.
        is DocClass.GeneratedCopy -> if (uri.endsWith(".xdl")) computeXdlDefinition(uri, position) else computeSchemaDefinition(uri, position)
    }

    /** The goto-definition of the schema element under the cursor in a `.xdls`, an authored one or a generated copy. */
    private fun computeSchemaDefinition(uri: String, position: Position): Location? {
        val universe = contexts.home(uri).universe
        val parsed = parseSchemaForCursor(uri, position, universe.registry)
        return parsed?.let { (element, file) ->
            SchemaDefinitionProvider.compute(element, file, universe.index)
        }
    }

    /**
     * The items of `textDocument/prepareTypeHierarchy`, given only in a `.xdls`. A generated copy of a schema prepares
     * against its home universe as an authored one does, as in [computeDefinition].
     *
     * Deliberate: a `.xdl` config, an effective view and the other derived classes give no item, and not the
     * declarations of another document. The relation is one between the declarations of the schema language
     * ([TypeHierarchyProvider]).
     */
    private fun computePrepareTypeHierarchy(uri: String, position: Position): List<TypeHierarchyItem> =
        when (docClassOf(uri)) {
            DocClass.XdlsSchema -> computeSchemaPrepareTypeHierarchy(uri, position)
            is DocClass.GeneratedCopy ->
                if (uri.endsWith(".xdls")) computeSchemaPrepareTypeHierarchy(uri, position) else emptyList()
            DocClass.XdlConfig, DocClass.PluginScratch,
            DocClass.DerivedDescriptor, DocClass.EffectiveView,
            -> emptyList()
        }

    /**
     * The items of `textDocument/prepareTypeHierarchy` in the `.xdls` [uri].
     *
     * Deliberate: it does not call [parseSchemaForCursor], which gives null when the cursor is on no named element.
     * [TypeHierarchyProvider.prepare] then falls back to the enclosing declaration, and reads the file and the offset
     * of the cursor. One read of `documentStore` also keeps the element, the offset and the file on one parse.
     */
    private fun computeSchemaPrepareTypeHierarchy(uri: String, position: Position): List<TypeHierarchyItem> {
        val doc = documentStore.get(uri) ?: return emptyList()
        val valid = doc.xdlsParse as? xdl.schema.ParseResult.Valid ?: return emptyList()
        val universe = contexts.home(uri).universe
        val cursor = valid.sourceMap.offsetOfLspPosition(position)
        val docReferences =
            xdl.eval.XdlsDocResolver(universe.registry).resolveAt(uri, valid.file, valid.sourceMap, cursor)
        val element = SchemaNamedElementFinder.find(valid.file, cursor, valid.sourceMap, docReferences)
        return TypeHierarchyProvider.prepare(element, cursor, valid.file, universe.index)
    }

    /**
     * The supertypes of `typeHierarchy/supertypes`, resolved from [item] and not from a cursor. The client hands back
     * an item that this server gave, and its `data` and the home universe of its URI are the whole input. It works
     * for a declaration in a file never opened, since [ContextSet.home] routes any URI.
     */
    private fun computeTypeHierarchySupertypes(item: TypeHierarchyItem): List<TypeHierarchyItem> {
        val universe = contexts.home(item.uri).universe
        return TypeHierarchyProvider.supertypes(item, universe.registry, universe.index)
    }

    /** The subtypes of `typeHierarchy/subtypes`, resolved from [item] as in [computeTypeHierarchySupertypes]. */
    private fun computeTypeHierarchySubtypes(item: TypeHierarchyItem): List<TypeHierarchyItem> {
        val universe = contexts.home(item.uri).universe
        return TypeHierarchyProvider.subtypes(item, universe.registry, universe.index)
    }

    /**
     * The goto-definition on an effective view (`docs/specs/effective-view.md` §5). At a name that
     * [effectiveViewSchemaElement] finds, the target is its declaration in the schema. Such a name is a property name,
     * the name of a body or of a typed record, a rule head, or the name of an extension activation. At another
     * position, such as a scalar value or the anchor of a poison, the target is the origin of the first span at the
     * cursor that has one.
     *
     * Deliberate: a name does not read the spans. The span of an element or an entry ([ProvenanceSpan.Element],
     * [ProvenanceSpan.Entry]) covers its whole value, and for a record element the names of its properties too. The
     * span of a property has no origin ([EffectiveViewSpans.originLocation]). A property name inside a record element
     * would then take the origin of the enclosing element, such as the settings rule that prepended it, and not its
     * declaration.
     */
    private fun computeEffectiveViewDefinition(uri: String, position: Position): Location? {
        val session = effectiveViewSession(uri) ?: return null
        val cursor = session.sourceMap.offsetOfLspPosition(position)
        val universe = effectiveViewUniverse(session.sidecar, uri)
        val element = effectiveViewSchemaElement(session.document, cursor, universe.registry)
        if (element != null) {
            return DefinitionProvider.compute(element, universe.registry, universe.index)
        }
        val locations = LocationResolver()
        // The spans of the sidecar and of the poison overlay. A poison span of the overlay resolves to the document of
        // its first contributor, as a poison span that the renderer wrote at the same anchor does.
        return EffectiveViewSpans.at(effectiveViewSurfaceSpans(session), cursor).firstNotNullOfOrNull { span ->
            EffectiveViewSpans.originLocation(span, locations::invoke)
        }
    }

    /**
     * The goto-definition on a `.xdl`, read first from the cached tree, as in [computeXdlHover]. The tree holds the
     * union branch and the extension that the evaluator matched at each position, which the walk of the text does not
     * always find. An example is an extension activated in an anonymous block, at a position of a list of a union.
     *
     * On the head of a preset invocation (`docs/specs/presets-spec.md` §10), the target is the key of the preset's map
     * entry in the document that defines it ([PresetLayer.documentName], [PresetLayer.loc], [PresetLayer.endLoc]).
     * [LocationResolver] resolves it as it resolves the `relatedInformation` of a defaults rule. A definition site
     * that the server wrote under `.gradle/xdl/lsp/` for a binary plugin then resolves too. Both lanes look for a
     * preset before the schema target. A poisoned preset name has no single definition site, and goto, unlike hover,
     * follows none.
     */
    private fun computeXdlDefinition(uri: String, position: Position): Location? {
        // A reaction's `ClassRef` in a plugin descriptor (`plugin { reactions [:a.b.Foo] }`) leads to the JVM source
        // file of the reaction. LSP gives a server no way to ask the client's Java tooling for a class, so the server
        // finds the file, and the client opens it. It is read first, since it matches the text and reads no tree.
        reactionClassRefDefinitionAt(uri, position)?.let { return it }
        awaitCurrentEval(uri)
        val doc = documentStore.get(uri) ?: return null
        val home = contexts.home(uri)
        // One universe per request, as in `computeXdlHover`.
        val universe = home.universe
        val presets = presetTableForHover(doc, home, universe)
        return cacheFirstXdl(
            uri, position, home, universe,
            // Deliberate: the preset lookup comes first, and not as a fallback. `EffectiveValueDefinition.compute` and
            // `DefinitionProvider.compute` resolve the scope that a head reaches, however the head reaches it. They
            // would lead a preset invocation to the declaration of its root, record or extension, and not to the map
            // entry (`docs/specs/presets-spec.md` §10). `invocationLayer` and `liveInvocationEntry` give a preset only
            // where the written head differs from the name of the scope, and a head that names its scope keeps its
            // target.
            fromCache = { found, _, index ->
                PresetSupport.invocationLayer(found, doc.text, presets)
                    ?.let { layer -> LocationResolver()(layer.documentName, layer.loc, layer.endLoc) }
                    ?: EffectiveValueDefinition.compute(found, index)
            },
            fromLive = { element, universe ->
                (PresetSupport.liveInvocationEntry(element, universe.registry, universe.index, presets) as? PresetLayer)
                    ?.let { layer -> LocationResolver()(layer.documentName, layer.loc, layer.endLoc) }
                    ?: DefinitionProvider.compute(element, universe.registry, universe.index)
            },
        )
    }

    /** The [Location] of the JVM source of the reaction whose `ClassRef` is under the cursor, or null. */
    private fun reactionClassRefDefinitionAt(uri: String, position: Position): Location? {
        val doc = documentStore.get(uri) ?: return null
        val parsed = doc.xdlParse as? ParseResult.Valid ?: return null
        return ReactionClassRefDefinition.compute(parsed.file, parsed.sourceMap.offsetOfLspPosition(position), uri)
    }

    /**
     * The answer of a `.xdl` request read first from the cached tree, by [fromCache] (the cache lane), else from the
     * element under the cursor in the text, by [fromLive] (the text lane). Null when [uri] is not open or neither lane
     * gives an answer. The cursor is
     * read through the document's `SourceMap`, which an [xdl.data.ParseResult] holds whether or not the parse
     * succeeded.
     *
     * The tree is read also when the current text does not parse, so that the last good tree serves hover and goto
     * through an edit. Its positions can then lag behind the text, and the answer is a best effort. The text lane
     * requires a clean parse ([NamedElementFinder]).
     *
     * The caller passes [universe], from which it reads its own defaults, presets and registry. A second read of the
     * field here could give this walk the index of another universe. [home] is the context of [uri], for the
     * descriptor role by which the text lane reads the document's rules.
     */
    private inline fun <T> cacheFirstXdl(
        uri: String,
        position: Position,
        home: SchemaContext,
        universe: Universe,
        fromCache: (FoundNode, xdl.text.SourceMap, SchemaIndex) -> T?,
        fromLive: (NamedElement, Universe) -> T?,
    ): T? {
        val doc = documentStore.get(uri) ?: return null
        val sourceMap = doc.xdlParse.sourceMap
        val cursor = sourceMap.offsetOfLspPosition(position)
        caches.cachedEval(uri)?.let { cached ->
            EffectiveValueFinder.find(cached.definition, cursor)?.let { found ->
                fromCache(found, sourceMap, universe.index)?.let { return it }
            }
        }
        val parsed = doc.xdlParse as? xdl.data.ParseResult.Valid ?: return null
        val slots = RuleSlots.of(parsed.file, universe.registry, descriptorRoleOf(uri, home))
        val element = NamedElementFinder.find(parsed.file, cursor, parsed.sourceMap, slots) ?: return null
        return fromLive(element, universe)
    }

    /**
     * The [SchemaNamedElement] under the cursor in the `.xdls` [uri], with its parsed file, which holds the package
     * that a qualified name is rendered in. Null when the text does not parse or the cursor is on no named element.
     */
    private fun parseSchemaForCursor(
        uri: String,
        position: Position,
        registry: xdl.eval.SchemaRegistry,
    ): Pair<SchemaNamedElement, xdl.schema.ast.SchemaFile>? {
        val doc = documentStore.get(uri) ?: return null
        val valid = doc.xdlsParse as? xdl.schema.ParseResult.Valid ?: return null
        val cursor = valid.sourceMap.offsetOfLspPosition(position)
        // The `///` doc references resolve in the open text, whose offsets the cursor has, and not in the universe's
        // copy, which can be one debounce behind. They resolve against the universe's registry, as the other names
        // here do. Only the run under the cursor is resolved, and a cursor outside every doc comment resolves nothing.
        val docReferences =
            xdl.eval.XdlsDocResolver(registry).resolveAt(uri, valid.file, valid.sourceMap, cursor)
        val element = SchemaNamedElementFinder.find(valid.file, cursor, valid.sourceMap, docReferences)
            ?: return null
        return element to valid.file
    }
    // endregion

    // region Inlay hints
    /**
     * The inlay hints of [uri], by its [DocClass]. A `.xdl` config reads them from its cached tree
     * ([computeXdlInlayHints]). An effective view reads them from its sidecar ([computeEffectiveViewInlayHints]), with
     * [inlayHintPreserveLocations] and the [LocationResolver] as for a config, so that a chip that navigates
     * behaves as on a config. A schema and the other derived classes have none.
     *
     * One [LocationResolver] serves the request, since a document can resolve the same host of `defaults [ … ]` many
     * times.
     */
    private fun computeInlayHints(uri: String, evalDeadline: Long): List<InlayHint> {
        val locations = LocationResolver()
        return when (docClassOf(uri)) {
            DocClass.EffectiveView -> computeEffectiveViewInlayHints(uri, locations)
            DocClass.XdlConfig, DocClass.PluginScratch -> computeXdlInlayHints(uri, locations, evalDeadline)
            // A schema has no inlay hint. No tree is cached for a generated copy or a derived descriptor, which are not
            // evaluable, so the parse and the cache read of `computeXdlInlayHints` would find nothing.
            DocClass.XdlsSchema, is DocClass.GeneratedCopy, DocClass.DerivedDescriptor -> emptyList()
        }
    }

    /**
     * The provenance inlays of an effective view (`docs/specs/effective-view.md` §5), read from the spans of its
     * sidecar by [EffectiveViewInlays]. They are always on, with no option of [inlayHintClasses], since they are what
     * a view is for. No tree is cached for a view, which is not evaluated.
     */
    private fun computeEffectiveViewInlayHints(uri: String, locations: LocationResolver): List<InlayHint> {
        val session = effectiveViewSession(uri) ?: return emptyList()
        val sidecar = session.sidecar ?: return emptyList()
        return EffectiveViewInlays.compute(
            // The spans of the sidecar and of the poison overlay, so that a poison of the overlay shows the chip that a
            // poison span of the renderer shows.
            effectiveViewSurfaceSpans(session), session.sourceMap, sidecar.header.sourceUri, uri, inlayHintPreserveLocations, locations::invoke,
        )
    }

    /**
     * The inlay hints of a `.xdl` config, read from its cached tree. None when [inlayHintClasses] is empty, the text
     * does not parse, or no current tree is cached ([CachedEval.isCurrentAt]). A chip is placed at the offsets of its
     * tree, so none comes from the last good tree of another text. Nor does one come from a tree that the text no
     * longer evaluates to.
     */
    private fun computeXdlInlayHints(uri: String, locations: LocationResolver, evalDeadline: Long): List<InlayHint> {
        if (inlayHintClasses.isEmpty()) return emptyList()
        val doc = documentStore.get(uri) ?: return emptyList()
        val parsed = doc.xdlParse as? xdl.data.ParseResult.Valid ?: return emptyList()
        awaitCurrentEval(uri, evalDeadline)
        val cached = currentCachedEval(uri, doc.version) ?: return emptyList()
        // The class `Extensions` calls `registry.extensionsFor` with scopes of the cached tree, by identity, so only
        // the registry that the tree was evaluated against answers it. A tooltip describes declarations from the
        // current universe, its index for the AST and its registry for the `applies to` line. Both come from one read,
        // so that a chip does not pair a declaration of one universe with the applicability of another.
        val universe = contexts.home(uri).universe
        return InlayHintProvider.compute(
            cached.definition, parsed.sourceMap, cached.universe.registry, universe.index, universe.registry,
            inlayHintClasses, inlayHintPreserveLocations, inlayHintTooltipFormat, locations::invoke,
        )
    }
    // endregion

    // region Location resolution
    /**
     * The [xdl.text.SourceMap] of [documentName]: the map of its open buffer when the buffer parses as a `.xdl`, else
     * a map built from its text on disk. Null when it is neither open nor a readable file. A map depends only on the
     * text, and the server builds the map of a closed document with no parse.
     */
    private fun loadSourceMap(documentName: String): xdl.text.SourceMap? =
        (documentStore.get(documentName)?.xdlParse as? ParseResult.Valid)?.sourceMap
            ?: readFromDisk(documentName)?.let { xdl.text.SourceMap.build(it) }

    /**
     * The resolver of a range of a document to a [Location], which reads the source map of each document once
     * ([loadSourceMap]). One operation, such as a publish of diagnostics or a request of inlay hints or references,
     * can resolve the same host of `defaults [ … ]` many times. An example is a settings file that several properties
     * name in their `relatedInformation`.
     *
     * Deliberate: an operation makes an instance of its own, and the resolver is not a field of [Coordinator]. The text
     * of a closed document can change on disk between two requests, and nothing here may outlive one.
     */
    private inner class LocationResolver {
        private val sourceMaps = HashMap<String, xdl.text.SourceMap?>()

        operator fun invoke(documentName: String, loc: Int, endLoc: Int): Location? =
            sourceMaps.getOrPut(documentName) { loadSourceMap(documentName) }
                ?.let { Location(documentName, Positions.rangeFor(loc, endLoc, it)) }
    }

    /**
     * This diagnostic, with one `DiagnosticRelatedInformation` for each of [related] whose origin [locations]
     * resolves, as for the goto of an inlay hint. Sets `relatedInformation` only when one resolves, and it stays null
     * otherwise, which LSP 3.17 reads as absent. An origin with no document, such as the `"config"` pseudo-document,
     * resolves to nothing.
     *
     * Deliberate: the related locations are attached here, and not by `Diagnostics`, which stays a pure function.
     * Their resolution reads the document store and the disk.
     */
    private fun Diagnostic.withRelated(related: List<RelatedLocation>, locations: LocationResolver): Diagnostic = apply {
        if (related.isEmpty()) return@apply
        val info = related.mapNotNull { rl ->
            locations(rl.documentName, rl.loc, rl.endLoc)?.let { DiagnosticRelatedInformation(it, rl.message) }
        }
        if (info.isNotEmpty()) relatedInformation = info
    }
    // endregion

    // region Commands
    /**
     * The result of the `workspace/executeCommand` command [name], answered after the wait of [afterQueuedWork]
     * ([XdlWorkspaceService.executeCommand]), or null for an unknown command. The wait of [onWriterAfterQueuedWork]
     * computes the two exports read from the writer's own state instead ([handleEffectiveJson],
     * [handleContributionsJson]), and the commands of a server extension ([computeExtensionCommand]). An export that
     * fails completes the answer exceptionally ([exportResult]).
     *
     * - [InlayHintCommands.GOTO] navigates from a part of an inlay hint, for a client that ignores
     *   `InlayHintLabelPart.location`, such as LSP4IJ. It reads `[uri, startLine, startChar, endLine, endChar]` from
     *   its arguments, and sends `window/showDocument` to the client.
     * - [ExplainCommands.EXPLAIN_VALUE] and [ExplainCommands.SHOW_EFFECTIVE_DEFINITION] give their rendered text as
     *   the result, and also write it to a file that the client opens ([deliverExplainText], [deliverEffectiveView]).
     */
    private fun executeQueuedCommand(name: String?, arguments: List<Any?>): CompletableFuture<Any?> = when (name) {
        InlayHintCommands.GOTO -> {
            val args = InlayHintCommands.parseGotoArgs(arguments)
            if (args == null) CompletableFuture.completedFuture(null)
            else window.showDocument(args.uri, args.range).thenApply { null }
        }
        REFRESH_SCHEMAS_COMMAND -> {
            logger.info("multiverse: xdl.refreshSchemas invoked — reloading universes")
            loadManifests()
            CompletableFuture.completedFuture(null)
        }
        ReactionCommands.BIND -> handleBindReaction(ReactionCommands.parseBindArgs(arguments))
        ExplainCommands.EXPLAIN_VALUE -> {
            val args = ExplainCommands.parseExplainValueArgs(arguments)
            if (args == null) CompletableFuture.completedFuture(null)
            else CompletableFuture.completedFuture(handleExplainValue(args.uri, args.position) as Any?)
        }
        ExplainCommands.SHOW_EFFECTIVE_DEFINITION -> {
            val uri = ExplainCommands.parseSingleString(arguments)
            if (uri == null) CompletableFuture.completedFuture(null)
            else CompletableFuture.completedFuture(handleShowEffectiveDefinition(uri) as Any?)
        }
        ExplainCommands.CATALOG_JSON ->
            exportResult { handleCatalogJson(ExplainCommands.parseSingleString(arguments)) }
        ExplainCommands.LIST_SCRIPTS_JSON ->
            exportResult { handleListScriptsJson(ExplainCommands.parseSingleString(arguments)) }
        else -> CompletableFuture.completedFuture(null)
    }

    /**
     * The text of `xdl.explainValue` at [position] in [uri], read on the request thread from the current cached tree
     * and from the defaults that hover shows ([defaultsEnvironmentForHover]). Writes the text to a file that the
     * client opens ([deliverExplainText]).
     */
    private fun handleExplainValue(uri: String, position: Position): String {
        awaitCurrentEval(uri)
        val doc = documentStore.get(uri)
        // Only the current tree, since the cursor is a position in the current text.
        val cached = currentCachedEval(uri, doc?.version)
        if (doc == null || cached == null) return ExplainValueRenderer.NOTHING_TO_EXPLAIN
        val home = contexts.home(uri)
        val defaults = defaultsEnvironmentForHover(doc, home, home.universe)
        val presets = presetTableForHover(doc, home, home.universe)
        val cursor = doc.xdlParse.sourceMap.offsetOfLspPosition(position)
        val found = ExplainValueRenderer.explainValue(cached.definition, cursor, defaults, presets)
            ?: return ExplainValueRenderer.NOTHING_TO_EXPLAIN
        deliverExplainText(uri, found.propertyName, found.text)
        return found.text
    }

    /**
     * The text of `xdl.showEffectiveDefinition` for [uri], the current cached tree rendered as a `.xdl` by
     * [xdl.eval.EffectiveViewRenderer] (`docs/specs/effective-view.md`). Writes the text and the sidecar of its
     * [ProvenanceSpan]s, and has the client open the text ([deliverEffectiveView]).
     */
    private fun handleShowEffectiveDefinition(uri: String): String {
        awaitCurrentEval(uri)
        // Only the current tree, since the spans of the view lead back into the current text.
        val cached = currentCachedEval(uri) ?: return ExplainValueRenderer.NOTHING_TO_EXPLAIN
        val rendered = EffectiveViewRenderer.render(cached.definition, effectiveViewHead(cached.definition, cached.universe.registry))
        deliverEffectiveView(uri, cached, rendered)
        return rendered.text
    }

    /**
     * The head of the view of [definition]: the spelling that resolves its root at the top level in [registry], the
     * registry that the tree was evaluated against. The view then reads back as its source does, in hover, goto and
     * the poison overlay. It is the bare block name while one root declares it, else the root's qualified block name.
     * A block name that several roots share does not resolve bare (`docs/specs/root-block-names.md` §2.1). A root
     * with neither spelling, declared in no package or beside another root of its package with its block name, is
     * reachable only through a preset. It keeps the bare name, and its view is the only one whose head does not
     * resolve.
     */
    private fun effectiveViewHead(definition: EffectiveDefinition, registry: SchemaRegistry): String {
        val blockName = definition.blockName
        if (registry.rootsWithBlockName(blockName).size == 1) return blockName
        return registry.qualifiedBlockNameOf(definition.root) ?: blockName
    }
    // endregion

    // region Server extension commands
    /**
     * The result of the command [name] of a [xdl.lsp.extension.ServerExtension], computed on the writer, as the
     * exports of the effective definition and of the contributions are. The extension reads the server through
     * [extensionView], valid only during the call.
     */
    private fun computeExtensionCommand(name: String, arguments: List<Any?>): Any? {
        checkOnWriter()
        val extension = checkNotNull(extensions.extensionFor(name)) { "no server extension answers '$name'" }
        return extension.execute(name, arguments, extensionView)
    }

    /** The server as the command of an extension reads it, the open configs of [documentStore], read on the writer. */
    private val extensionView = object : xdl.lsp.extension.WriterView {
        override fun config(uri: String): xdl.lsp.extension.ConfigDocument? {
            checkOnWriter()
            val doc = documentStore.get(uri)?.takeIf { isXdl(it) } ?: return null
            return ExtensionConfig(doc)
        }
    }

    private inner class ExtensionConfig(private val doc: Document) : xdl.lsp.extension.ConfigDocument {
        override val uri: String get() = doc.uri
        override val text: String get() = doc.text
        override val textSha: String by lazy { EffectiveViewSidecarCodec.sha256(doc.text) }
        override val parse: xdl.data.ParseResult get() = doc.xdlParse

        override fun prepare(): xdl.lsp.extension.PreparedConfig {
            checkOnWriter()
            val prep = prepareXdlEval(doc)
            val presets = presetTableForHover(doc, prep.home, prep.universe)
            return object : xdl.lsp.extension.PreparedConfig {
                override val registry get() = prep.universe.registry
                override val index get() = prep.universe.index
                override val presets get() = presets
                override val defaultsErrors get() = prep.ownDefaultsErrors(doc.uri)
                override val defaultsWarnings get() = prep.ownDefaultsWarnings(doc.uri)
                override fun evaluate() = prep.evaluate(doc).evaluation
                override fun evaluateText(file: xdl.data.ast.ConfigFile, sourceMap: xdl.text.SourceMap) =
                    prep.evaluateText(file, sourceMap)
            }
        }
    }
    // endregion

    // region JSON exports
    /**
     * The answer of `workspace/executeCommand` for the payload of [export]. A payload completes the request, and an
     * [ExportFailure] completes it exceptionally. A failure carries no payload, so that every payload that reaches the
     * client comes from [exportObj] and carries the format marker ([ExplainCommands.EXPORT_FORMAT]).
     *
     * Deliberate: the failure fails the future, and is not thrown out of [executeQueuedCommand]. A caller then handles
     * one outcome in one way, and LSP4J gets the shape that its `DEFAULT_EXCEPTION_HANDLER` reads first, the exception
     * or a `CompletionException` around it. LSP4J 1.0.0 also unwraps a thrown `RuntimeException`, a detail of the
     * library that the server does not use.
     *
     * Deliberate: an exception other than a `ResponseErrorException`, which [ExportFailure] throws, is not caught. It
     * is not a degraded result but a bug, and LSP4J turns it into an `InternalError` with the stack trace in `data`.
     */
    private fun exportResult(export: () -> String): CompletableFuture<Any?> =
        try {
            CompletableFuture.completedFuture(export())
        } catch (e: ResponseErrorException) {
            CompletableFuture.failedFuture(e)
        }

    private fun handleEffectiveJson(uri: String?): String {
        if (uri == null) ExportFailure.missingArgument("document uri")
        val export = effectiveForExport(uri) ?: ExportFailure.noEffectiveDefinition()
        return EffectiveDefinitionJson.serialize(export.definition)
    }

    private fun handleContributionsJson(uri: String?): String {
        if (uri == null) ExportFailure.missingArgument("document uri")
        // The defaults are folded on the writer, from the universe that the tree was evaluated against; see
        // `EffectiveForExport.defaults`.
        val export = effectiveForExport(uri, withDefaults = true) ?: ExportFailure.noEffectiveDefinition()
        return ContributionsJson.serialize(export.definition, export.defaults)
    }

    /**
     * An effective definition to export, with the universe and the home context that it was evaluated against. What
     * is read with [definition] comes from [universe], the universe that [prepareXdlEval] read, as for a [CachedEval].
     * A lookup by identity over the resolved types of a tree finds nothing in another registry.
     */
    private class EffectiveForExport(
        val definition: EffectiveDefinition,
        val universe: Universe,
        val home: SchemaContext,
        /**
         * The defaults of the exported document, folded on the writer from [universe]
         * ([defaultsEnvironmentForHover]). [DefaultsEnvironment.forScope] reads resolved types by identity, and an
         * environment of another universe would report no contribution. [DefaultsEnvironment.EMPTY] unless the caller
         * asks for it (`withDefaults` of [effectiveForExport]), since only the contributions export reads defaults.
         */
        val defaults: DefaultsEnvironment = DefaultsEnvironment.EMPTY,
    )

    /**
     * The effective definition of the open `.xdl` [uri] for an export, evaluated on the writer from its current text,
     * universe and defaults, with the defaults when [withDefaults]. Null when [uri] is not an open `.xdl` or its
     * evaluation gives no definition, whatever tree the cache holds for it. Writer only, as [computeDiagnosticReport]
     * is for diagnostics.
     *
     * Deliberate: it evaluates the document and does not read the evaluation cache ([CoordinatorCaches.cachedEval]).
     * The evaluation pool writes the cache, and when an export runs, the cache may hold no tree, as right after a
     * `didOpen`. It may also hold one of these trees:
     *
     * - the tree of the text before an edit whose evaluation has not committed;
     * - the last good tree of a text that no longer evaluates;
     * - the tree of the same text under defaults or a universe since replaced, by an edit of a defaults host or a
     *   rebuild.
     *
     * A read of the cache on the writer does not separate these trees from the tree of the current text. An
     * evaluation on the writer is of the text, the universe and the defaults that the export is asked about. A client
     * can then send `didOpen` and `executeCommand` with no
     * pull of diagnostics between them.
     */
    private fun effectiveForExport(uri: String, withDefaults: Boolean = false): EffectiveForExport? {
        checkOnWriter()
        val doc = documentStore.get(uri)
        if (doc == null || !isXdl(doc)) return null
        val prep = prepareXdlEval(doc)     // reads the home and its universe once
        val definition = prep.evaluate(doc).effectiveDefinition ?: return null
        return EffectiveForExport(
            definition, prep.universe, prep.home,
            if (withDefaults) defaultsEnvironmentForHover(doc, prep.home, prep.universe) else DefaultsEnvironment.EMPTY,
        )
    }

    private fun handleCatalogJson(uri: String?): String {
        if (uri == null) ExportFailure.missingArgument("document uri")
        // A catalog reads the schemas and requires no evaluation. Its universe is the universe that the current tree
        // of the document was evaluated against, when it has one (`CachedEval.isCurrentAt`), else the universe of its
        // home context.
        // The universe is read once and passed whole, since the serializer reads its registry and its alias table.
        val universe = currentCachedEval(uri)?.universe ?: contexts.home(uri).universe
        return CatalogJson.serialize(universe, catalogContextLabel(uri))
    }

    /**
     * The `context` label of the catalog, `settings` or `project`, read from the name of the script, since a
     * [SchemaContext] has no such flag. Null for a document that is not a `.gradle.xdl`.
     */
    private fun catalogContextLabel(uri: String): String? = when {
        uri.endsWith(SETTINGS_FILE) -> "settings"
        isConfigScript(uri) -> "project"
        else -> null
    }

    /**
     * The payload of `xdl.listScriptsJson`, `{format, scripts: [...]}`: the `.gradle.xdl` scripts of the build at
     * [rootPath], the settings script and every project script, from the `configScriptPaths` of its manifest. The
     * paths are relative to the root, with the settings script first. Only the build whose settings script is at
     * `<root>/settings.gradle.xdl` counts, and a nested or included build, with its settings in a subdirectory, is left
     * out. `scripts` is empty when no manifest covers the root, and the client may then search the file system.
     *
     * Deliberate: the payload is an object and not a bare array, so that it has a place for
     * [ExplainCommands.EXPORT_FORMAT]. A top-level array has no place for a version, and a verb whose payload is one
     * would escape the client's check of the format.
     *
     * An empty `scripts` answers that no manifest covers the root, and the request succeeds.
     *
     * Deliberate: a missing [rootPath] gets no empty answer, which would make that call look like a build with no
     * sync. It fails with [ExportFailure], as the missing argument of every export does.
     */
    private fun handleListScriptsJson(rootPath: String?): String {
        if (rootPath == null) ExportFailure.missingArgument("build root")
        // Both sides resolve their symlinks with `Uris.normalize`, as the routing of a request does. The manifest holds
        // real paths, since Gradle resolves them, such as macOS's `/tmp` to `/private/tmp`. `Uris.normalize` resolves
        // the longest prefix that exists when the file does not, so a script that the manifest declares and the disk
        // lacks still matches.
        //
        // Deliberate: not `toAbsolutePath().normalize()`, which resolves no link, while the client's root may be the
        // path through one. Nor a lexical fallback for a missing file, which would leave such a script out of the list.
        val rootDir = Uris.normalize(Path.of(rootPath))
        val settingsAtRoot = Uris.normalize(rootDir.resolve(SETTINGS_FILE))
        val context = contexts.all().firstOrNull { ctx ->
            ctx.declaredConfigScriptPaths().any { Uris.normalize(it) == settingsAtRoot }
        }
        val paths = context?.declaredConfigScriptPaths().orEmpty()
            .map { Uris.normalize(it) }
            .map { rootDir.relativize(it).toString() }
            .distinct()
            .sortedWith(compareBy({ it != SETTINGS_FILE }, { it }))
        return exportObj("scripts" to Json.Arr(paths.map(Json::Str))).render()
    }
    // endregion

    // region Delivery of explanations and effective views
    /**
     * Writes the sidecar of [rendered], has the text written by the client or by the server, and has the client open
     * the text, by the delivery of `docs/specs/effective-view.md` §2.1. The capability of the client is
     * [createFileSupported], and its edit [effectiveViewCreateEdit]. A failure is ignored, as in [deliverExplainText].
     *
     * The request is in `runCatching` too, since a client that does not conform can throw rather than fail the future.
     */
    private fun deliverEffectiveView(uri: String, cached: CachedEval, rendered: RenderedEffectiveView) {
        runCatching {
            val root = scratchRootFor(uri) ?: return
            val sourceUri = Uris.canonicalUri(uri)
            val header = EffectiveViewSidecarHeader(
                sourceUri = sourceUri,
                sourceGeneration = cached.version,
                renderedSha256 = EffectiveViewSidecarCodec.sha256(rendered.text),
                contextId = cached.contextId,
            )
            val sidecarText = EffectiveViewSidecarCodec.write(header, rendered.spans)
            val paths = EffectiveViewFiles.resolve(root, sourceUri) ?: return
            // The sidecar comes first. A reader that finds it before the client's edit applies finds a hash that
            // differs from the text, and reads the view as one with no sidecar (`docs/specs/effective-view.md` §2).
            EffectiveViewFiles.writeIfChanged(paths.sidecarFile, sidecarText)
            val textUri = Uris.toUri(paths.textFile)
            if (!createFileSupported) {
                EffectiveViewFiles.writeIfChanged(paths.textFile, rendered.text)
                window.showDocument(textUri, topOfFile())
                return
            }
            val editFuture = runCatching { window.applyEdit(effectiveViewCreateEdit(textUri, rendered.text)) }
                .getOrElse { CompletableFuture.completedFuture(false) }
            editFuture.handle { applied: Boolean?, _ ->
                if (applied != true) EffectiveViewFiles.writeIfChanged(paths.textFile, rendered.text)
                window.showDocument(textUri, topOfFile())
            }
        }
    }

    /**
     * The `workspace/applyEdit` edit that has the client write the text of an effective view: a `CreateFile` that
     * overwrites, followed by a [TextDocumentEdit] that replaces the whole document. An earlier run may have written
     * the file, which is then replaced.
     *
     * The replaced range ends at `Position(Int.MAX_VALUE, 0)`, which a client that conforms to LSP 3.17 clamps to the
     * end of the document. This function is not given the length of the target, unlike [SentText.computeFormatting],
     * which measures an open document. The target may be the empty file that `CreateFile` made, or an open view of an
     * earlier run. A range that ends too early would leave old text behind.
     *
     * Deliberate: both options of [CreateFileOptions] are set, `overwrite` to true and `ignoreIfExists` to false, and
     * neither is null. LSP4IJ unboxes `getIgnoreIfExists()` with no null check, and a null there makes
     * `LSPIJUtils.applyCreateFile` throw when the client has the file open. `overwrite` takes precedence when both are
     * set (LSP 3.17), so the false `ignoreIfExists` has no effect.
     */
    private fun effectiveViewCreateEdit(uri: String, text: String): WorkspaceEdit {
        val options = CreateFileOptions().apply {
            overwrite = true
            ignoreIfExists = false
        }
        val create: ResourceOperation = CreateFile(uri, options)
        val replace = TextEdit(Range(Position(0, 0), Position(Int.MAX_VALUE, 0)), text)
        val fill = TextDocumentEdit(
            VersionedTextDocumentIdentifier(uri, null),
            listOf(Either.forLeft<TextEdit, SnippetTextEdit>(replace)),
        )
        return WorkspaceEdit(listOf(Either.forRight(create), Either.forLeft(fill)))
    }

    /**
     * Writes [text] to `<root>/.gradle/xdl/lsp/explain/<doc-basename>.<label>.txt`, with the root of
     * [scratchRootFor], and has the client open the file with `window/showDocument`. It is a best effort. A failure,
     * such as no root to write under or an error of the file system, is ignored, and the result of the command holds
     * the text. The file is written only when its content changes ([ScratchArea.writeIfChanged]), so that a repeated
     * explanation of an unchanged value leaves its modification time unchanged.
     */
    private fun deliverExplainText(uri: String, label: String, text: String) {
        ScratchArea.bestEffort {
            val root = scratchRootFor(uri) ?: return
            val dir = ScratchArea.dirFor(root, "explain")
            if (!ScratchArea.createDirectoriesSafely(dir)) return
            val file = dir.resolve("${docBasename(uri)}.$label.txt")
            ScratchArea.writeIfChanged(file, text)
            window.showDocument(Uris.toUri(file), topOfFile())
        }
    }

    /**
     * The directory under which the scratch files of [uri] are written. It is the build root of its home context, the
     * `rootDir` of its `ConfigScripts` selector, when the context has one. Else it is the workspace folder that holds
     * [uri], the longest of [lastWorkspaceFolderUris], or the first folder when none holds it, as for the fallback or a
     * plugin-sources context. Null when neither resolves, for a URI that is not `file:` or with no workspace folder.
     */
    private fun scratchRootFor(uri: String): Path? {
        scratchRootFor(contexts.home(uri))?.let { return it }
        val docPath = Uris.toPath(uri) ?: return null
        val folderPaths = lastWorkspaceFolderUris.mapNotNull { Uris.toPath(it) }
        return folderPaths.filter { docPath.startsWith(it) }.maxByOrNull { it.nameCount }
            ?: folderPaths.firstOrNull()
    }
    // endregion

    // region Reaction binding
    /**
     * Binds a reaction that "Add Reaction" generated to a plugin, when the edit of the action could not. With no plugin
     * descriptor, it tells the user that the reaction is not bound. With several, it asks the user which plugin to
     * bind it to, and has the client apply the edit of that descriptor. Either way, it then has the client open the
     * new file.
     */
    private fun handleBindReaction(args: ReactionCommands.BindArgs?): CompletableFuture<Any?> {
        if (args == null) return CompletableFuture.completedFuture(null)
        val openAt = Range(Position(args.todoLine, 0), Position(args.todoLine, 0))
        val reactionName = args.classRef.removePrefix(":").substringAfterLast(".")
        if (args.descriptorUris.isEmpty()) {
            window.showMessage(
                org.eclipse.lsp4j.MessageType.Info,
                "Generated $reactionName — no plugin descriptor here, so it won't be bound until you add " +
                    "it to a plugin's reactions.",
            )
            return window.showDocument(args.javaUri, openAt).thenApply { null }
        }
        val byId = args.descriptorUris.associateBy { ReactionBinding.pluginIdOf(it) }
        val labels = byId.keys.sorted() + DONT_BIND
        return window.showMessageRequest("Bind $reactionName to which plugin?", labels).thenCompose { choice ->
            val chosenUri = byId[choice]
            val bound = if (chosenUri != null) {
                // Computed on the writer when the reply arrives, after a change that the client sent the descriptor
                // before its reply. The edit is then computed from the text that it applies to.
                CompletableFuture.supplyAsync({ bindEditFor(chosenUri, args.classRef) }, writer)
                    .thenCompose { edit -> edit?.let { window.applyEdit(it) } ?: CompletableFuture.completedFuture(false) }
                    .exceptionally { false }
                    .thenApply { applied ->
                        // The reaction exists either way, and is opened. When the descriptor does not parse or the
                        // client refuses the edit, the user is told what to bind by hand.
                        if (!applied) {
                            window.showMessage(
                                org.eclipse.lsp4j.MessageType.Warning,
                                "Generated $reactionName, but could not add ${args.classRef} to the reactions of $choice; add it there to bind it.",
                            )
                        }
                    }
            } else {
                CompletableFuture.completedFuture(Unit)
            }
            bound.thenCompose { window.showDocument(args.javaUri, openAt) }.thenApply { null }
        }
    }

    /**
     * The edit that appends [classRef] to the reactions of the descriptor [descriptorUri], or null when the descriptor
     * cannot be read or parsed, or [ReactionBinding.appendEdit] gives none. Writer only. It reads the descriptor's open
     * buffer, found by canonical identity and addressed by the URI the client opened it under, else its text on disk.
     * An edit of an open buffer carries its version where the client checks versions ([versionedRenameEdits]), and
     * applies only to the text it was computed from.
     */
    private fun bindEditFor(descriptorUri: String, classRef: String): org.eclipse.lsp4j.WorkspaceEdit? {
        val open = documentStore.byCanonical(Uris.canonicalUri(descriptorUri))?.let(documentStore::get)
        val uri = open?.uri ?: descriptorUri
        val content = open?.text
            ?: readFromDisk(descriptorUri)
            ?: return null
        val descriptor = ReactionBinding.parse(uri, content) ?: return null
        val edit = ReactionBinding.appendEdit(descriptor, classRef) ?: return null
        if (open == null || !versionedRenameEdits) return org.eclipse.lsp4j.WorkspaceEdit(mapOf(uri to mutableListOf(edit)))
        val change = TextDocumentEdit(VersionedTextDocumentIdentifier(uri, open.version), listOf(Either.forLeft(edit)))
        return org.eclipse.lsp4j.WorkspaceEdit(listOf(Either.forLeft<TextDocumentEdit, ResourceOperation>(change)))
    }
    // endregion

    // region Code actions
    /**
     * The code actions at [range] in [uri], filtered by the kinds of `CodeActionContext.only` ([wantsKind]). The quick
     * fixes of the diagnostics of [context] are these:
     *
     * - [DidYouMeanQuickFix], for a `C-DID-YOU-MEAN` diagnostic, or an `R-UNRESOLVED-REFERENCE` one with suggestions;
     * - [QualifyTargetQuickFix], one action per candidate of a `C-AMBIGUOUS-TARGET`, for an ambiguous head of a
     *   defaults rule or a top-level head that names a shared block name;
     * - [UnionBranchQuickFix], for a record value that several branches of a union match;
     * - [MissingPropertyQuickFix] and [DefaultsConflictQuickFix], for a missing required property and for conflicting
     *   defaults, which read the cached tree to find the record and to shape the insertion that completion would make;
     * - [OwnValueQuickFix], which writes `P { reset [ … ] }`, for a conflict of defaults at a container;
     * - [PlaneFlipQuickFix], which turns an `append` into a `prepend` or the reverse, for such a conflict whose
     *   `Diagnostic.data.escapes` names the opposite plane;
     * - [EmptySeedQuickFix], for a `W-COMPOSE-NONEMPTY-EMPTY-SEED`, which turns a bare seed `[]` or `[:]` into
     *   `{ reset [] }` or `{ reset [:] }`;
     * - [RedundantDefaultQuickFix], for a `W-DEFAULT-REDUNDANT`, which deletes the redundant assignment of a rule body;
     * - [AddImportQuickFix] and [DuplicateImportQuickFix], for an unresolved reference to another package and for a
     *   duplicate import in a `.xdls`.
     *
     * The cursor also gives two refactors with no diagnostic. [AddReactionAction] acts on a reaction target in a
     * `.xdls`. [ComposeAsRefactor], a `RefactorRewrite`, acts on a container property of a `.xdl`, in a config or a
     * rule body, whose written value is a bare literal that is not empty.
     */
    private fun computeCodeActions(
        uri: String,
        context: org.eclipse.lsp4j.CodeActionContext,
        range: org.eclipse.lsp4j.Range?,
        evalDeadline: Long,
    ): List<org.eclipse.lsp4j.CodeAction> {
        // A document class that is not editable, such as an effective view (`docs/specs/effective-view.md` §5), is
        // derived and read-only, and gets no code action. A read-only schema that a manifest supplies, and a generated
        // copy, still get them; see the `TODO`s of `DocClass.editable`.
        if (!docClassOf(uri).editable) return emptyList()
        val only = context.only
        val doc = documentStore.get(uri)
        // Only the current tree, as for rename (`freshCachedDefinition`), since the quick fixes that read it place
        // their edits at its offsets. A text that does not parse or no longer evaluates gets none of them. The tree is
        // read, and its evaluation waited for, only where an action needs it.
        val cachedEval by lazy {
            awaitCurrentEval(uri, evalDeadline)
            currentCachedEval(uri, doc?.version)
        }
        // The document's parse gives the `sourceMap`, and the `ConfigFile` that `OwnValueQuickFix` and
        // `PlaneFlipQuickFix` read, so that no fix parses the text again.
        val parsedConfig = doc?.xdlParse as? xdl.data.ParseResult.Valid
        val sourceMap = parsedConfig?.sourceMap
        val quickFixes = if (wantsKind(only, org.eclipse.lsp4j.CodeActionKind.QuickFix)) {
            context.diagnostics.flatMap { diag ->
                val dym = DidYouMeanQuickFix.actionsFor(uri, diag)
                val qualify = QualifyTargetQuickFix.actionsFor(uri, diag)
                val union = UnionBranchQuickFix.actionsFor(uri, diag)
                val definition = if (doc != null && parsedConfig != null && sourceMap != null) cachedEval?.definition else null
                val cacheFixes = if (doc != null && parsedConfig != null && sourceMap != null && definition != null) {
                    MissingPropertyQuickFix.actionsFor(uri, diag, doc.text, sourceMap, definition) +
                        DefaultsConflictQuickFix.actionsFor(uri, diag, doc.text, sourceMap, definition) +
                        OwnValueQuickFix.actionsFor(uri, diag, doc.text, parsedConfig.file, sourceMap, definition) +
                        PlaneFlipQuickFix.actionsFor(uri, diag, parsedConfig.file, sourceMap, definition) +
                        EmptySeedQuickFix.actionsFor(uri, diag, doc.text, sourceMap) +
                        RedundantDefaultQuickFix.actionsFor(uri, diag, doc.text, sourceMap)
                } else emptyList()
                val addImport = if (uri.endsWith(".xdls") && doc != null) {
                    AddImportQuickFix.actionsFor(uri, diag, contexts.home(uri).universe.index, doc.text)
                } else emptyList()
                val dedupeImport = if (uri.endsWith(".xdls") && doc != null) {
                    DuplicateImportQuickFix.actionsFor(uri, diag, doc.text)
                } else emptyList()
                dym + qualify + union + cacheFixes + addImport + dedupeImport
            }
        } else emptyList()
        // The diagnostic of a nested anonymous record covers only its `{…}`. With `r {}` on one line, a cursor on the
        // name `r` gets an empty context from the editor, or one that does not overlap, and no fix. The fix of a
        // missing property is then offered from the cached diagnostics where the range is on the property. Those
        // offered above are left out, so that a cursor inside the braces gets each fix once.
        val cursorFixes = if (range != null && wantsKind(only, org.eclipse.lsp4j.CodeActionKind.QuickFix) &&
            doc != null && sourceMap != null
        ) {
            cachedEval?.let { fresh ->
                val handled = context.diagnostics.mapTo(HashSet()) { it.range to Diagnostics.messageText(it) }
                val candidates = fresh.diagnostics.filter { (it.range to Diagnostics.messageText(it)) !in handled }
                MissingPropertyQuickFix.cursorActionsFor(
                    uri, candidates, doc.text, sourceMap, fresh.definition, sourceMap.offsetOfLspPosition(range.start),
                )
            }.orEmpty()
        } else emptyList()
        val refactors = if (range != null && wantsKind(only, org.eclipse.lsp4j.CodeActionKind.Refactor)) {
            addReactionActions(uri, range.start)
        } else emptyList()
        val composeAs = if (range != null && wantsKind(only, org.eclipse.lsp4j.CodeActionKind.RefactorRewrite) &&
            doc != null && parsedConfig != null && sourceMap != null
        ) {
            cachedEval?.let { fresh ->
                ComposeAsRefactor.actionsFor(
                    uri, doc.text, parsedConfig.file, sourceMap, fresh.definition, sourceMap.offsetOfLspPosition(range.start),
                )
            }.orEmpty()
        } else emptyList()
        return quickFixes + cursorFixes + refactors + composeAs
    }

    /**
     * Whether an action of [kind] passes the client's filter [only]. Every kind passes when [only] is absent or empty.
     * Otherwise [kind] passes when it is a requested kind or below one in the hierarchy of LSP 3.17's kinds. The
     * refactors then stay off the light bulb of an error (`only = ['quickfix']`), and the quick fixes off a request for
     * refactors.
     */
    private fun wantsKind(only: List<String>?, kind: String): Boolean =
        only.isNullOrEmpty() || only.any { kind == it || kind.startsWith("$it.") }

    /**
     * The "Add Reaction" and "Go to reaction" actions at [position] in a `.xdls`. Only an editable source schema of a
     * `plugin-sources` universe gets them, and not a universe of config scripts, a library member, a generated copy or
     * the fallback. None when the cursor is on no declaration that a reaction targets. [createFileSupported] gates only
     * the generation of a reaction, and not the navigation to a reaction written already.
     */
    private fun addReactionActions(uri: String, position: Position): List<org.eclipse.lsp4j.CodeAction> {
        if (!uri.endsWith(".xdls") || isGeneratedCopy(uri)) return emptyList()
        val sourceDir = contexts.sourceSchemaDir(uri) ?: return emptyList()
        val parsed = documentPool.parsedSchemas().firstOrNull { it.uri == uri } ?: return emptyList()
        // The index resolves the context of an extension's `for` target. The plugin descriptors beside the schema, to
        // which the generated reaction is bound, are read only when the action generates one. A descriptor's open
        // buffer is read when there is one, so that the offsets of its unsaved edits hold.
        return AddReactionAction.actionsFor(
            parsed.file, parsed.sourceMap, position, sourceDir, createFileSupported,
            contexts.home(uri).universe.index,
        ) {
            // Found by canonical identity, since the client may have opened a descriptor under another spelling.
            ReactionBinding.discover(sourceDir) { u ->
                documentStore.byCanonical(Uris.canonicalUri(u))?.let(documentStore::get)
                    ?.let { ReactionBinding.OpenBuffer(it.uri, it.text, it.version) }
            }
        }
    }
    // endregion

    // region References
    /**
     * The locations of `textDocument/references` at [position] in [uri]. A preset name resolves first, and
     * [presetReferencesFor] answers it. Otherwise the cursor resolves to a [RefTarget], a declaration, a property or
     * a defaults entry. Its occurrences are searched in the `.xdls` and `.xdl` documents of its fan-out ([fanOutFor],
     * [fanOutForHome]). These are the schemas of its contexts, their open configs, and the scripts on disk that they
     * claim. None when the cursor is on nothing that can be referenced, or the target is schema-only and the cursor is
     * in a `.xdl`.
     *
     * On the name of a composed property, or the opening bracket of its value, [contributionSitesAt] adds the
     * contribution points of its defaults after the occurrences. The search of the text does not reach some of them,
     * such as the `<plugin-id>.xdl` of a plugin, which is in another [SchemaContext] than the build that composes it.
     *
     * It gives nothing in a document that is not [DocClass.evaluable], a [DocClass.GeneratedCopy],
     * [DocClass.PluginScratch] or [DocClass.DerivedDescriptor]. No context pools or claims such a document. An
     * effective view gives the contribution sites of a composed property ([computeEffectiveViewReferences]).
     *
     * Deliberate: it does not search such a document against another context's universe, which would read it as an
     * ordinary config of the fallback.
     */
    private fun computeReferences(
        uri: String,
        position: Position,
        includeDeclaration: Boolean,
    ): List<Location> {
        val docClass = docClassOf(uri)
        if (docClass == DocClass.EffectiveView) return computeEffectiveViewReferences(uri, position)
        if (!docClass.evaluable) return emptyList()
        val doc = documentStore.get(uri)
        val home = contexts.home(uri)
        val presets = doc?.let { presetTableForHover(it, home, home.universe) } ?: PresetTable.EMPTY
        return withCursorContext(uri, position) { ctx ->
            val freshDef = freshCachedDefinition(uri)
            // One walk of the tree serves the preset lookup, `FindReferences.targetAt` and `contributionSitesAt`.
            val found = freshDef?.let { EffectiveValueFinder.find(it, ctx.cursor) }
            // A named preset is a name of the configuration, and not of the schema (`docs/specs/presets-spec.md` §0).
            // It resolves before `FindReferences.targetAt`, which reads no preset, as in `computeXdlDefinition`. A
            // preset invocation also resolves to the declaration of its scope, which is not its target.
            val presetHit = if (ctx.xdlFile != null && ctx.xdlSourceMap != null) {
                PresetSupport.resolveAt(ctx.xdlFile, ctx.xdlRole, ctx.cursor, ctx.registry, ctx.index, ctx.xdlSourceMap, presets, doc?.text, found)
            } else null
            if (presetHit != null) {
                return@withCursorContext presetReferencesFor(uri, home, presetHit.name, includeDeclaration)
            }
            val target = FindReferences.targetAt(
                uri, ctx.cursor, ctx.registry, ctx.index, ctx.schemas, ctx.xdlFile, ctx.xdlSourceMap, ctx.xdlRole, found,
                // The document of the cursor, against the home universe of `ctx.registry`. The index of the fan-out is
                // built below, when the target is known.
                DocReferenceIndex.of(ctx.registry),
            ) ?: return@withCursorContext emptyList()
            val fan = when (target) {
                // The references in a config are read from its resolved tree, for a declaration as for a property.
                is RefTarget.Decl -> fanOutFor(target.qname, target.kind, ctx.evalDeadline)
                is RefTarget.Property -> fanOutFor(target.ownerQName, target.ownerKind, ctx.evalDeadline)
                // A defaults entry applies to the whole context, so its fan-out is the home context of its config.
                is RefTarget.DefaultsEntry -> fanOutForHome(contexts.home(uri), ctx.evalDeadline)
            }
            val homeUniverses = capturedHomeUniverses(fan)
            // The home registry of each config, read before the walk as `homeUniverses` is, so that
            // `AstWalk.collectRuleHeadLocations` resolves the rule heads of each config against its own universe, as in
            // rename.
            val homeRegistries = fan.configs.associateWith { contexts.home(it.uri).universe.registry }
            val docRefs = DocReferenceIndex { homeUniverses[it.uri]?.registry }
            val textual = FindReferences.referencesTo(
                target, fan.schemas, fan.configs, fan.effectiveDefs, includeDeclaration, ctx.registry,
                { homeRegistries.getValue(it) }, docRefs,
            ) { homeUniverses.getValue(it.uri).index }
            (textual + contributionSitesAt(uri, found, textual)).distinct()
        } ?: emptyList()
    }

    /**
     * The locations of the references to the preset [name]: the map-entry keys that define it, when
     * [includeDeclaration], and every head that invokes it (`docs/specs/presets-spec.md` §10). [FindReferences]
     * reaches neither, since only this class reads the composed table of presets and the documents of other contexts.
     * The invocation heads are read from the AST, and not from the provenance of the projection
     * (`AstWalk.collectPresetInvocationSites`). The contexts of [consumingContextsFor] cover both starts. One is an
     * invocation head, whose home is the consuming context. The other is the defining key in a descriptor, whose home
     * is a hostless plugin-sources context that composes nothing.
     */
    private fun presetReferencesFor(
        uri: String,
        home: SchemaContext,
        name: String,
        includeDeclaration: Boolean,
    ): List<Location> {
        val presetConsumers = consumingContextsFor(uri)
        val presetDefs = if (includeDeclaration) {
            presetConsumers.flatMap { presetDefinitionSitesFor(it, it.universe, name) }.distinct()
        } else emptyList()
        val presetInvocations = presetConsumers.flatMap { presetInvocationSitesForContext(it, name) }.distinct()
        // The same sites among the descriptors of plugin-sources contexts (`docs/specs/presets-spec.md` §15.1).
        // `consumingContextsFor` gives the contexts of the build scripts, and does not reach the descriptor of a
        // sibling plugin, whose rule body may reference the preset of another plugin. `pluginSourcePresetSites` covers
        // both starts.
        val presetClusterSites = pluginSourcePresetSites(uri, home, name, includeDeclaration)
        return (presetDefs + presetInvocations + presetClusterSites).distinct()
    }

    /** The heads that invoke the preset [name] in the fan-out of [context], against its composed table of presets. */
    private fun presetInvocationSitesForContext(context: SchemaContext, name: String): List<Location> {
        // No deadline, since this fan-out reads the parse of the configs and not their trees.
        val fan = fanOutForHome(context, evalDeadline = null)
        val table = contextPresetsFor(context, context.universe)
        return presetInvocationSitesFor(fan.configs, context.universe.registry, context.universe.index, table, name)
    }

    /**
     * The locations of `textDocument/references` on an effective view (`docs/specs/effective-view.md` §5). When the
     * first span at the cursor is the activation of an extension ([ProvenanceSpan.Extension]), they are the sites of
     * the activation ([EffectiveViewSpans.extensionActivationSites]). In a composed property, at its name or in the
     * span of an element or an entry of its value at any depth ([EffectiveViewSpans.composedPropertyAt]), they are its
     * contribution sites ([EffectiveViewSpans.contributionSites]). The chips of [EffectiveViewInlays] list the same
     * sites from the same functions, so that the two cannot disagree.
     *
     * None where no site resolves, nor at another position, such as an ordinary property name or a scalar value written
     * in the config. The anchor of a removal, a window or a poison is such a position too.
     */
    private fun computeEffectiveViewReferences(uri: String, position: Position): List<Location> {
        val session = effectiveViewSession(uri) ?: return emptyList()
        val sidecar = session.sidecar ?: return emptyList()
        val cursor = session.sourceMap.offsetOfLspPosition(position)
        val locations = LocationResolver()
        val hit = EffectiveViewSpans.at(sidecar.spans, cursor).firstOrNull()
        if (hit is ProvenanceSpan.Extension) {
            return EffectiveViewSpans.extensionActivationSites(hit, sidecar.header.sourceUri, locations::invoke).map { it.location }
        }
        val property = EffectiveViewSpans.composedPropertyAt(sidecar.spans, cursor) ?: return emptyList()
        return EffectiveViewSpans.contributionSites(sidecar.spans, property, sidecar.header.sourceUri, locations::invoke)
    }

    /**
     * The locations of the contribution points of the defaults of the composed property at [found], for
     * `textDocument/references`. [found] is on the property's name ([FoundNode.Property]) or on the opening bracket of
     * its value ([FoundNode.ComposedListOpening], [FoundNode.ComposedMapOpening]), and its cell is a
     * [ListComposedCell] or a [MapComposedCell]. [LocationResolver] resolves each [ContainerOrigin], as for the goto
     * of an inlay hint and the `relatedInformation` of a diagnostic, and an origin with no document gives no site.
     * [found] comes from [computeReferences], so that the tree is walked once. A nested composition, such as the fold
     * of a value of a `[K: [T]]` map, has no property and no owner, and gives no site. The cell is read from the
     * defaults of [defaultsEnvironmentForHover] (see its `TODO`).
     *
     * A site that starts where a location of [already], the occurrences of the request, starts is left out. A
     * contribution of a host in the fan-out, such as a `settings.gradle.xdl` of the same build, can be among them,
     * found by `walkDefaultsBody` of [ResolvedRefs]. That location covers the property's name, and the
     * [ContainerOrigin] covers the whole assignment of the rule body, from the same start. The sites added are those
     * that the search of the text cannot reach, such as a plugin source in another [SchemaContext], or a host that
     * fails to evaluate.
     *
     * Neither [computeRename] nor [Rename.computeEdits] calls it. They compute their edits from their own walk of a
     * [RefTarget], and a contribution site in another document is not an occurrence to rename.
     */
    private fun contributionSitesAt(
        uri: String,
        found: FoundNode?,
        already: List<Location>,
    ): List<Location> {
        val cellRef = when (found) {
            is FoundNode.Property ->
                cellRefFor(found.property, found.owner, found.ownerPosition) ?: return emptyList()
            is FoundNode.ComposedListOpening ->
                cellRefFor(found.property, found.owner, found.ownerPosition) ?: return emptyList()
            is FoundNode.ComposedMapOpening ->
                cellRefFor(found.property, found.owner, found.ownerPosition) ?: return emptyList()
            else -> return emptyList()
        }
        val doc = documentStore.get(uri) ?: return emptyList()
        val home = contexts.home(uri)
        val defaults = defaultsEnvironmentForHover(doc, home, home.universe)
        // The cell is keyed by the position of the owning body on the path of a rule, and not by its type
        // (`docs/specs/composable-defaults-spec.md` §7.2, `DefaultsPosition`).
        val cell = DefaultsPosition.cellsReaching(defaults, cellRef.position, cellRef.scope)[cellRef.propertyName]
        val origins = when (cell) {
            is ListComposedCell -> cell.origins
            is MapComposedCell -> cell.origins
            else -> emptyList()
        }
        if (origins.isEmpty()) return emptyList()
        val locations = LocationResolver()
        val alreadyStarts = already.mapTo(HashSet()) { it.uri to it.range.start }
        return origins.mapNotNull { locations(it.documentName, it.loc, it.endLoc) }
            .filter { (it.uri to it.range.start) !in alreadyStarts }
    }

    /**
     * The defaults cell that a [FoundNode] names, by the [position] of the owning body on the path of a rule and the
     * name of the property. The environment is keyed by that position (`docs/specs/composable-defaults-spec.md` §7.2).
     * [scope], the owning body, is read only when there is no position.
     */
    private data class CellRef(
        val scope: ExtensibleScope,
        val position: ActivationPath?,
        val propertyName: String,
    )

    /**
     * The [CellRef] of the `property`, `owner` and `ownerPosition` of a [FoundNode]. Null for a nested composition,
     * which has no [property] and no [owner], and when [owner] is not an [ExtensibleScope].
     */
    private fun cellRefFor(
        property: EffectiveProperty?,
        owner: ResolvedType?,
        ownerPosition: ActivationPath?,
    ): CellRef? {
        val scope = owner as? ExtensibleScope ?: return null
        val prop = property ?: return null
        return CellRef(scope, ownerPosition, prop.name)
    }
    // endregion

    // region Rename
    /**
     * The preset at the cursor of [ctx], which [computePrepareRename] and [computeRename] read before
     * [Rename.prepareAt]. Null outside a `.xdl` document, and when the cursor is neither on the map key that defines a
     * preset nor on a head that invokes one.
     *
     * Deliberate: [PresetSupport.resolveAt] resolves it, and not [Rename], since a preset name is written in a
     * configuration and is not a schema declaration (`docs/specs/presets-spec.md` §0).
     */
    private fun resolvePresetCursor(
        uri: String,
        ctx: CursorContext,
        presets: PresetTable,
        docText: String?,
    ): PresetSupport.CursorHit? {
        if (ctx.xdlFile == null || ctx.xdlSourceMap == null) return null
        val found = freshCachedDefinition(uri)?.let { EffectiveValueFinder.find(it, ctx.cursor) }
        return PresetSupport.resolveAt(ctx.xdlFile, ctx.xdlRole, ctx.cursor, ctx.registry, ctx.index, ctx.xdlSourceMap, presets, docText, found)
    }

    /**
     * The answer to `textDocument/prepareRename`: the range and the name of the identifier at [position], or null when
     * nothing there can be renamed.
     */
    private fun computePrepareRename(uri: String, position: Position): RenameInfo? =
        withCursorContext(uri, position) { ctx ->
            val doc = documentStore.get(uri)
            val home = contexts.home(uri)
            val presets = doc?.let { presetTableForHover(it, home, home.universe) } ?: PresetTable.EMPTY
            val presetHit = resolvePresetCursor(uri, ctx, presets, doc?.text)
            if (presetHit != null) {
                // A preset defined in a document that is not editable cannot be renamed, and the prepare offers
                // no rename. A client may skip the prepare, and `computePresetRename` then refuses the same case
                // with an error, its refusal (a).
                val defSites = consumingContextsFor(uri).flatMap { presetDefinitionSitesFor(it, it.universe, presetHit.name) }
                if (defSites.any { !docClassOf(it.uri).editable }) return@withCursorContext null
                return@withCursorContext RenameInfo(presetHit.range, presetHit.name, target = null)
            }
            Rename.prepareAt(
                uri, ctx.cursor, ctx.registry, ctx.index, ctx.schemas,
                ctx.xdlFile, ctx.xdlSourceMap, ctx.xdlRole, freshCachedDefinition(uri),
                docRefs = DocReferenceIndex.of(ctx.registry),
            )
        }

    /**
     * The answer to `textDocument/rename`: the edit that renames to [newName] every occurrence of the name at
     * [position]. For a schema name, they are its declaration, its type references, its `///` doc references and its
     * uses in configurations. A use is a block name, a typed record, an activation, a property or a rule head. For a
     * preset, they are its definitions and its invocations ([computePresetRename]). An invalid name, the current name,
     * and a document that is not editable each give an empty edit. A rename that cannot reach every occurrence asks the
     * user first ([confirmPartialRename]).
     */
    private fun computeRename(
        uri: String,
        position: Position,
        newName: String,
    ): CompletableFuture<org.eclipse.lsp4j.WorkspaceEdit> {
        // An effective view, like every document class that is not editable, takes no rename
        // (`docs/specs/effective-view.md` §5).
        if (!docClassOf(uri).editable) return emptyEditFuture()
        return withCursorContext(uri, position) { ctx ->
            val doc = documentStore.get(uri)
            val home = contexts.home(uri)
            val presets = doc?.let { presetTableForHover(it, home, home.universe) } ?: PresetTable.EMPTY
            val presetHit = resolvePresetCursor(uri, ctx, presets, doc?.text)
            if (presetHit != null) {
                return@withCursorContext computePresetRename(uri, presetHit.name, newName, ctx.versions)
            }
            // The prepare and the walk of the fan-out read one index of doc references, which resolves the cursor's
            // document once. It resolves each schema against the registry of its home universe. The cursor's
            // registry is known now, and the others are added below, when the target of the prepare gives the
            // fan-out.
            val homeRegistryByUri = HashMap<String, xdl.eval.SchemaRegistry>()
            homeRegistryByUri[uri] = ctx.registry
            val docRefs = DocReferenceIndex { homeRegistryByUri[it.uri] }
            val info = Rename.prepareAt(
                uri, ctx.cursor, ctx.registry, ctx.index, ctx.schemas,
                ctx.xdlFile, ctx.xdlSourceMap, ctx.xdlRole, freshCachedDefinition(uri),
                enforceReadOnly = false,
                docRefs = docRefs,
            ) ?: return@withCursorContext emptyEditFuture()
            // `info.target` is not null, since `Rename.prepareAt` always gives a target. Only the preset branch of
            // `computePrepareRename` builds a `RenameInfo` with none.
            val (qname, kind) = info.target!!.declOwner()
            val fan = fanOutFor(qname, kind, ctx.evalDeadline)
            val homeUniverses = capturedHomeUniverses(fan)
            // The rule heads of each configuration resolve against the registry of its home universe. Each registry is
            // read once before the walk, as `capturedHomeUniverses` reads the universes of the schemas.
            val homeRegistries = fan.configs.associateWith { contexts.home(it.uri).universe.registry }
            // `putIfAbsent` keeps the registry that the prepare read for the cursor's document, so that one walk reads
            // one generation of it.
            for ((schemaUri, universe) in homeUniverses) homeRegistryByUri.putIfAbsent(schemaUri, universe.registry)
            val edit = Rename.computeEdits(
                info, newName, fan.schemas, fan.configs, fan.effectiveDefs,
                { homeRegistries.getValue(it) }, docRefs,
            ) { homeUniverses.getValue(it.uri).index }
            val versionedEdit = versionedRenameEdit(oneEditPerFile(edit), ctx.versions)
            // The walk above skips a configuration with no effective tree. When one mentions the name, the rename is
            // partial, and `confirmPartialRename` asks the user first. Such a configuration either parsed and did not
            // evaluate, which `ConfigMentions` reads, or did not parse, which only `renamePartialGuard` finds.
            val unevaluated = fan.configs
                .filter { it.uri !in fan.effectiveDefs && ConfigMentions.mentions(it.file, info.currentName) }
                .map { it.uri }
            val skipped = (unevaluated + renamePartialGuard(fan, info.currentName)).distinct()
            val result = if (skipped.isEmpty()) {
                CompletableFuture.completedFuture(versionedEdit)
            } else {
                confirmPartialRename(versionedEdit, skipped, info.currentName)
            }
            result.thenApply { applied -> refreshRenamedSchemasInRegistry(applied, fan.schemas); applied }
        } ?: emptyEditFuture()
    }

    private fun emptyEditFuture(): CompletableFuture<org.eclipse.lsp4j.WorkspaceEdit> =
        CompletableFuture.completedFuture(org.eclipse.lsp4j.WorkspaceEdit(emptyMap()))

    /**
     * How long [confirmPartialRename] waits for the answer to its dialog before it takes the rename as declined. A
     * client may hide a `window/showMessageRequest` from view and never answer it, and the rename would then wait with
     * no end. It is internal and variable so that the tests of this module can shorten it.
     */
    @Volatile
    internal var renameConfirmTimeoutMillis: Long = RENAME_CONFIRM_TIMEOUT_MS

    /**
     * The edit of a partial rename: [edit] when the user chooses to apply it, else an empty edit. [skipped] holds the
     * display URIs of the documents that mention [name] and that the rename cannot edit, since they have no effective
     * tree. This function asks the user with `window/showMessageRequest` before [edit] is applied to the other
     * documents.
     *
     * Only the choice to apply gives [edit]. A cancel, a dismissed dialog, no answer within
     * [renameConfirmTimeoutMillis] and a failed request each give the empty edit. A request fails when the client does
     * not implement it (`MethodNotFound`), and when the connection closes while the dialog is open.
     *
     * Deliberate: a failed request declines the rename and does not fail `textDocument/rename`. The user asked for a
     * rename, and an empty edit answers it where a protocol error does not.
     *
     * After a timeout, this function cancels the pending request, so that LSP4J sends `$/cancelRequest`. A client that
     * still shows the dialog can then close it.
     *
     * The message names at most [RENAME_SKIPPED_NAMES_SHOWN] documents, then the number of the others, and states the
     * total count. A client may show the message on one line, where a long list would hide the question.
     */
    private fun confirmPartialRename(
        edit: org.eclipse.lsp4j.WorkspaceEdit,
        skipped: List<String>,
        name: String,
    ): CompletableFuture<org.eclipse.lsp4j.WorkspaceEdit> {
        val names = skipped.map { it.substringAfterLast('/') }.sorted()
        val hidden = names.size - RENAME_SKIPPED_NAMES_SHOWN
        val listed = names.take(RENAME_SKIPPED_NAMES_SHOWN).joinToString(", ") +
            if (hidden > 0) ", … and $hidden more" else ""
        val message = "Rename of '$name' can't safely update ${skipped.size} document(s) with errors " +
            "($listed). Apply the rename to the other documents anyway?"
        val dialog = window.showMessageRequest(message, listOf(RENAME_APPLY, RENAME_CANCEL))
        val declined = org.eclipse.lsp4j.WorkspaceEdit(emptyMap())
        val derived = dialog.thenApply { choice ->
            if (choice == RENAME_APPLY) edit else declined
        }.completeOnTimeout(declined, renameConfirmTimeoutMillis, TimeUnit.MILLISECONDS)
            .exceptionally { failure ->
                logger.info("rename: confirmation dialog failed (${failure.message}) — treating as declined")
                declined
            }
        derived.whenComplete { _, _ -> if (!dialog.isDone) dialog.cancel(true) }
        return derived
    }

    /**
     * [edit] with at most one group of edits per file, by canonical URI. It returns [edit] when no two of its keys name
     * one file.
     *
     * Both rename paths group their edits by the URI under which they found each occurrence. Two spellings of one file
     * can be open at once (see [DocumentStore]), and each gives a group for the same text. A client given two groups
     * for one file may apply both, the second at offsets that the first has moved. The server keeps one group, since
     * LSP cannot state that two documents are one file.
     *
     * The group kept is the first of these, in an order that does not depend on the order of a map:
     *
     * - a spelling that the client has open, whose version and buffer the client can check;
     * - the canonical spelling ([Uris.canonicalUri]);
     * - the first spelling in lexicographic order.
     *
     * It keeps that group's edits as they are, since they were computed against that spelling's text.
     * [versionedRenameEdit] then stamps them with that document's version. It drops the other groups. When the buffers
     * hold the same text, the dropped edits are the kept ones. When the buffers differ, no edit can bring one file to
     * both texts, and the kept edit is correct for the document it names.
     */
    private fun oneEditPerFile(edit: org.eclipse.lsp4j.WorkspaceEdit): org.eclipse.lsp4j.WorkspaceEdit {
        val changes = edit.changes
        if (changes == null || changes.size < 2) return edit
        val byFile = changes.entries.groupBy { Uris.canonicalUri(it.key) }
        if (byFile.size == changes.size) return edit
        val collapsed = LinkedHashMap<String, List<TextEdit>>(byFile.size)
        for ((canonical, spellings) in byFile) {
            val winner = spellings.minWithOrNull(
                compareBy(
                    { if (documentStore.get(it.key) != null) 0 else 1 },
                    { if (it.key == canonical) 0 else 1 },
                    { it.key },
                )
            ) ?: continue
            collapsed[winner.key] = winner.value
        }
        return org.eclipse.lsp4j.WorkspaceEdit(collapsed)
    }

    /**
     * [edit] with its `changes` map turned into `documentChanges`, when [versionedRenameEdits] is on. It returns [edit]
     * when the option is off or [edit] is empty.
     *
     * Each [VersionedTextDocumentIdentifier] takes its version from [versions], the request's [CursorContext.versions],
     * read with the texts that [edit]'s offsets were computed against. A document that was not open then gets a null
     * version, with which the client applies the edit with no version check. [DocumentVersions] states why the version
     * is not read from the store here, and how [DocumentVersions.versionOf] reads a URI.
     *
     * Each rename path calls it on the output of [oneEditPerFile], before [confirmPartialRename]. The versions are then
     * those of the computation, and not of the apply. When a document changes while the dialog is open, a client that
     * checks versions refuses the edit.
     */
    private fun versionedRenameEdit(
        edit: org.eclipse.lsp4j.WorkspaceEdit,
        versions: DocumentVersions,
    ): org.eclipse.lsp4j.WorkspaceEdit {
        val changes = edit.changes
        if (!versionedRenameEdits || changes.isNullOrEmpty()) return edit
        val documentChanges = changes.map { (uri, edits) ->
            val version = versions.versionOf(uri)
            val textEdits = edits.map { Either.forLeft<TextEdit, SnippetTextEdit>(it) }
            Either.forLeft<TextDocumentEdit, ResourceOperation>(
                TextDocumentEdit(VersionedTextDocumentIdentifier(uri, version), textEdits),
            )
        }
        return org.eclipse.lsp4j.WorkspaceEdit(documentChanges)
    }

    /**
     * The edits of [edit] by URI, read from its `changes` map or from the [TextDocumentEdit]s of its `documentChanges`,
     * whichever [versionedRenameEdit] gave it. A rename makes no [ResourceOperation], and this function skips one.
     */
    private fun renameEditChanges(edit: org.eclipse.lsp4j.WorkspaceEdit): Map<String, List<TextEdit>> {
        edit.changes?.takeIf { it.isNotEmpty() }?.let { return it }
        val docChanges = edit.documentChanges ?: return emptyMap()
        return docChanges.mapNotNull { it.left }
            .associate { tde -> tde.textDocument.uri to tde.edits.mapNotNull { it.left } }
    }

    /**
     * The contexts whose composed preset table can hold the presets of [uri]. They are the home of [uri] when it
     * declares a defaults host, else every context that folds [uri] in as a live plugin source.
     *
     * The home of an invocation is a build-scripts context, which declares the hosts. So is the home of a map key that
     * defines a preset in one of those hosts. A plugin author's descriptor `<plugin-id>.xdl` under `src/main/xdl` is
     * homed in a plugin-sources context, which declares no defaults host ([SchemaContext.declaredDefaultsHosts]). A
     * rename from its map key reaches the builds that apply the plugin through the second case. That case resolves each
     * [SchemaContext.declaredPluginDefaults] entry with [pluginSourceUriFor], as [contextResolutionFor] does.
     */
    private fun consumingContextsFor(uri: String): List<SchemaContext> {
        val direct = contexts.home(uri)
        if (direct.declaredDefaultsHosts().isNotEmpty()) return listOf(direct)
        val canonical = Uris.canonicalUri(uri)
        return contexts.all().filter { ctx ->
            ctx.declaredDefaultsHosts().isNotEmpty() &&
                ctx.declaredPluginDefaults().any { pd -> pluginSourceUriFor(pd.pluginId, ctx) == canonical }
        }
    }

    /**
     * The heads in [configs] that invoke the preset [name], by [AstWalk.collectPresetInvocationSites]. Its callers pass
     * the configurations of one context ([fanOutForHome]), which share [registry], [index] and [table].
     */
    private fun presetInvocationSitesFor(
        configs: List<ParsedXdl>,
        registry: SchemaRegistry,
        index: SchemaIndex,
        table: PresetTable,
        name: String,
    ): List<Location> {
        if (table.isEmpty) return emptyList()
        val out = mutableListOf<Location>()
        for (doc in configs) {
            AstWalk.collectPresetInvocationSites(doc.file, doc.descriptorRole, name, doc.uri, doc.sourceMap, registry, index, table, out)
        }
        return out
    }

    /**
     * The display URIs of the `.xdl` documents in the scope of [fan] that mention [name] in their text and that [fan]
     * does not hold, since they do not parse. They are open buffers that do not parse, which [assembleFanOut] does not
     * replace with their disk text, and files on disk that do not parse. Both rename paths pass them to
     * [confirmPartialRename]. Both walks of a rename read a parsed configuration. A rename that left such a document
     * out would leave its uses of [name] unrenamed, with no warning.
     *
     * The scan is a regex over the characters of an identifier, since [ConfigMentions] reads a syntax tree that these
     * documents do not have. It also matches inside strings, comments and qualified names.
     *
     * Deliberate: the scan reports too many documents rather than too few. A false positive costs the user a dialog,
     * and a false negative a partial rename with no warning.
     *
     * This function only reports. The rename does not edit an open buffer that does not parse, since offsets of its
     * disk text would corrupt it.
     */
    private fun renamePartialGuard(fan: FanOut, name: String): List<String> {
        val fanCanonical = fan.configs.mapTo(HashSet()) { Uris.canonicalUri(it.uri) }
        val mentionPattern = Regex("(?<!$XDL_IDENTIFIER_CHAR)" + Regex.escape(name) + "(?!$XDL_IDENTIFIER_CHAR)")
        fun mentions(text: String?) = text != null && mentionPattern.containsMatchIn(text)

        val openXdl = documentStore.openUris().filter { it.endsWith(".xdl") }
        val openCanonical = openXdl.mapTo(HashSet()) { Uris.canonicalUri(it) }
        val openMissing = openXdl
            .filter { contexts.home(it).id in fan.contextIds && Uris.canonicalUri(it) !in fanCanonical }
            .filter { mentions(documentStore.get(it)?.text) }

        val diskMissing = fan.claimedDiskPaths.mapNotNull { path ->
            val uri = Uris.toUri(path)
            val canonical = Uris.canonicalUri(uri)
            if (canonical in fanCanonical || canonical in openCanonical) return@mapNotNull null
            val text = readFromDisk(path)
            if (mentions(text)) uri else null
        }

        return (openMissing + diskMissing).distinct()
    }

    /**
     * The answer to `textDocument/rename` at a preset ([resolvePresetCursor]): the edit that renames its definitions
     * and its invocations. It computes the edit from the composed [PresetTable] and the documents that define the
     * preset ([presetDefinitionSitesFor]). It reads every context of [consumingContextsFor]. The definition can be in
     * another context than the invocations, as a local plugin's descriptor is, and the rename can start from either.
     *
     * Deliberate: it does not compute the edit with [Rename.computeEdits], since a preset name is not a schema
     * declaration (`docs/specs/presets-spec.md` §0).
     *
     * It refuses in three cases:
     *
     * - (a) A map key that defines the preset is in a document whose [DocClass] is not editable, such as the scratch
     *   copy of a plugin's descriptor. It throws a [ResponseErrorException], as [Rename.computeEdits] does for an
     *   occurrence in a read-only schema. A rename of only the invocations would leave them naming no preset.
     * - (b) [newName] is not a valid preset name ([PresetSupport.isValidPresetName]), or is [name]. It returns an empty
     *   edit, as [Rename.computeEdits] does for an invalid name.
     * - (c) [newName] already names a schema declaration that would shadow the renamed preset
     *   (`docs/specs/presets-spec.md` §5.1), or a live preset of the table. It throws a [ResponseErrorException].
     *
     * The checks of case (c) read only the registry and the preset table of the first context of
     * [consumingContextsFor].
     *
     * As [computeRename] does, it passes to [confirmPartialRename] the documents that mention [name] and do not parse,
     * which [renamePartialGuard] gives. [versions] is the request's [CursorContext.versions], with which
     * [versionedRenameEdit] stamps the edit.
     *
     * TODO: Rename a preset among plugin sources that no build applies, such as a preset of one plugin that the rule
     * body of another invokes. Today [consumingContextsFor] gives no context there, and this function returns an empty
     * edit. [pluginSourcePresetSites] gives the sites, but the rename has no guard like [renamePartialGuard] there.
     * [pluginSourceDependentsOf] reads only open documents, and nothing lists the descriptors on disk that reach a
     * directory.
     */
    private fun computePresetRename(
        uri: String,
        name: String,
        newName: String,
        versions: DocumentVersions,
    ): CompletableFuture<org.eclipse.lsp4j.WorkspaceEdit> {
        if (!PresetSupport.isValidPresetName(newName) || newName == name) return emptyEditFuture()
        val consumers = consumingContextsFor(uri)
        if (consumers.isEmpty()) return emptyEditFuture()
        val defSites = consumers.flatMap { presetDefinitionSitesFor(it, it.universe, name) }.distinct()
        val readOnlyDef = defSites.firstOrNull { !docClassOf(it.uri).editable }
        if (readOnlyDef != null) {
            throw ResponseErrorException(
                ResponseError(
                    ResponseErrorCode.RequestFailed,
                    "cannot rename preset '$name': it is (also) defined in the read-only document " +
                        "${readOnlyDef.uri} — a plugin-shipped preset cannot be renamed from the " +
                        "consuming build",
                    null,
                ),
            )
        }
        val primary = consumers.first()
        val table = contextPresetsFor(primary, primary.universe)
        val shadow = PresetSupport.firstConcreteMatchLabel(newName, primary.universe.registry)
        if (shadow != null) {
            throw ResponseErrorException(
                ResponseError(
                    ResponseErrorCode.RequestFailed,
                    "cannot rename preset '$name' to '$newName': '$newName' already names $shadow — " +
                        "the renamed preset would be shadowed and could never be invoked",
                    null,
                ),
            )
        }
        if (PresetSupport.isLiveName(table, newName)) {
            throw ResponseErrorException(
                ResponseError(
                    ResponseErrorCode.RequestFailed,
                    "cannot rename preset '$name' to '$newName': a preset named '$newName' already exists",
                    null,
                ),
            )
        }
        // The fan-out waits for no evaluation, since `presetInvocationSitesFor` reads the parse of each configuration
        // and not its tree.
        val fansByConsumer = consumers.associateWith { fanOutForHome(it, evalDeadline = null) }
        val invocations = consumers.flatMap { ctx ->
            val fan = fansByConsumer.getValue(ctx)
            val t = contextPresetsFor(ctx, ctx.universe)
            presetInvocationSitesFor(fan.configs, ctx.universe.registry, ctx.universe.index, t, name)
        }.distinct()
        val edit = (defSites + invocations)
            .filter { docClassOf(it.uri).editable }
            .distinct()
            .groupBy { it.uri }
            .mapValues { (_, locs) -> locs.map { TextEdit(it.range, newName) }.toMutableList() }
            .let { org.eclipse.lsp4j.WorkspaceEdit(it) }
        val versionedEdit = versionedRenameEdit(oneEditPerFile(edit), versions)
        val guardSkipped = consumers.flatMap { renamePartialGuard(fansByConsumer.getValue(it), name) }.distinct()
        return if (guardSkipped.isEmpty()) {
            CompletableFuture.completedFuture(versionedEdit)
        } else {
            confirmPartialRename(versionedEdit, guardSkipped, name)
        }
    }

    /**
     * Copies the edits that [edit] makes to closed schema files into the document pool, on the writer, and rebuilds the
     * dirty contexts. A client may send no `didChangeWatchedFiles` for a file that its `WorkspaceEdit` writes. Without
     * the copy, an open configuration would show the renamed declaration as unknown until its next edit. It skips an
     * open schema, which its `didChange` refreshes, and a read-only one. A later watched-file event for the same write
     * reads the same text, and changes nothing.
     *
     * The copy is right only when the client applies [edit], and a response to `textDocument/rename` carries no
     * acknowledgment. When the copy runs, the writer checks two conditions for it:
     *
     * - The client still applies [edit]. A client that checks versions refuses the whole edit when one of its documents
     *   has changed since [versionedRenameEdit] stamped it. A copy would then leave the registry with a name that no
     *   file holds, since a refused rename writes nothing and causes no watched-file event. The writer skips the copy
     *   when [staleVersionStamps] gives a document.
     * - The ranges still address the pooled text. [basisSchemas] holds the parses that the edits were computed
     *   against. The copy skips an entry whose `SourceMap` is no longer that parse's, since the pool parses again only
     *   when the text changes. A second upsert of the same text keeps the parse and is copied.
     *
     * Deliberate: the writer checks the two conditions when the copy runs, and not when the edit is computed, since a
     * partial-rename dialog can stay open up to [renameConfirmTimeoutMillis] in between.
     *
     * A client that refuses the edit for another reason, such as a failed write, leaves the pool ahead of the disk
     * until a watched-file event reads the file again.
     */
    private fun refreshRenamedSchemasInRegistry(
        edit: org.eclipse.lsp4j.WorkspaceEdit,
        basisSchemas: List<ParsedSchema>,
    ) {
        val changes = renameEditChanges(edit).takeIf { it.isNotEmpty() } ?: return
        val basis = basisSchemas.associateBy { it.uri }
        writer.execute {
            val stale = staleVersionStamps(edit)
            if (stale.isNotEmpty()) {
                logger.info(
                    "rename: skipping the registry mirror — ${stale.size} document(s) moved since the edit " +
                        "was computed (${stale.joinToString { it.substringAfterLast('/') }}); a " +
                        "version-checking client refuses the whole edit"
                )
                return@execute
            }
            var changed = false
            for ((uri, edits) in changes) {
                if (!uri.endsWith(".xdls")) continue
                // The test is by canonical URI, so that a schema open under another spelling of its file is skipped
                // too. A copy of these edits would make its pool entry differ from the buffer the user edits.
                if (documentStore.byCanonical(Uris.canonicalUri(uri)) != null) continue
                val entry = documentPool.entry(uri) ?: continue
                if (entry.readOnly) continue
                val sm = basis[uri]?.sourceMap ?: continue
                if (documentPool.validSourceMapOf(uri) !== sm) continue
                val updated = applyTextEdits(entry.source, sm, edits)
                if (updated == entry.source) continue
                documentPool.upsert(uri, updated)
                markDirtyFor(uri)
                changed = true
            }
            if (changed) {
                rebuildDebouncer.cancel()
                rebuildDirtyAndReevaluate()
            }
        }
    }

    /**
     * The documents that [edit] stamps with a version other than their version in the store. A client that checks
     * versions refuses the whole edit over any one of them. It is empty when [edit] has no `documentChanges`
     * ([versionedRenameEdits] off), and it skips a null stamp, which asks for no check.
     *
     * It runs on the writer. [refreshRenamedSchemasInRegistry] queues its copy task before the response is sent. The
     * client's apply, and any `didChange` it causes, then comes after this read in the writer's order. A change
     * between this read and the apply makes the client refuse the edit, and the edit is copied all the same. That
     * window is one round trip. The window that this check covers is the dialog's, up to [renameConfirmTimeoutMillis].
     */
    private fun staleVersionStamps(edit: org.eclipse.lsp4j.WorkspaceEdit): List<String> {
        val documentChanges = edit.documentChanges ?: return emptyList()
        val current = documentStore.versionSnapshot()
        return documentChanges.mapNotNull { it.left }.mapNotNull { documentEdit ->
            val stamped = documentEdit.textDocument.version ?: return@mapNotNull null
            documentEdit.textDocument.uri.takeIf { current.versionOf(it) != stamped }
        }
    }

    /**
     * [text] with [edits] applied. [sm] is the source map of the parse of [text], which the caller checks, and it turns
     * each range into offsets. The splices run from the highest offset down, so that an edit does not move the offsets
     * of the edits before it. A rename's edits do not overlap. It skips an edit whose range is outside [text].
     */
    private fun applyTextEdits(text: String, sm: xdl.text.SourceMap, edits: List<org.eclipse.lsp4j.TextEdit>): String {
        val resolved = edits
            .map { Triple(sm.offsetOfLspPosition(it.range.start), sm.offsetOfLspPosition(it.range.end), it.newText) }
            .sortedByDescending { it.first }
        var result = text
        for ((start, end, newText) in resolved) {
            if (start in 0..result.length && end in start..result.length) {
                result = result.substring(0, start) + newText + result.substring(end)
            }
        }
        return result
    }
    // endregion

    // region Fan-out and cursor context
    /**
     * The home universe of each schema of [fan], by URI, against which the walk of the fan-out resolves that schema.
     * The walk reads its index for the type references, and its registry for the `///` doc references. A schema of
     * another context can declare a simple name that the universe of the request does not hold. The walk then resolves
     * each name as the registry build of its schema's home does, and does not report or rewrite another declaration.
     *
     * It reads the universes before the walk, since a commit during the walk would pair one walk with two generations.
     * It reads a whole [Universe], so that an index and its registry come from one generation. The URIs are distinct,
     * since [assembleFanOut] keeps one schema per canonical URI.
     */
    private fun capturedHomeUniverses(fan: FanOut): Map<String, Universe> =
        fan.schemas.associate { it.uri to contexts.home(it.uri).universe }

    /**
     * The documents that find-references and rename read across contexts, with the effective trees of the
     * configurations ([assembleFanOut]). Its schemas are the members of its contexts, each listed once. Its
     * configurations are the open documents homed in those contexts and the scripts on disk that they claim.
     */
    private class FanOut(
        val schemas: List<ParsedSchema>,
        val configs: List<ParsedXdl>,
        val effectiveDefs: Map<String, EffectiveDefinition>,
        /**
         * The ids of the contexts of the fan-out, by which [assembleFanOut] took the open configurations.
         * [renamePartialGuard] tests by them whether an open document is in scope.
         *
         * Deliberate: [renamePartialGuard] does not derive them again, since a commit in between could give another
         * answer.
         */
        val contextIds: Set<String>,
        /**
         * The claimed paths on disk that [assembleFanOut] read, whether or not their configuration is in [configs].
         *
         * Deliberate: [renamePartialGuard] reads them and does not walk the disk again, which could find another set of
         * files.
         */
        val claimedDiskPaths: List<Path>,
    )

    /**
     * The fan-out of the target ([qname], [kind]) over the contexts that hold a schema declaring it, or over the
     * fallback context when none does. A read-only extract of a schema declares the same target, and its contexts then
     * join the fan-out. [Rename.computeEdits] refuses a rename with an occurrence in such an extract.
     */
    private fun fanOutFor(qname: xdl.eval.QName, kind: DeclKind, evalDeadline: Long?): FanOut {
        val pool = documentPool.parsedSchemas()
        val declaring = pool.filter { doc ->
            var found = false
            AstWalk.forEachDecl(qname, kind, listOf(doc)) { _, _ -> found = true }
            found
        }
        val fanContexts = LinkedHashSet<SchemaContext>()
        for (doc in declaring) {
            val provider = contexts.containing(doc.uri)
            if (provider.isEmpty()) fanContexts += contexts.fallback else fanContexts += provider
        }
        if (fanContexts.isEmpty()) fanContexts += contexts.fallback
        return assembleFanOut(fanContexts, declaring, evalDeadline)
    }

    /**
     * The fan-out of only the context [home], which find-references and rename read for defaults and presets. These
     * apply to every configuration of a context, and not to the contexts that declare a name. [assembleFanOut]
     * evaluates each configuration with the defaults of [home], so that its tree holds the ghost properties that the
     * defaults project.
     */
    private fun fanOutForHome(home: SchemaContext, evalDeadline: Long?): FanOut =
        assembleFanOut(linkedSetOf(home), emptyList(), evalDeadline)

    /**
     * The [FanOut] over [fanContexts], whose schemas are their members and [declaring]. It evaluates every
     * configuration on disk that it covers, with the defaults of its context. It runs on a request thread. It reads
     * snapshots of the pool and of the contexts, immutable universes and the disk. It fills the caches of the context
     * resolutions and of the fan-out evaluations.
     *
     * With an [evalDeadline], the request's [CursorContext.evalDeadline], it first waits until then for the evaluation
     * of every open configuration it covers ([awaitCurrentEvals]). It reads the tree of an open configuration only when
     * the tree is current ([effectiveDefinitionsByUri]). Without the wait, an open configuration edited just before the
     * request would be left out with its references. A rename would also ask about it as if it did not evaluate.
     * [evalDeadline] is null for a caller that reads only the parse of the configurations, such as the preset sites.
     */
    private fun assembleFanOut(fanContexts: Set<SchemaContext>, declaring: List<ParsedSchema>, evalDeadline: Long?): FanOut {
        val byCanonical = documentPool.parsedSchemas().associateBy { xdl.lsp.internal.Uris.canonicalUri(it.uri) }
        val schemaSet = LinkedHashMap<String, ParsedSchema>()
        for (context in fanContexts) {
            for (member in context.membersSnapshot()) byCanonical[member]?.let { schemaSet[member] = it }
        }
        for (doc in declaring) schemaSet[xdl.lsp.internal.Uris.canonicalUri(doc.uri)] = doc

        val fanIds = fanContexts.mapTo(HashSet()) { it.id }
        val openConfigs = openXdlDocs().filter { contexts.home(it.uri).id in fanIds }
        if (evalDeadline != null) awaitCurrentEvals(openConfigs.map { it.uri }, evalDeadline)
        // The walk of the disk skips every open `.xdl` document, also one that does not parse, which `openXdlDocs`
        // leaves out. An edit computed at the offsets of its disk text would corrupt the open buffer.
        val openCanonical = documentStore.canonicalOpenUris().filterTo(HashSet()) { it.endsWith(".xdl") }
        val defs = HashMap<String, EffectiveDefinition>()
        defs += effectiveDefinitionsByUri().filterKeys { u -> contexts.home(u).id in fanIds }
        val diskConfigs = mutableListOf<ParsedXdl>()
        val claimedDiskPaths = mutableListOf<Path>()
        for (context in fanContexts) {
            if (context.isFallback) continue
            // The cells of a defaults environment are keyed by the identity of registry objects. One read of
            // `context.universe` gives the resolution and the registry below, from one universe also when a rebuild
            // runs during the fan-out.
            val universe = context.universe
            // Null for a context that declares no defaults host.
            val resolution = contextResolutionFor(context, universe)
            val defaults = resolution?.environment ?: DefaultsEnvironment.EMPTY
            // Every configuration on disk is evaluated at the project layer, the closed settings host too, which
            // `dispatchXdlEval` evaluates at the settings layer. The defaults above are likewise one environment of
            // the context, and not folded again per project.
            val presetResolver = resolution?.presetResolver(projectLayer.label) ?: NoPresets
            val evaluations = caches.fanOutEvaluationsFor(context.id, universe.registry, resolution)
            // The tasks read, parse and evaluate the claimed paths in parallel on `fanOutPool`, for the reason at
            // `fanOutPool`. The registry and the defaults are immutable, and the evaluations of `dispatchXdlEval`
            // share the preset resolver across threads too.
            //
            // Deliberate: each task is a `RecursiveTask`, and not a `Callable`. The pool wraps a checked exception that
            // a `Callable` throws in a new `RuntimeException`. `join` rethrows the exception of
            // `RecursiveTask.compute` with its type (the contract of `ForkJoinTask`).
            val tasks = ArrayList<java.util.concurrent.ForkJoinTask<DiskConfigResult?>>()
            val claimed = contexts.claimedConfigsOnDisk(context)
            claimedDiskPaths += claimed
            try {
                for (path in claimed) {
                    // A path that `context` claims is homed in it.
                    val role = DescriptorRole.homedIn(Uris.toUri(path), context)
                    tasks += fanOutPool.submit(diskConfigTask(universe.registry, defaults, presetResolver, evaluations, openCanonical, path, role))
                }
            } catch (_: RejectedExecutionException) {
                // The shutdown of the server can come while a request is in flight. The request then joins the tasks
                // that the pool accepted, which it still runs, and returns a partial result and no error.
            }
            // Deliberate: this loop joins the tasks in the order of their paths, and not in the order they end in.
            // The contents of the fan-out then do not depend on the pool's scheduling.
            for (task in tasks) {
                val result = task.join() ?: continue
                diskConfigs += result.parsed
                result.definition?.let { defs[result.parsed.uri] = it }
            }
        }
        return FanOut(schemaSet.values.toList(), openConfigs + diskConfigs, defs, fanIds, claimedDiskPaths)
    }

    /**
     * The cached effective trees of the open configurations that are current ([CachedEval.isCurrentAt]), by URI.
     * [freshCachedDefinition] applies the same test to one document. Find-references and rename place their locations
     * and edits at the offsets of these trees. It leaves out a tree that is older than its text, such as the tree of an
     * evaluation still running after the wait of [assembleFanOut]. It also leaves out a tree that its text no longer
     * evaluates to.
     */
    private fun effectiveDefinitionsByUri(): Map<String, xdl.eval.EffectiveDefinition> =
        caches.evalEntries()
            .filter { (uri, cached) -> cached.isCurrentAt(documentStore.get(uri)?.version) }
            .associate { (uri, cached) -> uri to cached.definition }

    /**
     * The result of the task of one path on disk of [assembleFanOut] ([diskConfigTask]). [definition] is null when the
     * evaluation built no tree, not even a partial one.
     */
    internal class DiskConfigResult(val parsed: ParsedXdl, val definition: EffectiveDefinition?)

    /**
     * The task that reads, parses and evaluates the configuration at [path] for [assembleFanOut], which merges the
     * results. The result is null when [path] is open, cannot be read or does not parse.
     *
     * A later request can read the result from [evaluations], [role] included. The role depends on the kind of the
     * context in the manifest, which only a manifest commit changes, and that commit drops [evaluations] (see
     * [FanOutEvaluations]).
     *
     * Deliberate: it takes [registry] and not a [SchemaContext], so that the task cannot read a newer universe than the
     * universe that [defaults] comes from.
     */
    private fun diskConfigTask(
        registry: SchemaRegistry,
        defaults: DefaultsEnvironment,
        presetResolver: PresetResolver,
        evaluations: FanOutEvaluations,
        openCanonical: Set<String>,
        path: Path,
        role: DescriptorRole?,
    ): java.util.concurrent.RecursiveTask<DiskConfigResult?> =
        object : java.util.concurrent.RecursiveTask<DiskConfigResult?>() {
            override fun compute(): DiskConfigResult? {
                val configUri = xdl.lsp.internal.Uris.toUri(path)
                if (xdl.lsp.internal.Uris.canonicalUri(configUri) in openCanonical) return null
                val text = readFromDisk(path) ?: return null
                return evaluations.getOrCompute(path, text) {
                    val parsed = xdl.data.Parser.parse(configUri, text) as? ParseResult.Valid ?: return@getOrCompute null
                    fanOutEvaluationHook?.invoke(path)
                    val definition = Evaluator.evaluate(
                        registry, parsed.file, parsed.sourceMap, defaults,
                        defaultsRuleResolver = DefaultsComposer.ruleResolver,
                        presetResolver = presetResolver,
                    ).definition
                    DiskConfigResult(ParsedXdl(configUri, parsed.file, parsed.sourceMap, role), definition)
                }
            }
        }

    /**
     * The state that a request across files reads at its cursor, read once when the request starts
     * ([withCursorContext]). [cursor] is the offset of the cursor. The `xdl` fields are null for a `.xdls` document.
     */
    private data class CursorContext(
        val cursor: Int,
        val schemas: List<ParsedSchema>,
        val registry: SchemaRegistry,
        val index: SchemaIndex,
        val xdlFile: xdl.data.ast.ConfigFile?,
        val xdlSourceMap: xdl.text.SourceMap?,
        /** The `.xdl` document's plugin-descriptor role, when it has one ([descriptorRoleOf]). */
        val xdlRole: DescriptorRole?,
        /**
         * The versions of the open documents, read before [schemas] and every later read of the request, from which
         * [versionedRenameEdit] stamps its edits. A stamp is then at most as new as the text it stamps; see
         * [DocumentVersions].
         */
        val versions: DocumentVersions,
        /**
         * Until when, on the monotonic clock, the request waits for evaluations, of the cursor's document and then of
         * its fan-out ([assembleFanOut]). The two waits share one [currentEvalTimeoutMillis].
         */
        val evalDeadline: Long,
    )

    /**
     * The result of [block] over the [CursorContext] of [position] in [uri], or null when [uri] is neither a pooled
     * `.xdls` document nor an open `.xdl` document that parses. It first waits for the current evaluation of [uri]
     * ([awaitCurrentEval]).
     */
    private inline fun <T> withCursorContext(
        uri: String,
        position: Position,
        block: (CursorContext) -> T?,
    ): T? {
        val evalDeadline = monotonicMillis() + currentEvalTimeoutMillis
        awaitCurrentEval(uri, evalDeadline)
        // The versions are read first; see `CursorContext.versions`.
        val versions = documentStore.versionSnapshot()
        // The schemas come from the pool, so that the offsets of a walk match the buffers. The pool holds the text of
        // each edit before the rebuild that follows it. The registry and the index come from one universe.
        val schemas = documentPool.parsedSchemas()
        val home = contexts.home(uri)
        val universe = home.universe
        val index = universe.index
        val registry = universe.registry
        return when {
            uri.endsWith(".xdls") -> {
                val ps = schemas.firstOrNull { it.uri == uri } ?: return null
                block(
                    CursorContext(
                        ps.sourceMap.offsetOfLspPosition(position), schemas, registry, index,
                        xdlFile = null, xdlSourceMap = null, xdlRole = null, versions = versions, evalDeadline = evalDeadline,
                    ),
                )
            }
            uri.endsWith(".xdl") -> {
                val doc = documentStore.get(uri) ?: return null
                val parsed = doc.xdlParse as? xdl.data.ParseResult.Valid ?: return null
                block(
                    CursorContext(
                        parsed.sourceMap.offsetOfLspPosition(position), schemas, registry, index,
                        parsed.file, parsed.sourceMap, descriptorRoleOf(uri, home), versions, evalDeadline,
                    ),
                )
            }
            else -> null
        }
    }

    /** The open `.xdl` documents that parse, for the walks across files. */
    private fun openXdlDocs(): List<ParsedXdl> =
        documentStore.openUris().mapNotNull { uri ->
            if (!uri.endsWith(".xdl")) return@mapNotNull null
            val doc = documentStore.get(uri) ?: return@mapNotNull null
            val parsed = doc.xdlParse as? xdl.data.ParseResult.Valid ?: return@mapNotNull null
            ParsedXdl(uri, parsed.file, parsed.sourceMap, descriptorRoleOf(uri, contexts.home(uri)))
        }
    // endregion

    // region Symbols
    /**
     * The answer to `workspace/symbol`: the top-level declarations of every universe whose simple name contains
     * [query], ignoring case. An empty query matches every declaration, since a client filters the answer further.
     */
    private fun computeWorkspaceSymbols(query: String): List<org.eclipse.lsp4j.WorkspaceSymbol> {
        val writableByUri = documentPool.parsedSchemas().associate { it.uri to !it.readOnly }
        // Contexts that share a universe give its index once.
        val indexes = contexts.all().map { it.universe }.distinct().map { it.index }
        return SchemaWorkspaceSymbols.buildUnion(
            indexes, query,
            isSource = { uri -> contexts.isSourceRole(uri) },
            writable = { uri -> writableByUri[uri] ?: false },
        )
    }

    /**
     * The outline of the document at [uri] (`textDocument/documentSymbol`), empty when [uri] is unknown or does not
     * parse. For a `.xdls` document, [SchemaDocumentSymbols] builds it with the index of the home universe, which
     * resolves the traits of a `with` clause. For a `.xdl` document, [SentDocuments] builds it only from the text, as
     * the client sent it.
     */
    private fun computeDocumentSymbols(uri: String): List<org.eclipse.lsp4j.DocumentSymbol> {
        return when {
            uri.endsWith(".xdls") -> {
                val doc = documentStore.get(uri) ?: return emptyList()
                val parsed = doc.xdlsParse as? xdl.schema.ParseResult.Valid ?: return emptyList()
                SchemaDocumentSymbols.build(parsed.file, parsed.sourceMap, contexts.home(uri).universe.index)
            }
            uri.endsWith(".xdl") -> sentDocuments.computeDocumentSymbols(uri)
            else -> emptyList()
        }
    }
    // endregion

    // region Semantic tokens
    /**
     * The semantic tokens of the document at [uri], in the relative encoding of LSP. Empty when the document is unknown
     * or is neither a `.xdl` nor a `.xdls` document. Any thread can call it. It writes only the
     * token caches and their counts, [semanticTokensCache] and the cache of [SentDocuments] for a `.xdl` document.
     */
    private fun computeSemanticTokens(uri: String): IntArray {
        // The tokens of a `.xdl` document read only its text, as the client sent it.
        if (uri.endsWith(".xdl")) return sentDocuments.computeSemanticTokens(uri)
        if (!uri.endsWith(".xdls")) return IntArray(0)
        val doc = documentStore.get(uri) ?: return IntArray(0)
        // One read of the universe gives the test of the cache and the registry below.
        val universe = contexts.home(uri).universe
        semanticTokensCache[uri]?.takeIf { it.isFor(doc, universe) }?.let { return it.data }
        val parsed = doc.xdlsParse as? xdl.schema.ParseResult.Valid
        // A resolved `///` reference is highlighted as the name it spells in the home universe
        // (`docs/specs/xdls-doc-references.md` §5). The resolver gives no did-you-mean, since an unresolved reference
        // is not highlighted.
        val docReferences = parsed?.let {
            xdl.eval.XdlsDocResolver(universe.registry, suggest = false)
                .resolveDocument(uri, it.file, doc.xdlsParse.sourceMap)
        }.orEmpty()
        val tokens = xdl.lsp.SemanticTokens.forXdls(doc.text, doc.xdlsParse.sourceMap, parsed, docReferences)
        semanticTokensComputed.incrementAndGet()
        return xdl.lsp.SemanticTokens.encode(tokens).also { semanticTokensCache[uri] = CachedTokens(doc, universe, it) }
    }

    /**
     * The semantic tokens last computed for each open schema, with the text and the universe they were computed from,
     * both held weakly. A request for a schema whose text and home universe are still those reads its tokens here. A
     * refresh makes the client ask for the tokens of every visible document, also of those that a rebuild left
     * unchanged. An entry is dropped at its document's close. The tokens of a configuration are cached with its text in
     * [SentDocuments].
     */
    private val semanticTokensCache = ConcurrentHashMap<String, CachedTokens>()

    private class CachedTokens(doc: Document, universe: Universe?, val data: IntArray) {
        private val doc = WeakReference(doc)
        private val universe = universe?.let { WeakReference(it) }

        fun isFor(doc: Document, universe: Universe?): Boolean =
            this.doc.get() === doc && this.universe?.get() === universe
    }

    /** The number of computations of the tokens of a schema, which [semanticTokensCache] did not answer. */
    private val semanticTokensComputed = AtomicInteger(0)

    /**
     * The number of computations of semantic tokens, for both kinds of document. It is internal so that the tests of
     * this module can read it.
     */
    internal val semanticTokensComputedCount: Int
        get() = semanticTokensComputed.get() + sentDocuments.semanticTokensComputedCount
    // endregion

    // region Code lenses
    /**
     * The code lenses of [uri], by its [DocClass]:
     *
     * - an effective view gets its document lens ([computeEffectiveViewLens]);
     * - a generated copy gets a lens that opens its source ([computeGeneratedCopyLens]);
     * - every other `.xdl` document gets the lenses of [computeXdlCodeLenses];
     * - a schema gets none.
     */
    private fun computeCodeLenses(
        uri: String,
        evalDeadline: Long,
    ): List<org.eclipse.lsp4j.CodeLens> = when (val docClass = docClassOf(uri)) {
        DocClass.EffectiveView -> listOfNotNull(computeEffectiveViewLens(uri))
        is DocClass.GeneratedCopy -> computeGeneratedCopyLens(docClass.match)
        DocClass.XdlConfig, DocClass.PluginScratch, DocClass.DerivedDescriptor -> computeXdlCodeLenses(uri, evalDeadline)
        DocClass.XdlsSchema -> emptyList()
    }

    /**
     * The lens at the top of a generated copy that opens its source, a schema or a `.xdl` descriptor. The copy at
     * `<generatedRoot>/<rel>` has its source at `<sourceDir>/<rel>`, under the first source directory of the same
     * context. The codegen packs the files flat by document name. The lens runs [InlayHintCommands.GOTO], which
     * the server answers with `window/showDocument`.
     */
    private fun computeGeneratedCopyLens(match: GeneratedMatch): List<org.eclipse.lsp4j.CodeLens> {
        val sourceDir = match.context.schemaSourceDirs().firstOrNull() ?: return emptyList()
        val sourceUri = Uris.toUri(sourceDir.resolve(match.root.root.relativize(match.path)))
        return listOf(
            topLens(
                "Generated schema copy — open source",
                InlayHintCommands.GOTO,
                InlayHintCommands.gotoArgs(Location(sourceUri, topOfFile())),
            ),
        )
    }

    /**
     * The lenses of a `.xdl` document, each behind its option. The document lens comes first
     * ([computeDocumentEffectiveDefinitionLens], [documentEffectiveDefinitionLensEnabled]), then one lens per composed
     * property ([computeCompositionCodeLenses], [compositionCodeLensEnabled]).
     */
    private fun computeXdlCodeLenses(uri: String, evalDeadline: Long): List<org.eclipse.lsp4j.CodeLens> {
        val out = mutableListOf<org.eclipse.lsp4j.CodeLens>()
        // The two lenses wait for the same evaluation, within one `evalDeadline`.
        if (documentEffectiveDefinitionLensEnabled) {
            computeDocumentEffectiveDefinitionLens(uri, evalDeadline)?.let(out::add)
        }
        if (compositionCodeLensEnabled) {
            out += computeCompositionCodeLenses(uri, evalDeadline)
        }
        return out
    }

    private fun topLens(title: String, command: String, args: List<Any>): org.eclipse.lsp4j.CodeLens =
        org.eclipse.lsp4j.CodeLens(topOfFile(), org.eclipse.lsp4j.Command(title, command, args), null)

    /**
     * The lens "Show Effective Definition" at the top of [uri], which runs [ExplainCommands.SHOW_EFFECTIVE_DEFINITION].
     * A client that offers no other way to run a command of a user-defined server, such as LSP4IJ, runs the command of
     * a lens. Null when [uri] has no current tree ([currentCachedEval]), such as a document that does not parse or is
     * not evaluated yet, where the command would fail.
     */
    private fun computeDocumentEffectiveDefinitionLens(uri: String, evalDeadline: Long): org.eclipse.lsp4j.CodeLens? {
        awaitCurrentEval(uri, evalDeadline)
        currentCachedEval(uri) ?: return null
        return topLens("Show Effective Definition", ExplainCommands.SHOW_EFFECTIVE_DEFINITION, ExplainCommands.showEffectiveDefinitionArgs(uri))
    }

    /**
     * The document lens of an effective view, which no option gates (`docs/specs/effective-view.md` §5). A current view
     * reads `Effective view of <source> (generation N)` and opens its source. N is the generation that the view was
     * rendered from ([EffectiveViewSidecarHeader.sourceGeneration]). A view is stale when the cached evaluation of its
     * source has another version ([CachedEval.version]). Its lens then reads `⟳ Stale — Regenerate`, and runs
     * [ExplainCommands.SHOW_EFFECTIVE_DEFINITION] on the source, which renders the view again from the current tree.
     *
     * Null when no sidecar can be loaded, since a provenance surface then shows nothing and reports no error (§2). No
     * header then names the source. A source with no cached evaluation, closed or never opened, reads as current.
     */
    private fun computeEffectiveViewLens(uri: String): org.eclipse.lsp4j.CodeLens? {
        val sidecar = effectiveViewSession(uri)?.sidecar ?: return null
        val sourceUri = sidecar.header.sourceUri
        val cachedVersion = caches.cachedEval(sourceUri)?.version
        val stale = cachedVersion != null && cachedVersion != sidecar.header.sourceGeneration
        return if (stale) {
            topLens("⟳ Stale — Regenerate", ExplainCommands.SHOW_EFFECTIVE_DEFINITION, ExplainCommands.showEffectiveDefinitionArgs(sourceUri))
        } else {
            topLens(
                "Effective view of ${docBasename(sourceUri)} (generation ${sidecar.header.sourceGeneration})",
                InlayHintCommands.GOTO,
                InlayHintCommands.gotoArgs(Location(sourceUri, topOfFile())),
            )
        }
    }

    /**
     * The lenses of the composed properties of [uri] ([CompositionCodeLensProvider]), read from its current tree
     * ([CachedEval.isCurrentAt]) and placed with its current source map, as [computeInlayHints] places its chips. Empty
     * when [uri] is unknown, does not parse or has no current tree. A lens at the offsets of another text's tree would
     * be on the wrong line.
     */
    private fun computeCompositionCodeLenses(uri: String, evalDeadline: Long): List<org.eclipse.lsp4j.CodeLens> {
        val doc = documentStore.get(uri) ?: return emptyList()
        val parsed = doc.xdlParse as? xdl.data.ParseResult.Valid ?: return emptyList()
        awaitCurrentEval(uri, evalDeadline)
        val cached = currentCachedEval(uri, doc.version) ?: return emptyList()
        return CompositionCodeLensProvider.compute(cached.definition, uri, parsed.sourceMap)
    }
    // endregion

    // region Upserts and rebuilds
    private fun handleUpsert(doc: Document, debounceRebuild: Boolean, isChange: Boolean) {
        // A document whose class is not evaluable stays in the store, where semantic tokens read it. Examples are a
        // generated copy, an effective view, a plugin's scratch copy and a derived descriptor. It is not evaluated,
        // and not pooled, since the fallback context would claim a pooled copy and analyze its declarations twice.
        if (!docClassOf(doc.uri).evaluable) {
            publisher.clear(doc.uri)
            return
        }
        when {
            isXdls(doc) -> {
                // The spelling that the pool held before this upsert, whose diagnostics `Respelled` withdraws.
                val previousSpelling = documentPool.entry(doc.uri)?.displayUri
                when (documentPool.upsert(doc.uri, doc.text, parse = { doc.xdlsParse })) {
                    Upsert.Changed -> {
                        markDirtyFor(doc.uri)
                        if (debounceRebuild) {
                            rebuildDebouncer.schedule()
                        } else {
                            rebuildDebouncer.cancel()
                            rebuildDirtyAndReevaluate()
                        }
                    }
                    // The same text under another spelling of its file, such as `File.toURI()` against a scan's
                    // `Uris.toUri`, or a symlink. Nothing is rebuilt, since no universe changes. The client names the
                    // document by a URI with no published diagnostics. `republishSchemaDiagnostics` publishes them
                    // under it and withdraws them from the previous spelling.
                    Upsert.Respelled -> republishSchemaDiagnostics(doc.uri, previousSpelling)
                    // The same text under the same URI. Nothing is rebuilt, and its diagnostics are already published
                    // under this URI. The document takes the pool's parse of the text, so that the two hold one tree.
                    Upsert.Unchanged -> documentPool.entry(doc.uri)?.let { doc.adoptXdlsParse(it.parseResult) }
                }
            }
            isXdl(doc) -> {
                // When the pull owns the evaluation, the pull that follows this open runs it
                // (`ServerEnvironment.pullOwnsEvaluation`). The steps below still run, since they evaluate other
                // documents.
                if (!environment.pullOwnsEvaluation) dispatchXdlEval(doc)
                // An edit to a declared host, such as the build's settings file, evaluates the other open
                // configurations of its context again. The defaults of the host apply to all of them. Where
                // `dispatchXdlEval` ran, it has already composed the defaults from the new text, which they read.
                if (isDeclaredDefaultsHost(doc.uri)) {
                    redispatchContextConfigs(doc.uri)
                    // An edit to the host can change the plugins and the builds of the build tree. The universes of the
                    // manifest describe them as they were at the last sync. An open does not warn, since it changes
                    // nothing.
                    if (isChange) warnIfSyncMayBeStale(doc.uri, onDisk = false)
                }
                // A plugin's descriptor `<plugin-id>.xdl` is homed in a plugin-sources context, and not in the
                // contexts that compose its defaults, which `refreshPluginConsumers` refreshes.
                refreshPluginConsumers(doc.uri)
            }
        }
    }

    /**
     * Rebuilds every dirty context in one batch, where contexts with one fingerprint share a universe, and drops the
     * universes that no context holds. Then queues the follow-up of the batch ([followUpRebuilds]) for the rebuilt
     * contexts, for [extraRedispatch], and for [rehomed]. [extraRedispatch] names the open configurations to evaluate
     * again although their home was not rebuilt. [rehomed] names the open documents whose home changed although their
     * new home was not rebuilt, as a discovery commit can cause.
     *
     * The follow-up is a writer task of its own. A request that waits for this rebuild ([afterQueuedWork]) reads the
     * rebuilt universes. Of what the follow-up gives, it reads only the tree of a configuration evaluated again, which
     * it waits for separately ([awaitFollowUpEvals]). Queued after the request's wait, the follow-up delays only a
     * request that reads such a tree. Follow-ups queued before one runs are merged into it.
     */
    private fun rebuildDirtyAndReevaluate(extraRedispatch: Set<String> = emptySet(), rehomed: Set<String> = emptySet()) {
        val dirty = dirtyContexts.toSet()
        dirtyContexts.clear()
        val rebuilt = if (dirty.isEmpty()) emptyList() else contexts.all().filter { it.id in dirty }
        if (rebuilt.isNotEmpty()) {
            rebuildBatchCount++
            rebuilt.forEach { it.rebuild() }
            contexts.sweepUniverses()
        }
        if (rebuilt.isEmpty() && extraRedispatch.isEmpty() && rehomed.isEmpty()) return
        rebuilt.mapTo(followUpRebuiltIds) { it.id }
        followUpRedispatch += extraRedispatch
        followUpRedispatch += rehomed
        followUpRehomed += rehomed
        awaitFollowUpEvals()
        if (followUpQueued) return
        followUpQueued = true
        try {
            writer.execute { followUpRebuilds() }
        } catch (_: RejectedExecutionException) {
            followUpQueued = false // the server is shutting down
            releaseFollowUpEvals()
        }
    }

    /**
     * The open configurations that the next [followUpRebuilds] evaluates again, each with the entry it holds in
     * [dispatchedEvals] until then. A request queued behind the rebuild then waits for the evaluation against the
     * rebuilt universe ([awaitCurrentEval]), and does not read the tree of the old universe. Only the writer uses it.
     */
    private val followUpEvals = HashMap<String, CompletableFuture<Unit>>()

    /**
     * Gives an entry of [followUpEvals] to each open configuration that the next [followUpRebuilds] evaluates again,
     * and completes the entry it replaces in [dispatchedEvals]. Runs on the writer.
     */
    private fun awaitFollowUpEvals() {
        for (uri in documentStore.openUris()) {
            if (uri in followUpEvals) continue
            val doc = documentStore.get(uri) ?: continue
            if (!isXdl(doc) || !docClassOf(uri).evaluable) continue
            if (uri !in followUpRedispatch && contexts.home(uri).id !in followUpRebuiltIds) continue
            val pending = CompletableFuture<Unit>()
            followUpEvals[uri] = pending
            dispatchedEvals.put(uri, pending)?.complete(Unit)
        }
    }

    /** Completes the entries of [followUpEvals] that no evaluation took over, and clears it. Runs on the writer. */
    private fun releaseFollowUpEvals() {
        followUpEvals.values.forEach { it.complete(Unit) }
        followUpEvals.clear()
    }

    /** The ids of the contexts rebuilt since the last [followUpRebuilds]. Only the writer uses it. */
    private val followUpRebuiltIds = HashSet<String>()

    /**
     * The open configurations that the next [followUpRebuilds] evaluates again although their home was not rebuilt.
     * Only the writer uses it.
     */
    private val followUpRedispatch = HashSet<String>()

    /** The open documents whose home changed since the last [followUpRebuilds]. Only the writer uses it. */
    private val followUpRehomed = HashSet<String>()

    /** Whether a [followUpRebuilds] left the schema diagnostics to the next one. Only the writer uses it. */
    private var schemaDiagnosticsOwed = false

    /** Whether a [followUpRebuilds] is queued and has not run. Only the writer writes it, and [awaitIdle] reads it. */
    @Volatile
    private var followUpQueued = false

    /**
     * Whether a [followUpRebuilds] is running. It is set before [followUpQueued] is cleared, so that [awaitIdle], which
     * reads the two in that order, finds one of them set while a follow-up runs. Only the writer writes it.
     */
    @Volatile
    private var followUpRunning = false

    /**
     * Runs on the writer what the rebuilds since the last call require beyond the rebuilt universes, in this order:
     *
     * 1. evaluates again every open `.xdl` document whose home was rebuilt or that [followUpRedispatch] names;
     * 2. publishes the merged schema diagnostics, and warns of the registry errors that no squiggle shows
     *    ([surfaceSwallowedRegistryFailures]);
     * 3. asks the client for the semantic tokens again ([refreshSemanticTokensAfterRebuild]);
     * 4. runs the opt-in eager pass over the rebuilt contexts.
     *
     * It publishes the diagnostics only while no schema has changed since the rebuilds. A schema's parse errors are
     * read from its current text, and its registry errors from the universe, which is then one rebuild behind. The next
     * rebuild publishes them ([schemaDiagnosticsOwed]).
     */
    private fun followUpRebuilds() {
        followUpRunning = true
        try {
            followUpHook?.invoke()
            followUpQueued = false
            val rebuiltIds = followUpRebuiltIds.toSet()
            val extraRedispatch = followUpRedispatch.toSet()
            val rehomed = followUpRehomed.toSet()
            followUpRebuiltIds.clear()
            followUpRedispatch.clear()
            followUpRehomed.clear()
            val rebuilt = contexts.all().filter { it.id in rebuiltIds }
            try {
                // The evaluations come first, so that those a request may wait for run on the eval pool while the
                // rest runs.
                documentStore.openUris().forEach { uri ->
                    val d = documentStore.get(uri) ?: return@forEach
                    if (!isXdl(d)) return@forEach
                    // These evaluations come with no edit from the user, and `reevaluation` makes the client ask for
                    // their inlay hints again.
                    if (uri in extraRedispatch || contexts.home(uri).id in rebuiltIds) dispatchEach(d, reevaluation = true)
                }
                if (rebuiltIds.isNotEmpty() || schemaDiagnosticsOwed) {
                    schemaDiagnosticsOwed = dirtyContexts.isNotEmpty()
                    if (!schemaDiagnosticsOwed) publishMergedSchemaDiagnostics()
                    surfaceSwallowedRegistryFailures(rebuilt)
                }
                refreshSemanticTokensAfterRebuild(rebuiltIds, rehomed)
            } finally {
                // A configuration closed since, moved out of the rebuilt universes, or left undispatched by a failure
                // above is not evaluated again. No request waits for it any longer.
                releaseFollowUpEvals()
            }
            // The opt-in eager pass also evaluates the closed configurations that the rebuilt contexts claim. Each
            // then publishes its diagnostics at initialization and after a change to its schemas.
            if (eagerDiagnostics && rebuilt.isNotEmpty()) evaluateClosedConfigsOf(rebuilt)
        } finally {
            followUpRunning = false
        }
    }

    /**
     * Asks the client for the semantic tokens again when [rebuiltIds] holds the home of an open `.xdls` document, or
     * [rehomed] names one. [computeSemanticTokens] highlights its `///` doc references as what they resolve to in its
     * home universe. The rebuild or the move can change that with no edit to the document. The tokens of a `.xdl`
     * document do not read the universe. The request covers the workspace, and one such schema is enough to send it. It
     * is also sent after the debounced rebuild that follows an edit to an open schema. Only then are the references of
     * the edited schema resolved against the universe built from its new text.
     */
    private fun refreshSemanticTokensAfterRebuild(rebuiltIds: Set<String>, rehomed: Set<String>) {
        if (!semanticTokensEnabled || !semanticTokensRefreshSupported) return
        // The test is by suffix, as in `computeSemanticTokens`, which gives no tokens to another buffer, such as an
        // untitled schema.
        val affected = documentStore.openUris().any { uri ->
            uri.endsWith(".xdls") && (uri in rehomed || contexts.home(uri).id in rebuiltIds)
        }
        if (affected) semanticTokensRefreshDebouncer.schedule()
    }
    // endregion

    // region Eager pass
    /**
     * Queues the eager pass ([eagerDiagnostics]) over the configurations that [rebuilt] claims and that are not open.
     * It lists them on disk here, on the writer, and adds each to [eagerBacklog] once, however many contexts claim it.
     * [runEagerRound] reads and dispatches a few at a time. [dispatchEach] runs each evaluation on the eval pool, under
     * the generation of its URI, as for an open configuration, so that a later open replaces it. It does not fill the
     * cache of effective trees. The fallback context claims no configuration, since only a manifest's selectors claim
     * one.
     */
    private fun evaluateClosedConfigsOf(rebuilt: List<SchemaContext>) {
        for (context in rebuilt) {
            if (context.isFallback) continue
            // The paths of the build scripts that the manifest lists skip the walk of the disk. A plugin-sources
            // context lists none, and its globs find its claimed configurations.
            val configPaths = context.declaredConfigScriptPaths().ifEmpty { contexts.claimedConfigsOnDisk(context) }
            for (path in configPaths) {
                val uri = Uris.toUri(path)
                eagerBacklog.putIfAbsent(Uris.canonicalUri(uri), uri)
            }
        }
        queueEagerRound()
    }

    /**
     * The URIs of the closed configurations that the eager pass has yet to read and dispatch, by canonical URI, in the
     * order of their addition. Only the writer uses it.
     */
    private val eagerBacklog = LinkedHashMap<String, String>()

    /** Whether [eagerBacklog] holds a configuration, for a reader off the writer. Only the writer writes it. */
    @Volatile
    private var eagerBacklogPending = false

    /**
     * The number of evaluations of the eager pass dispatched and not ended. Each evaluation decrements it as it ends,
     * off the writer.
     */
    private val eagerInFlight = AtomicInteger(0)

    /**
     * Whether a [runEagerRound] is queued or running, cleared when it is done. [awaitIdle] reads it, and an evaluation
     * of the pass sets it off the writer as it ends.
     */
    @Volatile
    private var eagerRoundQueued = false

    /**
     * Queues a [runEagerRound] while [eagerBacklog] holds a configuration and the pass has fewer than
     * [eagerInFlightLimit] evaluations in flight. Runs on the writer.
     */
    private fun queueEagerRound() {
        eagerBacklogPending = eagerBacklog.isNotEmpty()
        if (eagerRoundQueued || !eagerBacklogPending || eagerInFlight.get() >= eagerInFlightLimit) return
        submitEagerRound()
    }

    /** Queues a [runEagerRound], on the writer or on the thread that ran an evaluation of the pass. */
    private fun submitEagerRound() {
        eagerRoundQueued = true
        try {
            writer.execute(::runEagerRound)
        } catch (_: RejectedExecutionException) {
            eagerRoundQueued = false // the server is shutting down
        }
    }

    /**
     * Fills the eager pass up to [eagerInFlightLimit] evaluations in flight with the next configurations of
     * [eagerBacklog], each read from disk and prepared here, on the writer. Each evaluation queues the next fill as it
     * ends, so that the eval pool does not wait for the slowest evaluation of a batch. An open configuration's
     * evaluation, which a request may wait for ([awaitCurrentEval]), is then queued behind at most
     * [eagerInFlightLimit] evaluations of the pass. A request waits for at most one fill, since the writer runs every
     * task queued before it first ([afterQueuedWork]).
     *
     * It skips a configuration that is open, which is dispatched separately. It also skips one that the fallback
     * context now holds, whose eager diagnostics the commit that dropped its claim has withdrawn.
     */
    private fun runEagerRound() {
        if (!eagerDiagnostics) {
            eagerBacklog.clear()
            eagerBacklogPending = false
            eagerRoundQueued = false
            return
        }
        val openCanonical = documentStore.canonicalOpenUris()
        val backlog = eagerBacklog.entries.iterator()
        while (eagerInFlight.get() < eagerInFlightLimit && backlog.hasNext()) {
            val (canonical, uri) = backlog.next()
            backlog.remove()
            if (canonical in openCanonical || contexts.home(uri).isFallback) continue
            val text = readFromDisk(uri) ?: continue
            recordEagerSpelling(canonical, uri)
            val done = dispatchEach(closedXdlDocument(uri, text), cacheDefinition = false) ?: continue
            eagerInFlight.incrementAndGet()
            done.whenComplete { _, _ ->
                eagerInFlight.decrementAndGet()
                if (eagerBacklogPending && !eagerRoundQueued) submitEagerRound()
            }
        }
        eagerBacklogPending = eagerBacklog.isNotEmpty()
        // Cleared after the fill, so that the pass reads as busy until then (`awaitIdle`). An evaluation that ended
        // during the fill found a round queued and queued no other, and the next line fills its room.
        eagerRoundQueued = false
        if (eagerBacklogPending && eagerInFlight.get() < eagerInFlightLimit) submitEagerRound()
    }

    /**
     * Evaluates by the eager pass the disk text of [uri], a configuration that the client has just closed. Under the
     * eager pass, a claimed configuration always has its diagnostics published, and its close would otherwise leave
     * none until the next rebuild. It does nothing for a configuration of the fallback context, which the pass does not
     * evaluate.
     */
    private fun republishClosedConfigEagerly(uri: String) {
        if (!eagerDiagnostics) return
        val home = contexts.home(uri)
        if (home.isFallback) return
        val text = readFromDisk(uri) ?: return
        recordEagerSpelling(Uris.canonicalUri(uri), uri)
        dispatchXdlEval(closedXdlDocument(uri, text), cacheDefinition = false)
    }

    /**
     * Records [uri] as the spelling under which the eager pass publishes [canonical], and withdraws the diagnostics
     * published under the spelling it replaces. Runs on the writer.
     */
    private fun recordEagerSpelling(canonical: String, uri: String) {
        // An earlier pass may have published under another spelling, such as the client's and not `Uris.toUri`'s.
        // No later pass would clear the diagnostics under that spelling.
        val previous = caches.recordEagerPublished(canonical, uri)
        if (previous != null && previous != uri) withdrawPublished(previous)
    }
    // endregion

    // region Schema diagnostics
    /**
     * Publishes the merged diagnostics of every pooled schema ([computeMergedSchemaDiagnostics]), once per URI in a
     * batch. Withdraws those of a schema that showed diagnostics in the last batch and is now suppressed or gone.
     */
    private fun publishMergedSchemaDiagnostics() {
        val merged = computeMergedSchemaDiagnostics()
        merged.forEach { (uri, diags) -> publisher.publishIfChanged(uri, diags) }
        // A schema now suppressed or gone is absent from `merged`, such as a writable schema that became read-only.
        // A schema with no diagnostics is in `merged` with an empty list, which the line above publishes.
        for (uri in publishedSchemaUris) {
            if (uri !in merged) publisher.clear(uri)
        }
        publishedSchemaUris.clear()
        merged.forEach { (uri, diags) -> if (diags.isNotEmpty()) publishedSchemaUris += uri }
    }

    /**
     * The URIs of the schemas that show diagnostics, which [publishMergedSchemaDiagnostics] withdraws when they leave
     * the merge. Only the writer uses it.
     */
    private val publishedSchemaUris = HashSet<String>()

    /**
     * Publishes the merged diagnostics of only the schema [uri], with no rebuild, for a document under a new spelling
     * ([handleUpsert]). It first withdraws the diagnostics shown under [previousSpelling], so that the file does not
     * show them under two spellings.
     *
     * Deliberate: it gathers by canonical URI ([mergedSchemaDiagnosticsFor]), and not by the new spelling. A registry
     * error names its document by the spelling that the registry was built with, which a new spelling does not change.
     */
    private fun republishSchemaDiagnostics(uri: String, previousSpelling: String?) {
        if (previousSpelling != null && previousSpelling != uri && publishedSchemaUris.remove(previousSpelling)) {
            publisher.clear(previousSpelling)
        }
        val diagnostics = mergedSchemaDiagnosticsFor(uri)
        publisher.publish(uri, diagnostics)
        if (diagnostics.isEmpty()) publishedSchemaUris -= uri else publishedSchemaUris += uri
    }

    /**
     * The merged parse and registry diagnostics of each `.xdls` URI, over every context that holds it. Only the writer
     * calls it. [publishMergedSchemaDiagnostics] publishes them, and the pull of a `.xdls` document reads them
     * ([computeDiagnosticReport]).
     *
     * A document in several contexts merges their diagnostics, and equal diagnostics are kept once. A registry
     * diagnostic from a context other than the document's home is tagged with that context's name. An error that only a
     * consuming build's registry reports then shows on the file the user can fix, with the build that reports it.
     *
     * Under the default policy ([suppressReadOnlySchemaDiagnostics]), a read-only schema that a provider ingested shows
     * no diagnostics. Its registry errors reach the user through the evaluation of a build script, or through
     * [surfaceSwallowedRegistryFailures].
     *
     * [onlyCanonical] restricts the walk to one document ([SchemaContext.schemaDiagnostics]). Null merges every member
     * of every context.
     */
    private fun computeMergedSchemaDiagnostics(onlyCanonical: String? = null): Map<String, List<Diagnostic>> {
        val suppress = suppressReadOnlySchemaDiagnostics
        val merged = LinkedHashMap<String, MutableList<Diagnostic>>()
        // The home and the suppression of a URI are read once, though the URI recurs in each context that holds it.
        val homeIdByUri = HashMap<String, String>()
        val suppressedByUri = HashMap<String, Boolean>()
        for (context in contexts.all()) {
            for ((reportedUri, diags) in context.schemaDiagnostics(onlyCanonical)) {
                // The key is the spelling that the pool holds, the client's own after it opens the schema. A registry
                // error carries the spelling that its universe was built with, which can be another.
                val uri = documentPool.entry(reportedUri)?.displayUri ?: reportedUri
                // The suppression applies to a read-only schema that a provider ingested, such as the extract of a
                // dependency, which the user cannot fix. A schema that the folder scan found on a read-only mount is
                // the user's, and shows its diagnostics.
                if (suppressedByUri.getOrPut(uri) {
                        suppress && documentPool.entry(uri)?.let { it.readOnly && it.providerIngested } == true
                    }
                ) continue
                val isHome = homeIdByUri.getOrPut(uri) { contexts.home(uri).id } == context.id
                val list = merged.getOrPut(uri) { mutableListOf() }
                for (diag in diags) {
                    // A parse error belongs to the document, and only its home gives it, untagged. A registry
                    // diagnostic depends on the universe, and each context that holds the document gives it, tagged
                    // when not the home. Without the home test, one syntax error of a shared schema would show once
                    // untagged and once tagged per other context, copies that the merge could not collapse.
                    if (!isHome && diag.source == Diagnostics.SOURCE_XDLS_PARSE) continue
                    val tagged = if (isHome) diag else tagWithContext(diag, context)
                    if (tagged !in list) list += tagged
                }
            }
        }
        return merged
    }

    /**
     * The merged diagnostics of one `.xdls` document, gathered over every key whose canonical URI ([Uris.canonicalUri])
     * is that of [uri], for the pull of [computeDiagnosticReport].
     *
     * [computeMergedSchemaDiagnostics] keys a pooled document by the spelling of its pool entry, such as the `file:/…`
     * of the client's `File.toURI()`. A registry error carries the spelling that its registry was built with, such as
     * the `file:///…` of a scan's [Uris.toUri]. A new spelling does not rebuild an unchanged document. A key that no
     * pool entry carries keeps the spelling it was reported under. A lookup of only [uri] would miss such a key and
     * read a schema with a registry error as clean. A pull would then report no error for it.
     */
    private fun mergedSchemaDiagnosticsFor(uri: String): List<Diagnostic> {
        val canonical = Uris.canonicalUri(uri)
        val result = mutableListOf<Diagnostic>()
        // The merge walks only this document's parse result and the registry diagnostics addressed to it, and not
        // every schema of every context.
        for ((key, diags) in computeMergedSchemaDiagnostics(canonical)) {
            if (Uris.canonicalUri(key) != canonical) continue
            for (diag in diags) if (diag !in result) result += diag
        }
        return result
    }

    private fun tagWithContext(diag: Diagnostic, context: SchemaContext): Diagnostic =
        Diagnostic(diag.range, "[${context.displayName}] ${Diagnostics.messageText(diag)}", diag.severity, diag.source)

    /**
     * The (context id, generation) pairs for which [surfaceSwallowedRegistryFailures] has shown its warning. Only the
     * writer uses it.
     */
    private val shownRegistryFailureMessages = HashSet<Pair<String, Long>>()

    /**
     * Warns in a window message of the registry errors that read-only schemas cause in each context of [rebuilt] with
     * no open build script. The evaluation of an open build script reports such errors ([dispatchXdlEval]). With none
     * open, and the diagnostics of a read-only schema that a provider ingested suppressed by default, nothing else
     * would show them. The warning is shown once per context and generation, so that a sync shows it again and an edit
     * does not.
     *
     * TODO: Count only the errors of the schemas whose diagnostics are suppressed. Today it counts the registry errors
     * of every read-only schema. A read-only schema that the folder scan found, or any read-only schema with
     * [suppressReadOnlySchemaDiagnostics] off, shows its diagnostics. The message then also says that they cannot be
     * shown inline.
     */
    private fun surfaceSwallowedRegistryFailures(rebuilt: List<SchemaContext>) {
        val openConfigHomes = documentStore.openUris()
            .filter { isConfigScript(it) }
            .mapTo(HashSet()) { contexts.home(it).id }
        for (context in rebuilt) {
            if (context.isFallback) continue
            if (context.id in openConfigHomes) continue // the evaluation of a build script reports the errors
            val readOnlyRooted = context.universe.registryErrors.count {
                documentPool.entry(it.documentName)?.readOnly == true
            }
            if (readOnlyRooted == 0) continue // a writable schema shows its errors
            if (shownRegistryFailureMessages.add(context.id to context.gen)) {
                window.showMessage(
                    org.eclipse.lsp4j.MessageType.Warning,
                    "xdl: the schema universe for '${context.displayName}' has $readOnlyRooted registry " +
                        "error(s) in read-only schemas it can't show inline — open a build script in that " +
                        "build for details, or re-run xdl-gradle-sync.",
                )
            }
        }
        val live = contexts.all().mapTo(HashSet()) { it.id to it.gen }
        shownRegistryFailureMessages.retainAll(live)
        caches.retainWarnedGenerations(live)
    }
    // endregion

    // region Manifest commits and stale-sync warnings
    /**
     * Tells the client ([warnSyncMayBeStale]) that the universes may be stale after a change of [uri], a declared
     * defaults host such as a settings file. [onDisk] is whether the change is on disk, where a sync reads it. A
     * change of the build tree, such as an added plugin, `includeBuild` or `include`, leaves the universes stale
     * until the next sync, since only a sync updates them.
     *
     * Without the notification ([syncMayBeStaleNotification]), it tells the client once per context and generation.
     * A manifest load that changes the context gives it a new generation. After every manifest load, the next change
     * tells the client again ([CoordinatorCaches.clearWarnedGenerations]). With the notification, it tells the client
     * at each call, and the report says whether it is the first of its context and generation
     * ([SyncMayBeStaleParams.first]). It does nothing for the fallback context, which has no manifest, or for a
     * document that is not a host.
     *
     * Deliberate: with the notification, it does not stop at the first report of a context and a generation. See
     * `docs/specs/language-server.md` §8.
     */
    private fun warnIfSyncMayBeStale(uri: String, onDisk: Boolean) {
        if (!isDeclaredDefaultsHost(uri)) return
        val home = contexts.home(uri)
        if (home.isFallback) return
        val path = Uris.toPath(uri) ?: return
        val first = caches.shouldWarnStaleSync(home.id, home.gen)
        if (!first && !syncMayBeStaleNotification) return
        warnSyncMayBeStale(
            SyncStaleness.HOST_EDITED, root = path.parent?.toString(), uri = uri, plugins = null, onDisk = onDisk,
            first = first,
            "xdl: $path changed after the last sync — the schema universes may be stale. Re-run " +
                "`xdl-gradle-sync sync ${path.parent}` and the server will pick the new manifest up automatically.",
        )
    }

    /**
     * Tells the client that the manifest of the last sync may be stale. It sends the notification
     * [SyncStaleness.SYNC_MAY_BE_STALE] when [syncMayBeStaleNotification] is set, and the warning [message] otherwise.
     * Only the notification carries [onDisk] and [first] ([SyncMayBeStaleParams]).
     */
    private fun warnSyncMayBeStale(
        reason: String, root: String?, uri: String?, plugins: List<String>?, onDisk: Boolean, first: Boolean,
        message: String,
    ) {
        if (syncMayBeStaleNotification) {
            window.notifyInPlaceOfWarning(
                SyncStaleness.SYNC_MAY_BE_STALE,
                SyncMayBeStaleParams(reason, root, uri, plugins, onDisk, first, message),
                message,
            )
        } else {
            window.showMessage(org.eclipse.lsp4j.MessageType.Warning, message)
        }
    }

    /**
     * Replaces the contexts of the partition [partitionId] with [manifests], on the writer. It reads the member
     * documents from disk, except a document open in the client. It evicts a document that a provider ingested when no
     * context holds it any longer and no scan has found it since ([discoveredOrClaimed]). It then computes the changes
     * of home of the open configurations, and rebuilds the dirty contexts.
     *
     * A commit of the manifests that the partition already holds skips the rest ([ContextSet.commit]), but still:
     *
     * - lets the warn-once messages show again;
     * - reads the members from disk;
     * - reads again the schemas claimed by path;
     * - evaluates the open configurations again.
     */
    fun commitManifests(partitionId: String, manifests: List<ContextManifest>) {
        writer.execute { applyManifestsOnWriter(partitionId, manifests) }
    }

    private fun applyManifestsOnWriter(partitionId: String, manifests: List<ContextManifest>) {
        rebuildDebouncer.cancel()
        // Every load lets the warn-once messages show again (see `CoordinatorCaches.clearWarnedGenerations`), also
        // before the early return below, since the user has run the sync that those messages ask for.
        shownRegistryFailureMessages.clear()
        caches.clearWarnedGenerations()
        val openUris = documentStore.openUris()
        val homesBefore = openUris.associateWith { contexts.home(it).id }
        val idsBefore = contexts.all().mapTo(HashSet()) { it.id }

        // The members are read from disk at every load, since no folder scan covers a member outside the folders, such
        // as one of an included build. A warm server reads the same files at each connection. Only a member whose text
        // changed marks its contexts dirty, by the routing before the commit. A commit that changes the contexts
        // marks each of them dirty further down.
        val ingested = manifests.map { manifest ->
            val missing = mutableListOf<String>()
            for (member in manifest.members) {
                if (documentStore.byCanonical(Uris.canonicalUri(member.uri)) != null) {
                    // An open buffer is not replaced with its disk text. The test is by canonical URI, as in the folder
                    // scan and the watched-file events. The client may have opened the member under another spelling
                    // than the manifest's.
                    if (member.readOnly && documentPool.markReadOnly(member.uri)) markDirtyFor(member.uri)
                    continue
                }
                if (documentPool.contains(member.uri)) {
                    // The document is closed and pooled, by a folder scan or an earlier ingest. A load is when a member
                    // outside the folders can have changed, such as a `library` or `source` member of another build.
                    // `upsert` changes nothing for the same text, and moves the revision for another, which moves the
                    // fingerprint of its universe.
                    //
                    // Deliberate: the member is read again, and the pooled copy is not kept. With a kept copy, the
                    // fingerprint would not move, and the cache of universes would serve a stale registry until a
                    // restart.
                    //
                    // `providerIngested = null` keeps the document's origin, so that a commit does not evict a schema
                    // that the folder scan found.
                    //
                    // Deliberate: this upsert sets the read-only flag and never clears it, since a cleared flag would
                    // let a rename edit the member.
                    val source = readFromDisk(member.uri)
                    if (source != null) {
                        val result = documentPool.upsert(
                            member.uri, source,
                            readOnly = if (member.readOnly) true else null,
                            providerIngested = null,
                        )
                        if (result == Upsert.Changed) markDirtyFor(member.uri)
                    } else {
                        // A member deleted since it was pooled leaves the pool, with the diagnostic of a member missing
                        // at its first ingest. A warm server runs no watcher that reports the deletion, and would
                        // otherwise serve its last text until a restart.
                        evict(member.uri)
                        missing += missingOnDisk(member, manifest)
                        logger.warn("multiverse: ${missing.last()}")
                    }
                } else {
                    val source = readFromDisk(member.uri)
                    if (source == null) {
                        // A member missing on disk is skipped with a diagnostic of its context
                        // (`docs/specs/multiverse-manifest.md` §4.3).
                        missing += missingOnDisk(member, manifest)
                        logger.warn("multiverse: ${missing.last()}")
                        continue
                    }
                    documentPool.upsert(member.uri, source, readOnly = member.readOnly, providerIngested = true)
                    // A new member is a change, which marks its contexts dirty by the routing before the commit, as the
                    // members above do.
                    markDirtyFor(member.uri)
                }
            }
            if (missing.isEmpty()) manifest else manifest.copy(diagnostics = manifest.diagnostics + missing)
        }

        // A commit of the same manifests replaces no context (see `ContextSet.commit`). No universe is emptied, no
        // generation moves, and no cache is dropped. Only the reads from disk above can have changed something, and
        // they marked their contexts dirty. A warm server commits the same universes at each connection.
        if (!contexts.commit(partitionId, ingested)) {
            // The open configurations are still evaluated again, since a load is an event the user sees. The
            // conditions of the context and the staleness warnings that the lines above let show again come with an
            // evaluation. Without it, a sync that did not fix a staleness would look as if it had. A warm server's
            // connection commits during `initialized`, before any document is open, and evaluates nothing here.
            rereadSchemasClaimedByPath()
            rebuildDirtyAndReevaluate(extraRedispatch = openUris)
            return
        }

        // A document that a provider ingested and that this commit leaves in no context leaves the pool. One that a
        // scan has found since its ingest stays, such as one in a folder added after the sync. The origin flag is set
        // only at the ingest.
        evictPooled { uri -> documentPool.isProviderIngested(uri) && !discoveredOrClaimed(uri) }
        // Settles a closed schema kept for a claim that this commit dropped, and a copy under a root it declared.
        resettleClosedSchemas()
        rereadSchemasClaimedByPath()

        // Under the eager pass, a configuration that this commit no longer claims has its eager diagnostics
        // withdrawn. No deletion event comes for it, since it is still on disk, and the eager pass evaluates only what
        // a rebuilt context claims. The test reads `contexts.home`, which `CoordinatorCaches` does not read, and runs
        // before `onManifestCommit` below.
        val declaimed = caches.eagerEntries().filter { (_, published) -> contexts.home(published).isFallback }
        for ((canonical, published) in declaimed) {
            caches.removeEagerPublished(canonical)
            withdrawPublished(published)
        }

        manifests.forEach { dirtyContexts += it.id }
        // The fallback context holds what no other context claims, which the commit has changed.
        dirtyContexts += ContextSet.FALLBACK_ID

        // A commit can change the claims, the declared defaults hosts of a remaining context and the home of an open
        // document. `CoordinatorCaches.onManifestCommit` drops what they invalidate.
        val removedIds = idsBefore - contexts.all().mapTo(HashSet()) { it.id }
        val homeChanged = openUris.filterTo(HashSet()) { uri -> contexts.home(uri).id != homesBefore[uri] }
        caches.onManifestCommit(removedIds, homeChanged)

        rebuildDirtyAndReevaluate(rehomed = homeChanged)
    }

    private fun missingOnDisk(member: MemberRef, manifest: ContextManifest): String =
        "schema '${member.uri}' declared by '${manifest.displayName}' is missing on disk" +
            " — its universe is incomplete (re-run a build or refresh)"
    // endregion

    // region Workspace folder scans
    private fun addFolder(folder: WorkspaceFolder) {
        val rootPath = Uris.toPath(folder.uri) ?: return
        val root = folderRoot(folder.uri)
        root?.let(scannedRoots::add)
        val found = HashSet<String>()
        // When git cannot answer, the walk that replaces it also finds what git ignores. What it finds is pooled, but
        // not recorded as discovered, and is judged again later, as at a close, when git may answer.
        val scan = SchemaSources.scan(rootPath)
        scan.files.forEach { path ->
            val uri = Uris.toUri(path)
            val canonical = Uris.canonicalUri(uri)
            if (scan.settled) recordDiscovered(uri)
            found += canonical
            // An open document is skipped by its canonical URI. The scan names a file by the path it walked, which
            // can differ from the spelling the client opened. A test of that spelling would put the disk text over
            // the open buffer in the pool, and change the spelling of its pool entry.
            if (documentStore.byCanonical(Uris.canonicalUri(uri)) != null) return@forEach
            val source = readFromDisk(path) ?: return@forEach
            // A schema that is not writable on disk, such as one on a read-only mount, is pooled read-only. A rename
            // then makes no edit to it that the client cannot apply.
            //
            // Only a change of text marks its contexts dirty. A warm socket server scans again at each `initialized`,
            // and an unchanged workspace would otherwise rebuild every context at each connection. A new spelling is
            // not a change either, since the scan's spelling is not an open document's. The inputs of a registry are
            // keyed by canonical URI.
            if (documentPool.upsert(uri, source, readOnly = SchemaSources.isReadOnly(path)) == Upsert.Changed) {
                markDirtyFor(uri)
            }
            if (!scan.settled && canonical !in discoveredSchemas && contexts.containing(uri).isEmpty()) judgeLater(canonical)
        }
        root?.let { forgetUnfound(it, found) }
    }

    /**
     * Forgets the schemas discovered under [root], by the path they were found at, that its scan, just run, no longer
     * finds ([found]). They were deleted, or moved where the scan does not look. A closed one that a context
     * claims goes back to its disk text, or leaves the pool with its file ([handBackToDisk]). Any other closed one
     * leaves the pool ([leavePool]). Runs on the writer.
     *
     * A warm socket server runs no watcher and has no client to report a file deleted between two connections. This
     * scan at each `initialized` is then its only news of the deletion. A schema that another scanned root still finds,
     * such as a folder nested in [root] with a scan of its own, is found again when its eviction is due.
     */
    private fun forgetUnfound(root: Path, found: Set<String>) {
        val gone = discoveredSchemas.filter { (canonical, at) -> canonical !in found && at.startsWith(root) }.keys
        if (gone.isEmpty()) return
        discoveredSchemas.keys.removeAll(gone)
        for (canonical in gone) {
            if (documentStore.byCanonical(canonical) != null) continue
            val uri = documentPool.entry(canonical)?.displayUri ?: continue
            if (contexts.containing(uri).isNotEmpty()) handBackToDisk(uri) else leavePool(uri)
        }
    }

    /** The normalized path of the workspace folder [uri] names, or null when it names none. */
    private fun folderRoot(uri: String): Path? = Uris.toPath(uri)?.let(Uris::normalize)

    /**
     * Forgets the schemas found under [folder], and drops the closed ones from the pool. Those that a folder of
     * [remainingRoots] holds stay, since its scan found them too and does not run again.
     */
    private fun removeFolder(folder: WorkspaceFolder, remainingRoots: List<Path>) {
        // Deliberate: the test is by path, and not by a prefix of the URI. `Path.toUri()` ends a directory with `/`
        // only while the directory exists, which a removed folder usually does not. A prefix test would then evict
        // `<t>/foobar/s.xdls` with the folder `<t>/foo`. `Path.startsWith` compares whole segments.
        val rootPath = folderRoot(folder.uri) ?: return
        // The test reads the path at which a schema was found, since a symlink in the folder can name a file elsewhere.
        val leavingPath = { path: Path -> path.startsWith(rootPath) && remainingRoots.none(path::startsWith) }
        val leaving = { uri: String -> placeOf(uri)?.let(leavingPath) == true }
        scannedRoots.remove(rootPath)
        evictPooled(leaving)
        discoveredSchemas.values.removeIf(leavingPath)
    }
    // endregion

    // region Evaluation dispatch
    /**
     * One error of a registry build, read on the writer, so that [computeXdlEval] turns it into a diagnostic without
     * reading the pool or a `SourceMap`. [range] is the range of the error in its schema
     * ([Universe.registrySourceMaps]). It is null when that map has no entry for [documentName], and the diagnostic
     * then has no related information. [label] is the error's text, the message of the related information.
     */
    private data class RegistryFailureCause(
        val message: String,
        val documentName: String,
        val range: Range?,
        val label: String,
    )

    /**
     * Dispatches the evaluation of [doc] to [evalExec], on the writer, and gives the future that completes when it
     * ends. It reads the inputs of the evaluation here ([prepareXdlEval]), and takes a ticket of the evaluation
     * generation of the URI ([CoordinatorCaches.mintDispatchTicket]).
     *
     * A [reevaluation] evaluates a text that the user did not edit, against a rebuilt universe or new defaults. Its
     * cached tree is then no longer current, and the server asks the client for the inlay hints again. With
     * [cacheDefinition] false, as in the eager pass, the tree is not cached and no request waits for it.
     *
     * Deliberate: the task evaluates [doc] with these inputs, and does not read the store, so that the document and the
     * registry agree while the writer changes its state.
     */
    private fun dispatchXdlEval(doc: Document, reevaluation: Boolean = false, cacheDefinition: Boolean = true): CompletableFuture<Unit> {
        // A document whose class is not evaluable, such as a generated copy or an effective view
        // (`docs/specs/effective-view.md` §5), is not evaluated, as in `handleUpsert`. The other paths that dispatch,
        // such as the follow-up of a rebuild, the refresh of a host or of a plugin's consumers, reach here directly.
        // A generated copy would otherwise be evaluated against the fallback context and show
        // `'plugin' is not a valid root`.
        if (!docClassOf(doc.uri).evaluable) {
            publisher.clear(doc.uri)
            return CompletableFuture.completedFuture(Unit)
        }
        // Requests read only the tree of an open configuration, and not the trees of the eager pass. The entry goes
        // into `dispatchedEvals` before the ticket is taken. The evaluation that this one replaces may then end at
        // once, and a request that waited for it finds this one (`awaitCurrentEval`).
        val done = CompletableFuture<Unit>()
        if (cacheDefinition) {
            dispatchedEvals.put(doc.uri, done)?.complete(Unit)
            // This evaluation, against the rebuilt universe, takes over the entry that a rebuild gave the document. A
            // further rebuild before the follow-up runs gives it another (`awaitFollowUpEvals`).
            followUpEvals.remove(doc.uri)
        }
        val ticket = caches.mintDispatchTicket(doc.uri)
        // A reevaluation runs at the version of the cached tree, whose version then does not show that it is stale.
        if (reevaluation && cacheDefinition) caches.supersedeForReevaluation(doc.uri)
        val prep = try {
            prepareXdlEval(doc)
        } catch (t: Throwable) {
            done.complete(Unit)
            throw t
        }
        val snapshot = doc
        val evaluate = Runnable {
            try {
                // When a newer dispatch has replaced this one, the task skips the evaluation, whose result
                // `commitEvalOutcome` would drop. Only the test of `commitEvalOutcome` keeps or drops a result. This
                // read of the ticket can race. It only saves work while the user types, since the evaluation of a
                // `.xdl` is not debounced.
                if (ticket.superseded) return@Runnable
                try {
                    val outcome = prep.evaluate(snapshot)
                    commitEvalOutcome(
                        snapshot.uri, ticket.gen, outcome, prep.universe, prep.home, snapshot.version,
                        nudgeInlays = reevaluation, cacheDefinition = cacheDefinition, onCached = { done.complete(Unit) },
                    )
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                } catch (e: RuntimeException) {
                    // A `RuntimeException` from `:xdl-eval` or `:xdl-data` is logged here, and does not reach the pool.
                    logger.warn("eval: unexpected failure evaluating ${snapshot.uri}: ${e.message}")
                }
            } finally {
                done.complete(Unit)
            }
        }
        try {
            evalExec.execute(evaluate)
        } catch (_: RejectedExecutionException) {
            // The pool shuts down at exit, while the writer may still run a follow-up queued earlier. Nothing is left
            // to evaluate for then.
            done.complete(Unit)
        }
        return done
    }

    /**
     * [dispatchXdlEval] for one of the configurations that a writer task dispatches in turn, or null when preparing it
     * fails. A failure of [prepareXdlEval], which composes the defaults of the user's text, is logged and not thrown,
     * so that the task still dispatches the others. Runs on the writer.
     */
    private fun dispatchEach(doc: Document, reevaluation: Boolean = false, cacheDefinition: Boolean = true): CompletableFuture<Unit>? =
        try {
            dispatchXdlEval(doc, reevaluation, cacheDefinition)
        } catch (e: RuntimeException) {
            logger.warn("eval: could not prepare ${doc.uri} for evaluation: ${e.message}")
            null
        }

    /**
     * The inputs of the evaluation of one document, read on the writer by [prepareXdlEval]. [evaluate] evaluates with
     * them, off the writer on the eval pool, or on the writer for a pull.
     */
    private inner class XdlEvalPrep(
        val home: SchemaContext,
        val universe: Universe,
        private val registryFailureCauses: List<RegistryFailureCause>,
        private val providerConditions: List<Diagnostic>,
        private val projectionDefaults: DefaultsEnvironment,
        private val projectionPresetResolver: PresetResolver,
        private val defaultsErrors: List<EvalError>,
        private val defaultsWarnings: List<RegistryWarning>,
        private val isSettingsHost: Boolean,
    ) {
        fun evaluate(doc: Document): XdlEvalOutcome {
            xdlEvalCounter.incrementAndGet()
            val outcome = computeXdlEval(
                doc, universe.registry, registryFailureCauses, projectionDefaults, defaultsErrors, defaultsWarnings,
                projectionPresetResolver, isSettingsHost,
            )
            return if (providerConditions.isEmpty()) outcome
            else outcome.copy(diagnostics = providerConditions + outcome.diagnostics)
        }

        /** The errors of the defaults composition that are located in the rules written in the document [uri]. */
        fun ownDefaultsErrors(uri: String): List<EvalError> = defaultsErrors.filter { it.documentName == uri }

        /** The W-class warnings of the defaults composition that are located in the document [uri]. */
        fun ownDefaultsWarnings(uri: String): List<RegistryWarning> = defaultsWarnings.filter { it.documentName == uri }

        /**
         * The evaluation of [file], a parsed text that is not the document's, with the inputs of [evaluate].
         * It is the evaluation that [computeXdlEval] runs, and [xdl.lsp.extension.PreparedConfig.evaluateText] gives it
         * to a server extension.
         */
        fun evaluateText(file: xdl.data.ast.ConfigFile, sourceMap: xdl.text.SourceMap): xdl.eval.EvaluationResult =
            Evaluator.evaluate(
                universe.registry, file, sourceMap, projectionDefaults,
                defaultsRuleResolver = DefaultsComposer.ruleResolver,
                presetResolver = projectionPresetResolver,
            )
    }

    /**
     * The inputs of the evaluation of [doc], read on the writer, since they read entries of the pool, which only the
     * writer mutates ([DocumentPool]). The home and its universe are read once, so that the cache pairs a tree with the
     * registry of its evaluation.
     */
    private fun prepareXdlEval(doc: Document): XdlEvalPrep {
        prepareHook?.invoke(doc)
        val home = contexts.home(doc.uri)
        val universe = home.universe

        // A registry error is named in the diagnostics of every configuration of the context, whatever schema it is
        // in. A read-only schema that a provider ingested shows no diagnostics by default, and the configuration is
        // then the only place that names the error. A writable schema shows its error, but every configuration of the
        // universe then reports unknown roots, and the note names their cause.
        val registryFailureCauses = universe.registryErrors.map { err ->
            val entry = documentPool.entry(err.documentName)
            val readOnly = entry?.readOnly == true
            val sourceMap = universe.registrySourceMaps[err.documentName]
            val range = sourceMap?.let { Positions.rangeFor(err.loc, err.endLoc, it) }
            val message = if (readOnly) {
                "schema registry for '${home.displayName}' failed: ${err.message} (in read-only schema ${err.documentName})"
            } else {
                "schema registry for '${home.displayName}' failed: ${err.message} (in schema ${err.documentName})"
            }
            RegistryFailureCause(message, err.documentName, range, err.message)
        }
        // The conditions that the manifest reports for the context, such as staleness, missing members or a broken
        // build, show in every build script (`*.gradle.xdl`) of the context. A user who edits a settings file served by
        // a last-good universe sees them there, and not only in a log.
        val providerConditions = if (isConfigScript(doc.uri)) {
            (home.manifest?.diagnostics ?: emptyList()).map { message ->
                Diagnostic(
                    topOfFile(),
                    message,
                    org.eclipse.lsp4j.DiagnosticSeverity.Warning,
                    SOURCE_XDL_CONTEXT,
                )
            }
        } else {
            emptyList()
        }
        // Only a context whose manifest declares a defaults host projects defaults, since a defaults block has no scope
        // without a host. A context with no host, the fallback or a universe with no `defaults` selector, projects
        // none, except to a plugin's descriptor (below). It still validates the block of each document separately.
        val projectionDefaults: DefaultsEnvironment
        // The preset resolver comes from the resolution of `projectionDefaults`, at the layer of this document
        // (`docs/specs/presets-spec.md` §6.3). The settings host takes the settings layer, and every other document
        // of a context with a host the project layer. The label names only the layer in which an invocation is written,
        // since the registry and the environment are already built. A context with no host gives `NoPresets`, except to
        // a plugin's descriptor, which takes the plugin layer.
        val projectionPresetResolver: PresetResolver
        val defaultsErrors: List<EvalError>
        // The warnings of the composition, such as a conflict at one specificity, are given whether or not a
        // configuration reaches the cell. `computeXdlEval` keeps the errors and warnings located in this document. A
        // host's warning then shows on the host, and the warning of a document's own block on that document.
        val defaultsWarnings: List<RegistryWarning>
        // Whether this document is the declared settings host. The host shows a warning of the context resolution
        // whose document, a plugin's descriptor, is not open in the workspace (`computeXdlEval`, `pluginsBlockRange`).
        // It is false in a context with no host, whose `declaredDefaultsHostUris` is empty.
        val isSettingsHost = isDeclaredDefaultsHost(doc.uri)
        if (home.declaredDefaultsHosts().isEmpty()) {
            // A plugin's descriptor, edited in its plugin-sources context, composes with the descriptors of the
            // plugins it declares (`docs/specs/presets-spec.md` §15.1), and not with `ownDefaults`. Its references
            // to the presets of those plugins then validate, complete and navigate as the codegen validates them.
            val authoring = if (isPluginSourceDescriptor(doc.uri, home)) pluginAuthoringResolutionFor(doc, home, universe) else null
            if (authoring != null) {
                projectionDefaults = authoring.resolution.environment
                // A descriptor invokes its presets as its plugin, the contributor of the descriptor's own rules, whose
                // id is the file name of the descriptor (`ReactionBinding.pluginIdOfFileName`).
                val ownAuthor = Uris.normalizedPath(doc.uri)?.fileName?.toString()?.removeSuffix(".xdl")
                projectionPresetResolver = authoring.resolution.presetResolver(pluginLayer.label, ContributorId(ownAuthor ?: pluginLayer.label))
                defaultsErrors = authoring.resolution.environment.errors + authoring.visibilityErrors
                defaultsWarnings = authoring.resolution.environment.warnings
            } else {
                projectionDefaults = DefaultsEnvironment.EMPTY
                projectionPresetResolver = NoPresets
                val own = ownDefaults(doc, universe)
                defaultsErrors = own.errors
                defaultsWarnings = own.warnings
            }
        } else {
            // The resolution of the build's settings and plugin layers, folded again with this document's project layer
            // when it is a `build.gradle.xdl` host, as the build folds each project.
            val resolution = projectedResolutionFor(home, universe, doc)
            val ctx = resolution?.environment ?: DefaultsEnvironment.EMPTY
            projectionDefaults = ctx
            val invokingLayer = if (isSettingsHost) settingsLayer.label else projectLayer.label
            projectionPresetResolver = resolution?.presetResolver(invokingLayer) ?: NoPresets
            // `ctx` holds the errors and warnings of each declared host, by document name. A settings host or a project
            // host finds the diagnostics of its block there, and `ownDefaults` would report them twice. Another
            // document that can hold a block is not projected, and its block is validated separately.
            if (isSettingsHost || isProjectHost(doc.uri, home)) {
                defaultsErrors = ctx.errors
                defaultsWarnings = ctx.warnings
            } else {
                val own = ownDefaults(doc, universe)
                defaultsErrors = ctx.errors + own.errors
                defaultsWarnings = ctx.warnings + own.warnings
            }
        }
        // The class references of a plugin's descriptor are checked only from its parse, with no defaults, universe or
        // manifest. Their errors join the defaults errors, which are filtered by document downstream, and carry this
        // document's URI.
        val classRefErrors = (doc.xdlParse as? ParseResult.Valid)
            ?.takeIf { isPluginSourceDescriptor(doc.uri, home) }
            ?.let { PluginAuthoring.classRefProblems(doc.uri, it.file) }
            ?: emptyList()
        return XdlEvalPrep(
            home, universe, registryFailureCauses, providerConditions,
            projectionDefaults, projectionPresetResolver, defaultsErrors + classRefErrors, defaultsWarnings,
            isSettingsHost,
        )
    }
    // endregion

    // region Pull diagnostics
    /**
     * The diagnostics of [doc], a `.xdl` document, evaluated on the writer for a pull.
     *
     * When [ServerEnvironment.pullOwnsEvaluation] holds, as on the warm socket server, this is the document's only
     * evaluation, since [handleUpsert] dispatches none. It then commits the [CachedEval] that the later requests of the
     * connection read, such as hover, find-references and the exports. It takes its ticket before it evaluates, and
     * commits under the generation test of a dispatched evaluation. An evaluation dispatched meanwhile then does not
     * publish over the pull's newer tree. It publishes nothing, since the response of the pull holds the
     * diagnostics.
     *
     * Deliberate: otherwise, it commits nothing. The evaluation dispatched at an open or an edit owns the cache and the
     * publish, and a pull may come while the user edits. With a commit here, the cache would hold the tree of whichever
     * of the two ended last.
     */
    private fun evaluateForPull(doc: Document): List<Diagnostic> {
        val prep = prepareXdlEval(doc)
        if (!environment.pullOwnsEvaluation) return prep.evaluate(doc).diagnostics
        val ticket = caches.mintDispatchTicket(doc.uri)
        val outcome = prep.evaluate(doc)
        commitEvalOutcome(
            doc.uri, ticket.gen, outcome, prep.universe, prep.home, doc.version,
            nudgeInlays = false, cacheDefinition = true, publish = false,
        )
        return outcome.diagnostics
    }

    /**
     * The diagnostics of the open document [uri] for `textDocument/diagnostic`, computed on the writer by the wait of
     * the request ([onWriterAfterQueuedWork]), after every `didOpen` and `initialized` sent before it. Empty for an
     * unknown document, or one that is not evaluable. A `.xdl` document is evaluated again ([evaluateForPull]), and a
     * `.xdls` document gives its merged schema diagnostics ([mergedSchemaDiagnosticsFor]).
     *
     * Deliberate: it computes the diagnostics here, and does not read the pushed diagnostics or the cache, which a
     * client that pulls right after `didOpen` would race.
     *
     * It throws on a failure of the computation, such as a defect of `:xdl-eval` or `:xdl-data`, and does not return an
     * empty list. The response then fails, as with a stuck writer or a shutdown. A client that validates does not read
     * the failure as a clean document.
     */
    private fun computeDiagnosticReport(uri: String): List<Diagnostic> {
        val doc = documentStore.get(uri)
        return when {
            doc == null -> emptyList()
            !docClassOf(doc.uri).evaluable -> emptyList()
            isXdl(doc) -> evaluateForPull(doc)
            isXdls(doc) -> mergedSchemaDiagnosticsFor(uri)
            else -> emptyList()
        }
    }
    // endregion

    // region Evaluation and its commit
    /**
     * Caches the outcome of an evaluation of [uri], then publishes its diagnostics, when [gen] is still the current
     * generation of [uri] ([CoordinatorCaches.commitIfCurrent]). Two evaluations of one URI commit one after the other
     * under its commit lock, so that the client's diagnostics and the cached tree are of one generation. A commit for a
     * URI closed since writes and publishes nothing. [nudgeInlays] marks a reevaluation ([dispatchXdlEval]).
     *
     * [publish] is false only for the pull of the socket server ([evaluateForPull]), whose response holds the
     * diagnostics. [onCached] runs after the commit, the tree cached or the tree before marked no longer current or
     * dropped, and before the publish. A request that the publish causes has then stopped waiting for this evaluation
     * ([awaitCurrentEval]).
     */
    private fun commitEvalOutcome(
        uri: String,
        gen: Long,
        outcome: XdlEvalOutcome,
        universe: Universe,
        home: SchemaContext,
        version: Int,
        nudgeInlays: Boolean,
        cacheDefinition: Boolean,
        publish: Boolean = true,
        onCached: () -> Unit = {},
    ) {
        val ran = caches.commitIfCurrent(uri, gen) {
            // Deliberate: the cache is written before the publish, and not after. A client acts on a publish at once,
            // with requests such as code actions and inlay hints. They wait for this evaluation only until `onCached`
            // runs (`awaitCurrentEval`), and then read the cache. With the publish first, such a request could find no
            // tree or an older one, and code actions would return nothing. A request between the two statements reads
            // the new tree with its diagnostics (`CachedEval.diagnostics`), while the client shows the older ones.
            //
            // Both statements run under the commit lock of the URI. A close waits for the whole block, since
            // `removeEvalStateUnderLock` does not return, and the caller's `publisher.clear` does not run, before it
            // ends.
            //
            // With `cacheDefinition` false, as in the eager pass, no tree is kept for a file that the user has not
            // opened, which bounds the memory. Any entry is removed.
            if (!cacheDefinition) {
                caches.removeEval(uri)
            } else if (outcome.effectiveDefinition != null) {
                caches.storeEval(uri, CachedEval(outcome.effectiveDefinition, universe, home.id, outcome.diagnostics, version))
            } else if (outcome.parsedEmpty) {
                caches.removeEval(uri)
            } else {
                caches.supersedeEval(uri)
            }
            // With no tree, the two last arms keep or remove the cached entry by whether the state is transient or
            // stable.
            //
            // A transient state takes the last `else`. It is a parse failure while the user types, an unknown or
            // half-renamed head, or several top-level bodies. It is also the same text after a change of schema or
            // defaults under which it no longer evaluates. The cached tree, if any, stays, marked no longer current.
            // Edits and chips placed at its offsets skip it (`CachedEval.isCurrentAt`), and hover and goto still read
            // it. Its version does not mark it, since a reevaluation that the user did not cause runs at the version of
            // the tree.
            //
            // A stable state (`XdlEvalOutcome.parsedEmpty`) is a document that parses with no top-level body, such as
            // an emptied one or one with only comments. The entry is removed, as with `cacheDefinition` false, for the
            // reason that `CoordinatorCaches.effectiveCache` gives.
            onCached()
            if (publish) publisher.publish(uri, outcome.diagnostics)
        }
        // After a commit (`ran`), a reevaluation of a document that the user did not edit asks the client for its
        // inlay hints again. The client would not request them otherwise. The debouncer sends one refresh for a batch,
        // and none to a client that advertises no support for it (`inlayRefreshSupported`).
        if (ran && nudgeInlays && inlayHintClasses.isNotEmpty() && inlayRefreshSupported) inlayRefreshDebouncer.schedule()
        // A server extension can hold state built from the inputs of this evaluation: the universe, the
        // defaults and the presets that reach the document. A reevaluation (`nudgeInlays`) is of a text that
        // the client did not edit. Examples are an evaluation after a rebuild, after a move to another universe,
        // or after an edit of a defaults host or a plugin descriptor. The extensions are told of it after the
        // outcome is committed and the commit lock is released. They are told only of an open configuration's
        // reevaluation (`cacheDefinition`) that is published. A superseded commit (`ran` false) tells nothing. The
        // extensions are told of the evaluation that superseded it, unless that evaluation is of the client's own edit.
        if (ran && nudgeInlays && cacheDefinition && publish) extensions.reevaluated(uri)
    }

    /**
     * The outcome of one evaluation of a `.xdl` document: its diagnostics, and its effective tree when the text parses
     * and the evaluation builds one, partial or not. [parsedEmpty] marks a text that parses with no top-level body, the
     * only state with no tree that is stable (see [commitEvalOutcome]). Its default keeps the cached tree of a text
     * that does not parse.
     */
    private data class XdlEvalOutcome(
        val diagnostics: List<Diagnostic>,
        val effectiveDefinition: EffectiveDefinition?,
        val parsedEmpty: Boolean = false,
        /**
         * The evaluation, for a reader of its errors as `:xdl-eval` reports them, such as
         * [xdl.lsp.extension.PreparedConfig.evaluate]; null when the text does not parse.
         */
        val evaluation: xdl.eval.EvaluationResult? = null,
    )

    private fun computeXdlEval(
        doc: Document,
        registry: SchemaRegistry,
        registryFailureCauses: List<RegistryFailureCause>,
        projectionDefaults: DefaultsEnvironment,
        defaultsErrors: List<EvalError>,
        defaultsWarnings: List<RegistryWarning>,
        presetResolver: PresetResolver,
        isSettingsHost: Boolean,
    ): XdlEvalOutcome {
        return when (val parsed = doc.xdlParse) {
            is ParseResult.Valid -> {
                val result = Evaluator.evaluate(
                    registry, parsed.file, parsed.sourceMap, projectionDefaults,
                    defaultsRuleResolver = DefaultsComposer.ruleResolver,
                    presetResolver = presetResolver,
                )
                // The causes come first, as diagnostics of the whole file. The errors of the evaluation below are their
                // symptoms. The user cannot see a registry error in a read-only schema, and may not spot one among its
                // symptoms. The related information points at the error in its schema when its range is known.
                val end = Positions.toLspPosition(parsed.sourceMap.resolve(doc.text.length))
                val causes = registryFailureCauses.map { cause ->
                    Diagnostic(
                        Range(Position(0, 0), end), cause.message,
                        org.eclipse.lsp4j.DiagnosticSeverity.Error, SOURCE_XDL_CONTEXT,
                    ).apply {
                        val causeRange = cause.range ?: return@apply
                        relatedInformation = listOf(
                            DiagnosticRelatedInformation(Location(cause.documentName, causeRange), cause.label),
                        )
                    }
                }
                // One resolver serves the evaluation, since every diagnostic below can point at one document in
                // which defaults are written, usually a settings file. The resolver then reads and parses it once.
                val locations = LocationResolver()
                // The errors of a defaults block show on the document in which the entry is written. With a host, they
                // are the context's errors located in this document, and without one, those of this document's block.
                val defaultsDiags = defaultsErrors
                    .filter { it.documentName == doc.uri }
                    .map { Diagnostics.fromEvalError(it, parsed.sourceMap).withRelated(it.related, locations) }
                // The warnings of the composition located in this document, at the conflicting entry.
                val defaultsWarningDiags = defaultsWarnings
                    .filter { it.documentName == doc.uri }
                    .map { Diagnostics.fromRegistryWarning(it, parsed.sourceMap).withRelated(it.related, locations) }
                // The settings host shows each other warning of the context resolution at its `plugins` property
                // (`pluginsBlockRange`). Such a warning is located in a plugin's descriptor, a live `<plugin-id>.xdl`
                // or a scratch copy under `.gradle/xdl/lsp/`, which the consuming build does not open. Another
                // document, a project host included, shows none of them. The filter above and this one split
                // `defaultsWarnings` by `documentName == doc.uri`, so that no warning is published twice.
                val reanchoredWarningDiags = if (isSettingsHost) {
                    val foreign = defaultsWarnings.filter { it.documentName != doc.uri }
                    if (foreign.isEmpty()) {
                        emptyList()
                    } else {
                        val anchor = pluginsBlockRange(parsed.file, parsed.sourceMap)
                        foreign.map { w ->
                            Diagnostics.fromRegistryWarningAt(w, anchor, reanchoredMessage(w)).withRelated(w.related, locations)
                        }
                    }
                } else {
                    emptyList()
                }
                // The errors and warnings of the evaluation are this document's, and take no filter, unlike
                // `defaultsWarnings`, which come from the whole context.
                XdlEvalOutcome(
                    diagnostics = causes + defaultsDiags + defaultsWarningDiags + reanchoredWarningDiags +
                        result.errors.map { Diagnostics.fromEvalError(it, parsed.sourceMap).withRelated(it.related, locations) } +
                        result.warnings.map { Diagnostics.fromEvalWarning(it, parsed.sourceMap).withRelated(it.related, locations) },
                    effectiveDefinition = result.definition,
                    parsedEmpty = parsed.file.bodies.isEmpty(),
                    evaluation = result,
                )
            }
            is ParseResult.Invalid -> XdlEvalOutcome(
                parsed.errors.map { Diagnostics.fromParseError(it, parsed.sourceMap, Diagnostics.SOURCE_XDL_PARSE) },
                null,
            )
        }
    }

    /**
     * The range at which the settings host shows a warning of the context resolution located in another document
     * ([computeXdlEval]). It is the top-level `plugins` property, which brought the conflicting contributors of the
     * plugin layer into the build. A fix, such as the removal of a plugin, is made there. The property is found by name
     * in the first body, as [PluginAuthoring.declaredPluginIds] finds a descriptor's `plugins`, and not by its type.
     * Without a `plugins` property, the range is the first component of the head as written, and without a body, the
     * start of the file.
     */
    private fun pluginsBlockRange(file: xdl.data.ast.ConfigFile, sourceMap: xdl.text.SourceMap): Range {
        val body = file.bodies.firstOrNull() ?: return topOfFile()
        val pluginsProp = body.properties.firstOrNull { it.name.name == "plugins" }
        val (loc, endLoc) = if (pluginsProp != null) {
            pluginsProp.loc to pluginsProp.endLoc
        } else {
            val head = body.head.first()
            head.loc to head.endLoc
        }
        return Positions.rangeFor(loc, endLoc, sourceMap)
    }

    /**
     * The message of a warning that the settings host shows for another document ([computeXdlEval]): [warning]'s
     * message when it contains the origin, else the message after `[<origin>] `. The origin is the base name of
     * [RegistryWarning.documentName] without `.xdl`, which is the plugin id of a descriptor, live or a scratch copy
     * (see `PluginDefaultsScratch`). The test is by substring, since a message does not quote the id.
     *
     * A conflict between contributors names each by its plugin id (`DefaultsEngine`), and keeps its message. An
     * interposition warning (`docs/specs/presets-spec.md` §15.3) names the referenced preset and the document of the
     * interposing layer, and not the origin, and gets the prefix. So does a conflict between the rules of one plugin,
     * which `DefaultsEngine` labels by the keys of the rules. The test reads the text of the message, and not
     * [RegistryWarning.code].
     */
    private fun reanchoredMessage(warning: RegistryWarning): String {
        val origin = warning.documentName.substringAfterLast('/').substringAfterLast('\\').removeSuffix(".xdl")
        return if (origin.isBlank() || warning.message.contains(origin)) warning.message else "[$origin] ${warning.message}"
    }
    // endregion

    // region Document helpers
    /** The cached effective tree of [uri], or null when none is cached, none yet or none since it was dropped. */
    fun getEffectiveDefinition(uri: String): EffectiveDefinition? = caches.cachedEval(uri)?.definition

    private fun readFromDisk(uri: String): String? = Uris.toPath(uri)?.let { readFromDisk(it) }

    /** The text of the file at [path], or null when it cannot be read. */
    private fun readFromDisk(path: Path): String? = runCatching { Files.readString(path) }.getOrNull()

    /** The [Document], not stored, of [text], read from disk for [uri], a `.xdl` file that is not open. */
    private fun closedXdlDocument(uri: String, text: String) = Document(uri, "xdl", CLOSED_CONFIG_VERSION, text)

    private fun isXdl(doc: Document) =
        doc.languageId == "xdl" || doc.uri.endsWith(".xdl")

    private fun isXdls(doc: Document) =
        doc.languageId == "xdls" || doc.uri.endsWith(".xdls")

    private fun isConfigScript(uri: String) = uri.endsWith(FileSelector.ConfigScripts.SUFFIX)

    /**
     * The empty range at the start of a document. A lens at the top of the file ([topLens]) and a diagnostic of the
     * whole document are placed there, and [InlayHintCommands.GOTO] and a shown document open there.
     */
    private fun topOfFile(): Range = Range(Position(0, 0), Position(0, 0))
    // endregion

    companion object {
        private const val REBUILD_DEBOUNCE_MS = 100L
        internal const val CLOSED_SCHEMA_EVICTION_DELAY_MS = 30_000L
        private const val INLAY_REFRESH_DEBOUNCE_MS = 50L
        private const val SEMANTIC_TOKENS_REFRESH_DEBOUNCE_MS = 50L
        private const val QUEUED_WORK_TIMEOUT_MS = 30_000L
        private const val CURRENT_EVAL_TIMEOUT_MS = 2_000L
        private const val RENAME_CONFIRM_TIMEOUT_MS = 30_000L
        private const val SHUTDOWN_AWAIT_SECONDS = 2L
        private const val TREE_READER_THREADS = 4
        private const val TREE_READER_KEEP_ALIVE_SECONDS = 30L

        /**
         * Milliseconds on a monotonic clock, for the deadlines of the waits. A change of the system time moves no
         * deadline.
         */
        internal fun monotonicMillis(): Long = System.nanoTime() / 1_000_000

        /**
         * A pool for [evalPool] or [fanOutPool], with one worker per core and at least two. It runs its tasks in FIFO
         * order (`asyncMode`), since both pools run independent tasks submitted from outside, and no forked ones.
         */
        private fun newWorkStealingPool(): ForkJoinPool = ForkJoinPool(
            Runtime.getRuntime().availableProcessors().coerceAtLeast(2),
            ForkJoinPool.defaultForkJoinWorkerThreadFactory,
            null,
            true,
        )

        /**
         * The version of the [Document] of a closed configuration that the eager pass evaluates, which is not stored,
         * and of an effective view read from disk.
         */
        private const val CLOSED_CONFIG_VERSION = 0

        /** The source of the diagnostics of a context: its conditions and the causes of its registry errors. */
        const val SOURCE_XDL_CONTEXT = "xdl-context"

        const val REFRESH_SCHEMAS_COMMAND = "xdl.refreshSchemas"

        /** The label of the choice that binds no plugin, when [handleBindReaction] asks which plugin to bind. */
        private const val DONT_BIND = "Don't bind"

        /** The label of the choice of [confirmPartialRename] that applies the rename. */
        const val RENAME_APPLY = "Apply"

        /** The label of the choice of [confirmPartialRename] that declines the rename. */
        const val RENAME_CANCEL = "Cancel"

        /** The number of skipped documents that [confirmPartialRename] names before the number of the others. */
        private const val RENAME_SKIPPED_NAMES_SHOWN = 5

        /**
         * The regex class of the characters an identifier of the configuration language holds
         * (`[a-zA-Z_][a-zA-Z0-9_-]*`).
         */
        private const val XDL_IDENTIFIER_CHAR = "[A-Za-z0-9_-]"

        /**
         * The head under which a plugin's wire-snapshot defaults are re-hosted: the qualified block name of the
         * bootstrap's `PluginDescriptor` (`docs/specs/root-block-names.md` §1.3). A root elsewhere in the universe with
         * the block name `plugin` then neither captures the defaults nor makes their head ambiguous (§1.2). A build
         * re-hosts them under the same head, which [ReactionBinding.QUALIFIED_PLUGIN_BLOCK_NAME] spells.
         */
        private const val PLUGIN_REHOST_HEAD = ReactionBinding.QUALIFIED_PLUGIN_BLOCK_NAME

        /**
         * The part of a URI that marks the directory of the derived members that the sync writes under
         * `<buildRoot>/.gradle/xdl/` (see `ManifestLayout.derivedDir`). [docClassOf] tests it first for a
         * [DocClass.DerivedDescriptor], as [ScratchArea.MARKER] marks the server's scratch tree.
         *
         * Deliberate: the test is of a substring, and not of the segments of a `Path`. Such a URI is
         * `file://<buildRoot>/.gradle/xdl/derived/<name>.xdl`, with forward slashes on every platform.
         */
        private const val DERIVED_MARKER = "/.gradle/xdl/derived/"
    }
}
