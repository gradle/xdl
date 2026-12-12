package xdl.lsp.manifest

import xdl.annotations.StableContract
import xdl.json.Json
import java.io.File

/**
 * The number of hex digits of a universe's content address ([UniverseFiles]), the only length [MultiverseRead]
 * accepts.
 */
internal const val CONTENT_ADDRESS_LENGTH = 16

/**
 * The writer of a build's universe files: each universe as `<address>.json` under [ManifestLayout.universesDir],
 * where `<address>` is its content address (`docs/specs/multiverse-manifest.md` §3). A content address is the prefix
 * of [CONTENT_ADDRESS_LENGTH] lowercase hex digits of the SHA-256 of the file's bytes. This writer writes the files
 * apart from the manifest, so that it can run in the process that builds the universes. Only the addresses then leave
 * that process, and not the lists of the universes, which grow with the build. [ManifestWriter] lists the addresses
 * in a manifest.
 */
@StableContract
class UniverseFiles(buildDir: File) {
    private val universesDir = ManifestLayout.universesDir(buildDir)

    /**
     * The content addresses of [universes], in the order of `docs/specs/multiverse-manifest.md` §5. Writes the file of
     * each universe, also when it is already there. A file's bytes are the rendered JSON object of its universe and a
     * final newline (§3). The object has its fields in the order of §4, each conditional field only under its
     * condition. Sorts the lists of the object as §5 says.
     *
     * Deliberate: it writes a `File` as its `invariantSeparatorsPath`, and not as its `path`, whose separator is the
     * platform's. See §5.
     *
     * @throws java.io.IOException when it cannot write a file.
     */
    fun write(universes: List<Universe>): List<String> {
        universesDir.mkdirs()
        return universes
            .sortedWith(compareBy({ it.kind }, { it.buildPath }, { it.projectPath ?: "" }))
            .map { universe ->
                val json = universeJson(universe).render() + "\n"
                val address = sha256Hex(json.toByteArray(Charsets.UTF_8)).take(CONTENT_ADDRESS_LENGTH)
                ManifestLayout.universeFile(universesDir, address).writeText(json)
                address
            }
    }

    /** The JSON object of [u], in the form [write] states. */
    private fun universeJson(u: Universe): Json.Obj = Json.Obj(
        listOf(
            UniverseKeys.FORMAT_VERSION to Json.Num(FORMAT_VERSION.toLong()),
            UniverseKeys.KIND to Json.Str(u.kind),
            UniverseKeys.BUILD to Json.Obj(
                listOf(
                    BuildKeys.PATH to Json.Str(u.buildPath),
                    BuildKeys.ROOT_DIR to Json.Str(u.buildRootDir.invariantSeparatorsPath),
                ),
            ),
            UniverseKeys.PROJECT to (u.projectPath?.let(Json::Str) ?: Json.Null),
            UniverseKeys.SELECTORS to Json.Arr(
                u.selectors
                    .sortedWith(
                        compareBy(
                            { it.kind }, { it.root.invariantSeparatorsPath }, { it.glob.joinToString(",") }, { it.role },
                        ),
                    )
                    .map(::selectorJson),
            ),
            UniverseKeys.MEMBERS to Json.Arr(u.members.sortedBy { it.documentName }.map(::memberJson)),
        ) + pluginDefaultsField(u),
    )

    private fun selectorJson(s: Selector): Json.Obj {
        val fields = mutableListOf(
            SelectorKeys.KIND to Json.Str(s.kind),
            SelectorKeys.ROOT to Json.Str(s.root.invariantSeparatorsPath),
            // This function does not sort the glob, unlike every other list of the format
            // (`docs/specs/multiverse-manifest.md` §5).
            SelectorKeys.GLOB to Json.Arr(s.glob.map(Json::Str)),
            SelectorKeys.ROLE to Json.Str(s.role),
        )
        s.owningBuildPath?.let { fields += SelectorKeys.OWNING_BUILD_PATH to Json.Str(it) }
        s.owningProjectPath?.let { fields += SelectorKeys.OWNING_PROJECT_PATH to Json.Str(it) }
        s.layer?.let { fields += SelectorKeys.LAYER to Json.Str(it) }
        if (s.paths.isNotEmpty()) {
            fields += SelectorKeys.PATHS to Json.Arr(s.paths.map { it.invariantSeparatorsPath }.sorted().map(Json::Str))
        }
        return Json.Obj(fields)
    }

    private fun pluginDefaultsField(u: Universe): List<Pair<String, Json>> =
        if (u.pluginDefaults.isEmpty()) emptyList()
        else listOf(
            UniverseKeys.PLUGIN_DEFAULTS to Json.Arr(
                u.pluginDefaults.sortedBy { it.pluginId }.map { pd ->
                    Json.Obj(
                        listOf(
                            PluginDefaultKeys.PLUGIN_ID to Json.Str(pd.pluginId),
                            PluginDefaultKeys.DEFAULTS to Json.Str(pd.defaults),
                            PluginDefaultKeys.DEPENDS_ON to Json.Arr(pd.dependsOn.sorted().map(Json::Str)),
                        ),
                    )
                },
            ),
        )

    private fun memberJson(m: Member): Json.Obj {
        val fields = mutableListOf(
            MemberKeys.DOCUMENT_NAME to Json.Str(m.documentName),
            MemberKeys.PATH to Json.Str(m.path.invariantSeparatorsPath),
            MemberKeys.ROLE to Json.Str(m.role),
            MemberKeys.READ_ONLY to Json.Bool(m.readOnly),
            MemberKeys.OWNER to (m.owner?.let(Json::Str) ?: Json.Null),
        )
        m.owningBuildPath?.let { fields += MemberKeys.BUILD_PATH to Json.Str(it) }
        m.owningProjectPath?.let { fields += MemberKeys.PROJECT_PATH to Json.Str(it) }
        if (m.kind != MEMBER_KIND_SCHEMA) fields += MemberKeys.KIND to Json.Str(m.kind)
        m.pluginId?.let { fields += MemberKeys.PLUGIN_ID to Json.Str(it) }
        return Json.Obj(fields)
    }
}
