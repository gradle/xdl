package xdl.lsp

import xdl.lsp.internal.Uris
import xdl.lsp.manifest.KIND_BUILD_SCRIPTS
import xdl.lsp.manifest.KIND_PLUGIN_SOURCES
import xdl.lsp.manifest.MEMBER_KIND_DESCRIPTOR
import xdl.lsp.manifest.MultiverseRead
import xdl.lsp.manifest.PathContainment
import xdl.lsp.manifest.ROLE_DEFAULTS
import xdl.lsp.manifest.ROLE_GENERATED
import xdl.lsp.manifest.ROLE_LIBRARY
import xdl.lsp.manifest.SELECTOR_CONFIG_SCRIPTS
import xdl.lsp.manifest.SELECTOR_PLUGIN_SOURCES
import xdl.lsp.manifest.Universe
import java.nio.file.Files
import java.nio.file.Path

/**
 * The mapping of the universes of a manifest to the [ContextManifest]s that [ContextSet] routes against.
 * [MultiverseRead] of `:xdl-lsp-manifest` reads the files, with the layout, the version gate and the decode policy of
 * the format. This object only maps the [Universe]s it gives, so a test runs it on a tree of files.
 *
 * A selector maps by its kind and its role (`docs/specs/multiverse-manifest.md` §4.2):
 *
 * - `config` gives a [FileSelector.ConfigScripts], which routes the build scripts to the context;
 * - `source` gives a [FileSelector.SchemaSources], which routes and adds the `.xdls` files, so that a new schema joins
 *   the context with no sync;
 * - `library` gives a [MemberRef] for each `.xdls` file and a [DescriptorRef] for each `.xdl` file of the directory;
 * - `generated` gives a [GeneratedRoot];
 * - `defaults` gives a [DefaultsHost].
 */
internal object MultiverseLoader {

    /**
     * What a load found, the manifest of the generation it read and the universes it mapped. [manifest] is null when
     * there is no manifest, or one that the reader cannot open and reports in a warning. The caller then serves the
     * fallback context from its own scan. A caller names the generation from [manifest], since the reader lists the
     * manifest directory once.
     */
    data class Loaded(val manifest: Path?, val universes: List<ContextManifest>)

    /**
     * The universes of the latest manifest under [buildDir], mapped. The reader skips a universe that is missing,
     * malformed or of another version of the format, with a [warn], and keeps the others.
     */
    fun loadUniverses(buildDir: Path, warn: (String) -> Unit = {}): Loaded {
        // A reader of the format adds the prefix of its tool to each warning (`docs/specs/multiverse-manifest.md`
        // §7). Each warning of a load, of the reader or of the mapping, gets it here.
        val prefixed: (String) -> Unit = { warn("multiverse: $it") }
        val multiverse = MultiverseRead.load(buildDir.toFile(), prefixed) ?: return Loaded(null, emptyList())
        return Loaded(
            manifest = multiverse.manifest.toPath(),
            universes = multiverse.entries.map { toContextManifest(it.address, it.universe, prefixed) },
        )
    }

    /**
     * [universe] mapped to a [ContextManifest]. Its content address [address] is the id of the context, so a sync that
     * changes nothing in a universe keeps its context.
     */
    fun toContextManifest(address: String, universe: Universe, warn: (String) -> Unit = {}): ContextManifest {
        val selectors = mutableListOf<FileSelector>()
        val members = mutableListOf<MemberRef>()
        val configScriptPaths = mutableListOf<Path>()
        val defaultsHosts = mutableListOf<DefaultsHost>()
        val generatedRoots = mutableListOf<GeneratedRoot>()
        val descriptorMembers = mutableListOf<DescriptorRef>()

        for (selector in universe.selectors) {
            val root = selector.root.toPath()
            // A selector maps by its kind first, then by its role (`docs/specs/multiverse-manifest.md` §4.2).
            // The files of a `library` directory are inputs of this universe's registry. They are routed to the context
            // of the project that owns them, so they are members here and not a selector. A `defaults` selector routes
            // nothing, since the `config` selector routes its file.
            when (selector.kind) {
                SELECTOR_CONFIG_SCRIPTS ->
                    if (selector.role == ROLE_DEFAULTS) {
                        // The reader checks the shape of the format, and the mapping checks a field that only its
                        // role requires (`docs/specs/multiverse-manifest.md` §7). A `defaults` selector with no glob
                        // or no layer is dropped with a warning, and the rest of the universe is kept.
                        val glob = selector.glob.firstOrNull()
                        if (glob == null) {
                            warn("universe '$address' defaults selector at '$root' has no 'glob'; dropped")
                            continue
                        }
                        val layer = selector.layer
                        if (layer == null) {
                            warn("universe '$address' defaults selector at '$root' is missing 'layer'; dropped")
                            continue
                        }
                        // The host file is `root.resolve(glob)` (`Coordinator.declaredDefaultsHostUris`). The reader
                        // confines the root to the build tree. A glob with `..`, in a repository that is not trusted,
                        // could lead out of it, so the file is confined too.
                        if (PathContainment.resolveWithinBuild(root, root.resolve(glob)) == null) {
                            warn("universe '$address' defaults host glob '$glob' escapes the build tree; dropped")
                            continue
                        }
                        defaultsHosts += DefaultsHost(root, glob, layer)
                    } else {
                        // The glob of a `config` selector is not read; see `FileSelector.ConfigScripts`.
                        selectors += FileSelector.ConfigScripts(root)
                        // With no `paths`, the pass over the closed scripts walks the tree for them.
                        selector.paths.mapTo(configScriptPaths) { it.toPath() }
                    }
                SELECTOR_PLUGIN_SOURCES ->
                    when (selector.role) {
                        ROLE_LIBRARY -> {
                            members += librarySources(root)
                            descriptorMembers += libraryDescriptors(root)
                        }
                        // Matched before the `else` arm, which would claim the copies as sources.
                        ROLE_GENERATED -> generatedRoots += GeneratedRoot(root)
                        else -> selectors += FileSelector.SchemaSources(root, selector.glob)
                    }
                else -> {} // a kind that a newer writer adds, skipped
            }
        }

        for (member in universe.members) {
            val path = member.path.toPath()
            // A `descriptor` member is a `DescriptorRef`, and not a member (`docs/specs/multiverse-manifest.md`
            // §4.3). The reader drops a descriptor member with no plugin id, so the `continue` is not reached.
            if (member.kind == MEMBER_KIND_DESCRIPTOR) {
                descriptorMembers += DescriptorRef(pluginId = member.pluginId ?: continue, uri = Uris.toUri(path))
                continue
            }
            members += MemberRef(uri = Uris.toUri(path), readOnly = member.readOnly)
        }

        return ContextManifest(
            id = address,
            displayName = displayName(universe.kind, universe.buildPath, universe.projectPath),
            kind = universe.kind,
            selectors = selectors,
            members = members,
            configScriptPaths = configScriptPaths,
            defaultsHosts = defaultsHosts,
            generatedRoots = generatedRoots,
            pluginDefaults = universe.pluginDefaults,
            descriptorMembers = descriptorMembers,
        )
    }

    /** A writable member for each `.xdls` file directly under [dir]. */
    private fun librarySources(dir: Path): List<MemberRef> =
        filesDirectlyUnder(dir, ".xdls").map { MemberRef(uri = Uris.toUri(it), readOnly = false) }

    /**
     * A [DescriptorRef] for each `.xdl` file directly under the `library` directory [dir], a build script included. Its
     * plugin id is the stem of its file name.
     *
     * Deliberate: a descriptor is carried as a [DescriptorRef], and not found from the directories of the members. A
     * project dependency with a descriptor and no `.xdls` file has no member, and
     * `Coordinator.reachableSiblingDescriptors` would find no directory for its descriptor.
     */
    private fun libraryDescriptors(dir: Path): List<DescriptorRef> =
        filesDirectlyUnder(dir, ".xdl").map {
            DescriptorRef(pluginId = ReactionBinding.pluginIdOfFileName(it.fileName.toString()), uri = Uris.toUri(it))
        }

    /** The regular files directly under [dir] whose name ends with [suffix]; none when [dir] cannot be listed. */
    private fun filesDirectlyUnder(dir: Path, suffix: String): List<Path> {
        if (!Files.isDirectory(dir)) return emptyList()
        return runCatching {
            Files.list(dir).use { stream ->
                stream.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(suffix) }.toList()
            }
        }.getOrDefault(emptyList())
    }

    private fun displayName(kind: String, buildPath: String, projectPath: String?): String {
        val build = if (buildPath == ":") "root" else buildPath
        return when (kind) {
            KIND_BUILD_SCRIPTS -> "$build build scripts"
            KIND_PLUGIN_SOURCES -> {
                val where = if (projectPath == null || projectPath == ":") build else "$build$projectPath"
                "$where schemas"
            }
            else -> "$build $kind"
        }
    }
}
