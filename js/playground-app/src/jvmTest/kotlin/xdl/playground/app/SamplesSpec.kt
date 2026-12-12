package xdl.playground.app

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import xdl.editor.model.EditOp
import xdl.editor.model.EditOpKind
import xdl.editor.model.EditPlan
import xdl.playground.planEdit
import xdl.playground.validate

/**
 * The sample pair that the panes open with ([SCHEMA_SAMPLE], [CONFIG_SAMPLE]), through the facade that the page calls.
 * The pair evaluates with no diagnostic.
 */
class SamplesSpec : FunSpec({

    val result = validate(SCHEMA_SAMPLE, CONFIG_SAMPLE)

    test("both samples validate cleanly") {
        result.schemaDiagnostics.shouldBeEmpty()
        result.configDiagnostics.shouldBeEmpty()
        result.effective.shouldNotBeNull()
    }

    test("the config activates an extension inside another extension's block") {
        val lines = result.effectiveView.shouldNotBeNull().text.lines()
        // The indent of each level; see `docs/specs/effective-view.md` §3.3.
        val dependencies = lines.indexOf("  dependencies {")
        val snapshots = lines.indexOf("    snapshots {")
        dependencies shouldBeGreaterThan -1
        snapshots shouldBeGreaterThan dependencies
        lines[snapshots + 1].startsWith("      repo \"") shouldBe true
    }

    test("a property of the block the preset invocation activates is set through the invocation") {
        // `fast {}` invokes the preset `fast: hotReload { reloadDelayMs 50 }`. The planner writes the set into that
        // invocation, and the preset keeps its definition.
        val plan = planEdit(SCHEMA_SAMPLE, CONFIG_SAMPLE, EditOp(EditOpKind.SET, "hotReload.state", literal = ":clear"))
            .shouldBeInstanceOf<EditPlan.Planned>()
        val edited = plan.edits.sortedByDescending { it.start }
            .fold(CONFIG_SAMPLE) { text, e -> text.substring(0, e.start) + e.newText + text.substring(e.end) }
        edited shouldContain "fast {\n    state :clear\n  }"
        edited shouldContain "fast: hotReload { reloadDelayMs 50 },"
    }
})
