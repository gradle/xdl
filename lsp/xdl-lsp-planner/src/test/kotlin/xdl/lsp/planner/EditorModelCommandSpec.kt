package xdl.lsp.planner

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import java.io.File
import java.util.concurrent.ExecutionException
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException
import io.kotest.assertions.throwables.shouldThrow
import xdl.editor.model.EditorModelJson
import xdl.editor.model.ModelState
import xdl.editor.model.NodeState
import xdl.json.Json
import xdl.lsp.extension.ExtensionPayloads
import xdl.lsp.support.ExtensionFixture
import xdl.lsp.support.ExtensionFixture.Companion.uriOf

/**
 * The command [PlannerCommands.EDITOR_MODEL] (`docs/specs/visual-editor-model.md` §3): its routing to the document,
 * its format marker and its failures. The tests also assert the docs and the presets that the model reads from the
 * universe and from the defaults host. A test asserts the feature that the planner announces
 * (`docs/specs/language-server.md` §7.3). The content of the model follows the rules of
 * [xdl.editor.EditorModelBuilder], and this spec tests only the command.
 */
class EditorModelCommandSpec : FunSpec({

    val schema = """
        /// # Java library
        root JavaLibrary {
          javaLib {
            /// # Name
            /// The published artifact name.
            name: String
            version: String?
          }
        }
    """.trimIndent() + "\n"

    fun ExtensionFixture.editorModelText(uri: String): String =
        executeCommand(PlannerCommands.EDITOR_MODEL, listOf(uri)).get() as String

    test("the server with the planner announces the feature of its commands") {
        val (fx, _) = fixture(schema, withDefaultsHost = false)
        fx.features shouldBe mapOf("editPlanner" to 1)
    }

    test("the model of an open config, format-marked and decodable") {
        val (fx, ws) = fixture(schema, withDefaultsHost = false)
        val uri = uriOf(File(ws, "app.gradle.xdl"))
        fx.open(uri, "javaLib {\n  name \"app\"\n}\n")

        val json = Json.parse(fx.editorModelText(uri)) as Json.Obj
        json["format"]?.intOrNull() shouldBe ExtensionPayloads.EXPORT_FORMAT

        val model = EditorModelJson.decode(json)
        model.state shouldBe ModelState.CURRENT
        val root = model.root!!
        root.name shouldBe "javaLib"
        root.displayName shouldBe "Java library"
        val name = root.children.single { it.name == "name" }
        name.state shouldBe NodeState.SET_HERE
        name.value shouldBe "\"app\""
        name.displayName shouldBe "Name"
        name.summary shouldBe "The published artifact name."
        name.writtenValue shouldNotBe null
        root.children.single { it.name == "version" }.state shouldBe NodeState.NOT_SET
    }

    test("a document with no definition answers NO_DEFINITION") {
        val (fx, ws) = fixture(schema, withDefaultsHost = false)
        val uri = uriOf(File(ws, "app.gradle.xdl"))
        fx.open(uri, "")

        fx.editorModel(uri).state shouldBe ModelState.NO_DEFINITION
    }

    test("a missing argument fails the request") {
        val (fx, _) = fixture(schema, withDefaultsHost = false)
        val error = shouldThrow<ExecutionException> {
            fx.executeCommand(PlannerCommands.EDITOR_MODEL, emptyList()).get()
        }
        (error.cause is ResponseErrorException) shouldBe true
    }

    test("the settings host's presets are offered at their positions (visual-editor-model.md §9)") {
        val (fx, ws) = fixture(PRESET_SCHEMA, bootstrap = DESCRIPTOR_BOOTSTRAP)
        fx.open(uriOf(File(ws, "settings.gradle.xdl")), PRESET_SETTINGS)
        val uri = uriOf(File(ws, "app.gradle.xdl"))
        fx.open(uri, "fast {\n  res big {}\n}\n")
        fx.awaitIdle()

        val model = fx.editorModel(uri)
        model.rootPresets.map { it.name to it.displayName } shouldBe listOf("fast" to "Fast app")
        val root = model.root!!
        root.presetApplied shouldBe "fast"
        root.children.single { it.id == "port" }.source?.preset shouldBe "fast"
        val res = root.children.single { it.id == "res" }
        res.presets.map { it.name } shouldBe listOf("big")
        res.presetApplied shouldBe "big"
        root.children.single { it.id == "hot" }.presets.map { it.name } shouldBe listOf("quick")
    }

    test("a value inherited through a preset names the preset its definition invokes, from another document") {
        val (fx, ws) = fixture(PRESET_SCHEMA, bootstrap = DESCRIPTOR_BOOTSTRAP)
        // `bigApp` overrides every leaf `big` gives, so only the text of its definition names `big`.
        fx.open(uriOf(File(ws, "settings.gradle.xdl")), "settings {\n  presets [\n    big: Res { cpu 8 }\n    bigApp: app { res big { cpu 9 } }\n  ]\n}\n")
        val uri = uriOf(File(ws, "app.gradle.xdl"))
        fx.open(uri, "bigApp {}\n")
        fx.awaitIdle()

        val res = fx.editorModel(uri).root!!.children.single { it.id == "res" }
        res.state shouldBe NodeState.INHERITED
        res.presetApplied shouldBe null
        res.invokedPreset?.name shouldBe "big"
        res.children.single { it.id == "res.cpu" }.value shouldBe "9"
    }
})
