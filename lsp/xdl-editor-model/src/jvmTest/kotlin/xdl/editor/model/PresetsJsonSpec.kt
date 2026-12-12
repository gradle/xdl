package xdl.editor.model

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import xdl.json.Json

/**
 * The wire forms of a model's preset fields (`docs/specs/visual-editor-model.md` §9) and of the preset operations
 * (`docs/specs/visual-editor-edits.md` §9.1), as [EditorModelJson] and [EditOpJson] encode and decode them.
 */
class PresetsJsonSpec : FunSpec({
    val big = PresetChoice("big", "Big machine", "Eight cores.", "Res", PresetHeadKind.RECORD)
    val quick = PresetChoice("quick", head = "hot", headKind = PresetHeadKind.EXTENSION)
    val model = EditorModel(
        ModelState.CURRENT,
        Node(
            id = "", kind = NodeKind.ROOT, name = "app", state = NodeState.ACTIVE, type = TypeInfo("App", Control.Record),
            presetApplied = "fast",
            children = listOf(
                Node(
                    id = "res", kind = NodeKind.PROPERTY, name = "res", state = NodeState.SET_HERE,
                    type = TypeInfo("Res", Control.Record), source = Source(SourceKind.CONFIG),
                    presets = listOf(big), presetApplied = "big",
                ),
                Node(
                    id = "hot", kind = NodeKind.EXTENSION, name = "hot", state = NodeState.AVAILABLE,
                    type = TypeInfo("Hot", Control.Extension), presets = listOf(quick),
                ),
            ),
        ),
        rootPresets = listOf(PresetChoice("fast", "Fast app", null, "app", PresetHeadKind.ROOT)),
    )

    test("presets survive encode, render, parse and decode") {
        EditorModelJson.decode(Json.parse(EditorModelJson.encode(model).render())) shouldBe model
    }

    test("a choice's absent docs are omitted, and empty lists are left out") {
        val json = Json.parse(EditorModelJson.encode(model).render()) as Json.Obj
        val children = json["root"]!!.objOrNull()!!["children"]!!.arrayItems().map { it.objOrNull()!! }
        children[1]["presets"] shouldBe Json.parse("""[{"name":"quick","head":"hot","headKind":"EXTENSION"}]""")
        children[1]["presetApplied"] shouldBe null
        children[0]["presetApplied"] shouldBe Json.Str("big")
        json["rootPresets"]!!.arrayItems().single() shouldBe
            Json.parse("""{"name":"fast","displayName":"Fast app","head":"app","headKind":"ROOT"}""")
        EditorModelJson.encode(EditorModel(ModelState.NO_DEFINITION, null))["rootPresets"] shouldBe null
    }

    test("applyPreset carries its preset; clearPreset needs none") {
        val apply = EditOpJson.decode(Json.parse("""{"op":"applyPreset","node":"res","preset":"big"}""")).getOrThrow()
        apply shouldBe EditOp(EditOpKind.APPLY_PRESET, "res", preset = "big")
        EditOpJson.decode(EditOpJson.encode(apply)).getOrThrow() shouldBe apply
        EditOpJson.decode(Json.parse("""{"op":"clearPreset","node":""}""")).getOrThrow() shouldBe EditOp(EditOpKind.CLEAR_PRESET, "")
    }

    test("applyPreset without a preset is malformed") {
        EditOpJson.decode(Json.parse("""{"op":"applyPreset","node":"res"}""")).exceptionOrNull()?.message shouldBe
            "applyPreset needs a 'preset' string"
        EditOpJson.decode(Json.parse("""{"op":"applyPreset","node":"res","preset":1}""")).exceptionOrNull()?.message shouldBe
            "the op's 'preset' is not a string"
    }
})
