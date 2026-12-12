package xdl.playground.app

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import xdl.editor.model.Control
import xdl.editor.model.EditOp
import xdl.editor.model.EditOpKind
import xdl.editor.model.EditPlan
import xdl.editor.model.EditorModel
import xdl.editor.model.ModelState
import xdl.editor.model.Node
import xdl.editor.model.NodeKind
import xdl.editor.model.NodeState
import xdl.editor.model.PresetChoice
import xdl.editor.model.PresetHeadKind
import xdl.editor.model.RootChoice
import xdl.editor.model.TypeInfo
import xdl.playground.EditorModelResult
import xdl.playground.editorModel
import xdl.playground.planEdit

/** The choices of the start page of an empty file ([StartPage]), over models made by hand and over the facade. */
class StartPageSpec : FunSpec({

    val roots = listOf(RootChoice("app", "app", "Application", "A runnable `app`."), RootChoice("lib", "lib"))
    val presets = listOf(PresetChoice("quick", displayName = "Quick app", head = "app", headKind = PresetHeadKind.ROOT))

    test("an empty file offers its roots, then its root presets, each with the op that starts it") {
        val choices = StartPage.choices(EditorModel(ModelState.NO_DEFINITION, null, roots = roots, rootPresets = presets))
        choices.map { it.codeName } shouldBe listOf("app", "lib", "quick")
        choices.map { it.preset } shouldBe listOf(false, false, true)
        choices[0].op shouldBe EditOp(EditOpKind.SWITCH_ROOT, "", root = "app")
        choices[0].summary shouldBe "A runnable `app`."
        choices[2].op shouldBe EditOp(EditOpKind.APPLY_PRESET, "", preset = "quick")
    }

    test("a file with no definition that is not empty, or with one, offers no start") {
        StartPage.choices(EditorModel(ModelState.NO_DEFINITION, null)).shouldBeEmpty()
        val root = Node(id = "", kind = NodeKind.ROOT, name = "app", state = NodeState.ACTIVE, type = TypeInfo("App", Control.Record))
        StartPage.choices(EditorModel(ModelState.CURRENT, root, roots = roots)).shouldBeEmpty()
        StartPage.choices(null).shouldBeEmpty()
    }

    test("the page's own sample schema starts an empty file with a root, at once") {
        val model = editorModel(SCHEMA_SAMPLE, "").shouldBeInstanceOf<EditorModelResult.Model>().model
        val choice = StartPage.choices(model).first { !it.preset }
        val plan = planEdit(SCHEMA_SAMPLE, "", choice.op).shouldBeInstanceOf<EditPlan.Planned>()
        plan.dropped.orEmpty().shouldBeEmpty()
        plan.edits.single().newText shouldContain choice.codeName
    }
})
