package xdl.lsp.planner

import com.google.gson.JsonParser
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException
import org.eclipse.lsp4j.jsonrpc.messages.ResponseError
import org.eclipse.lsp4j.jsonrpc.messages.ResponseErrorCode
import xdl.editor.model.Control
import xdl.editor.model.EditOpJson
import xdl.editor.model.EditPlan
import xdl.editor.model.HeadKind
import xdl.editor.model.NodeKind
import xdl.editor.model.NodeState
import xdl.editor.model.Plane
import xdl.editor.model.RuleTarget
import xdl.json.Json
import xdl.lsp.extension.ExtensionFailure
import xdl.lsp.extension.ExtensionPayloads
import xdl.lsp.support.ExtensionFixture
import xdl.lsp.support.ExtensionFixture.Companion.uriOf
import java.io.File
import java.util.concurrent.ExecutionException

/**
 * The command [PlannerCommands.PLAN_EDIT] (`docs/specs/visual-editor-edits.md` §1): the hash of the text that it
 * checks, its failures, and the next model after a client applies its edits. The plans follow the rules of
 * [xdl.editor.EditPlanner], and this spec tests only the command.
 */
class PlanEditCommandSpec : FunSpec({

    val schema = """
        root JavaLibrary {
          javaLib {
            /// # Name
            name: String
            version: String?
          }
        }
    """.trimIndent() + "\n"

    fun ExtensionFixture.planEdit(uri: String, textSha: String, op: Any): Json.Obj =
        Json.parse(executeCommand(PlannerCommands.PLAN_EDIT, listOf(uri, textSha, op)).get() as String) as Json.Obj

    fun errorOf(block: () -> Any?): ResponseError {
        val error = shouldThrow<ExecutionException> { block() }
        return (error.cause as ResponseErrorException).responseError
    }

    /** [source] with the edits of [plan] applied as a client applies them (`docs/specs/visual-editor-edits.md` §1). */
    fun applied(source: String, plan: EditPlan.Planned) = plan.edits.sortedByDescending { it.start }
        .fold(source) { acc, e -> acc.substring(0, e.start) + e.newText + acc.substring(e.end) }

    val text = "javaLib {\n  name \"app\"\n}\n"

    test("the editor model carries the hash of the text it describes") {
        val (fx, ws) = fixture(schema, withDefaultsHost = false)
        val uri = uriOf(File(ws, "app.gradle.xdl"))
        fx.open(uri, text)
        fx.editorModel(uri).textSha shouldBe sha256(text)
    }

    test("an empty file's model offers its roots, and a start fills it in") {
        val (fx, ws) = fixture(schema, withDefaultsHost = false)
        val uri = uriOf(File(ws, "app.gradle.xdl"))
        fx.open(uri, "")
        val model = fx.editorModel(uri)
        model.root shouldBe null
        model.roots.map { it.spelling } shouldBe listOf("javaLib")

        val plan = EditOpJson.decodePlan(fx.planEdit(uri, model.textSha!!, """{"op":"switchRoot","node":"","root":"javaLib"}"""))
        plan.label shouldBe "Start with javaLib"
        plan.dropped shouldBe emptyList()
        plan.added shouldBe listOf("name")
        val started = plan.edits.single().newText
        started shouldBe "javaLib {}\n"
        fx.change(uri, started, version = 2)
        fx.editorModel(uri).root!!.name shouldBe "javaLib"
    }

    test("a plan applied by the client shows the change in the next model") {
        val (fx, ws) = fixture(schema, withDefaultsHost = false)
        val uri = uriOf(File(ws, "app.gradle.xdl"))
        fx.open(uri, text)
        val sha = fx.editorModel(uri).textSha!!

        val json = fx.planEdit(uri, sha, """{"op":"set","node":"version","literal":"\"1.0\""}""")
        json["format"]?.intOrNull() shouldBe ExtensionPayloads.EXPORT_FORMAT
        json["textSha"]?.stringOrNull() shouldBe sha
        val plan = EditOpJson.decodePlan(json)
        plan.label shouldBe "Set version"
        plan.select shouldBe "version"

        val edited = applied(text, plan)
        edited shouldBe "javaLib {\n  name \"app\"\n  version \"1.0\"\n}\n"
        fx.change(uri, edited, version = 2)
        val model = fx.editorModel(uri)
        model.textSha shouldBe sha256(edited)
        val version = model.root!!.children.single { it.id == "version" }
        version.state shouldBe NodeState.SET_HERE
        version.value shouldBe "\"1.0\""
    }

    test("the op may arrive as a parsed object") {
        val (fx, ws) = fixture(schema, withDefaultsHost = false)
        val uri = uriOf(File(ws, "app.gradle.xdl"))
        fx.open(uri, text)
        val sha = fx.editorModel(uri).textSha!!
        val op = JsonParser.parseString("""{"op":"reset","node":"name"}""")
        val plan = EditOpJson.decodePlan(fx.planEdit(uri, sha, op))
        plan.label shouldBe "Reset Name"
    }

    test("a stale hash is refused as ContentModified") {
        val (fx, ws) = fixture(schema, withDefaultsHost = false)
        val uri = uriOf(File(ws, "app.gradle.xdl"))
        fx.open(uri, text)
        val stale = fx.editorModel(uri).textSha!!
        fx.change(uri, "javaLib {\n  name \"lib\"\n}\n", version = 2)

        val error = errorOf { fx.planEdit(uri, stale, """{"op":"reset","node":"name"}""") }
        error.code shouldBe ResponseErrorCode.ContentModified.value
        error.message shouldContain "changed"
    }

    test("a refused plan fails the request with the planner's reason, marked as a refusal") {
        val (fx, ws) = fixture(schema, withDefaultsHost = false)
        val uri = uriOf(File(ws, "app.gradle.xdl"))
        fx.open(uri, text)
        val sha = fx.editorModel(uri).textSha!!

        val error = errorOf { fx.planEdit(uri, sha, """{"op":"add","node":"name"}""") }
        error.code shouldBe ResponseErrorCode.RequestFailed.value
        error.message shouldBe "'name' is already written in this document"
        error.data shouldBe ExtensionFailure.REFUSED
    }

    context("structure edits") {
        // The ops of `docs/specs/visual-editor-edits.md` §6.
        val structureSchema = """
            /// # Coordinates
            record Coords {
              lat: Float
              lon: Float
            }

            type Place = Coords | String

            /// # Application
            root App {
              app {
                name: String?
                place: Place?
                port: Int?
              }
            }

            /// # Library
            root Lib {
              lib {
                name: String?
              }
            }
        """.trimIndent() + "\n"

        test("the model carries the switchable roots and a union node's branch") {
            val (fx, ws) = fixture(structureSchema, withDefaultsHost = false)
            val uri = uriOf(File(ws, "app.gradle.xdl"))
            fx.open(uri, "app {\n  place \"home\"\n}\n")
            val model = fx.editorModel(uri)
            model.roots.map { it.spelling to it.displayName }.filter { it.first in setOf("app", "lib") } shouldBe
                listOf("app" to "Application", "lib" to "Library")
            val place = model.root!!.children.single { it.id == "place" }
            place.branch shouldBe "String"
            (place.type.control as Control.Union).branches.map { it.label to it.displayName } shouldBe
                listOf("Coords" to "Coordinates", "String" to null)
        }

        test("switchBranch plans a value of the new branch") {
            val (fx, ws) = fixture(structureSchema, withDefaultsHost = false)
            val uri = uriOf(File(ws, "app.gradle.xdl"))
            val source = "app {\n  place \"home\"\n}\n"
            fx.open(uri, source)
            val sha = fx.editorModel(uri).textSha!!

            val json = fx.planEdit(uri, sha, """{"op":"switchBranch","node":"place","branch":"Coords"}""")
            val plan = EditOpJson.decodePlan(json)
            // The string that the record branch cannot reuse, and the required properties that the new value leaves
            // unwritten (`docs/specs/visual-editor-edits.md` §6.2, "Branch switch and reuse").
            plan.dropped shouldBe listOf("\"home\"")
            plan.added shouldBe listOf("lat", "lon")
            plan.label shouldBe "Switch place to Coordinates"
            val edited = applied(source, plan)
            edited shouldBe "app {\n  place {}\n}\n"
            fx.change(uri, edited, version = 2)
            fx.editorModel(uri).root!!.children.single { it.id == "place" }.branch shouldBe "Coords"
        }

        test("switchRoot answers the dropped names beside the edits") {
            val (fx, ws) = fixture(structureSchema, withDefaultsHost = false)
            val uri = uriOf(File(ws, "app.gradle.xdl"))
            val source = "app {\n  name \"x\"\n  port 8080\n}\n"
            fx.open(uri, source)
            val sha = fx.editorModel(uri).textSha!!

            val json = fx.planEdit(uri, sha, """{"op":"switchRoot","node":"","root":"lib"}""")
            json["textSha"]?.stringOrNull() shouldBe sha
            val plan = EditOpJson.decodePlan(json)
            plan.label shouldBe "Switch to Library"
            plan.dropped shouldBe listOf("port")
            plan.added shouldBe emptyList()
            plan.select shouldBe ""
            val edited = applied(source, plan)
            edited shouldBe "lib {\n  name \"x\"\n}\n"
        }

        test("a structure edit the planner refuses fails with its reason") {
            val (fx, ws) = fixture(structureSchema, withDefaultsHost = false)
            val uri = uriOf(File(ws, "app.gradle.xdl"))
            fx.open(uri, "app {}\n")
            val sha = fx.editorModel(uri).textSha!!
            val error = errorOf { fx.planEdit(uri, sha, """{"op":"switchRoot","node":"","root":"app"}""") }
            error.code shouldBe ResponseErrorCode.RequestFailed.value
            error.message shouldBe "the document's root is already 'app'"
        }
    }

    context("container ops") {
        // The ops of `docs/specs/visual-editor-edits.md` §7.
        val containerSchema = """
            root App {
              app {
                tags: [String]?
                env: [String: String]?
              }
            }
        """.trimIndent() + "\n"

        test("the model carries an element's plane and what can be done to it") {
            val (fx, ws) = fixture(containerSchema, withDefaultsHost = false)
            val uri = uriOf(File(ws, "app.gradle.xdl"))
            fx.open(uri, "app {\n  tags { prepend [\"a\"], append [\"b\"] }\n}\n")
            val tags = fx.editorModel(uri).root!!.children.single { it.id == "tags" }
            tags.children.map { Triple(it.id, it.plane, it.removable) } shouldBe listOf(
                Triple("tags[0]", Plane.PREPEND, true),
                Triple("tags[1]", Plane.APPEND, true),
            )
        }

        test("addElement and moveElement plan edits whose result the next model shows") {
            val (fx, ws) = fixture(containerSchema, withDefaultsHost = false)
            val uri = uriOf(File(ws, "app.gradle.xdl"))
            val source = "app {\n  tags [\"a\"]\n}\n"
            fx.open(uri, source)
            val sha = fx.editorModel(uri).textSha!!

            val add = EditOpJson.decodePlan(fx.planEdit(uri, sha, """{"op":"addElement","node":"tags","literal":"\"b\""}"""))
            add.select shouldBe "tags[1]"
            val added = applied(source, add)
            added shouldBe "app {\n  tags [\"a\", \"b\"]\n}\n"
            fx.change(uri, added, version = 2)
            val model = fx.editorModel(uri)
            model.root!!.children.single { it.id == "tags" }.children.map { it.value } shouldBe listOf("\"a\"", "\"b\"")

            // The op as an object, whose `index` is a JSON number.
            val op = JsonParser.parseString("""{"op":"moveElement","node":"tags[1]","index":0}""")
            val move = EditOpJson.decodePlan(fx.planEdit(uri, model.textSha!!, op))
            move.select shouldBe "tags[0]"
            applied(added, move) shouldBe "app {\n  tags [\"b\", \"a\"]\n}\n"
        }

        test("addEntry refuses a duplicate key with the planner's reason") {
            val (fx, ws) = fixture(containerSchema, withDefaultsHost = false)
            val uri = uriOf(File(ws, "app.gradle.xdl"))
            fx.open(uri, "app {\n  env [\"A\": \"1\"]\n}\n")
            val sha = fx.editorModel(uri).textSha!!
            val error = errorOf { fx.planEdit(uri, sha, """{"op":"addEntry","node":"env","key":"\"A\"","literal":"\"2\""}""") }
            error.code shouldBe ResponseErrorCode.RequestFailed.value
            error.message shouldBe "'env' already has the key \"A\"; set it instead"
            errorOf { fx.planEdit(uri, sha, """{"op":"addEntry","node":"env"}""") }.code shouldBe ResponseErrorCode.InvalidParams.value
        }
    }

    test("a malformed op or missing arguments fail as InvalidParams") {
        val (fx, ws) = fixture(schema, withDefaultsHost = false)
        val uri = uriOf(File(ws, "app.gradle.xdl"))
        fx.open(uri, text)
        val sha = fx.editorModel(uri).textSha!!

        errorOf { fx.planEdit(uri, sha, """{"op":"rename","node":"name"}""") }.code shouldBe ResponseErrorCode.InvalidParams.value
        errorOf { fx.executeCommand(PlannerCommands.PLAN_EDIT, listOf(uri)).get() }.code shouldBe ResponseErrorCode.InvalidParams.value
    }

    context("rules and presets in a settings host") {
        // The ops of `docs/specs/visual-editor-edits.md` §8.
        val settingsSchema = """
            /// # Java library
            root JavaLibrary {
              javaLib {
                javaVersion: Int = 11
              }
            }
            trait Named { name: String? }
            root Settings {
              settings {
                defaults: [default]?
                presets: [String: default]?
              }
            }
        """.trimIndent() + "\n"

        test("a settings host shows its rules, their problems and the head choices") {
            val (fx, ws) = fixture(settingsSchema, bootstrap = DESCRIPTOR_BOOTSTRAP)
            val uri = uriOf(File(ws, "settings.gradle.xdl"))
            fx.open(uri, "settings {\n  defaults [\n    javaLib { javaVersion 17 }\n    nope {}\n  ]\n  presets [quick: javaLib {}]\n}\n")
            val root = fx.editorModel(uri).root!!
            val defaults = root.children.single { it.id == "defaults" }
            defaults.ruleSlot shouldBe true
            (defaults.heads.map { it.spelling }.contains("javaLib")) shouldBe true
            val (good, bad) = defaults.children
            good.kind shouldBe NodeKind.RULE
            good.rule!!.target shouldBe RuleTarget(HeadKind.ROOT, "JavaLibrary")
            good.rule!!.headDisplayName shouldBe "Java library"
            good.children.single { it.name == "javaVersion" }.value shouldBe "17"
            bad.rule!!.target shouldBe null
            // The message of the defaults composer; see `shownModel` in `PlannerServerExtension.kt`.
            bad.diagnostics.single() shouldContain "nope"
            val presets = root.children.single { it.id == "presets" }
            presets.heads.single { it.kind == HeadKind.PRESET }.spelling shouldBe "quick"
        }

        test("addRule and addPreset plan against the settings host") {
            val (fx, ws) = fixture(settingsSchema, bootstrap = DESCRIPTOR_BOOTSTRAP)
            val uri = uriOf(File(ws, "settings.gradle.xdl"))
            val text = "settings {\n  presets [quick: javaLib {}]\n}\n"
            fx.open(uri, text)
            val sha = fx.editorModel(uri).textSha!!

            val rule = EditOpJson.decodePlan(fx.planEdit(uri, sha, """{"op":"addRule","node":"defaults","head":"javaLib"}"""))
            rule.select shouldBe "defaults[0]"
            applied(text, rule) shouldBe
                "settings {\n  defaults [javaLib {}]\n  presets [quick: javaLib {}]\n}\n"

            // A head that names another preset of the composed table (`docs/specs/presets-spec.md` §17.3).
            val preset = EditOpJson.decodePlan(fx.planEdit(uri, sha, """{"op":"addPreset","node":"presets","key":"quicker","head":"quick"}"""))
            preset.select shouldBe "presets[\"quicker\"]"
            errorOf { fx.planEdit(uri, sha, """{"op":"addRule","node":"defaults","head":"Named & Named"}""") }.message shouldBe
                "'Named & Named' repeats 'Named'; '&' is idempotent, so each trait may appear once"
            errorOf { fx.planEdit(uri, sha, """{"op":"addRule","node":"defaults"}""") }.code shouldBe ResponseErrorCode.InvalidParams.value
        }
    }

    context("presets in use") {
        // The ops of `docs/specs/visual-editor-edits.md` §9.

        test("applyPreset and clearPreset plan against the host's presets (visual-editor-edits.md §9)") {
            val (fx, ws) = fixture(PRESET_SCHEMA, bootstrap = DESCRIPTOR_BOOTSTRAP)
            fx.open(uriOf(File(ws, "settings.gradle.xdl")), PRESET_SETTINGS)
            val uri = uriOf(File(ws, "app.gradle.xdl"))
            val before = "app {\n  port 1\n}\n"
            fx.open(uri, before)
            fx.awaitIdle()

            val sha = fx.editorModel(uri).textSha!!
            val answer = fx.planEdit(uri, sha, """{"op":"applyPreset","node":"hot","preset":"quick"}""")
            answer["dropped"] shouldBe Json.Arr(emptyList())
            val activated = applied(before, EditOpJson.decodePlan(answer))
            activated shouldBe "app {\n  port 1\n  quick {}\n}\n"

            fx.change(uri, activated, version = 2)
            fx.awaitIdle()
            val cleared = EditOpJson.decodePlan(fx.planEdit(uri, fx.editorModel(uri).textSha!!, """{"op":"clearPreset","node":"hot"}"""))
            cleared.label shouldBe "Clear preset quick from hot"
            applied(activated, cleared) shouldBe "app {\n  port 1\n  hot {\n    interval 1\n  }\n}\n"
        }

        test("applyPreset refuses a preset of another head kind, and needs a preset") {
            val (fx, ws) = fixture(PRESET_SCHEMA, bootstrap = DESCRIPTOR_BOOTSTRAP)
            fx.open(uriOf(File(ws, "settings.gradle.xdl")), PRESET_SETTINGS)
            val uri = uriOf(File(ws, "app.gradle.xdl"))
            fx.open(uri, "app {}\n")
            fx.awaitIdle()
            val sha = fx.editorModel(uri).textSha!!

            val error = errorOf { fx.planEdit(uri, sha, """{"op":"applyPreset","node":"res","preset":"quick"}""") }
            error.code shouldBe ResponseErrorCode.RequestFailed.value
            error.message shouldBe "preset 'quick' targets extension hot, not 'res'"
            errorOf { fx.planEdit(uri, sha, """{"op":"applyPreset","node":"res"}""") }.code shouldBe ResponseErrorCode.InvalidParams.value
        }
    }
})
