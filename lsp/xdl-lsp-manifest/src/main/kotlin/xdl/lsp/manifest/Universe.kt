package xdl.lsp.manifest

import xdl.annotations.StableContract
import java.io.File

/**
 * A universe: the schemas from which a consumer builds one schema registry, and the plugin descriptors beside them
 * (`docs/specs/multiverse-manifest.md` §4). The universe also holds the documents the consumer routes to that
 * registry. Its [selectors] give these files by directory, and its [members] one by one, each at a path on disk.
 * [UniverseFiles] writes it and [MultiverseRead] reads it. The reader confines every path of it but [buildRootDir] to
 * the build tree ([MultiverseRead.entriesFrom]). The producer of the format maps its Tooling API models to it, so that
 * the format holds no Tooling API type.
 */
@StableContract
data class Universe(
    /** [KIND_BUILD_SCRIPTS] or [KIND_PLUGIN_SOURCES] (`docs/specs/multiverse-manifest.md` §4.1). */
    val kind: String,
    /** The path of the build that owns the universe (`docs/specs/multiverse-manifest.md` §4.1). */
    val buildPath: String,
    val buildRootDir: File,
    /** For a [KIND_PLUGIN_SOURCES] universe, the path of its project (`docs/specs/multiverse-manifest.md` §4.1). */
    val projectPath: String?,
    val selectors: List<Selector>,
    val members: List<Member>,
    /**
     * On a [KIND_BUILD_SCRIPTS] universe, the defaults of the plugins the build applies
     * (`docs/specs/multiverse-manifest.md` §4.4).
     */
    val pluginDefaults: List<PluginDefault> = emptyList(),
)

/**
 * A live-directory rule of a universe: the files under [root] that match [glob], which a consumer reads as [role]
 * says (`docs/specs/multiverse-manifest.md` §4.2). An author who adds a schema or a descriptor under a selector, or
 * removes one, changes no universe file and no address. Only the documents the build resolves are [Member]s.
 */
@StableContract
data class Selector(
    /** [SELECTOR_CONFIG_SCRIPTS] or [SELECTOR_PLUGIN_SOURCES] (`docs/specs/multiverse-manifest.md` §4.2). */
    val kind: String,
    val root: File,
    /**
     * The patterns of the rule under [root] (`docs/specs/multiverse-manifest.md` §4.2). The producer writes one for a
     * `config` or a `defaults` selector.
     */
    val glob: List<String>,
    /**
     * [ROLE_CONFIG], [ROLE_SOURCE], [ROLE_LIBRARY], [ROLE_DEFAULTS] or [ROLE_GENERATED]
     * (`docs/specs/multiverse-manifest.md` §4.2).
     */
    val role: String,
    /**
     * For a `library` selector, the build that owns the schemas under [root]
     * (`docs/specs/multiverse-manifest.md` §4.2).
     */
    val owningBuildPath: String? = null,
    /**
     * For a `library` selector, the project, in the build [owningBuildPath], that owns the schemas under [root]
     * (`docs/specs/multiverse-manifest.md` §4.2).
     */
    val owningProjectPath: String? = null,
    /**
     * For a `defaults` selector, [LAYER_SETTINGS] or [LAYER_PROJECT] (`docs/specs/multiverse-manifest.md` §4.2). A
     * layer's name is the label of the layer of `GradleLayers` in `xdl-provider`, and its order is the order of
     * `GradleLayers.LADDER`. The plugin layer has no selector, since its defaults are [Universe.pluginDefaults].
     */
    val layer: String? = null,
    /**
     * For a `config` selector, the build scripts of the build at the sync (`docs/specs/multiverse-manifest.md` §4.2).
     */
    val paths: List<File> = emptyList(),
)

/**
 * A document the build resolved for a universe, at a path on disk (`docs/specs/multiverse-manifest.md` §4.3). A
 * text-carried member is one whose text the producer holds, and not a file. It is a bootstrap schema, or a schema or a
 * descriptor of a binary jar. The producer writes it into one of the [ManifestLayout.materializedDirs] before it builds
 * this model.
 *
 * @throws IllegalArgumentException when [kind] is [MEMBER_KIND_DESCRIPTOR] and [pluginId] is null.
 */
@StableContract
data class Member(
    /** The name of the document in diagnostics (`docs/specs/multiverse-manifest.md` §4.3). */
    val documentName: String,
    val path: File,
    /** [ROLE_SOURCE] or [ROLE_LIBRARY] (`docs/specs/multiverse-manifest.md` §4.3). */
    val role: String,
    /**
     * Whether the document is read-only in the consumer, independently of [role]
     * (`docs/specs/multiverse-manifest.md` §4.3).
     */
    val readOnly: Boolean,
    /**
     * The display name of the component that ships the document, or [BOOTSTRAP_OWNER] for a bootstrap schema
     * (`docs/specs/multiverse-manifest.md` §4.3).
     */
    val owner: String?,
    /** The build of the component that owns the document (`docs/specs/multiverse-manifest.md` §4.3). */
    val owningBuildPath: String?,
    /**
     * The project, in the build [owningBuildPath], of the component that owns the document
     * (`docs/specs/multiverse-manifest.md` §4.3).
     */
    val owningProjectPath: String?,
    /** [MEMBER_KIND_SCHEMA] or [MEMBER_KIND_DESCRIPTOR] (`docs/specs/multiverse-manifest.md` §4.3). */
    val kind: String = MEMBER_KIND_SCHEMA,
    /**
     * The plugin id of a [MEMBER_KIND_DESCRIPTOR] member (`docs/specs/multiverse-manifest.md` §4.3). Since it names no
     * file, [MultiverseRead] does not check its grammar, unlike that of [PluginDefault.pluginId].
     */
    val pluginId: String? = null,
) {
    init {
        // The reader drops a descriptor member with no plugin id. The model refuses one too, so that a producer
        // cannot build a member that no reader accepts.
        require(kind != MEMBER_KIND_DESCRIPTOR || pluginId != null) {
            "a '$MEMBER_KIND_DESCRIPTOR' member requires a pluginId (documentName '$documentName')"
        }
    }
}

/**
 * The defaults of one plugin the build applies (`docs/specs/multiverse-manifest.md` §4.4). A consumer composes them in
 * the plugin layer. A [KIND_BUILD_SCRIPTS] universe has one for each applied plugin whose carrier is annotated
 * `@PluginDefaults`.
 */
data class PluginDefault @StableContract constructor(
    /** The id of the plugin (`docs/specs/multiverse-manifest.md` §4.4). */
    val pluginId: String,
    /** The plugin's `defaults [ … ]` text (`docs/specs/multiverse-manifest.md` §4.4). */
    val defaults: String,
    /** The ids of the plugins this plugin depends on (`docs/specs/multiverse-manifest.md` §4.4). */
    val dependsOn: List<String>,
)
