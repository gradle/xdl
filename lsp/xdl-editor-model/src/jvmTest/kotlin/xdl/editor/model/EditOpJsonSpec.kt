package xdl.editor.model

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import xdl.json.Json

/** The wire forms of an operation and of a plan, as [EditOpJson] decodes and encodes them. */
class EditOpJsonSpec : FunSpec({

    test("an op with a literal decodes from the documented shape") {
        EditOpJson.decode(Json.parse("""{"op":"set","node":"version","literal":"17"}""")).getOrThrow() shouldBe
            EditOp(EditOpKind.SET, "version", "17")
    }

    test("an op without a literal has none") {
        EditOpJson.decode(Json.parse("""{"op":"reset","node":"res.cpu"}""")).getOrThrow() shouldBe
            EditOp(EditOpKind.RESET, "res.cpu")
    }

    test("every op survives encode and decode") {
        EditOpKind.entries.forEach { kind ->
            val op = EditOp(
                kind,
                if (kind == EditOpKind.SWITCH_ROOT) "" else "a.b",
                "\"x\"".takeIf { kind == EditOpKind.SET },
                "Coords".takeIf { kind == EditOpKind.SWITCH_BRANCH },
                "a.app".takeIf { kind == EditOpKind.SWITCH_ROOT },
                "\"k\"".takeIf { kind == EditOpKind.ADD_ENTRY || kind == EditOpKind.RENAME_KEY || kind == EditOpKind.ADD_PRESET },
                "start".takeIf { kind == EditOpKind.ADD_ELEMENT || kind == EditOpKind.ADD_RULE },
                2.takeIf { kind == EditOpKind.MOVE_ELEMENT || kind == EditOpKind.MOVE_RULE || kind == EditOpKind.MOVE_OP },
                "Named & Versioned".takeIf { kind == EditOpKind.ADD_RULE || kind == EditOpKind.ADD_PRESET || kind == EditOpKind.SET_HEAD },
                "fast".takeIf { kind == EditOpKind.APPLY_PRESET },
                opName = "append".takeIf { kind == EditOpKind.ADD_OP },
            )
            EditOpJson.decode(Json.parse(EditOpJson.encode(op).render())).getOrThrow() shouldBe op
        }
    }

    test("the rule ops decode their head, key and index") {
        EditOpJson.decode(Json.parse("""{"op":"addRule","node":"defaults","head":"app","index":1}""")).getOrThrow() shouldBe
            EditOp(EditOpKind.ADD_RULE, "defaults", index = 1, head = "app")
        EditOpJson.decode(Json.parse("""{"op":"addPreset","node":"presets","key":"fast","head":"app"}""")).getOrThrow() shouldBe
            EditOp(EditOpKind.ADD_PRESET, "presets", key = "fast", head = "app")
    }

    test("an op carries the client's line width, a positive integer") {
        EditOpJson.decode(Json.parse("""{"op":"addElement","node":"tags","literal":"\"a\"","lineWidth":120}""")).getOrThrow() shouldBe
            EditOp(EditOpKind.ADD_ELEMENT, "tags", "\"a\"", lineWidth = 120)
        EditOpJson.encode(EditOp(EditOpKind.ADD_ELEMENT, "tags", lineWidth = 120))["lineWidth"] shouldBe Json.Num(120)
        EditOpJson.decode(Json.parse("""{"op":"addElement","node":"tags","lineWidth":0}""")).exceptionOrNull()?.message shouldBe
            "the op's 'lineWidth' is not a positive integer"
    }

    test("a rule op without what it needs is malformed") {
        fun reason(json: String) = EditOpJson.decode(Json.parse(json)).exceptionOrNull()?.message
        reason("""{"op":"addRule","node":"defaults"}""") shouldBe "addRule needs a 'head' string"
        reason("""{"op":"setHead","node":"defaults[0]"}""") shouldBe "setHead needs a 'head' string"
        reason("""{"op":"addPreset","node":"presets","head":"app"}""") shouldBe "addPreset needs a 'key' string"
        reason("""{"op":"moveRule","node":"defaults[0]"}""") shouldBe "moveRule needs an 'index' integer"
        reason("""{"op":"addRule","node":"d","head":"a","at":"end","index":0}""") shouldBe "addRule takes 'at' or 'index', not both"
        reason("""{"op":"addRule","node":"d","head":3}""") shouldBe "the op's 'head' is not a string"
    }

    test("an unknown op is refused with the known ones named") {
        EditOpJson.decode(Json.parse("""{"op":"remove","node":"a"}""")).exceptionOrNull()?.message shouldBe
            "unknown op 'remove'; expected one of set, override, reset, add, activate, deactivate, switchBranch, switchRoot, " +
                "addElement, addEntry, removeElement, restoreElement, moveElement, own, renameKey, " +
                "addRule, removeRule, moveRule, addPreset, removePreset, setHead, applyPreset, clearPreset, addOp, removeOp, moveOp"
    }

    test("switchBranch and switchRoot decode from the documented shapes") {
        EditOpJson.decode(Json.parse("""{"op":"switchBranch","node":"place","branch":"Coords"}""")).getOrThrow() shouldBe
            EditOp(EditOpKind.SWITCH_BRANCH, "place", branch = "Coords")
        EditOpJson.decode(Json.parse("""{"op":"switchRoot","node":"","root":"a.app"}""")).getOrThrow() shouldBe
            EditOp(EditOpKind.SWITCH_ROOT, "", root = "a.app")
        EditOpJson.decode(Json.parse("""{"op":"switchRoot","root":"lib"}""")).getOrThrow() shouldBe
            EditOp(EditOpKind.SWITCH_ROOT, "", root = "lib")
    }

    test("switchBranch without a branch and switchRoot without a root are refused") {
        EditOpJson.decode(Json.parse("""{"op":"switchBranch","node":"place"}""")).exceptionOrNull()?.message shouldBe
            "switchBranch needs a 'branch' string"
        EditOpJson.decode(Json.parse("""{"op":"switchRoot","node":""}""")).exceptionOrNull()?.message shouldBe
            "switchRoot needs a 'root' string"
    }

    test("the container ops decode from the documented shapes") {
        EditOpJson.decode(Json.parse("""{"op":"addElement","node":"tags","literal":"\"a\"","at":"start"}""")).getOrThrow() shouldBe
            EditOp(EditOpKind.ADD_ELEMENT, "tags", "\"a\"", at = "start")
        EditOpJson.decode(Json.parse("""{"op":"addElement","node":"deps","branch":"Coords"}""")).getOrThrow() shouldBe
            EditOp(EditOpKind.ADD_ELEMENT, "deps", branch = "Coords")
        EditOpJson.decode(Json.parse("""{"op":"addEntry","node":"env","key":"\"A\"","literal":"\"1\""}""")).getOrThrow() shouldBe
            EditOp(EditOpKind.ADD_ENTRY, "env", "\"1\"", key = "\"A\"")
        EditOpJson.decode(Json.parse("""{"op":"moveElement","node":"tags[2]","index":0}""")).getOrThrow() shouldBe
            EditOp(EditOpKind.MOVE_ELEMENT, "tags[2]", index = 0)
        EditOpJson.decode(Json.parse("""{"op":"own","node":"tags"}""")).getOrThrow() shouldBe EditOp(EditOpKind.OWN, "tags")
        EditOpJson.decode(Json.parse("""{"op":"moveElement","node":"tags[2]","index":1.0}""")).getOrThrow() shouldBe
            EditOp(EditOpKind.MOVE_ELEMENT, "tags[2]", index = 1)
    }

    test("addEntry without a key, moveElement without an index and a bad 'at' are refused") {
        EditOpJson.decode(Json.parse("""{"op":"addEntry","node":"env"}""")).exceptionOrNull()?.message shouldBe
            "addEntry needs a 'key' string"
        EditOpJson.decode(Json.parse("""{"op":"moveElement","node":"tags[0]","index":"1"}""")).exceptionOrNull()?.message shouldBe
            "the op's 'index' is not an integer"
        EditOpJson.decode(Json.parse("""{"op":"moveElement","node":"tags[0]"}""")).exceptionOrNull()?.message shouldBe
            "moveElement needs an 'index' integer"
        EditOpJson.decode(Json.parse("""{"op":"addElement","node":"tags","at":"middle"}""")).exceptionOrNull()?.message shouldBe
            "the op's 'at' is 'start' or 'end', not 'middle'"
    }

    test("renameKey decodes with its new key and is malformed without one") {
        EditOpJson.decode(Json.parse("""{"op":"renameKey","node":"env[\"A\"]","key":"\"B\""}""")).getOrThrow() shouldBe
            EditOp(EditOpKind.RENAME_KEY, "env[\"A\"]", key = "\"B\"")
        EditOpJson.decode(Json.parse("""{"op":"renameKey","node":"env[\"A\"]"}""")).exceptionOrNull()?.message shouldBe
            "renameKey needs a 'key' string"
    }

    test("addElement takes an index to add after, but not with 'at'") {
        EditOpJson.decode(Json.parse("""{"op":"addElement","node":"tags","literal":"\"a\"","index":1}""")).getOrThrow() shouldBe
            EditOp(EditOpKind.ADD_ELEMENT, "tags", "\"a\"", index = 1)
        EditOpJson.decode(Json.parse("""{"op":"addElement","node":"tags","at":"end","index":1}""")).exceptionOrNull()?.message shouldBe
            "addElement takes 'at' or 'index', not both"
    }

    test("a plan's dropped names travel only when set") {
        val plan = EditPlan.Planned("Switch to Library", listOf(TextEdit(0, 3, "lib")), "", dropped = listOf("port", "fast"))
        EditOpJson.encode(plan)["dropped"] shouldBe Json.parse("""["port","fast"]""")
        EditOpJson.decodePlan(Json.parse(EditOpJson.encode(plan).render())) shouldBe plan
        EditOpJson.encode(plan.copy(dropped = emptyList()))["dropped"] shouldBe Json.parse("[]")
        EditOpJson.encode(plan.copy(dropped = null))["dropped"] shouldBe null
    }

    test("a plan's added names travel only when set, after the dropped ones") {
        val plan = EditPlan.Planned("Switch place to Coords", listOf(TextEdit(0, 3, "{}")), "place", dropped = listOf("street"), added = listOf("lat", "lon"))
        EditOpJson.encode(plan) shouldBe Json.parse(
            """{"label":"Switch place to Coords","edits":[{"range":[0,3],"newText":"{}"}],"select":"place","dropped":["street"],"added":["lat","lon"]}""",
        )
        EditOpJson.decodePlan(Json.parse(EditOpJson.encode(plan).render())) shouldBe plan
        EditOpJson.encode(plan.copy(added = emptyList()))["added"] shouldBe Json.parse("[]")
        EditOpJson.encode(plan.copy(added = null))["added"] shouldBe null
    }

    test("a plan renders ranges as two-element arrays and survives a round trip") {
        val plan = EditPlan.Planned("Set Port", listOf(TextEdit(10, 14, "9090"), TextEdit(20, 20, "\n  a 1")), "port")
        EditOpJson.encode(plan) shouldBe Json.parse(
            """{"label":"Set Port","edits":[{"range":[10,14],"newText":"9090"},{"range":[20,20],"newText":"\n  a 1"}],"select":"port"}""",
        )
        EditOpJson.decodePlan(Json.parse(EditOpJson.encode(plan).render())) shouldBe plan
    }
})
