package xdl.lsp

import org.eclipse.lsp4j.Diagnostic
import xdl.eval.EvalError
import xdl.eval.ParsedNamedSchema
import xdl.eval.RegistryBuildResult
import xdl.eval.RegistryWarning
import xdl.eval.ResolvedRefinement
import xdl.eval.ResolvedUnion
import xdl.eval.SchemaRegistry
import xdl.eval.XdlsDocResolver
import xdl.lsp.internal.Glob
import xdl.lsp.internal.Uris
import xdl.lsp.manifest.KIND_PLUGIN_SOURCES
import xdl.schema.ParseResult as SchemaParseResult
import xdl.text.SourceMap as SchemaSourceMap
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap

/**
 * The state built from the members of a schema context. It holds the registry, the declaration index of the server and
 * the type aliases of the catalog. It also holds the errors and warnings of the registry build and of the `///` doc
 * references. [SchemaContext.rebuild] replaces it as one value. A request reads one universe and takes the registry and
 * the index from it. It then never pairs the registry of one build with the index of another. In such a pair, a lookup
 * keyed by identity finds nothing, with no error.
 *
 * Deliberate: each part of a universe is computed when it is built, and not lazily. Request threads and the evaluation
 * pool share a universe, and its final fields publish its state to them with no lock.
 */
internal class Universe private constructor(
    val registry: SchemaRegistry,
    val index: SchemaIndex,
    val aliases: SchemaAliases,
    val registryErrors: List<EvalError>,
    val registryWarnings: List<RegistryWarning>,
    val registrySourceMaps: Map<String, SchemaSourceMap>,
    /**
     * The W-class warnings of the `///` doc references of the members (`docs/specs/xdls-doc-references.md` §3). As for
     * [registryWarnings], each is published on its document, a library schema included.
     */
    val docWarnings: List<RegistryWarning>,
) {
    companion object {
        val EMPTY: Universe = Universe(
            buildEmptyRegistry(), SchemaIndex.EMPTY, SchemaAliases.EMPTY,
            emptyList(), emptyList(), emptyMap(), emptyList(),
        )

        /**
         * The universe of the members whose current valid parses are [registryInputs], and whose last valid parses are
         * [indexInputs] ([DocumentPool.lastValidParsedFor]). A registry that fails to build is replaced by an empty
         * one, and its error is kept.
         */
        fun build(registryInputs: List<ParsedNamedSchema>, indexInputs: List<ParsedSchema>): Universe =
            when (val result = SchemaRegistry.buildFromParsed(registryInputs)) {
                is RegistryBuildResult.Built -> Universe(
                    registry = result.registry,
                    index = SchemaIndex.build(indexInputs),
                    aliases = SchemaAliases.of(result.registry),
                    registryErrors = emptyList(),
                    registryWarnings = result.registry.warnings(),
                    registrySourceMaps = result.registry.schemaSourceMaps(),
                    docWarnings = docWarningsOf(result.registry, registryInputs),
                )
                is RegistryBuildResult.Errors -> Universe(
                    registry = buildEmptyRegistry(),
                    index = SchemaIndex.build(indexInputs),
                    // The empty registry declares no alias.
                    aliases = SchemaAliases.EMPTY,
                    registryErrors = result.errors,
                    registryWarnings = emptyList(),
                    registrySourceMaps = result.schemaSourceMaps,
                    // Against the empty registry, every doc reference would be unresolved, a warning that explains
                    // nothing beside the error.
                    docWarnings = emptyList(),
                )
            }

        /**
         * The warnings of the doc references of [inputs], resolved once, when the universe is built ([Universe]). It
         * costs a scan of the doc comments of each document, shared by each context that the [UniverseCache] gives the
         * universe to.
         */
        private fun docWarningsOf(
            registry: SchemaRegistry,
            inputs: List<ParsedNamedSchema>,
        ): List<RegistryWarning> {
            val resolver = XdlsDocResolver(registry)
            return inputs.flatMap { resolver.warningsFor(it.documentName, it.file, it.sourceMap) }
        }

        private fun buildEmptyRegistry(): SchemaRegistry =
            (SchemaRegistry.build(emptyList()) as RegistryBuildResult.Built).registry
    }
}

/**
 * The type aliases of a [Universe], in the two kinds that the catalog has a section for ([xdl.lsp.json.CatalogJson]).
 * Each kind is sorted by the qname of the alias. The aliases are built with the universe ([Universe]). That costs a
 * filter and a sort of the registry's table of aliases, also for a universe whose catalog no request reads.
 *
 * A transparent alias, such as `type Small = Int`, is absent. It resolves to its type, which has no alias name, and the
 * catalog has no section for it.
 */
internal class SchemaAliases(
    val unions: List<ResolvedUnion>,
    val refinements: List<ResolvedRefinement>,
) {
    companion object {
        val EMPTY = SchemaAliases(emptyList(), emptyList())

        /**
         * The aliases that [registry] declares ([SchemaRegistry.typeAliases]), so that an alias that no property
         * references is in the catalog too. They are sorted, since the order of the table is the build's, and the
         * catalog is an export whose form is stable.
         */
        fun of(registry: SchemaRegistry): SchemaAliases {
            val declared = registry.typeAliases().values
            if (declared.isEmpty()) return EMPTY
            return SchemaAliases(
                unions = declared.filterIsInstance<ResolvedUnion>().sortedBy { it.aliasName.toString() },
                refinements = declared.filterIsInstance<ResolvedRefinement>().sortedBy { it.aliasName.toString() },
            )
        }
    }
}

/** The `(canonical URI, revision)` pairs of the members of a context, in member order, which key its [Universe]. */
internal typealias MemberFingerprint = List<Pair<String, Int>>

/**
 * The built [Universe]s by [MemberFingerprint], confined to the writer thread. Contexts with the same members at the
 * same revisions, as sibling builds with the same classpath have, share one universe. No build mutates a registry
 * after it returns, so the contexts read it with no lock. [retainOnly] drops the universes that no context references.
 * Without it, each edit of a schema that contexts share would leave an old universe behind. A universe of 100 schemas
 * holds about 0.5 MB (measurement not recorded).
 */
internal class UniverseCache {
    private val byFingerprint = HashMap<MemberFingerprint, Universe>()

    /**
     * The number of universes built, the misses of the cache. It is lower than the number of contexts when contexts
     * share a universe. It is written on the writer thread, and read when the server is idle.
     */
    var buildCount: Int = 0
        private set

    fun universeFor(fingerprint: MemberFingerprint, build: () -> Universe): Universe =
        byFingerprint.getOrPut(fingerprint) { buildCount++; build() }

    fun retainOnly(live: Set<MemberFingerprint>) {
        byFingerprint.keys.retainAll(live)
    }
}

/**
 * A schema context, a scope of routing with its [universe]. [ContextSet] gives its members ([memberUris]). They are the
 * members of its manifest and the schemas that its selectors claim. For the fallback context, they are the pool less
 * what the other contexts hold.
 */
internal class SchemaContext(
    val id: String,
    val displayName: String,
    val isFallback: Boolean,
    /**
     * A number that grows at each commit that replaces the manifest of [id]. An entry of a cache paired with an older
     * context then never compares as fresher.
     */
    val gen: Long,
    /** The manifest that declares the context, null only for the fallback context. */
    internal val manifest: ContextManifest?,
    private val pool: DocumentPool,
    private val cache: UniverseCache,
    private val memberUris: () -> List<String>,
) {
    /**
     * What [rebuild] produces, the universe with the fingerprint and the members it was built from. One volatile
     * reference publishes the three. A request thread that reads it once then gets the members that built the universe,
     * as a request reads the parts of one [Universe].
     */
    private class Rebuilt(
        val universe: Universe,
        val fingerprint: MemberFingerprint?,
        val members: List<String>,
    )

    @Volatile
    private var rebuilt: Rebuilt = Rebuilt(Universe.EMPTY, null, emptyList())

    val universe: Universe
        get() = rebuilt.universe

    /**
     * The canonical URIs of the members, read now from the pool, which only the writer thread reads. The members of the
     * manifest come first, in its order. The schemas that the selectors claim follow, in the order of the pool.
     */
    fun members(): List<String> = memberUris()

    /** The hosts of defaults rules that the manifest declares, none for the fallback context ([DefaultsHost]). */
    fun declaredDefaultsHosts(): List<DefaultsHost> = manifest?.defaultsHosts ?: emptyList()

    /** The scripts of the build at the sync, none for the fallback context ([ContextManifest.configScriptPaths]). */
    fun declaredConfigScriptPaths(): List<Path> = manifest?.configScriptPaths ?: emptyList()

    /** The defaults of the plugins that the build applies, none for the fallback context ([PluginDefault]). */
    fun declaredPluginDefaults(): List<PluginDefault> = manifest?.pluginDefaults ?: emptyList()

    /** The directories of generated copies that the manifest declares, none for the fallback ([GeneratedRoot]). */
    fun declaredGeneratedRoots(): List<GeneratedRoot> = manifest?.generatedRoots ?: emptyList()

    /** The descriptors that the context reaches outside its registry, none for the fallback ([DescriptorRef]). */
    fun declaredDescriptorMembers(): List<DescriptorRef> = manifest?.descriptorMembers ?: emptyList()

    /** The directories of the `source` selectors of the context, which hold the sources of its generated copies. */
    fun schemaSourceDirs(): List<Path> =
        manifest?.selectors?.filterIsInstance<FileSelector.SchemaSources>()?.map { it.dir } ?: emptyList()

    /**
     * The members from which the last [rebuild] built the universe. A request thread reads these, and not [members],
     * which reads the pool.
     */
    fun membersSnapshot(): List<String> = rebuilt.members

    internal fun currentFingerprint(): MemberFingerprint? = rebuilt.fingerprint

    /** Builds the universe of the current members, or takes it from the cache. Only the writer thread calls it. */
    fun rebuild() {
        val members = memberUris()
        // Deliberate: the fingerprint keeps the order of the members, and is not sorted. The order of the inputs of a
        // registry and an index settles some ties. The manifest lists the members of sibling contexts in one order,
        // so they still share a universe.
        val fp = members.map { it to pool.revisionOf(it) }
        val u = cache.universeFor(fp) {
            Universe.build(pool.currentValidNamedFor(members), pool.lastValidParsedFor(members))
        }
        rebuilt = Rebuilt(u, fp, members)
    }

    /**
     * The diagnostics of each member schema of the context, by its URI. They are its parse errors, and the errors and
     * warnings of the registry build and of its doc references. A schema with none maps to an empty list, so that a
     * publish clears its old diagnostics.
     *
     * [onlyCanonical] keeps one document, by its canonical URI. The members are canonical, and the document names of
     * the registry are spellings of clients. A request for one document, such as a pull of the diagnostics of a
     * `.xdls`, then builds no diagnostic of the other schemas. Each diagnostic comes from one document, so the result
     * is the full result, filtered.
     */
    fun schemaDiagnostics(onlyCanonical: String? = null): Map<String, List<Diagnostic>> {
        val u = universe
        val result = LinkedHashMap<String, MutableList<Diagnostic>>()

        // Adds the diagnostic of each of `items` under the name of its document, built with its source map.
        fun <T> fanOut(
            items: List<T>,
            documentName: (T) -> String,
            toDiagnostic: (T, SchemaSourceMap) -> Diagnostic,
        ) {
            for (item in items) {
                val name = documentName(item)
                if (onlyCanonical != null && Uris.canonicalUri(name) != onlyCanonical) continue
                val sm = u.registrySourceMaps[name] ?: continue
                result.getOrPut(name) { mutableListOf() } += toDiagnostic(item, sm)
            }
        }

        // 1. Parse errors, and an empty list for each member
        for (memberUri in memberUris()) {
            // The URIs of the members are canonical. `ContextSet` normalizes those of a manifest, and the others are
            // keys of the pool.
            if (onlyCanonical != null && memberUri != onlyCanonical) continue
            val entry = pool.entry(memberUri) ?: continue
            val list = result.getOrPut(entry.displayUri) { mutableListOf() }
            if (entry.parseResult is SchemaParseResult.Invalid) {
                for (err in entry.parseResult.errors) {
                    list += Diagnostics.fromParseError(err, entry.parseResult.sourceMap, Diagnostics.SOURCE_XDLS_PARSE)
                }
            }
        }

        // 2. Errors of the registry build
        fanOut(u.registryErrors, EvalError::documentName, Diagnostics::fromEvalError)

        // 3. Warnings of the registry build
        fanOut(u.registryWarnings, RegistryWarning::documentName, Diagnostics::fromRegistryWarning)

        // 4. Warnings of the doc references (`docs/specs/xdls-doc-references.md` §5), resolved with the universe
        fanOut(u.docWarnings, RegistryWarning::documentName, Diagnostics::fromRegistryWarning)

        return result
    }
}

/**
 * The schema contexts, and the routing of each document to its home context ([home]). The manifest of each workspace
 * folder is a partition of contexts, and a [commit] replaces one partition.
 *
 * Only the writer thread commits. Request threads route through volatile references to maps that no commit mutates.
 */
internal class ContextSet(private val pool: DocumentPool) {

    private val universeCache = UniverseCache()

    val fallback: SchemaContext = SchemaContext(
        id = FALLBACK_ID,
        displayName = "workspace",
        isFallback = true,
        gen = 0,
        manifest = null,
        pool = pool,
        cache = universeCache,
        memberUris = ::fallbackMembers,
    )

    /** The contexts of each partition, in the order of the first commits of the partitions. */
    @Volatile
    private var partitions: LinkedHashMap<String, List<SchemaContext>> = LinkedHashMap()

    private class MemberEntry(val context: SchemaContext, val priority: Int)

    /**
     * The contexts whose manifest has each canonical URI as a member, each with the priority of its partition. The
     * routing of a file that no selector claims reads it at each request. It also reads it for each URI of a batch of
     * diagnostics, so the priority is computed at the commit. A scan of the manifests at each comparison made a batch
     * of 60 contexts take seconds (measurement not recorded).
     */
    @Volatile
    private var memberIndex: Map<String, List<MemberEntry>> = emptyMap()

    /** The last generation of each context id ([SchemaContext.gen]), confined to the writer thread. */
    private val genByContextId = HashMap<String, Long>()

    /** Whether each directory holds a `settings.gradle*` file ([hasSettingsFile]), cleared at each commit. */
    private val settingsProbe = ConcurrentHashMap<Path, Boolean>()

    /**
     * Whether the contexts of [partitionId] changed. Replaces them with those of [manifests], unless the normalized
     * manifests equal those of the partition. Only the writer thread calls it.
     *
     * A commit that replaces a partition costs work. Each new [SchemaContext] starts from [Universe.EMPTY] and
     * rebuilds, each [SchemaContext.gen] grows, and the caller drops the caches paired with contexts
     * ([CoordinatorCaches.onManifestCommit]). The server started with `--socket` commits the same manifests at each
     * connection of a client, so a partition that does not change is kept.
     *
     * The commit clears [settingsProbe] in both cases, since a `settings.gradle*` file is a fact of the disk and not of
     * the manifest.
     */
    fun commit(partitionId: String, manifests: List<ContextManifest>): Boolean {
        val normalized = manifests.map(::normalizeManifest)
        settingsProbe.clear()
        val current = partitions[partitionId]
        // `ContextManifest` and what it holds are data classes, so the equality compares each field.
        if (current != null && current.map { it.manifest } == normalized) return false
        val contexts = normalized.map { manifest ->
            val gen = (genByContextId[manifest.id] ?: 0L) + 1
            genByContextId[manifest.id] = gen
            SchemaContext(
                id = manifest.id,
                displayName = manifest.displayName,
                isFallback = false,
                gen = gen,
                manifest = manifest,
                pool = pool,
                cache = universeCache,
                memberUris = { membersOf(manifest) },
            )
        }
        val next = LinkedHashMap(partitions)
        next[partitionId] = contexts
        partitions = next
        memberIndex = buildMemberIndex(next)
        return true
    }

    /**
     * The home context of [uri], whose universe serves each feature of a single document. Among the selectors that
     * claim the document ([claimStrength]), the selector with the longest path wins. A tie goes to the partition
     * committed first, then to the lower context id. A `ConfigScripts` selector does not claim a file in a nested
     * build ([crossesForeignSettingsBoundary]). A document that no selector claims routes to a context whose manifest
     * has it as a member, by the same order. Any other document routes to [fallback].
     */
    fun home(uri: String): SchemaContext {
        val path = Uris.normalizedPath(uri) ?: return fallback
        var best: SchemaContext? = null
        var bestStrength = -1
        var bestPriority = Int.MAX_VALUE
        forEachProviderContext { priority, context ->
            val strength = claimStrength(context, path) ?: return@forEachProviderContext
            val better = strength > bestStrength ||
                (strength == bestStrength && priority < bestPriority) ||
                (strength == bestStrength && priority == bestPriority && context.id < (best?.id ?: ""))
            if (better) {
                best = context
                bestStrength = strength
                bestPriority = priority
            }
        }
        best?.let { return it }

        // A member that no selector claims, such as a member outside the workspace, routes to a context that has it.
        // The universe of the fallback context does not hold it.
        val canonical = Uris.canonicalUri(uri)
        memberIndex[canonical]?.minWithOrNull(
            compareBy({ it.priority }, { it.context.id })
        )?.let { return it.context }

        return fallback
    }

    fun all(): List<SchemaContext> = buildList {
        add(fallback)
        partitions.values.forEach(::addAll)
    }

    /** Drops from the cache the universes that no context references. Only the writer thread calls it. */
    fun sweepUniverses() {
        universeCache.retainOnly(all().mapNotNullTo(HashSet()) { it.currentFingerprint() })
    }

    /** The number of universes built ([UniverseCache.buildCount]). */
    internal fun universeBuildCount(): Int = universeCache.buildCount

    /**
     * The configurations on disk whose home is [context], which find-references and rename read with the open ones. A
     * rename of only the open files would leave the closed ones out of step. They are the `*.gradle.xdl` files under
     * a `ConfigScripts` selector, at any depth, and the descriptors directly under a `SchemaSources` selector
     * ([claimsSourceConfig]). [home] routes each file, so a file of a nested build or of another context is left out.
     * A request thread may call it.
     */
    fun claimedConfigsOnDisk(context: SchemaContext): List<Path> {
        val manifest = context.manifest ?: return emptyList()
        val out = mutableListOf<Path>()
        for (selector in manifest.selectors) {
            when (selector) {
                is FileSelector.ConfigScripts -> {
                    val root = selector.rootDir
                    if (!Files.isDirectory(root)) continue
                    // A workspace in a directory named `build` keeps its scripts (`Glob.findFiles`). A symlinked
                    // script counts.
                    runCatching {
                        Glob.findFiles(root) { file, _ ->
                            file.fileName.toString().endsWith(FileSelector.ConfigScripts.SUFFIX) &&
                                Files.isRegularFile(file)
                        }.forEach { path -> if (home(Uris.toUri(path)).id == context.id) out.add(path) }
                    }
                }
                is FileSelector.SchemaSources -> {
                    val dir = selector.dir
                    if (!Files.isDirectory(dir)) continue
                    runCatching {
                        Files.list(dir).use { stream ->
                            stream
                                .filter { Files.isRegularFile(it) && claimsSourceConfig(selector, it) }
                                .forEach { path -> if (home(Uris.toUri(path)).id == context.id) out.add(path) }
                        }
                    }
                }
            }
        }
        return out
    }

    /** Whether the manifest of a context has [uri] as a member, as against a selector that claims it by its path. */
    fun declaresMember(uri: String): Boolean = memberIndex.containsKey(Uris.canonicalUri(uri))

    /** The contexts that have [uri] as a member, by their manifest or by the claim of a `SchemaSources` selector. */
    fun containing(uri: String): List<SchemaContext> {
        val canonical = Uris.canonicalUri(uri)
        val declared = memberIndex[canonical].orEmpty().map { it.context }
        val path = Uris.normalizedPath(canonical)
        val implied = if (path == null) emptyList() else buildList {
            forEachProviderContext { _, context ->
                if (context !in declared && impliedSchemaMember(context, path)) add(context)
            }
        }
        return declared + implied
    }

    /**
     * Whether a `SchemaSources` selector claims [uri], which makes it the source of its schema, and not a copy that a
     * manifest declares as a member. Workspace symbols keep the source of a declaration that both hold.
     */
    fun isSourceRole(uri: String): Boolean {
        val path = Uris.normalizedPath(Uris.canonicalUri(uri)) ?: return false
        var source = false
        forEachProviderContext { _, context -> if (!source && impliedSchemaMember(context, path)) source = true }
        return source
    }

    /**
     * The directory of the `SchemaSources` selector, such as `…/src/main/xdl`, that claims [uri] in its home
     * plugin-sources context, or null. The "Add Reaction" action is offered only for a schema in such a directory, and
     * writes beside it. The caller leaves out a generated copy (`Coordinator.isGeneratedCopy`).
     */
    fun sourceSchemaDir(uri: String): Path? {
        val manifest = home(uri).manifest ?: return null
        if (manifest.kind != KIND_PLUGIN_SOURCES) return null
        val path = Uris.normalizedPath(uri) ?: return null
        return manifest.selectors.filterIsInstance<FileSelector.SchemaSources>()
            .firstOrNull { claimsSchema(it, path) }?.dir
    }

    // region Member resolution
    private fun membersOf(manifest: ContextManifest): List<String> {
        val declared = manifest.members.map { Uris.canonicalUri(it.uri) }
        val seen = declared.toMutableSet()
        val implied = pool.knownCanonicalUris().filter { uri ->
            if (uri in seen) return@filter false
            val path = Uris.normalizedPath(uri) ?: return@filter false
            manifest.selectors.any { it is FileSelector.SchemaSources && claimsSchema(it, path) }
                .also { if (it) seen += uri }
        }
        return declared + implied
    }

    /**
     * The members of the fallback context, the pooled documents that no manifest has as a member and no selector
     * claims. Without the subtraction, the fallback context would hold the schemas of every build, fail on their
     * duplicate declarations, and join every fan-out.
     */
    private fun fallbackMembers(): List<String> =
        pool.knownCanonicalUris().filter { uri ->
            if (memberIndex.containsKey(uri)) return@filter false
            val path = Uris.normalizedPath(uri) ?: return@filter true
            var claimed = false
            forEachProviderContext { _, context ->
                if (!claimed && claimStrength(context, path) != null) claimed = true
            }
            !claimed
        }
    // endregion

    // region Routing internals
    private inline fun forEachProviderContext(action: (priority: Int, SchemaContext) -> Unit) {
        var priority = 0
        for (contexts in partitions.values) {
            for (context in contexts) action(priority, context)
            priority++
        }
    }

    /** The length, in segments, of the longest path of a selector of [context] that claims [path], or null. */
    private fun claimStrength(context: SchemaContext, path: Path): Int? {
        val manifest = context.manifest ?: return null
        val name = path.fileName?.toString() ?: return null
        var best: Int? = null
        for (selector in manifest.selectors) {
            val strength = when (selector) {
                is FileSelector.ConfigScripts ->
                    if (name.endsWith(FileSelector.ConfigScripts.SUFFIX) &&
                        path.startsWith(selector.rootDir) &&
                        !crossesForeignSettingsBoundary(selector.rootDir, path)
                    ) selector.rootDir.nameCount else null
                is FileSelector.SchemaSources ->
                    if (claimsSchema(selector, path) || claimsSourceConfig(selector, path))
                        selector.dir.nameCount else null
            }
            if (strength != null && strength > (best ?: -1)) best = strength
        }
        return best
    }

    private fun claimsSchema(selector: FileSelector.SchemaSources, path: Path): Boolean =
        path.fileName?.toString()?.endsWith(".xdls") == true &&
            selector.claims(".xdls") &&
            path.parent == selector.dir

    /**
     * Whether [selector] claims [path] as the descriptor of its plugin, such as `src/main/xdl/<plugin-id>.xdl`. The
     * descriptor then evaluates in the plugin-sources context. There, the bootstrap schema declares the `plugin` root,
     * and the plugin's schemas declare what its rules name. Neither resolves in the fallback context. A descriptor is
     * not a member of the context. A build script is left out, since a build-scripts context claims it.
     */
    private fun claimsSourceConfig(selector: FileSelector.SchemaSources, path: Path): Boolean {
        val name = path.fileName?.toString() ?: return false
        return ReactionBinding.isDescriptorName(name) &&
            // A selector whose globs claim only `.xdls` routes no descriptor.
            selector.claims(".xdl") &&
            path.parent == selector.dir
    }

    private fun impliedSchemaMember(context: SchemaContext, path: Path): Boolean {
        val manifest = context.manifest ?: return false
        return manifest.selectors.any { it is FileSelector.SchemaSources && claimsSchema(it, path) }
    }

    /**
     * Whether a directory between [root] and [file], below [root], holds a `settings.gradle*` file, which puts [file]
     * in a nested build. A `ConfigScripts` selector of [root] does not claim such a file, which the universe of the
     * enclosing build would evaluate wrongly. The file then routes as one that the selector does not claim, to another
     * context or to the fallback context. No diagnostic says that no universe serves its build.
     */
    private fun crossesForeignSettingsBoundary(root: Path, file: Path): Boolean {
        var dir = file.parent
        while (dir != null && dir != root && dir.startsWith(root)) {
            if (hasSettingsFile(dir)) return true
            dir = dir.parent
        }
        return false
    }

    private fun hasSettingsFile(dir: Path): Boolean = settingsProbe.computeIfAbsent(dir) { d ->
        runCatching {
            Files.list(d).use { entries ->
                entries.anyMatch { it.fileName.toString().startsWith("settings.gradle") }
            }
        }.getOrDefault(false)
    }

    private fun normalizeManifest(manifest: ContextManifest): ContextManifest = manifest.copy(
        selectors = manifest.selectors.map { selector ->
            when (selector) {
                is FileSelector.ConfigScripts -> FileSelector.ConfigScripts(Uris.normalize(selector.rootDir))
                is FileSelector.SchemaSources -> FileSelector.SchemaSources(Uris.normalize(selector.dir), selector.globs)
            }
        },
        members = manifest.members.map { it.copy(uri = Uris.canonicalUri(it.uri)) },
        configScriptPaths = manifest.configScriptPaths.map { Uris.normalize(it) },
        defaultsHosts = manifest.defaultsHosts.map { it.copy(root = Uris.normalize(it.root)) },
        generatedRoots = manifest.generatedRoots.map { it.copy(root = Uris.normalize(it.root)) },
        descriptorMembers = manifest.descriptorMembers.map { it.copy(uri = Uris.canonicalUri(it.uri)) },
    )

    private fun buildMemberIndex(
        partitions: Map<String, List<SchemaContext>>,
    ): Map<String, List<MemberEntry>> {
        val index = HashMap<String, MutableList<MemberEntry>>()
        var priority = 0
        for (contexts in partitions.values) {
            for (context in contexts) {
                for (member in context.manifest?.members.orEmpty()) {
                    index.getOrPut(member.uri) { mutableListOf() } += MemberEntry(context, priority)
                }
            }
            priority++
        }
        return index
    }
    // endregion

    companion object {
        const val FALLBACK_ID = "fallback"
    }
}
