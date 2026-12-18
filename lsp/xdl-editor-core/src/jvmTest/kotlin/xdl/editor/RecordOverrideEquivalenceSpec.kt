package xdl.editor

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import org.yaml.snakeyaml.Yaml
import xdl.editor.model.BranchShape
import xdl.editor.model.Control
import xdl.editor.model.EditOp
import xdl.editor.model.EditOpKind
import xdl.editor.model.EditPlan
import xdl.editor.model.Node
import xdl.editor.model.NodeKind
import xdl.editor.model.NodeState
import xdl.editor.model.SourceKind
import xdl.eval.EffectiveAssociation
import xdl.eval.EffectiveDefaultsEntry
import xdl.eval.EffectivePoison
import xdl.eval.EffectivePrimitive
import xdl.eval.EffectiveRecord
import xdl.eval.EffectiveSequence
import xdl.eval.EffectiveValue
import xdl.eval.EvaluationResult
import xdl.eval.ResolvedRecord
import xdl.eval.renderPrimitiveLiteral
import java.io.File

/**
 * The equality of the effective definition before and after the `override` of an inherited record
 * (`docs/specs/visual-editor-edits.md` §2). The tests plan the override of each inherited record value of the editor
 * and edit goldens ([corpus], [candidates]), apply it and evaluate the text again. They compare the effective
 * definition and the errors of the evaluation with those before, without provenance ([canon]). They print each
 * candidate with its shape and its outcome.
 *
 * A changed order of the entries of a map is allowed ([Outcome.ENTRY_ORDER]). The planner writes an inherited entry
 * at the end of a map literal that the document writes (§7.3, "Adding an entry, or writing an inherited entry"), so
 * the entry moves in the composed map.
 */
class RecordOverrideEquivalenceSpec : FunSpec({

    test("overriding an inherited record keeps every value of the effective definition") {
        val results = corpus().flatMap { (label, session) -> candidates(session).map { node -> check(label, session, node) } }
        println(results.joinToString("\n") { it.line() })
        println("${results.size} candidates: " + Outcome.entries.joinToString { o -> "${results.count { it.outcome == o }} $o" })
        results.filter { it.outcome == Outcome.DIFFERENT || it.outcome == Outcome.REFUSED } shouldBe emptyList()
        // The comparison above covers a shape only when the corpus has a candidate of it.
        for (shape in listOf("entry", "union", "via preset", "invokes", "nested record", "active extension", "container leaf")) {
            withClue(shape) { results.any { shape in it.shape } shouldBe true }
        }
    }

    test("a value that invokes a preset is overridden as its reference exactly where that keeps every value") {
        // The preset form is `thermals hot {}`, and the branch form `thermals Heating {}`. See `presetForm` in
        // `EditPlanner.kt` for when the planner writes the preset form.
        val rows = corpus().flatMap { (label, session) ->
            candidates(session).filter { it.invokedPreset != null }.map { node -> presetForm(label, session, node) }
        }
        println(rows.joinToString("\n") { it.report })
        rows.forEach { row -> withClue(row.report) { row.plannedPreset shouldBe row.presetEquivalent } }
        // The reference keeps every value in each case of the corpus.
        rows.map { it.presetEquivalent }.toSet() shouldBe setOf(true)
    }
})

/**
 * How the effective definition after an override compares with the definition before. `ENTRY_ORDER` is a difference
 * only in the order of the entries of a map, and `REFUSED` is an override that the planner refused.
 */
private enum class Outcome { EQUIVALENT, ENTRY_ORDER, DIFFERENT, REFUSED }

/** The [outcome] of the override of [node] in the session [label], with the [shape] that the report prints. */
private data class Result(val label: String, val node: Node, val shape: String, val outcome: Outcome, val detail: String = "") {
    fun line() = "$outcome  $label  ${node.id}  [$shape]" + if (detail.isEmpty()) "" else "\n    " + detail.replace("\n", "\n    ")
}

/**
 * The distinct configs of the cases of each editor and edit golden, each as a session with its label. A config
 * whose session cannot be built is left out.
 */
private fun corpus(): List<Pair<String, EditSession>> = listOf("editor-scenarios", "edit-scenarios").flatMap { dir ->
    File("src/jvmTest/resources/$dir").listFiles { f -> f.extension == "yaml" }!!.sorted().flatMap { file ->
        // SnakeYAML reads the scenario as untyped maps and lists. Each cast below follows the scenario format of
        // `EditorModelGoldenSpec` and `EditPlanGoldenSpec`.
        @Suppress("UNCHECKED_CAST")
        val y = Yaml().load<Map<String, Any>>(file.readText())
        @Suppress("UNCHECKED_CAST")
        val schemas = (y["schemas"] as List<Map<String, String>>).map { it.getValue("name") to it.getValue("text") }
        @Suppress("UNCHECKED_CAST")
        val hosts = (y["hosts"] as List<Map<String, String>>?).orEmpty().map { Triple(it.getValue("name"), it.getValue("layer"), it.getValue("text")) }
        @Suppress("UNCHECKED_CAST")
        val cases = y["cases"] as List<Map<String, Any>>
        cases.map { it.getValue("config") as String }.distinct().mapNotNull { config ->
            runCatching { "${file.nameWithoutExtension}: ${config.lineSequence().first()}…" to EditSession(schemas, config, hosts) }.getOrNull()
        }
    }
}

/** The inherited properties and map entries of [session]'s model whose value is a record, outside the rule slots. */
private fun candidates(session: EditSession): List<Node> {
    val root = runCatching { session.model().root }.getOrNull() ?: return emptyList()
    return buildList {
        fun walk(n: Node) {
            if (n.ruleSlot) return
            if ((n.kind == NodeKind.PROPERTY || n.kind == NodeKind.ENTRY) && n.state == NodeState.INHERITED && recordValued(n)) add(n)
            n.children.forEach(::walk)
        }
        walk(root)
    }
}

private fun recordValued(n: Node): Boolean = when (val c = n.type.control) {
    Control.Record -> true
    is Control.Union -> c.branches.firstOrNull { it.label == n.branch }?.shape == BranchShape.RECORD
    else -> false
}

private fun shape(n: Node): String = listOfNotNull(
    n.kind.name.lowercase(),
    if (n.type.control is Control.Union) "union" else "record",
    n.source?.kind?.let { if (it == SourceKind.PRESET) "via preset" else "via ${it.name.lowercase()}" },
    "invokes ${n.invokedPreset?.name}".takeIf { n.invokedPreset != null },
    "nested record".takeIf { n.children.any { c -> c.children.isNotEmpty() && c.kind == NodeKind.PROPERTY && (c.type.control is Control.Record || c.type.control is Control.Union) } },
    "active extension".takeIf { n.children.any { c -> c.kind == NodeKind.EXTENSION && c.state == NodeState.ACTIVE } },
    "container leaf".takeIf { n.children.any { c -> c.type.control is Control.ListOf || c.type.control is Control.MapOf } },
    "in entry".takeIf { n.id.contains('[') },
).joinToString(", ")

private fun check(label: String, session: EditSession, node: Node): Result {
    val shape = shape(node)
    val plan = session.plan(EditOp(EditOpKind.OVERRIDE, node.id))
    if (plan is EditPlan.Refused) return Result(label, node, shape, Outcome.REFUSED, plan.reason)
    plan as EditPlan.Planned
    val after = session.at(applyEdits(session.text, plan))
    val before = canon(session.evaluation())
    val now = canon(after.evaluation())
    return when {
        before == now -> Result(label, node, shape, Outcome.EQUIVALENT)
        canon(session.evaluation(), sorted = true) == canon(after.evaluation(), sorted = true) -> Result(label, node, shape, Outcome.ENTRY_ORDER, after.text)
        else -> Result(label, node, shape, Outcome.DIFFERENT, "text after:\n${after.text}\n--- before\n$before\n--- after\n$now")
    }
}

/**
 * The text of the effective definition and of the errors of [result], with no provenance and no source position. The
 * entries of a map are in key order when [sorted].
 */
private fun canon(result: EvaluationResult, sorted: Boolean = false): String = buildString {
    val definition = result.definition
    if (definition == null) append("no definition\n") else {
        append(definition.blockName).append('\n')
        Canon(this, sorted).record(definition.record, "  ")
    }
    result.errors.map { it.message }.sorted().forEach { append("error: ").append(it).append('\n') }
}

/** The writer of the text of [canon], which appends the records and the values of a definition to [out]. */
private class Canon(val out: StringBuilder, val sorted: Boolean) {

    fun record(r: EffectiveRecord, indent: String) {
        (r.type as? ResolvedRecord)?.let { out.append(indent).append("type ").append(it.qname).append('\n') }
        r.properties.sortedBy { it.name }.forEach { p ->
            out.append(indent).append(p.name).append(": ")
            value(p.value, indent)
        }
        r.activeExtensions.sortedBy { it.blockName }.forEach { e ->
            out.append(indent).append('+').append(e.blockName).append('\n')
            record(e.record, "$indent  ")
        }
    }

    fun value(v: EffectiveValue?, indent: String) {
        when (v) {
            null -> out.append("POISONED ENTRY\n")
            is EffectivePrimitive -> out.append(renderPrimitiveLiteral(v.value)).append('\n')
            is EffectiveRecord -> {
                out.append("record\n")
                record(v, "$indent  ")
            }
            is EffectiveSequence -> {
                out.append("list\n")
                v.values.forEach { out.append(indent).append("  - "); value(it, "$indent    ") }
            }
            is EffectiveAssociation -> {
                out.append("map\n")
                val entries = v.keys.zip(v.values).map { (k, x) -> ((k as? EffectivePrimitive)?.let { renderPrimitiveLiteral(it.value) } ?: k.toString()) to x }
                (if (sorted) entries.sortedBy { it.first } else entries).forEach { (key, x) ->
                    out.append(indent).append("  ").append(key).append(": ")
                    value(x, "$indent    ")
                }
            }
            is EffectivePoison -> out.append("POISON\n")
            is EffectiveDefaultsEntry -> out.append("rule\n")
            else -> out.append(v::class.simpleName).append('\n')
        }
    }
}

/**
 * The result of [presetForm] for one node: its [report], whether the preset form keeps every value, and whether the
 * planner wrote the preset form.
 */
private class PresetFormRow(val report: String, val presetEquivalent: Boolean, val plannedPreset: Boolean)

/**
 * The branch form and the preset form of overriding [node], each with its outcome and what the picker names
 * after it, and whether the planner wrote the preset form.
 */
private fun presetForm(label: String, session: EditSession, node: Node): PresetFormRow {
    val preset = node.invokedPreset!!.name
    val plan = session.plan(EditOp(EditOpKind.OVERRIDE, node.id)) as EditPlan.Planned
    val written = Regex("""\b${Regex.escape(node.name)} (\w+ )?\{\}""")
    fun form(text: String) = plan.copy(edits = plan.edits.map { e -> e.copy(newText = written.replace(e.newText, text)) })
    val branchHead = if (node.type.control is Control.Union) "${node.branch} " else ""
    val before = canon(session.evaluation())
    fun outcome(p: EditPlan.Planned): Pair<Boolean, String> {
        val after = session.at(applyEdits(session.text, p))
        val now = canon(after.evaluation())
        val shown = after.model().root?.let { EditPlanner.find(it, node.id) }?.let { n -> n.presetApplied ?: n.invokedPreset?.name ?: n.branch }
        val text = (if (now == before) "keeps every value" else "CHANGES the definition\n--- before\n$before\n--- after\n$now") +
            "\n  the picker names: ${shown ?: "nothing (Choose preset…)"}\n  text:\n${after.text}"
        return (now == before) to text
    }
    val (_, branchReport) = outcome(form("${node.name} $branchHead{}"))
    val (presetEquivalent, presetReport) = outcome(form("${node.name} $preset {}"))
    val plannedPreset = plan.edits.any { "${node.name} $preset {}" in it.newText }
    return PresetFormRow(
        "== $label  ${node.id} invokes '$preset'; planned: ${if (plannedPreset) "preset" else "branch"} form\n" +
            "-- branch form: $branchReport\n-- preset form: $presetReport",
        presetEquivalent, plannedPreset,
    )
}
