package xdl.lsp.manifest

import xdl.annotations.StableContract
import xdl.json.Json
import java.io.File

/**
 * The manifest of the highest version and the universes it lists, as [MultiverseRead.load] returns them. Each
 * universe comes with its content address, the identity a consumer keys it by
 * (`docs/specs/multiverse-manifest.md` §3).
 */
@StableContract
data class Multiverse(
    val manifest: File,
    /** The decoded universes, in the order of the manifest's lines. A universe that the reader skips has no entry. */
    val entries: List<Entry>,
) {
    val universes: List<Universe> = entries.map { it.universe }

    data class Entry(val address: String, @StableContract val universe: Universe)
}

/**
 * The reader of a build's [Multiverse]: the manifest of the highest version under `<buildDir>/.gradle/xdl/lsp/` and the
 * universe files it lists (`docs/specs/multiverse-manifest.md` §1 and §2). It is the only decoder of universe
 * documents.
 *
 * **Version gate**
 *
 * The reader skips a universe whose `formatVersion` is not [FORMAT_VERSION], with a warning
 * (`docs/specs/multiverse-manifest.md` §6). It cuts an integer outside `Int`'s range and inside `Long`'s to its low 32
 * bits before the comparison; see the TODO in [decodeAt]. The warning for an integer version says whether an older or a
 * newer `xdl-gradle-sync` wrote it. The warning for a version that is not an integer says neither.
 *
 * **Decode policy**
 *
 * A gap in the structure skips the universe, and a missing field drops one element (§7). The structure is a JSON
 * object with `kind`, `build.path` and `build.rootDir`, whose selectors are objects with `kind`, `root`, `role` and
 * an array `glob`. The reader drops a member without `documentName`, `path`, `role` or `readOnly`, a descriptor
 * member without `pluginId`, and a `pluginDefaults` entry without `pluginId`. It keeps their siblings. The reader
 * takes every other field as optional, and an absent one reads as null, as an empty list or as its default.
 *
 * The reader checks the shape and not the meaning. The consumer checks what a role requires, such as a `layer` on a
 * `defaults` selector (§7).
 *
 * The reader passes a warning for each skipped universe and each dropped element to `warn`, with no tool prefix,
 * since each consumer adds its prefix. It drops some values with no warning; see the TODOs in [decode],
 * [decodeSelector], [decodeMember] and [decodePluginDefault].
 */
@StableContract
object MultiverseRead {

    private val CONTENT_ADDRESS = Regex("[0-9a-f]{$CONTENT_ADDRESS_LENGTH}")

    /**
     * The grammar of a Gradle plugin id, which a `pluginDefaults` entry's id must match. A consumer may write a file
     * named `<pluginId>.xdl` in a separate directory. An id with a `/`, or a `\` on Windows, could name a file outside
     * that directory.
     */
    private val PLUGIN_ID = Regex("""[A-Za-z0-9_\-]+(\.[A-Za-z0-9_\-]+)*""")

    /**
     * The multiverse under [buildDir], or null when there is no manifest or it cannot read the manifest. Passes a read
     * failure to [warn].
     */
    fun load(buildDir: File, warn: (String) -> Unit): Multiverse? {
        val manifest = ManifestLayout.latest(ManifestLayout.lspDir(buildDir)) ?: return null
        val addresses = runCatching { manifest.readLines() }.getOrElse {
            warn("cannot read manifest ${manifest.path}: ${it.message}")
            return null
        }.map { it.trim() }.filter { it.isNotEmpty() }
        return Multiverse(manifest, entriesFrom(ManifestLayout.universesDir(buildDir), buildDir, addresses, warn))
    }

    /**
     * The universes of [addresses] as it decodes them from the files in [universesDir], each with its address. Skips
     * an address that is not a content address, or whose file is missing, malformed or of another version, with a
     * warning.
     * [buildDir] is the build whose `.gradle/xdl/` holds the files. Confines every path of a universe but
     * `build.rootDir` to it, and drops a selector, member or config path that escapes, with a warning
     * ([PathContainment]). [addresses] may come from several manifests.
     */
    fun entriesFrom(universesDir: File, buildDir: File, addresses: List<String>, warn: (String) -> Unit): List<Multiverse.Entry> =
        addresses.mapNotNull { address ->
            decodeAt(universesDir, buildDir, address, warn)?.let { Multiverse.Entry(address, it) }
        }

    /** The universe of [address] in [universesDir], or null after a warning when it cannot read or decode the file. */
    private fun decodeAt(universesDir: File, buildDir: File, address: String, warn: (String) -> Unit): Universe? {
        // An attacker can craft a manifest line. This function checks it before it names a file, since an address
        // with `..` would read a file outside the universes directory.
        if (!CONTENT_ADDRESS.matches(address)) {
            warn("manifest entry '$address' is not a $CONTENT_ADDRESS_LENGTH-character content address; skipped")
            return null
        }
        val file = ManifestLayout.universeFile(universesDir, address)
        val text = runCatching { file.readText() }.getOrElse {
            warn("universe '$address' referenced by the manifest is missing or unreadable")
            return null
        }
        val json = runCatching { Json.parse(text) }.getOrElse {
            warn("universe '$address' is malformed (${it.message})")
            return null
        }
        // A fractional version, or one outside `Long`'s range, is not a `Json.Num` and reads as null, like an
        // absent one.
        //
        // TODO: Stop cutting a version outside `Int`'s range. Today `intOrNull` cuts an integer outside `Int`'s range
        // to its low 32 bits. With a `FORMAT_VERSION` of 9, `4294967305` and `-4294967287` pass the gate, and the gate
        // reports `4294967306` as version 10.
        val version = json.objOrNull()?.get(UniverseKeys.FORMAT_VERSION)?.intOrNull()
        if (version != FORMAT_VERSION) {
            warn(versionSkew(address, version))
            return null
        }
        return runCatching { decode(address, buildDir, json, warn) }.getOrElse {
            warn("universe '$address' is malformed (${it.message})")
            null
        }
    }

    private fun versionSkew(address: String, version: Int?): String {
        if (version == null) {
            return "universe '$address' has no integer formatVersion (malformed or pre-versioning); " +
                "re-run `xdl-gradle-sync sync`"
        }
        val hint = if (version < FORMAT_VERSION) "an OLDER xdl-gradle-sync — re-run `xdl-gradle-sync sync`"
        else "a NEWER xdl-gradle-sync — upgrade this reader"
        return "universe '$address' is formatVersion $version but this reader reads $FORMAT_VERSION; " +
            "it was written by $hint. Skipped."
    }

    /**
     * The universe of [json]. It throws on a gap in the structure, and [decodeAt] skips the universe with a warning.
     * Passes a warning for each dropped selector, member or `pluginDefaults` entry to [warn].
     *
     * TODO: Warn for each value of the universe object that it drops with no warning
     * (`docs/specs/multiverse-manifest.md` §7). Today it drops these silently:
     *
     * - a `selectors`, `members` or `pluginDefaults` that is not an array, which reads as empty;
     * - a missing `selectors` or `members`, which reads as empty;
     * - a `project` of the wrong type, such as `"project": 5`, which reads as absent;
     * - every value of a repeated key but the first.
     */
    private fun decode(address: String, buildDir: File, json: Json, warn: (String) -> Unit): Universe {
        val obj = json.objOrNull() ?: error("expected a JSON object")
        val build = obj[UniverseKeys.BUILD]?.objOrNull() ?: error("missing 'build'")
        return Universe(
            kind = obj[UniverseKeys.KIND]?.stringOrNull() ?: error("missing 'kind'"),
            buildPath = build[BuildKeys.PATH]?.stringOrNull() ?: error("missing 'build.path'"),
            buildRootDir = File(build[BuildKeys.ROOT_DIR]?.stringOrNull() ?: error("missing 'build.rootDir'")),
            projectPath = obj[UniverseKeys.PROJECT]?.stringOrNull(),
            selectors = obj[UniverseKeys.SELECTORS]?.arrayItems().orEmpty()
                .mapNotNull { decodeSelector(address, buildDir, it, warn) },
            members = obj[UniverseKeys.MEMBERS]?.arrayItems().orEmpty()
                .mapIndexedNotNull { i, item -> decodeMember(address, buildDir, i, item, warn) },
            pluginDefaults = obj[UniverseKeys.PLUGIN_DEFAULTS]?.arrayItems().orEmpty()
                .mapIndexedNotNull { i, item -> decodePluginDefault(address, i, item, warn) },
        )
    }

    /**
     * The selector [json], or null after a warning when its root escapes the build tree ([PathContainment]). It throws
     * on a gap in its structure.
     *
     * TODO: Warn for each value of the selector that it drops with no warning (`docs/specs/multiverse-manifest.md`
     * §7). Today it drops a non-string item of `glob` or `paths` with no warning. It also drops a `paths` that is not
     * an array, which reads as empty. An optional field of the wrong type reads as absent, with no warning.
     */
    private fun decodeSelector(address: String, buildDir: File, json: Json, warn: (String) -> Unit): Selector? {
        val obj = json.objOrNull() ?: error("selector is not an object")
        val kind = obj[SelectorKeys.KIND]?.stringOrNull() ?: error("selector missing 'kind'")
        val rootStr = obj[SelectorKeys.ROOT]?.stringOrNull() ?: error("selector missing 'root'")
        // A `glob` that is not an array is a gap in the structure (`docs/specs/multiverse-manifest.md` §7).
        val glob = (obj[SelectorKeys.GLOB] as? Json.Arr)?.items?.mapNotNull { it.stringOrNull() }
            ?: error("selector 'glob' must be a JSON array")
        val role = obj[SelectorKeys.ROLE]?.stringOrNull() ?: error("selector missing 'role'")
        // A root must stay inside the build tree, since a consumer of the universe scans and reads the directory it
        // names.
        val root = confined(buildDir, rootStr, warn) {
            "universe '$address' selector root '$rootStr' escapes the build tree; dropped"
        } ?: return null
        return Selector(
            kind = kind,
            root = root,
            glob = glob,
            role = role,
            owningBuildPath = obj[SelectorKeys.OWNING_BUILD_PATH]?.stringOrNull(),
            owningProjectPath = obj[SelectorKeys.OWNING_PROJECT_PATH]?.stringOrNull(),
            layer = obj[SelectorKeys.LAYER]?.stringOrNull(),
            // A path must stay inside the build tree, since a consumer of the universe reads each config path from
            // disk.
            paths = obj[SelectorKeys.PATHS]?.arrayItems().orEmpty().mapNotNull { item ->
                val s = item.stringOrNull() ?: return@mapNotNull null
                confined(buildDir, s, warn) { "universe '$address' config path '$s' escapes the build tree; dropped" }
            },
        )
    }

    /**
     * The member [json] at [index], or null after a warning when it drops the member.
     *
     * TODO: Warn for an optional field of the wrong type, which reads as absent with no warning
     * (`docs/specs/multiverse-manifest.md` §7).
     */
    private fun decodeMember(address: String, buildDir: File, index: Int, json: Json, warn: (String) -> Unit): Member? {
        if (json !is Json.Obj) {
            warn("universe '$address' member #$index is not an object; dropped")
            return null
        }
        val label = json[MemberKeys.PATH]?.stringOrNull() ?: json[MemberKeys.DOCUMENT_NAME]?.stringOrNull()
            ?: "#$index"
        fun drop(field: String): Member? {
            warn("universe '$address' member '$label' is missing '$field'; dropped")
            return null
        }
        val kind = json[MemberKeys.KIND]?.stringOrNull() ?: MEMBER_KIND_SCHEMA
        val pluginId = json[MemberKeys.PLUGIN_ID]?.stringOrNull()
        // See `docs/specs/multiverse-manifest.md` §4.3.
        if (kind == MEMBER_KIND_DESCRIPTOR && pluginId == null) {
            warn("universe '$address' descriptor member '$label' is missing 'pluginId'; dropped")
            return null
        }
        val documentName = json[MemberKeys.DOCUMENT_NAME]?.stringOrNull() ?: return drop(MemberKeys.DOCUMENT_NAME)
        val pathStr = json[MemberKeys.PATH]?.stringOrNull() ?: return drop(MemberKeys.PATH)
        val role = json[MemberKeys.ROLE]?.stringOrNull() ?: return drop(MemberKeys.ROLE)
        val readOnly = json[MemberKeys.READ_ONLY]?.boolOrNull() ?: return drop(MemberKeys.READ_ONLY)
        // A consumer of the universe reads a member's file as a schema or a descriptor; see `PathContainment`.
        val path = confined(buildDir, pathStr, warn) {
            "universe '$address' member '$label' path '$pathStr' escapes the build tree; dropped"
        } ?: return null
        return Member(
            documentName = documentName,
            path = path,
            role = role,
            readOnly = readOnly,
            owner = json[MemberKeys.OWNER]?.stringOrNull(),
            owningBuildPath = json[MemberKeys.BUILD_PATH]?.stringOrNull(),
            owningProjectPath = json[MemberKeys.PROJECT_PATH]?.stringOrNull(),
            kind = kind,
            pluginId = pluginId,
        )
    }

    private inline fun confined(
        buildDir: File,
        untrusted: String,
        warn: (String) -> Unit,
        escaped: () -> String,
    ): File? {
        val path = PathContainment.resolveWithinBuild(buildDir.toPath(), untrusted)
        if (path == null) warn(escaped())
        return path?.toFile()
    }

    /**
     * The `pluginDefaults` entry [json] at [index], or null after a warning when it is not an object or has no valid
     * `pluginId` ([PLUGIN_ID]). A missing `defaults` reads as an empty text and a missing `dependsOn` as an empty list;
     * [UniverseFiles] writes both on every entry.
     *
     * TODO: Warn for each value of the entry that it drops with no warning (`docs/specs/multiverse-manifest.md` §7).
     * Today it drops a `dependsOn` that is not an array, which reads as empty, and a non-string item of it, with no
     * warning. It also drops a `defaults` of the wrong type, which reads as an empty text.
     */
    private fun decodePluginDefault(address: String, index: Int, json: Json, warn: (String) -> Unit): PluginDefault? {
        if (json !is Json.Obj) {
            warn("universe '$address' pluginDefaults entry #$index is not an object; dropped")
            return null
        }
        val pluginId = json[PluginDefaultKeys.PLUGIN_ID]?.stringOrNull()
        if (pluginId == null) {
            warn("universe '$address' pluginDefaults entry #$index is missing 'pluginId'; dropped")
            return null
        }
        if (!PLUGIN_ID.matches(pluginId)) {
            warn("universe '$address' pluginDefaults entry #$index has an illegal plugin id '$pluginId'; dropped")
            return null
        }
        return PluginDefault(
            pluginId = pluginId,
            defaults = json[PluginDefaultKeys.DEFAULTS]?.stringOrNull() ?: "",
            dependsOn = json[PluginDefaultKeys.DEPENDS_ON]?.arrayItems().orEmpty().mapNotNull { it.stringOrNull() },
        )
    }
}
