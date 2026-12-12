package xdl.editor

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import org.yaml.snakeyaml.Yaml
import xdl.editor.model.EditOp
import xdl.editor.model.EditOpKind
import xdl.editor.model.EditPlan
import java.io.File

/**
 * The golden scenarios of the edit planner (`docs/specs/visual-editor-edits.md` §5), read in the format below.
 * Each file under `edit-scenarios/` declares its `schemas` once, and optional defaults `hosts` as in
 * [EditorModelGoldenSpec]. Each case has a `config`, an `op` and one expected outcome:
 *
 * - the text after the planned edits, in `result`, with the `dropped`, `added` and `retyped` names and an optional
 *   `label`, `addedLabels` and `select`;
 * - the refusal of the planner, in `refused`.
 *
 * An `op` has the keys `op` and `node`, and an optional `literal` and `lineWidth`. The other keys depend on the op:
 *
 * - `switchBranch` takes `branch`, and `switchRoot` takes `root`, with `node` empty or left out;
 * - the container ops (§7) take `key`, `at`, `index` and `branch`;
 * - the rule ops (§8) take `head`, `key`, `at` and `index`, and `addOp` takes `opName`;
 * - the preset ops (§9) take `preset`.
 *
 * A case that leaves out `dropped`, `added` or `retyped` asserts that the plan has no such list. A case that leaves
 * out `label` or `addedLabels` asserts nothing of it. `select` names the node selected after the edit, when it is
 * not the node of the op.
 */
class EditPlanGoldenSpec : FunSpec({
    val dir = File(checkNotNull(EditPlanGoldenSpec::class.java.getResource("/edit-scenarios")).toURI())
    dir.listFiles { f -> f.name.endsWith(".yaml") }!!.sortedBy { it.name }.forEach { scenarioFile ->
        val scenario = Yaml().load<Map<String, Any>>(scenarioFile.readText())
        // SnakeYAML reads the scenario as untyped maps and lists. Each cast below follows the scenario format of
        // the doc comment of this class.
        @Suppress("UNCHECKED_CAST")
        val schemas = (scenario["schemas"] as List<Map<String, String>>).map { it.getValue("name") to it.getValue("text") }
        @Suppress("UNCHECKED_CAST")
        val hosts = (scenario["hosts"] as List<Map<String, String>>? ?: emptyList())
            .map { Triple(it.getValue("name"), it.getValue("layer"), it.getValue("text")) }
        @Suppress("UNCHECKED_CAST")
        val cases = scenario["cases"] as List<Map<String, Any>>

        context(scenarioFile.nameWithoutExtension) {
            cases.forEach { case ->
                test(case.getValue("name") as String) {
                    // SnakeYAML reads the `op` of a case as an untyped map.
                    @Suppress("UNCHECKED_CAST")
                    val opYaml = case.getValue("op") as Map<String, Any>
                    val op = EditOp(
                        EditOpKind.ofWire(opYaml.getValue("op") as String) ?: error("unknown op ${opYaml["op"]}"),
                        opYaml["node"]?.toString() ?: "",
                        opYaml["literal"]?.toString(),
                        opYaml["branch"]?.toString(),
                        opYaml["root"]?.toString(),
                        opYaml["key"]?.toString(),
                        opYaml["at"]?.toString(),
                        (opYaml["index"] as Int?),
                        opYaml["head"]?.toString(),
                        preset = opYaml["preset"]?.toString(),
                        opName = opYaml["opName"]?.toString(),
                        lineWidth = opYaml["lineWidth"] as Int?,
                    )
                    val config = case.getValue("config") as String
                    val plan = EditSession(schemas, config, hosts).plan(op)
                    val refused = case["refused"] as String?
                    if (refused != null) {
                        plan shouldBe EditPlan.Refused(refused)
                    } else {
                        val planned = plan as? EditPlan.Planned ?: error("expected a plan, got $plan")
                        applyEdits(config, planned) shouldBe case.getValue("result")
                        (case["label"] as String?)?.let { planned.label shouldBe it }
                        // SnakeYAML reads the expected names as untyped lists.
                        @Suppress("UNCHECKED_CAST")
                        planned.dropped shouldBe (case["dropped"] as List<String>?)
                        @Suppress("UNCHECKED_CAST")
                        planned.added shouldBe (case["added"] as List<String>?)
                        @Suppress("UNCHECKED_CAST")
                        planned.retyped shouldBe (case["retyped"] as List<String>?)
                        @Suppress("UNCHECKED_CAST")
                        (case["addedLabels"] as List<String>?)?.let { planned.addedLabels shouldBe it }
                        planned.select shouldBe (case["select"]?.toString() ?: op.node)
                    }
                }
            }
        }
    }
})

/**
 * The text after the edits of [plan], applied from the last to the first as a client applies them
 * (`docs/specs/visual-editor-edits.md` §1).
 */
internal fun applyEdits(text: String, plan: EditPlan.Planned): String =
    plan.edits.sortedByDescending { it.start }.fold(text) { acc, e -> acc.substring(0, e.start) + e.newText + acc.substring(e.end) }

