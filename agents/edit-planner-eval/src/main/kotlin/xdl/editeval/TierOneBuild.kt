package xdl.editeval

import xdl.data.ParseResult
import xdl.data.Parser
import xdl.data.ast.ConfigFile
import xdl.defaults.AuthorityOrder
import xdl.defaults.Contribution
import xdl.defaults.ContributorId
import xdl.defaults.DefaultsComposer
import xdl.defaults.DefaultsResolution
import xdl.defaults.LayerId
import xdl.defaults.Layers
import xdl.defaults.presetResolver
import xdl.editor.EditPlanner
import xdl.editor.EditorModelBuilder
import xdl.editor.EditorModelDump
import xdl.editor.model.EditOp
import xdl.editor.model.EditPlan
import xdl.editor.model.EditorModel
import xdl.eval.EffectiveDefinitionDumper
import xdl.eval.EvaluationResult
import xdl.eval.Evaluator
import xdl.eval.NamedSchema
import xdl.eval.RegistryBuildResult
import xdl.eval.SchemaRegistry
import xdl.lsp.ParsedSchema
import xdl.lsp.SchemaIndex
import xdl.text.SourceMap
import java.io.File

/** A build's files by path relative to its root, `/`-separated. */
class Workspace(val files: Map<String, String>) {

    /** This workspace with [overrides] written over it; a `null` text deletes the file. */
    fun with(overrides: Map<String, String?>): Workspace =
        Workspace((files + overrides.filterValues { it != null }.mapValues { it.value!! }) - overrides.filterValues { it == null }.keys)

    fun writeTo(dir: File) = files.forEach { (path, text) -> File(dir, path).apply { parentFile.mkdirs() }.writeText(text) }

    companion object {
        /**
         * The workspace of the `.xdl` and `.xdls` files under [dir]. It leaves out the directories of build outputs and
         * of tool state, which hold no source of the build.
         */
        fun load(dir: File): Workspace = Workspace(
            dir.walkTopDown()
                .onEnter { it == dir || it.name !in setOf("build", ".gradle", ".git", ".claude") }
                .filter { it.isFile && (it.name.endsWith(".xdl") || it.name.endsWith(".xdls")) }
                .associate { it.relativeTo(dir).invariantSeparatorsPath to it.readText() }
                .toSortedMap(),
        )
    }
}

/**
 * The tier-1 reading of a workspace as its Gradle build would read it, without Gradle
 * (`docs/specs/edit-planner-eval.md` §4): the registry, and the defaults and the presets that each document is
 * evaluated against.
 */
class TierOneBuild private constructor(
    val workspace: Workspace,
    val registry: SchemaRegistry?,
    val registryErrors: List<Located>,
    private val schemaMaps: Map<String, SourceMap>,
    val index: SchemaIndex,
) {
    /** A diagnostic with its document and range, for `validate`. */
    class Located(val path: String, val loc: Int, val endLoc: Int, val message: String, val code: String?, val warning: Boolean)

    /**
     * The diagnostics of one document and, when it evaluated, its dump: the evaluator's, then the model's after
     * [DUMP_SEPARATOR].
     */
    class Document(val errors: List<String>, val warnings: List<String>, val dump: String?)

    /** The diagnostics and dumps of each document, or only [registryErrors] when the registry does not build. */
    class Result(val registryErrors: List<String>, val documents: Map<String, Document>) {
        /** The registry errors, then the errors of each document, each prefixed with the path of its document. */
        val errors: List<String> get() = registryErrors + documents.flatMap { (path, d) -> d.errors.map { "$path: $it" } }
    }

    private val parsed = HashMap<String, ParseResult>()
    private fun parse(path: String): ParseResult = parsed.getOrPut(path) { Parser.parse(path, workspace.files.getValue(path)) }

    private val contributionCache = HashMap<String, List<Contribution>>()
    private fun contributions(path: String, layer: LayerId, contributor: String): List<Contribution> = contributionCache.getOrPut(path) {
        val p = parse(path) as? ParseResult.Valid ?: return@getOrPut emptyList()
        DefaultsComposer.contributionsFor(path, p.file, registry!!, layer, ContributorId(contributor))
    }

    val descriptors: List<String> get() = workspace.files.keys.filter(::isDescriptor).sorted()
    val projects: List<String> get() = projectFiles(workspace)

    /** Every document the build evaluates, descriptors first. */
    val documents: List<String> get() = descriptors + listOfNotNull(SETTINGS_FILE.takeIf { it in workspace.files }) + projects

    fun layerOf(path: String): LayerId = when {
        isDescriptor(path) -> PLUGIN
        path == SETTINGS_FILE -> SETTINGS
        else -> PROJECT
    }

    private fun contributorOf(path: String) = if (isDescriptor(path)) path.substringAfterLast('/').removeSuffix(".xdl") else path

    /** The contributions that [path] is evaluated over, besides its own rules. */
    private fun base(path: String): List<Contribution> {
        val plugin = descriptors.flatMap { contributions(it, PLUGIN, contributorOf(it)) }
        val settings = if (SETTINGS_FILE in workspace.files) contributions(SETTINGS_FILE, SETTINGS, "settings") else emptyList()
        return when (layerOf(path)) {
            PLUGIN -> emptyList()
            SETTINGS -> plugin
            else -> plugin + settings
        }
    }

    /** The defaults and presets [path] is evaluated against when its text is [file]. */
    fun resolution(path: String, file: ConfigFile): DefaultsResolution {
        val own = DefaultsComposer.contributionsFor(path, file, registry!!, layerOf(path), ContributorId(contributorOf(path)))
        return DefaultsComposer.resolve(base(path) + own, LADDER, AuthorityOrder.NONE, registry)
    }

    fun evaluate(path: String, file: ConfigFile, sourceMap: SourceMap): EvaluationResult =
        evaluate(path, file, sourceMap, resolution(path, file))

    private fun evaluate(path: String, file: ConfigFile, sourceMap: SourceMap, r: DefaultsResolution): EvaluationResult =
        Evaluator.evaluate(registry!!, file, sourceMap, r.environment, r.ruleResolver, r.presetResolver(layerOf(path).label))

    /** The editor model of [path] parsed as [p], from its evaluation [result] against [r]. */
    private fun buildModel(path: String, p: ParseResult.Valid, result: EvaluationResult, r: DefaultsResolution): EditorModel =
        EditorModelBuilder.build(
            registry!!, p.file, p.sourceMap, result, index,
            defaultsErrors = r.environment.errors.filter { it.documentName == path },
            presets = r.presets,
            defaultsWarnings = r.environment.warnings.filter { it.documentName == path },
        )

    /**
     * The editor model of [path] as it stands, or null when it does not parse or has no definition.
     *
     * TODO: Stop throwing when the registry does not build. Today it then throws a `NullPointerException` for a
     * document that parses. The `model` and `edit` of [Client] then end with exit code 1 and no reason, where [Client]
     * reports another failure with exit code 2 and its reason.
     */
    fun model(path: String): EditorModel? {
        val p = parse(path) as? ParseResult.Valid ?: return null
        val r = resolution(path, p.file)
        val result = evaluate(path, p.file, p.sourceMap, r)
        if (result.definition == null) return null
        return buildModel(path, p, result, r)
    }

    /** The plan of [op] on [path], which [EditPlanner] makes as `PlannerServerExtension` in `:xdl-lsp-planner` does. */
    fun plan(path: String, op: EditOp): EditPlan {
        val text = workspace.files.getValue(path)
        val p = parse(path) as? ParseResult.Valid ?: return EditPlan.Refused("the document has no definition to edit")
        val presets = resolution(path, p.file).presets
        return EditPlanner.plan(registry!!, text, op, { file, sourceMap -> evaluate(path, file, sourceMap) }, index, presets)
    }

    /** Every diagnostic of [path], as `validate` reports them. */
    fun diagnostics(path: String): List<Located> {
        if (path.endsWith(".xdls")) return registryErrors.filter { it.path == path }
        if (registry == null) return registryErrors
        return when (val p = parse(path)) {
            is ParseResult.Invalid -> p.errors.map { Located(path, it.loc, it.endLoc, it.message, null, false) }
            is ParseResult.Valid -> {
                val r = resolution(path, p.file)
                val result = evaluate(path, p.file, p.sourceMap, r)
                val errors = (result.errors.filter { it.documentName == path || it.documentName !in workspace.files } +
                    r.environment.errors.filter { it.documentName == path })
                    .distinctBy { Triple(it.loc, it.endLoc, it.message) }
                    .map { Located(path, it.loc, it.endLoc, it.message, it.code, false) }
                val warnings = result.warnings.map { Located(path, it.loc, it.endLoc, it.message, it.code, true) } +
                    r.environment.warnings.filter { it.documentName == path }.map { Located(path, it.loc, it.endLoc, it.message, it.code, true) }
                errors + warnings.distinctBy { Triple(it.loc, it.endLoc, it.message) }
            }
        }
    }

    fun sourceMap(path: String): SourceMap? = schemaMaps[path] ?: parse(path).sourceMap

    /** The diagnostics and the dump of [path], as the grader compares them. */
    fun document(path: String): Document {
        val p = parse(path)
        val map = p.sourceMap
        val diags = diagnostics(path)
        val errors = diags.filter { !it.warning }.map { "${at(map, it.loc)}: ${it.message}" }
        val warnings = diags.filter { it.warning }.map { "${at(map, it.loc)}: ${it.message}" }
        if (p !is ParseResult.Valid) return Document(errors, warnings, null)
        val r = resolution(path, p.file)
        val result = evaluate(path, p.file, p.sourceMap, r)
        // The model's dump has the state and the source of each node. It shows a list value of a union only by the
        // label of its branch, and the evaluator's dump has every value.
        val dump = result.definition?.let {
            EffectiveDefinitionDumper.dump(it) + "\n$DUMP_SEPARATOR\n" + EditorModelDump.render(buildModel(path, p, result, r))
        }
        return Document(errors, warnings, dump)
    }

    fun result(): Result =
        if (registry == null) Result(registryErrors.map { "${it.path}:${schemaMaps[it.path]?.let { m -> at(m, it.loc) } ?: "?"}: ${it.message}" }, emptyMap())
        else Result(emptyList(), documents.associateWith(::document))

    companion object {
        val PLUGIN = LayerId("plugin")
        val SETTINGS = LayerId("settings")
        val PROJECT = LayerId("project")
        private val LADDER = Layers.of(listOf(PLUGIN, SETTINGS, PROJECT))
        const val SETTINGS_FILE = "settings.gradle.xdl"

        /** The line of a [Document.dump] between the evaluator's dump and the model's. */
        const val DUMP_SEPARATOR = "---"

        /** The directory of a plugin build that holds its schemas and its plugin descriptors. */
        const val PLUGIN_SOURCES = "src/main/xdl"

        fun isDescriptor(path: String) = path.endsWith(".xdl") && path.contains("$PLUGIN_SOURCES/") && !path.endsWith(".gradle.xdl")

        /** The project build files: every `build.gradle.xdl` outside a plugin build. */
        fun projectFiles(ws: Workspace): List<String> {
            val pluginBuilds = ws.files.keys.filter(::isDescriptor).map { it.substringBefore("$PLUGIN_SOURCES/") }.toSet()
            return ws.files.keys.filter { path ->
                (path == "build.gradle.xdl" || path.endsWith("/build.gradle.xdl")) && pluginBuilds.none { it.isNotEmpty() && path.startsWith(it) }
            }.sorted()
        }

        fun of(ws: Workspace): TierOneBuild {
            val schemas = BootstrapSchemaCopy.all() + ws.files.filterKeys { it.endsWith(".xdls") }.map { (path, text) -> NamedSchema(path, text) }
            val schemaMaps = HashMap<String, SourceMap>()
            val parseErrors = ArrayList<Located>()
            val parsedSchemas = schemas.mapNotNull { s ->
                when (val p = xdl.schema.Parser.parse(s.documentName, s.source)) {
                    is xdl.schema.ParseResult.Valid -> ParsedSchema(s.documentName, p.file, p.sourceMap).also { schemaMaps[s.documentName] = p.sourceMap }
                    is xdl.schema.ParseResult.Invalid -> {
                        schemaMaps[s.documentName] = p.sourceMap
                        p.errors.forEach { parseErrors += Located(s.documentName, it.loc, it.endLoc, it.message, null, false) }
                        null
                    }
                }
            }
            val index = SchemaIndex.build(parsedSchemas)
            if (parseErrors.isNotEmpty()) return TierOneBuild(ws, null, parseErrors, schemaMaps, index)
            return when (val built = SchemaRegistry.build(schemas)) {
                is RegistryBuildResult.Built -> TierOneBuild(ws, built.registry, emptyList(), schemaMaps, index)
                is RegistryBuildResult.Errors -> TierOneBuild(
                    ws, null, built.errors.map { Located(it.documentName, it.loc, it.endLoc, it.message, it.code, false) }, schemaMaps, index,
                )
            }
        }

        fun evaluate(ws: Workspace): Result = of(ws).result()

        fun at(map: SourceMap, loc: Int): String = map.resolve(loc).let { "${it.line}:${it.column}" }
    }
}
