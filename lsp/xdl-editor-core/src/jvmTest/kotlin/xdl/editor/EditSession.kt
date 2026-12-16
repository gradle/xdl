package xdl.editor

import xdl.data.ParseResult
import xdl.data.Parser
import xdl.defaults.AuthorityOrder
import xdl.defaults.ContributorId
import xdl.defaults.DefaultsComposer
import xdl.defaults.LayerId
import xdl.defaults.Layers
import xdl.defaults.PresetTable
import xdl.defaults.presetResolver
import xdl.editor.model.EditOp
import xdl.editor.model.EditOpKind
import xdl.editor.model.EditPlan
import xdl.editor.model.EditorModel
import xdl.editor.model.Node
import xdl.eval.EvaluationResult
import xdl.eval.Evaluator
import xdl.eval.NamedSchema
import xdl.eval.RegistryBuildResult
import xdl.eval.SchemaRegistry
import xdl.lsp.ParsedSchema
import xdl.lsp.SchemaIndex

/**
 * A document edited through [EditPlanner] as a client edits it (`docs/specs/visual-editor-edits.md` §1), for the
 * tests of this module. [apply] plans an operation against [text] and applies its edits, and [model] builds the
 * model of the text that results. With it, a test walks a flow of operations and checks the plan and the model of
 * each step.
 *
 * Each host is a defaults document, given as its name, its layer and its text, and contributes rules and presets
 * at its layer. The layers are those of the hosts, in the order given, lowest first, then [PROJECT]. The session
 * folds the rules of the edited document in at [PROJECT], at each evaluation and in the preset table of [plan] and
 * [model].
 */
internal class EditSession(
    private val schemas: List<Pair<String, String>>,
    initial: String,
    private val hosts: List<Triple<String, String, String>> = emptyList(),
) {
    private val named = schemas.map { NamedSchema(it.first, it.second) }
    val registry: SchemaRegistry = when (val built = SchemaRegistry.build(named)) {
        is RegistryBuildResult.Built -> built.registry
        is RegistryBuildResult.Errors -> error("schemas do not build: ${built.errors}")
    }
    private val index = SchemaIndex.build(named.map { schema ->
        val p = xdl.schema.Parser.parse(schema.documentName, schema.source) as xdl.schema.ParseResult.Valid
        ParsedSchema(schema.documentName, p.file, p.sourceMap)
    })
    private val contributions = hosts.flatMap { (name, layer, text) ->
        DefaultsComposer.contributionsFor(name, parse(name, text).file, registry, LayerId(layer), ContributorId(name))
    }
    private val layers = Layers.of((hosts.map { it.second } + PROJECT).distinct().map(::LayerId))
    private val resolution = DefaultsComposer.resolve(contributions, layers, AuthorityOrder.NONE, registry)

    var text: String = initial
        private set

    /** Every plan applied so far, in order. */
    val applied = mutableListOf<EditPlan.Planned>()

    private fun parse(name: String, text: String): ParseResult.Valid =
        Parser.parse(name, text) as? ParseResult.Valid ?: error("$name does not parse:\n$text")

    private fun evaluate(file: xdl.data.ast.ConfigFile, sourceMap: xdl.text.SourceMap): EvaluationResult {
        val own = DefaultsComposer.contributionsFor(CONFIG_DOCUMENT, file, registry, LayerId(PROJECT), ContributorId(CONFIG_DOCUMENT))
        val folded = if (own.isEmpty()) resolution else DefaultsComposer.resolve(contributions + own, layers, AuthorityOrder.NONE, registry)
        return Evaluator.evaluate(registry, file, sourceMap, folded.environment, folded.ruleResolver, folded.presetResolver(PROJECT))
    }

    private fun presets(): PresetTable {
        val own = DefaultsComposer.contributionsFor(CONFIG_DOCUMENT, parse("config", text).file, registry, LayerId(PROJECT), ContributorId(CONFIG_DOCUMENT))
        return DefaultsComposer.resolve(contributions + own, layers, AuthorityOrder.NONE, registry).presets
    }

    /**
     * The model of [text], with none of the errors and warnings of the defaults composition that
     * [EditorModelBuilder.build] can take.
     */
    fun model(): EditorModel {
        val p = parse("config", text)
        return EditorModelBuilder.build(registry, p.file, p.sourceMap, evaluate(p.file, p.sourceMap), index, presets = presets(), presetSources = contributions)
    }

    fun node(id: String): Node? = model().root?.let { EditPlanner.find(it, id) }

    /** The evaluation of the current text, with the hosts' defaults and the text's own. */
    fun evaluation(): EvaluationResult = parse("config", text).let { evaluate(it.file, it.sourceMap) }

    /** The plan of [op] against [text], not applied. */
    fun plan(op: EditOp): EditPlan = EditPlanner.plan(registry, text, op, ::evaluate, index, presets(), contributions)

    /**
     * The plan of [op]. Applies its edits to [text] and adds it to [applied]. Fails the test when the planner
     * refuses [op].
     */
    fun apply(op: EditOp): EditPlan.Planned {
        val plan = plan(op) as? EditPlan.Planned ?: error("refused: ${(plan(op) as EditPlan.Refused).reason}\n  op: $op\n  text:\n$text")
        text = applyEdits(text, plan)
        applied += plan
        return plan
    }

    /** A session over [text] with the same schemas and hosts: the document as another edit left it. */
    fun at(text: String): EditSession = EditSession(schemas, text, hosts)

    /** The reason of the planner's refusal of [op]. Fails the test when [op] is planned. */
    fun refused(op: EditOp): String = (plan(op) as? EditPlan.Refused ?: error("expected a refusal of $op, got a plan")).reason

    companion object {
        /** The layer at which the session folds in the edited document's rules. */
        const val PROJECT = "project"

        /** The document name and the contributor of the edited document's rules. */
        const val CONFIG_DOCUMENT = "config.xdl"

        /** The [EditOp] whose kind has the wire name [kind]. */
        fun op(kind: String, node: String, literal: String? = null, branch: String? = null, root: String? = null, key: String? = null, at: String? = null,
               index: Int? = null, head: String? = null, preset: String? = null, opName: String? = null, lineWidth: Int? = null) =
            EditOp(EditOpKind.ofWire(kind) ?: error("unknown op $kind"), node, literal, branch, root, key, at, index, head, preset, opName, lineWidth)
    }
}
