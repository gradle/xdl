package xdl.lsp

import xdl.lsp.manifest.LAYER_SETTINGS
import java.nio.file.Path

/**
 * A rule by which a context claims files of a directory. It is the form in the server of a selector of the manifest
 * (`docs/specs/multiverse-manifest.md` §4.2), which [MultiverseLoader] maps. [ContextSet.home] routes a file to the
 * context of the longest claiming path, comparing normalized paths.
 */
internal sealed interface FileSelector {
    /**
     * Claims each `*.gradle.xdl` file under [rootDir], at any depth, unless a nested build holds it
     * ([ContextSet.home]). It has no glob, since the server routes a build script by [SUFFIX]. The glob of a `config`
     * selector states the rule for documentation only (`docs/specs/multiverse-manifest.md` §4.2). The scripts of the
     * build at the sync are [ContextManifest.configScriptPaths].
     */
    data class ConfigScripts(val rootDir: Path) : FileSelector {
        companion object {
            /** The suffix of the settings and build scripts a [ConfigScripts] selector claims. */
            const val SUFFIX = ".gradle.xdl"
        }
    }

    /**
     * Claims the files that [globs] match directly under [dir], a plugin's `src/main/xdl`. A `.xdls` schema is a
     * member of the context. A descriptor `<plugin-id>.xdl` is routed to the context, and is not a member. A glob
     * claims the extension it ends with ([claims]).
     */
    data class SchemaSources(val dir: Path, val globs: List<String>) : FileSelector {
        /** Whether a glob of the selector claims the extension [ext], such as `.xdls`. The glob `*` claims all. */
        fun claims(ext: String): Boolean = globs.any { it == "*" || it.endsWith(ext) }
    }
}

/** A schema member of a context. */
internal data class MemberRef(
    /** Canonical after [ContextSet.commit] normalizes the manifest. */
    val uri: String,
    /**
     * The flag of the manifest (`docs/specs/multiverse-manifest.md` §4.3), which rename and the suppression of
     * diagnostics read. Formatting and code actions do not read it, as the TODO at [DocClass.editable] says.
     */
    val readOnly: Boolean,
)

/**
 * A plugin descriptor that a context reaches outside its registry ([PluginAuthoring.SiblingDescriptor]). It is a live
 * `<plugin-id>.xdl` in the directory of a `library` selector, or the descriptor of a binary dependency. The manifest
 * gives the second as a `descriptor` member (`docs/specs/multiverse-manifest.md` §4.3). Its file is a read-only file
 * under `.gradle/xdl/derived/`, which goto and hover open. The name of that file is the mangled `documentName`, such as
 * `<jar>_META-INF_xdl_<pluginId>.xdl`, so [pluginId] is carried apart from [uri].
 *
 * Deliberate: it is not a [MemberRef]. A member is an input of the context's registry ([ContextSet]), where a
 * configuration document would fail the build of the registry.
 */
internal data class DescriptorRef(val pluginId: String, val uri: String)

/**
 * A file that can hold the defaults rules of a context at [layer], as a `defaults` selector of the manifest names it
 * (`docs/specs/multiverse-manifest.md` §4.2). It is the file [glob] under [root], such as a build's
 * `settings.gradle.xdl`, or a project's `build.gradle.xdl` at the `project` layer. The server reads the rules of a
 * context only from these files, and watches them. The selector names a file whether or not it exists or holds rules,
 * so a file or a rule added later is read. A context with no host diagnoses the rules of each document and projects
 * none, since a rule applies in the scope of its host.
 */
internal data class DefaultsHost(val root: Path, val glob: String, val layer: String = LAYER_SETTINGS)

/**
 * The defaults of a plugin that a build applies, as the manifest carries them for a build-scripts context
 * (`docs/specs/multiverse-manifest.md` §4.4). `Coordinator` composes them at the plugin layer, in the authority order
 * of their `dependsOn`. Where the plugin's own descriptor parses, the order of its live `plugins` list takes their
 * place.
 *
 * Deliberate: the server uses the type of the manifest, and not a type of its own as for a selector ([FileSelector]) or
 * a member ([MemberRef]). It takes a plugin default as it is, and a copy with the same fields would be a second place
 * to forget a field.
 */
internal typealias PluginDefault = xdl.lsp.manifest.PluginDefault

/**
 * A directory of the packed copies of a project's schemas and descriptors, under a `generated` selector of the manifest
 * (`docs/specs/multiverse-manifest.md` §4.2). A copy is not a member of the universe, which would then declare its
 * declarations twice. The scan of the fallback context leaves it out too. An opened copy is a [DocClass.GeneratedCopy].
 * The selector names the directory whether or not the build has run, so a copy is recognized as soon as it exists.
 */
internal data class GeneratedRoot(val root: Path)

/**
 * A context as a partition commits it ([ContextSet.commit]). It holds the selectors that route files to it, the schema
 * members of its universe, and what else the manifest declares for it.
 */
internal data class ContextManifest(
    val id: String,
    val displayName: String,
    val kind: String,
    val selectors: List<FileSelector> = emptyList(),
    val members: List<MemberRef> = emptyList(),
    /**
     * The scripts of the build at the sync, the `paths` of its `config` selector (`docs/specs/multiverse-manifest.md`
     * §4.2). The pass that publishes the diagnostics of the closed scripts reads them, with no walk of the tree. A
     * plugin-sources context and the fallback have none. A script created after the sync joins them at the next sync.
     */
    val configScriptPaths: List<Path> = emptyList(),
    val defaultsHosts: List<DefaultsHost> = emptyList(),
    val pluginDefaults: List<PluginDefault> = emptyList(),
    val generatedRoots: List<GeneratedRoot> = emptyList(),
    /** The descriptors that the context reaches outside its registry. */
    val descriptorMembers: List<DescriptorRef> = emptyList(),
    /**
     * The conditions of the context that the server reports, such as a member missing on disk, which `Coordinator`
     * adds when it reads the members. Each is a warning on each evaluated script of the context.
     */
    val diagnostics: List<String> = emptyList(),
)
