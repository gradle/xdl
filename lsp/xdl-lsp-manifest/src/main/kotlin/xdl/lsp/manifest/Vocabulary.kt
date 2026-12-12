package xdl.lsp.manifest

// The vocabulary of the format (`docs/specs/multiverse-manifest.md` §4). The writers and the reader of this module
// share it with the other modules that write or read the format.

import xdl.annotations.StableContract

/**
 * The version of the shape of a universe document, which [UniverseFiles] writes as its first field
 * (`docs/specs/multiverse-manifest.md` §6). The gate a reader applies to it is [MultiverseRead]'s.
 */
@StableContract
const val FORMAT_VERSION = 9

/**
 * The [Member.owner] of a bootstrap schema (`docs/specs/multiverse-manifest.md` §4.3). The producer writes a member
 * with this owner into [ManifestLayout.bootstrapDir], and any other text-carried [Member] into
 * [ManifestLayout.derivedDir].
 */
@StableContract
const val BOOTSTRAP_OWNER = "gradle-bootstrap"

/** The kind of a universe that routes the build scripts of one build (`docs/specs/multiverse-manifest.md` §4). */
@StableContract
const val KIND_BUILD_SCRIPTS = "build-scripts"

/**
 * The kind of a universe that holds the schemas and descriptors of one project that applies `xdl-gradle-plugin`
 * (`docs/specs/multiverse-manifest.md` §4).
 */
@StableContract
const val KIND_PLUGIN_SOURCES = "plugin-sources"

/**
 * The role of a selector that routes build scripts to its universe and contributes no schema
 * (`docs/specs/multiverse-manifest.md` §4.2).
 */
@StableContract
const val ROLE_CONFIG = "config"

/**
 * The role of a selector over the live schema and descriptor directory of the universe's project
 * (`docs/specs/multiverse-manifest.md` §4.2). It is also a [Member.role].
 */
@StableContract
const val ROLE_SOURCE = "source"

/**
 * The role of a selector over the live source directory of a dependency (`docs/specs/multiverse-manifest.md` §4.2).
 * Its schemas are inputs of the universe's registry, and a consumer routes its files to the dependency's universe. It
 * is also a [Member.role].
 */
@StableContract
const val ROLE_LIBRARY = "library"

/**
 * The role of a selector that names the build scripts that can hold defaults rules, for one [Selector.layer]. Its glob
 * is the file name of those scripts. It adds no schema and routes nothing (`docs/specs/multiverse-manifest.md` §4.2).
 */
@StableContract
const val ROLE_DEFAULTS = "defaults"

/**
 * The role of a selector over the packed copies of a project's schemas and descriptors, which a consumer opens
 * read-only (`docs/specs/multiverse-manifest.md` §4.2). The producer writes a selector for each directory of copies.
 * The `xdlCodegen` task packs them into `<outputDir>/resources/META-INF/xdl`, and in a project with a `main` source
 * set, `processResources` copies them into `<resourcesDir>/META-INF/xdl`.
 */
@StableContract
const val ROLE_GENERATED = "generated"

/** The [Member.kind] of a `.xdls` schema, the default (`docs/specs/multiverse-manifest.md` §4.3). */
@StableContract
const val MEMBER_KIND_SCHEMA = "schema"

/**
 * The [Member.kind] of the `<plugin-id>.xdl` descriptor of a plugin in a binary jar, which the producer reads from the
 * jar (`docs/specs/multiverse-manifest.md` §4.3). A consumer must keep such a member out of the inputs of its schema
 * registry, and takes the plugin id from [Member.pluginId].
 */
@StableContract
const val MEMBER_KIND_DESCRIPTOR = "descriptor"

/** The kind of a selector over the build scripts of a build (`docs/specs/multiverse-manifest.md` §4.2). */
@StableContract
const val SELECTOR_CONFIG_SCRIPTS = "config-scripts"

/**
 * The kind of a selector over a directory of schemas and descriptors (`docs/specs/multiverse-manifest.md` §4.2).
 *
 * Deliberate: [KIND_PLUGIN_SOURCES] has the same value and is a separate concept, since a selector of this kind can
 * be in a [KIND_BUILD_SCRIPTS] universe.
 */
@StableContract
const val SELECTOR_PLUGIN_SOURCES = "plugin-sources"

/** The [Selector.layer] of a `defaults` selector over the settings script. */
@StableContract
const val LAYER_SETTINGS = "settings"

/** The [Selector.layer] of a `defaults` selector over the build scripts of the projects. */
@StableContract
const val LAYER_PROJECT = "project"

/** The file name of a project's build script: the glob of a [LAYER_PROJECT] `defaults` selector. */
@StableContract
const val BUILD_FILE = "build.gradle.xdl"

/** The file name of a build's settings script: the glob of a [LAYER_SETTINGS] `defaults` selector. */
@StableContract
const val SETTINGS_FILE = "settings.gradle.xdl"
