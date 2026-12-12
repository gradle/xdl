package xdl.lsp

import org.eclipse.lsp4j.Diagnostic
import xdl.defaults.AuthorityOrder
import xdl.defaults.Contribution
import xdl.defaults.DefaultsResolution
import xdl.defaults.PresetTable
import xdl.eval.DefaultsEnvironment
import xdl.eval.EffectiveDefinition
import xdl.eval.EvalError
import xdl.eval.SchemaRegistry
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * The tree of an evaluation of a configuration, with the [universe] it was evaluated against. In another registry, a
 * lookup keyed by identity, such as `extensionsFor`, finds none of the tree's resolved types. A reader of the tree then
 * reads [universe], and not the current one.
 *
 * `Coordinator.commitEvalOutcome` builds it inside the block that [CoordinatorCaches.commitIfCurrent] runs.
 */
internal class CachedEval(
    val definition: EffectiveDefinition,
    val universe: Universe,
    /**
     * The id of the context, by which a commit that removes the context drops the entry
     * ([CoordinatorCaches.onManifestCommit]).
     */
    val contextId: String,
    /**
     * The diagnostics published for the document. A quick fix at the cursor reads them for a diagnostic that the client
     * does not send with its request. An example is a diagnostic on the braces of `r {}` on one line.
     */
    val diagnostics: List<Diagnostic>,
    /** The version of the document whose text was evaluated. */
    val version: Int,
    /**
     * Whether the last evaluation committed for the document produced this tree. It is false also from the dispatch of
     * a reevaluation of the same text ([CoordinatorCaches.supersedeForReevaluation]). An evaluation that produces no
     * tree leaves this one as the last good tree, no longer current ([superseded]). A current tree and a last good tree
     * can have one [version]. A change of a schema or of defaults evaluates the same text again at that version.
     * [isCurrentAt] tests this flag and [version]. Which readers take only a current tree is
     * `docs/specs/language-server.md` §4.4.
     */
    val current: Boolean = true,
) {
    /** Whether this tree is [current] and of the text at [documentVersion]. */
    fun isCurrentAt(documentVersion: Int?): Boolean = current && version == documentVersion

    /** This tree, no longer current, for a later evaluation that produced none. */
    fun superseded(): CachedEval =
        if (!current) this else CachedEval(definition, universe, contextId, diagnostics, version, current = false)
}

/** The composed defaults of one context, which [CoordinatorCaches.defaults] holds. */
internal class CachedContextDefaults(
    /**
     * The environment, the resolver of the rules and the [PresetTable] of the context (`docs/specs/presets-spec.md`
     * §5), folded under one order of layers and authority. A [xdl.eval.PresetResolver] compares the layer of an
     * invocation with the layer of a cell's winner under that order (§6.3).
     */
    val resolution: DefaultsResolution,
    /** The contributions of the build, from its settings and its plugins, over which each project's defaults fold. */
    val buildContribs: List<Contribution>,
    val authority: AuthorityOrder,
) {
    val defaults: DefaultsEnvironment get() = resolution.environment
    val presets: PresetTable get() = resolution.presets
}

/** The composition of the authoring world of a plugin descriptor (`docs/specs/presets-spec.md` §15). */
internal class CachedPluginAuthoring(
    val resolution: DefaultsResolution,
    /**
     * The errors of reference visibility ([PluginAuthoring.checkPresetVisibility]), which are not among the errors of
     * the environment of [resolution], and which a caller adds. The function of `:xdl-defaults` that would add them,
     * `withExtraDiagnostics`, is internal to that module.
     */
    val visibilityErrors: List<EvalError>,
)

/**
 * The state that `Coordinator` derives and keeps. It holds the gate of the generations of evaluations and the cache of
 * the last good trees. It also holds the sessions of effective views, the memos and the bookkeeping. A call site reads
 * and fills them through the members of this class. Each drop of an entry is a method of this class. These are the
 * methods of the region "Invalidation", [removeEval] and [supersedeEval] in the gated commit, and
 * [supersedeForReevaluation]. No call site removes an entry itself.
 *
 * This class calls nothing of `Coordinator`. `Coordinator` passes the context ids and the URIs that an event names, and
 * clears diagnostics and dispatches evaluations itself.
 */
internal class CoordinatorCaches {

    // region Eval-generation gate
    // The gate by which an evaluation commits only when no later evaluation of its document was dispatched.

    /**
     * The clock of the generations of the evaluations of `.xdl` documents ([mintDispatchTicket]).
     *
     * Deliberate: one clock for the server, and not a counter for each URI. A close removes the state of its URI
     * ([onConfigClosed], [onConfigWithdrawn]). A counter of the state created at the next open would start below the
     * generations of the dispatches before the close. A late commit of such a dispatch could then pass the gate of
     * [commitIfCurrent], and publish over a newer evaluation. With one clock, a state created after an open gets only
     * generations minted after every dispatch before it.
     */
    private val genClock = AtomicLong(0)

    /**
     * The evaluation state of one URI: the last generation dispatched for it ([genClock]), and its commit lock. A
     * commit runs under the lock: the test of the gate, the store of the tree and the publish. The state is removed
     * under it too ([removeEvalStateUnderLock]). The two live from the first dispatch to the close. A commit after the
     * close finds no state, or a state that the map no longer holds ([commitIfCurrent]). It then publishes nothing, and
     * leaves no lock in the map.
     *
     * Deliberate: a state is created with the generation of the dispatch that creates it ([mintDispatchTicket]), and
     * not with 0. A commit of a dispatch before the close could otherwise read the new state while it holds 0. It would
     * pass the test of the generation, and commit under the lock of the next open.
     */
    private class PerUriEvalState(
        val gen: AtomicLong = AtomicLong(0),
        val commitLock: Any = Any(),
    )

    private val perUriEvalState = ConcurrentHashMap<String, PerUriEvalState>()

    /**
     * Called, when set, between the read of the state and the lock in [commitIfCurrent], so that a test can run a close
     * in that window. It is null outside tests.
     */
    @Volatile
    internal var commitFetchHook: (() -> Unit)? = null

    /**
     * Called, when set, between the creation of a state and the set of its generation in [mintDispatchTicket]. That is
     * the window of the race that [PerUriEvalState] describes, in which a test can run a commit. It is null outside
     * tests.
     */
    @Volatile
    internal var mintCreateHook: (() -> Unit)? = null

    /**
     * The generation [gen] of a dispatch, with the counter of its URI as the dispatch found it. [superseded] lets the
     * evaluation task stop early when a later dispatch has started. The ticket holds the `AtomicLong`, since
     * [PerUriEvalState] is private to this class.
     *
     * Deliberate: [superseded] is not the gate. It reads the counter of the state at the dispatch, which a close and an
     * open can replace. [commitIfCurrent] reads the state that the map holds at the commit. A race of [superseded] only
     * lets a stale task run longer before the gate refuses its commit.
     */
    internal class EvalTicket internal constructor(private val currentGen: AtomicLong, val gen: Long) {
        val superseded: Boolean get() = currentGen.get() > gen
    }

    /**
     * The ticket of a new dispatch of an evaluation of [uri]. Mints a generation, and sets it as the last one of [uri],
     * whose state it creates at the first dispatch.
     */
    fun mintDispatchTicket(uri: String): EvalTicket {
        // Minted before the state is created, which then holds it from the start (see `PerUriEvalState`).
        val gen = genClock.incrementAndGet()
        val state = perUriEvalState.computeIfAbsent(uri) { PerUriEvalState(AtomicLong(gen)) }
        mintCreateHook?.invoke()
        // Deliberate: a plain `set`, and not a compare-and-set. Only the writer thread dispatches, and the evaluation
        // task and the commit only read the generation. For a state just created, the `set` changes nothing.
        state.gen.set(gen)
        return EvalTicket(state.gen, gen)
    }

    /**
     * Whether [block] ran. Runs it under the lock of [uri] when no dispatch after the generation [gen] has started for
     * [uri]. The caller runs its follow-ups, such as the refresh of inlay hints, only when it did. Two evaluations of
     * one URI commit one at a time. The diagnostics of the client and the cached [CachedEval] then come from one
     * generation.
     *
     * The state is read before the lock, so that a closed URI locks nothing. Under the lock, the function reads the
     * state again. It runs [block] only when the map holds the same instance and the generation has not moved. A close
     * removes the state under the same lock ([removeEvalStateUnderLock]). A commit that read the state before a close
     * then runs [block] before the close returns, and so before the caller clears the diagnostics. A URI closed and
     * opened again between the read and the lock fails the test of identity. It fails it also when the generation of
     * the new state would pass. A commit after a close returns false, and publishes, stores and locks nothing.
     */
    fun commitIfCurrent(uri: String, gen: Long, block: () -> Unit): Boolean {
        val state = perUriEvalState[uri] ?: return false
        commitFetchHook?.invoke()
        synchronized(state.commitLock) {
            if (perUriEvalState[uri] !== state) return false
            if (state.gen.get() > gen) return false
            block()
        }
        return true
    }
    // endregion

    // region Last-good-tree eval cache
    /**
     * The last tree evaluated for each URI ([CachedEval]). [storeEval] fills it inside the gate of [commitIfCurrent],
     * as the diagnostics are published. These drop an entry:
     *
     * - a close or a withdrawal ([onConfigClosed], [onConfigWithdrawn]);
     * - the removal of its context, or a change of the home of its URI ([onManifestCommit]);
     * - an evaluation that keeps no tree, of a closed file, or of a text that parses with no top-level body
     *   ([removeEval]).
     *
     * An evaluation that fails on an open document keeps the last good tree, no longer current ([supersedeEval]).
     *
     * Deliberate: an evaluation of a text that parses with no top-level body drops the tree, and does not keep it as
     * the last good tree. Such a text is not a failure in the middle of an edit, and each later evaluation of it gives
     * no tree either.
     *
     * Which readers take the last good tree, and which only a current one ([CachedEval.isCurrentAt]), is
     * `docs/specs/language-server.md` §4.4.
     */
    private val effectiveCache = ConcurrentHashMap<String, CachedEval>()

    fun cachedEval(uri: String): CachedEval? = effectiveCache[uri]

    /** Stores [entry] for [uri]. `Coordinator` calls it inside the block of [commitIfCurrent]. */
    fun storeEval(uri: String, entry: CachedEval) {
        effectiveCache[uri] = entry
    }

    fun removeEval(uri: String) {
        effectiveCache.remove(uri)
    }

    /**
     * Marks the cached tree of [uri], if any, no longer current ([CachedEval.superseded]). `Coordinator` calls it
     * inside the block of [commitIfCurrent], for an evaluation that produced no tree.
     */
    fun supersedeEval(uri: String) {
        effectiveCache.computeIfPresent(uri) { _, entry -> entry.superseded() }
    }

    /**
     * [supersedeEval] for a new evaluation of the same text of [uri], against a rebuilt universe or composed defaults.
     * The tree is the last good one until that evaluation commits. A reader that stops waiting for it
     * ([CachedEval.isCurrentAt]) then does not take the tree of the old universe as current. `Coordinator` calls it
     * after it mints the ticket of the dispatch. It runs under the commit lock, so an evaluation dispatched before it,
     * which commits already, cannot store its tree as current after it.
     */
    fun supersedeForReevaluation(uri: String) {
        val state = perUriEvalState[uri] ?: return
        synchronized(state.commitLock) { supersedeEval(uri) }
    }

    /** The cached evaluations, in a list that no later change of the cache mutates. */
    fun evalEntries(): List<Pair<String, CachedEval>> = effectiveCache.map { it.key to it.value }
    // endregion

    // region Effective-view session cache

    /** The sessions of the effective views ([EffectiveViewCache]). */
    val effectiveViews = EffectiveViewCache()
    // endregion

    // region Fingerprint memos
    // The memos of values computed against a universe, most of them `FingerprintMemo`s.

    /**
     * The composed defaults of each context, by context id, with a fingerprint of the revisions of the context's hosts
     * ([DefaultsHost]). The rules of a host apply in the whole context. The composition is then computed once per
     * context, and kept until a host or the universe changes. The manifest names the hosts, so an edit of another
     * configuration leaves the fingerprint as it is. An evaluation reads the composition by one lookup, with no parse.
     * [onDefaultsHostTouched] drops the entry of one context. [onManifestCommit] drops every entry, since a commit can
     * change the hosts of a context, and a rule resolves its scope against the registry.
     */
    val defaults = FingerprintMemo<String, CachedContextDefaults>()

    /**
     * The defaults of each project build script, folded over those of its build (`Coordinator.projectedResolutionFor`).
     * The fingerprint is the build's entry of [defaults], by identity, so that a new composition of the build misses,
     * and the text of the script. [onConfigClosed] and [onManifestCommit] drop entries.
     */
    val projectDefaults = FingerprintMemo<String, DefaultsResolution>()

    /** The closed scripts of each context that find-references and rename evaluated ([fanOutEvaluationsFor]). */
    private val fanOutEvaluations = ConcurrentHashMap<String, FanOutEvaluations>()

    /**
     * The evaluations of the closed scripts of the context [contextId] against [registry] and [resolution].
     * `Coordinator.assembleFanOut` reuses them, so that a request evaluates again only a script whose text changed.
     * Another registry or resolution, by identity, starts a new set for the context, and only the last set is kept.
     * [onManifestCommit], which can move claims and roles, drops every set. The open or the close of a document drops
     * nothing, since the fan-out skips an open configuration before it reads the set.
     */
    fun fanOutEvaluationsFor(contextId: String, registry: SchemaRegistry, resolution: DefaultsResolution?): FanOutEvaluations =
        fanOutEvaluations.compute(contextId) { _, previous ->
            if (previous != null && previous.registry === registry && previous.resolution === resolution) {
                previous
            } else {
                FanOutEvaluations(registry, resolution)
            }
        }!!

    /**
     * The authoring world of each plugin descriptor, by the URI of the descriptor. Each descriptor is a world of its
     * own, also beside another descriptor of its context. The fingerprint holds the generation of the home context, the
     * revision of the descriptor, and those of the descriptors it reaches. With the generation in it,
     * [onManifestCommit] does not clear the memo (`Coordinator.pluginAuthoringResolutionFor` says why the generation is
     * there). [onConfigClosed] and [dropPluginAuthoring] drop entries.
     */
    val pluginAuthoring = FingerprintMemo<String, CachedPluginAuthoring>()

    /**
     * The parse of each sibling descriptor (`Coordinator.reachableSiblingDescriptors`), by canonical path. An edit of
     * one descriptor then does not parse again each sibling that it reaches. The fingerprint of an open buffer is
     * `uri to version`, and that of a file on disk the time of its last change. An open or a close of the sibling then
     * changes it. The universe is in the key, since the extraction of presets reads the types of properties from the
     * registry (`DefaultsComposer.extractPresets`). [onPluginDescriptorTouched] drops entries.
     */
    val siblingDescriptors = FingerprintMemo<String, PluginAuthoring.SiblingDescriptor>()

    /**
     * The `.xdl` files of each sibling directory, by canonical path. An edit of a descriptor changes no listing, so a
     * request does not list the directories again before `Coordinator.pluginAuthoringResolutionFor` tests its
     * fingerprint. [onPluginDescriptorTouched] drops the listing of the directory of a descriptor that changes.
     */
    private val siblingDirListingCache = ConcurrentHashMap<Path, List<Path>>()

    /** The listing of [dir], or the listing that [compute] gives, which it stores. */
    fun siblingListing(dir: Path, compute: (Path) -> List<Path>): List<Path> =
        siblingDirListingCache.getOrPut(dir) { compute(dir) }
    // endregion

    // region Plugin-scratch idempotence memos
    // The memos by which `Coordinator` skips a prune or a write of the scratch area that would change nothing. Request
    // threads use them too.

    /**
     * The live plugin ids of each scratch root at its last prune ([PluginDefaultsScratch.pruneStale]).
     * `Coordinator.pluginContributions` skips a prune for the same ids. It runs on each thread that calls
     * `Coordinator.contextResolutionFor`, request threads included. [onManifestCommit] clears the map on the writer
     * thread, so the map is concurrent. A write that a race loses only runs a prune again, with the same outcome.
     */
    val lastPrunedLiveIds = ConcurrentHashMap<Path, Set<String>>()

    /**
     * The last text and document name that `Coordinator.materializedDocNameFor` wrote for each scratch root and plugin
     * id. With it, the function skips the read and the compare of [PluginDefaultsScratch.materialize] for the same
     * text. It is used on the threads of [lastPrunedLiveIds], and is concurrent for the same reason. A write that a
     * race loses only writes the same name again. Its values are pairs, never null, as a `ConcurrentHashMap` requires.
     */
    val lastMaterializedBody = ConcurrentHashMap<Pair<Path, String>, Pair<String, String?>>()
    // endregion

    // region Eager-published-config bookkeeping
    // Where the diagnostics of closed configurations were published, so that a later event withdraws them. It is
    // confined to the writer thread, and is not a cache.

    /**
     * The spelling of the URI under which the pass over the closed configurations published the diagnostics of each, by
     * canonical URI. A file that the client never opened is never closed. A later deletion, or the loss of its claim,
     * withdraws its diagnostics under that spelling.
     */
    private val eagerConfigByCanonical = HashMap<String, String>()

    fun eagerPublished(canonical: String): String? = eagerConfigByCanonical[canonical]

    /**
     * The spelling that was recorded for [canonical], or null. Records [publishedUri] in its place.
     *
     * The map keeps one spelling for each URI. A caller can publish under a new spelling, such as the client's and then
     * that of `Uris.toUri`. It then withdraws the diagnostics of the spelling it gets back, so that the client has no
     * two copies of them.
     */
    fun recordEagerPublished(canonical: String, publishedUri: String): String? =
        eagerConfigByCanonical.put(canonical, publishedUri)

    fun removeEagerPublished(canonical: String): String? = eagerConfigByCanonical.remove(canonical)

    /** The recorded `(canonical, published)` pairs, in a list that no later record mutates. */
    fun eagerEntries(): List<Pair<String, String>> = eagerConfigByCanonical.map { it.key to it.value }
    // endregion

    // region Warn-once bookkeeping
    // The generations of contexts that showed a warning, which shows once. `Coordinator` shows the warnings.

    /**
     * The `(context id, generation)` pairs that showed the warning of `Coordinator.warnIfSyncMayBeStale`, confined to
     * the writer thread.
     */
    private val staleSyncWarned = HashSet<Pair<String, Long>>()

    /**
     * Whether the warning of [contextId] at [gen] is to be shown, which is true at the first call only. A commit that
     * changes a context gives it a new generation, so the warning shows again when the state it is about has changed. A
     * commit of the same manifest keeps the generation, and shows nothing. [clearWarnedGenerations] and
     * [retainWarnedGenerations] drop pairs.
     */
    fun shouldWarnStaleSync(contextId: String, gen: Long): Boolean = staleSyncWarned.add(contextId to gen)

    /**
     * The `(context id, generation)` pairs that showed the warning of `Coordinator.warnIfPluginAuthorityMayBeStale`.
     * Request threads add to it through `Coordinator.contextResolutionFor`, while the writer thread keeps only its live
     * pairs ([retainWarnedGenerations]), so the set is concurrent. Two threads that race for one pair add the same
     * fact.
     */
    private val staleAuthorityWarned = ConcurrentHashMap.newKeySet<Pair<String, Long>>()

    /** As [shouldWarnStaleSync], for the warning of [staleAuthorityWarned]. */
    fun shouldWarnStaleAuthority(contextId: String, gen: Long): Boolean = staleAuthorityWarned.add(contextId to gen)
    // endregion

    // region Invalidation
    // The events that drop entries of the caches.

    /**
     * Removes the state of [uri] under its commit lock. A commit that read the state before then runs its whole block,
     * the store and the publish, before this function returns. It runs it before the caller clears the diagnostics. The
     * order of the statements of the block changes only what a reader with no lock reads between them
     * (`Coordinator.commitEvalOutcome`).
     *
     * Deliberate: the state is read and then locked, and not removed by an atomic `computeIfPresent`. Only the writer
     * thread creates and removes states. No other thread then puts another state for [uri] in between, and the state
     * locked is the state that the map holds.
     */
    private fun removeEvalStateUnderLock(uri: String) {
        val state = perUriEvalState[uri] ?: return
        synchronized(state.commitLock) { perUriEvalState.remove(uri) }
    }

    /**
     * Drops what the caches hold for the `.xdl` document [uri] at its close (`Coordinator.onDidClose`). It can wait for
     * a commit of [uri] that has started, for at most one publish ([removeEvalStateUnderLock]). The caller clears the
     * diagnostics after it returns, so that no stale publish follows the clear.
     */
    fun onConfigClosed(uri: String) {
        removeEvalStateUnderLock(uri)
        effectiveCache.remove(uri)
        projectDefaults.remove(uri)
        pluginAuthoring.remove(uri)
        effectiveViews.evict(uri)
    }

    /**
     * Drops what the caches hold for the configuration [uri] when its diagnostics are withdrawn
     * (`Coordinator.withdrawPublished`). That is when no context claims it any longer, or when its file is deleted. It
     * waits, and the caller clears after it, as for [onConfigClosed].
     */
    fun onConfigWithdrawn(uri: String) {
        removeEvalStateUnderLock(uri)
        effectiveCache.remove(uri)
    }

    /**
     * Drops the composed defaults of the context [contextId] when one of its hosts changes. An open host can close, and
     * the text on disk takes its place. The file can change on disk. A plugin that the context applies can change.
     */
    fun onDefaultsHostTouched(contextId: String) {
        defaults.remove(contextId)
    }

    /**
     * Drops the parse of the descriptor [canonicalUri] when it changes, by an open, an edit or a close, or on disk
     * (`Coordinator.refreshPluginConsumers`). Drops the listing of its directory [dir] too, when it is known, since a
     * create or a delete changes the listing.
     *
     * Deliberate: the listing is dropped at each change of a descriptor, and not only at a create or a delete. A
     * listing in the cache is then one of a directory whose descriptors have not changed since.
     */
    fun onPluginDescriptorTouched(canonicalUri: String, dir: Path?) {
        siblingDescriptors.remove(canonicalUri)
        dir?.let { siblingDirListingCache.remove(it) }
    }

    /**
     * Drops the authoring world of the descriptor [uri], which reaches a descriptor that changed
     * (`Coordinator.refreshPluginConsumers`).
     */
    fun dropPluginAuthoring(uri: String) {
        pluginAuthoring.remove(uri)
    }

    /**
     * Drops what a commit of manifests makes stale (`Coordinator.applyManifestsOnWriter`). These are the trees of the
     * contexts [removedContextIds] that it removes, and of the URIs [homeChangedUris] whose home it changes. They are
     * also each entry of the other caches it clears. A commit can move claims, and change the hosts of a context that
     * it keeps, so no entry of [defaults] holds after it. The memos of the scratch area are keyed by root and plugin
     * id, and not by context. A change of routing then leaves their keys as they are. Before it calls this function,
     * `Coordinator` withdraws the diagnostics of the closed configurations that the commit no longer claims.
     */
    fun onManifestCommit(removedContextIds: Set<String>, homeChangedUris: Collection<String>) {
        if (removedContextIds.isNotEmpty()) {
            effectiveCache.entries.removeIf { it.value.contextId in removedContextIds }
        }
        homeChangedUris.forEach { effectiveCache.remove(it) }
        defaults.clear()
        projectDefaults.clear()
        fanOutEvaluations.clear()
        lastPrunedLiveIds.clear()
        lastMaterializedBody.clear()
    }

    /**
     * Clears both sets of shown warnings at each load of the manifests, whether or not it changes a context
     * (`Coordinator.applyManifestsOnWriter`). A warning shows once per sync, and a commit of the same manifest keeps
     * the generations of its contexts.
     *
     * Deliberate: it clears the pairs of every partition, and not only those of the partition loaded. A sync is an
     * event of the workspace, and keeping the pairs of the other partitions would change nothing that a user sees.
     */
    fun clearWarnedGenerations() {
        staleSyncWarned.clear()
        staleAuthorityWarned.clear()
    }

    /**
     * Keeps in both sets of shown warnings only the pairs [live], those of the current contexts
     * (`Coordinator.surfaceSwallowedRegistryFailures`). A dropped pair shows its warning again if it comes back.
     */
    fun retainWarnedGenerations(live: Set<Pair<String, Long>>) {
        staleSyncWarned.retainAll(live)
        staleAuthorityWarned.retainAll(live)
    }
    // endregion
}

/**
 * The closed scripts of one context that find-references and rename evaluated against [registry] and [resolution]
 * ([CoordinatorCaches.fanOutEvaluationsFor]). Each holds the text it was read with. A script whose text does not parse
 * is kept too, with no result.
 *
 * A later request reads a result, so within a set a result depends only on the text of its path. The set holds
 * [registry] and [resolution] by identity. An evaluation takes its environment and its preset resolver from
 * [resolution]. The only other input is the descriptor role that `Coordinator.diskConfigTask` stores on the
 * `ParsedXdl`. It comes from the kind of the context's manifest, which only a commit of manifests changes, and a commit
 * drops every set ([CoordinatorCaches.onManifestCommit]). An input of an evaluation that none of these holds joins the
 * key.
 *
 * Deliberate: [getOrCompute] reads and then stores, and is not atomic, as in [FingerprintMemo]. Two misses for one path
 * can both evaluate, and the later store wins. They can read different texts, after a save between their reads. Each
 * entry is a pair of a text and its result, stored by one `put` and read by its text. No reader then gets the result of
 * another text, and a race costs one more evaluation. This holds whether the fan-outs run one at a time on the thread
 * of the connection, as now, or at the same time. An evaluation inside `ConcurrentHashMap.compute` would hold a lock of
 * the map across a parse and an evaluation, and make unrelated paths wait.
 */
internal class FanOutEvaluations(val registry: SchemaRegistry, val resolution: DefaultsResolution?) {
    private class Evaluated(val text: String, val result: Coordinator.DiskConfigResult?)

    private val byPath = ConcurrentHashMap<Path, Evaluated>()

    fun getOrCompute(path: Path, text: String, evaluate: () -> Coordinator.DiskConfigResult?): Coordinator.DiskConfigResult? {
        byPath[path]?.let { if (it.text == text) return it.result }
        // Not atomic; see the class doc comment.
        return evaluate().also { byPath[path] = Evaluated(text, it) }
    }
}
