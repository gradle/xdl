package xdl.lsp.planner

import com.google.gson.Gson
import com.google.gson.JsonPrimitive
import xdl.annotations.StableContract
import xdl.data.ParseResult
import xdl.data.Parser
import xdl.editor.ClassRefSlots
import xdl.editor.EditBatch
import xdl.editor.EditPlanner
import xdl.editor.EditTarget
import xdl.editor.EditorModelBuilder
import xdl.editor.EditorModelDump
import xdl.editor.model.EditOp
import xdl.editor.model.EditOpJson
import xdl.editor.model.EditPlan
import xdl.editor.model.EditorFeatures
import xdl.editor.model.EditorModel
import xdl.editor.model.EditorModelJson
import xdl.eval.SchemaRegistry
import xdl.json.Json
import xdl.json.JsonParseException
import xdl.lsp.SchemaIndex
import xdl.lsp.Timing
import xdl.lsp.extension.ConfigDocument
import xdl.lsp.extension.ExtensionFailure
import xdl.lsp.extension.ExtensionPayloads
import xdl.lsp.extension.PreparedConfig
import xdl.lsp.extension.ServerExtension
import xdl.lsp.extension.WriterView
import java.security.MessageDigest
import java.util.ServiceLoader

/**
 * The server extension of the edit planner (`docs/specs/visual-editor-model.md` §2). It answers the model of a
 * document, as JSON ([PlannerCommands.EDITOR_MODEL]) or as text ([PlannerCommands.EDITOR_MODEL_DUMP]). It also
 * answers the plan of one op ([PlannerCommands.PLAN_EDIT]) or of a batch of ops ([PlannerCommands.PLAN_EDITS]). The
 * regular `xdl-lsp` package carries it (`docs/specs/edit-planner-for-agents.md` §4.2).
 *
 * The model has class fields only when [classRefs] is not null; see [ClassRefSlotsProvider].
 */
class PlannerServerExtension @StableContract constructor(
    private val classRefs: ClassRefSlotsProvider? = ServiceLoader.load(ClassRefSlotsProvider::class.java, PlannerServerExtension::class.java.classLoader).firstOrNull(),
) : ServerExtension {

    override val commands: List<String> = listOf(
        PlannerCommands.EDITOR_MODEL,
        PlannerCommands.EDITOR_MODEL_DUMP,
        PlannerCommands.PLAN_EDIT,
        PlannerCommands.PLAN_EDITS,
    )

    override val features: Map<String, Int> = mapOf(EditorFeatures.EDIT_PLANNER to EditorFeatures.EDIT_PLANNER_VERSION)

    override fun execute(command: String, arguments: List<Any?>, server: WriterView): Any? {
        val analysesBefore = EditPlanner.analysesRun
        return Timing.timed(command, "analyses" to LazyField { EditPlanner.analysesRun - analysesBefore }) {
            when (command) {
                PlannerCommands.EDITOR_MODEL -> editorModel(arguments, server)
                PlannerCommands.EDITOR_MODEL_DUMP -> editorModelDump(arguments, server)
                PlannerCommands.PLAN_EDIT -> planEdit(PlannerCommands.parsePlanEditArgs(arguments), server)
                PlannerCommands.PLAN_EDITS -> planEdits(PlannerCommands.parsePlanEditsArgs(arguments), server)
                else -> error("not a planner command: $command")
            }
        }
    }

    /** A field of the timing trace ([Timing]), whose value the trace reads when it writes the line of the command. */
    private class LazyField(private val read: () -> Any?) {
        override fun toString(): String = read().toString()
    }

    /** The answer to [PlannerCommands.EDITOR_MODEL]: [shownModel] as JSON, with the `textSha` of the document. */
    private fun editorModel(arguments: List<Any?>, server: WriterView): String {
        val (doc, model) = shownModel(arguments, server)
        return ExtensionPayloads.export(*EditorModelJson.encode(model.copy(textSha = doc.textSha)).entries.toTypedArray())
    }

    /** The answer to [PlannerCommands.EDITOR_MODEL_DUMP]: [shownModel] as text, with the `textSha` of the document. */
    private fun editorModelDump(arguments: List<Any?>, server: WriterView): String {
        val (doc, model) = shownModel(arguments, server)
        return ExtensionPayloads.export("textSha" to Json.Str(doc.textSha), "dump" to Json.Str(EditorModelDump.render(model)))
    }

    /**
     * The document that [arguments] names, and its model from its current text, or the subtree of the `node` argument
     * in that model. A document with no definition gets a `NO_DEFINITION` model. The command fails for a document that
     * does not parse, so that a client keeps showing its last model (`docs/specs/visual-editor-model.md` §3).
     */
    private fun shownModel(arguments: List<Any?>, server: WriterView): Pair<ConfigDocument, EditorModel> {
        val uri = PlannerCommands.parseUri(arguments) ?: ExtensionFailure.missingArgument("document uri")
        val node = PlannerCommands.parseNode(arguments)
        val doc = server.config(uri) ?: ExtensionFailure.noEffectiveDefinition()
        val parsed = doc.parse as? ParseResult.Valid ?: ExtensionFailure.noEffectiveDefinition()
        val prep = doc.prepare()
        val evaluation = prep.evaluate() ?: ExtensionFailure.noEffectiveDefinition()
        // The errors of the defaults composition on this document are the problems of the heads and the bodies of its
        // rules, which the evaluation does not report (`docs/specs/visual-editor-model.md` §8.5).
        val model = EditorModelBuilder.build(
            prep.registry, parsed.file, parsed.sourceMap, evaluation, prep.index,
            defaultsErrors = prep.defaultsErrors,
            presets = prep.presets,
            defaultsWarnings = prep.defaultsWarnings,
            classRefs = classRefSlots(prep),
            presetSources = prep.presetSources,
        )
        if (node == null) return doc to model
        val subtree = model.root?.let { EditBatch.find(it, node) } ?: ExtensionFailure.invalidArgument("no node '$node' in this document")
        return doc to model.copy(root = subtree)
    }

    /**
     * The answer to [PlannerCommands.PLAN_EDIT] (`docs/specs/visual-editor-edits.md` §1): the plan of the op against
     * the current text of the document. The command fails when the `textSha` argument is not the hash of that text.
     * The planner evaluates the result with the inputs that the document is evaluated with now.
     */
    private fun planEdit(args: PlannerCommands.PlanEditArgs?, server: WriterView): String {
        if (args == null) ExtensionFailure.missingArgument("uri, textSha or op")
        val op = try {
            EditOpJson.decode(Json.parse(args.op)).getOrElse { ExtensionFailure.invalidArgument(it.message ?: "invalid op") }
        } catch (e: JsonParseException) {
            ExtensionFailure.invalidArgument("the op is not JSON: ${e.message}")
        }
        val doc = server.config(args.uri) ?: ExtensionFailure.noEffectiveDefinition()
        if (doc.textSha != args.textSha) {
            ExtensionFailure.contentModified("the document changed since its editor model was built")
        }
        val prep = doc.prepare()
        return when (val plan = EditPlanner.plan(prep.registry, doc.text, op, prep::evaluateText, prep.index, prep.presets, prep.presetSources)) {
            is EditPlan.Refused -> ExtensionFailure.refused(plan.reason)
            is EditPlan.Planned ->
                ExtensionPayloads.export("textSha" to Json.Str(doc.textSha), *EditOpJson.encode(plan).entries.toTypedArray())
        }
    }

    /**
     * The answer to [PlannerCommands.PLAN_EDITS] (`docs/specs/edit-planner-for-agents.md` §4.3): the [EditBatch] of
     * the ops against the current text of the document. The command fails when the `textSha` argument is neither
     * empty nor the hash of that text. The answer has the `edits` also for a dry run ([EditBatch.encode]).
     */
    private fun planEdits(args: PlannerCommands.PlanEditsArgs?, server: WriterView): String {
        if (args == null) ExtensionFailure.missingArgument("uri, textSha, ops or dryRun")
        val ops = try {
            Json.parse(args.ops)
        } catch (e: JsonParseException) {
            ExtensionFailure.invalidArgument("the ops are not JSON: ${e.message}")
        }
        val doc = server.config(args.uri) ?: ExtensionFailure.noEffectiveDefinition()
        if (args.textSha.isNotEmpty() && doc.textSha != args.textSha) {
            ExtensionFailure.contentModified("the document changed since its editor model was built")
        }
        val prep = doc.prepare()
        return when (val result = EditBatch.run(ServerTarget(doc, prep, classRefSlots(prep)), doc.text, ops)) {
            is EditBatch.Result.Invalid -> ExtensionFailure.invalidArgument(result.reason)
            is EditBatch.Result.Refused -> ExtensionFailure.refused(result.reason)
            is EditBatch.Result.Planned -> ExtensionPayloads.export(
                *EditBatch.encode(result, doc.text, doc.textSha, sha256(result.result), write = !args.dryRun).toTypedArray(),
            )
        }
    }

    private fun classRefSlots(prep: PreparedConfig): ClassRefSlots = classRefs?.over(prep.registry, prep.index) ?: ClassRefSlots.NONE

    /**
     * The document [doc] as [EditBatch] reads it: any text of it, evaluated with the inputs of [prep]. The errors and
     * warnings of the defaults composition in [prep] are those of the current text of [doc].
     */
    private class ServerTarget(
        private val doc: ConfigDocument,
        private val prep: PreparedConfig,
        private val classRefs: ClassRefSlots,
    ) : EditTarget {
        private fun parse(text: String): ParseResult = Parser.parse(doc.uri, text)

        override fun model(text: String): EditorModel? {
            val parsed = parse(text) as? ParseResult.Valid ?: return null
            val own = text == doc.text
            return EditorModelBuilder.build(
                prep.registry, parsed.file, parsed.sourceMap, prep.evaluateText(parsed.file, parsed.sourceMap), prep.index,
                defaultsErrors = if (own) prep.defaultsErrors else emptyList(),
                presets = prep.presets,
                defaultsWarnings = if (own) prep.defaultsWarnings else emptyList(),
                classRefs = classRefs,
                presetSources = prep.presetSources,
            )
        }

        override fun plan(text: String, op: EditOp): EditPlan =
            EditPlanner.plan(prep.registry, text, op, prep::evaluateText, prep.index, prep.presets, prep.presetSources)

        override fun errors(text: String): Set<String> = when (val parsed = parse(text)) {
            is ParseResult.Invalid -> parsed.errors.map { it.message }.toSet()
            is ParseResult.Valid -> prep.evaluateText(parsed.file, parsed.sourceMap).errors.map { it.message }.toSet()
        }

        override fun warnings(text: String): Set<String> {
            val parsed = parse(text) as? ParseResult.Valid ?: return emptySet()
            return prep.evaluateText(parsed.file, parsed.sourceMap).warnings.map { it.message }.toSet()
        }
    }

    private companion object {
        fun sha256(text: String): String =
            MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }
}

/**
 * The provider of the class fields of a model (`docs/specs/visual-editor-model.md` §5.1), from a module that a host
 * adds to the classpath of the server. [PlannerServerExtension] takes the first one that [ServiceLoader] finds
 * (`META-INF/services/xdl.lsp.planner.ClassRefSlotsProvider`). The regular `xdl-lsp` package carries none, and a
 * model there has no class fields.
 */
@StableContract
fun interface ClassRefSlotsProvider {
    /** The class fields of the configurations evaluated against [registry], whose schemas [index] holds. */
    fun over(registry: SchemaRegistry, index: SchemaIndex): ClassRefSlots
}

/**
 * The planner's command names, and the decoding of their arguments. The authority for the names is this object.
 * `EDITOR_MODEL`, `EDITOR_MODEL_DUMP` and `PLAN_EDITS` in `Main.kt` of `:xdl-lsp-client` mirror three of them as
 * values.
 */
object PlannerCommands {

    /**
     * `xdl.editorModel [uri, node?]` (`docs/specs/visual-editor-model.md` §3): the model of a document, or of the
     * subtree of `node`, as a JSON string that leads with the format marker, as the exports of the server do.
     */
    @StableContract
    const val EDITOR_MODEL = "xdl.editorModel"

    /**
     * `xdl.editorModelDump [uri, node?]` (`docs/specs/visual-editor-edits.md` §1): the text form of what
     * [EDITOR_MODEL] answers, under `dump`, with the `textSha` of the document.
     */
    const val EDITOR_MODEL_DUMP = "xdl.editorModelDump"

    /**
     * `xdl.planEdit [uri, textSha, op]` (`docs/specs/visual-editor-edits.md` §1): one op planned as text edits
     * against the current text of the server, as a JSON string that leads with the format marker.
     */
    const val PLAN_EDIT = "xdl.planEdit"

    /**
     * `xdl.planEdits [uri, textSha, ops, dryRun]` (`docs/specs/edit-planner-for-agents.md` §4.3): one op or an array
     * of ops planned in order, with what the batch loses, the required properties that it leaves unset, and each node
     * after the change.
     */
    const val PLAN_EDITS = "xdl.planEdits"

    /** The decoded arguments of a [PLAN_EDIT] command, with [op] as JSON text. */
    data class PlanEditArgs(val uri: String, val textSha: String, val op: String)

    /** The decoded arguments of a [PLAN_EDITS] command, with [ops] as JSON text and an empty [textSha] for none. */
    data class PlanEditsArgs(val uri: String, val textSha: String, val ops: String, val dryRun: Boolean)

    /** The uri, the first of the arguments `[uri]` or `[uri, node]`, or null when the arguments have another shape. */
    fun parseUri(arguments: List<Any?>): String? =
        arguments.takeIf { it.size in 1..2 }?.first()?.let(ExtensionPayloads::string)

    /** The node, the second of the arguments `[uri, node]`, or null when it is absent or empty. */
    fun parseNode(arguments: List<Any?>): String? =
        arguments.getOrNull(1)?.let(ExtensionPayloads::string)?.takeIf { it.isNotEmpty() }

    /**
     * The arguments `[uri, textSha, op]`, or null when they have another shape. The op is a JSON string, which a
     * client sends, or an object: a gson `JsonObject` over the wire, a `Map` in process.
     */
    fun parsePlanEditArgs(arguments: List<Any?>): PlanEditArgs? {
        if (arguments.size != 3) return null
        val uri = ExtensionPayloads.string(arguments[0]) ?: return null
        val textSha = ExtensionPayloads.string(arguments[1]) ?: return null
        val op = ExtensionPayloads.jsonText(arguments[2]) ?: return null
        return PlanEditArgs(uri, textSha, op)
    }

    /** The arguments `[uri, textSha, ops, dryRun]`, or null when they have another shape. */
    fun parsePlanEditsArgs(arguments: List<Any?>): PlanEditsArgs? {
        if (arguments.size != 4) return null
        val uri = ExtensionPayloads.string(arguments[0]) ?: return null
        val textSha = ExtensionPayloads.string(arguments[1]) ?: return null
        val ops = jsonTextOf(arguments[2]) ?: return null
        val dryRun = booleanOf(arguments[3]) ?: return null
        return PlanEditsArgs(uri, textSha, ops, dryRun)
    }

    /** [argument] as JSON text, as [ExtensionPayloads.jsonText] reads it, or from a `List`, an array in process. */
    private fun jsonTextOf(argument: Any?): String? = when (argument) {
        is List<*> -> Gson().toJson(argument)
        else -> ExtensionPayloads.jsonText(argument)
    }

    /** [argument] as a boolean, from a `Boolean` passed in process or a gson boolean sent over the wire, else null. */
    private fun booleanOf(argument: Any?): Boolean? = when (argument) {
        is Boolean -> argument
        is JsonPrimitive -> if (argument.isBoolean) argument.asBoolean else null
        else -> null
    }
}
