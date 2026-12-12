package xdl.lsp.manifest

// The keys of the format, in one object for each kind of JSON object of a universe document. Together the objects
// hold every key of the format, so that `UniverseFiles` and `MultiverseRead` spell each key the same way.

/** The keys of the top-level object of a universe document (`docs/specs/multiverse-manifest.md` §4.1). */
internal object UniverseKeys {
    const val FORMAT_VERSION = "formatVersion"
    const val KIND = "kind"
    const val BUILD = "build"
    const val PROJECT = "project"
    const val SELECTORS = "selectors"
    const val MEMBERS = "members"
    const val PLUGIN_DEFAULTS = "pluginDefaults"
}

/** The keys of a universe's `build` object (`docs/specs/multiverse-manifest.md` §4.1). */
internal object BuildKeys {
    const val PATH = "path"
    const val ROOT_DIR = "rootDir"
}

/** The keys of a selector object (`docs/specs/multiverse-manifest.md` §4.2). */
internal object SelectorKeys {
    const val KIND = "kind"
    const val ROOT = "root"
    const val GLOB = "glob"
    const val ROLE = "role"
    const val OWNING_BUILD_PATH = "owningBuildPath"
    const val OWNING_PROJECT_PATH = "owningProjectPath"
    const val LAYER = "layer"
    const val PATHS = "paths"
}

/**
 * The keys of a member object (`docs/specs/multiverse-manifest.md` §4.3). [BUILD_PATH] and [PROJECT_PATH] hold a
 * member's owning build and project, the fields a selector names [SelectorKeys.OWNING_BUILD_PATH] and
 * [SelectorKeys.OWNING_PROJECT_PATH].
 */
internal object MemberKeys {
    const val DOCUMENT_NAME = "documentName"
    const val PATH = "path"
    const val ROLE = "role"
    const val READ_ONLY = "readOnly"
    const val OWNER = "owner"
    const val BUILD_PATH = "buildPath"
    const val PROJECT_PATH = "projectPath"
    const val KIND = "kind"
    const val PLUGIN_ID = "pluginId"
}

/** The keys of a `pluginDefaults` entry (`docs/specs/multiverse-manifest.md` §4.4). */
internal object PluginDefaultKeys {
    const val PLUGIN_ID = "pluginId"
    const val DEFAULTS = "defaults"
    const val DEPENDS_ON = "dependsOn"
}
