package xdl.lsp.planner

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldStartWith
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException
import org.eclipse.lsp4j.jsonrpc.messages.ResponseError
import org.eclipse.lsp4j.jsonrpc.messages.ResponseErrorCode
import xdl.editor.EditBatch
import xdl.json.Json
import xdl.lsp.extension.ExtensionFailure
import xdl.lsp.extension.ExtensionPayloads
import xdl.lsp.support.ExtensionFixture
import xdl.lsp.support.ExtensionFixture.Companion.uriOf
import java.io.File
import java.util.concurrent.ExecutionException

/**
 * The commands [PlannerCommands.EDITOR_MODEL_DUMP] and [PlannerCommands.PLAN_EDITS]
 * (`docs/specs/edit-planner-for-agents.md` §4.3): their answers, and the hashes of the text before and after. The
 * tests also assert a write and a dry run, and the error of each failure. The batch follows the rules of [EditBatch],
 * and this spec tests only the commands.
 */
class PlanEditsCommandSpec : FunSpec({

    val schema = """
        record Res {
          cpu: Int = 1
        }

        root JavaLibrary {
          javaLib {
            name: String
            version: String?
            res: Res?
          }
        }
    """.trimIndent() + "\n"

    val text = "javaLib {\n  name \"app\"\n}\n"

    fun ExtensionFixture.object_(command: String, vararg arguments: Any?): Map<String, Json> =
        (Json.parse(executeCommand(command, arguments.toList()).get() as String) as Json.Obj).entries.toMap()

    fun errorOf(block: () -> Any?): ResponseError =
        (shouldThrow<ExecutionException> { block() }.cause as ResponseErrorException).responseError

    fun opened(): Pair<ExtensionFixture, String> {
        val (fx, ws) = fixture(schema, withDefaultsHost = false)
        val uri = uriOf(File(ws, "app.gradle.xdl"))
        fx.open(uri, text)
        return fx to uri
    }

    test("the dump is the model as text, with the hash of the text it describes") {
        val (fx, uri) = opened()
        val answer = fx.object_(PlannerCommands.EDITOR_MODEL_DUMP, uri)
        answer["format"] shouldBe Json.Num(ExtensionPayloads.EXPORT_FORMAT.toLong())
        answer["textSha"] shouldBe Json.Str(sha256(text))
        (answer["dump"] as Json.Str).value shouldContain "name"
    }

    test("a node argument dumps that subtree only") {
        val (fx, uri) = opened()
        val dump = (fx.object_(PlannerCommands.EDITOR_MODEL_DUMP, uri, "name")["dump"] as Json.Str).value
        dump shouldStartWith "name"
        dump.contains("version") shouldBe false
    }

    test("a node that is not in the model is an invalid argument") {
        val (fx, uri) = opened()
        errorOf { fx.executeCommand(PlannerCommands.EDITOR_MODEL_DUMP, listOf(uri, "nope")).get() }.code shouldBe
            ResponseErrorCode.InvalidParams.value
    }

    test("a write answers the edits, the hash of the result and the check") {
        val (fx, uri) = opened()
        val answer = fx.object_(PlannerCommands.PLAN_EDITS, uri, "", """{"op": "set", "node": "version", "literal": "\"1\""}""", false)
        answer["written"] shouldBe Json.Bool(true)
        answer["textSha"] shouldBe Json.Str(sha256(text))
        answer["resultSha"] shouldBe Json.Str(sha256("javaLib {\n  name \"app\"\n  version \"1\"\n}\n"))
        answer["checked"] shouldBe Json.Str(EditBatch.CHECKED)
        (answer["edits"] as Json.Arr).items.size shouldBe 1
    }

    test("a dry run answers the edits and no result hash") {
        val (fx, uri) = opened()
        val answer = fx.object_(PlannerCommands.PLAN_EDITS, uri, sha256(text), """{"op": "set", "node": "version", "literal": "\"1\""}""", true)
        answer["written"] shouldBe Json.Bool(false)
        answer.containsKey("resultSha") shouldBe false
        (answer["edits"] as Json.Arr).items.size shouldBe 1
    }

    test("an array of ops is planned in order, and an array is accepted as a list in process") {
        val (fx, uri) = opened()
        val ops = listOf(mapOf("op" to "add", "node" to "res"), mapOf("op" to "set", "node" to "\$1.cpu", "literal" to "4"))
        val answer = fx.object_(PlannerCommands.PLAN_EDITS, uri, "", ops, false)
        (answer["steps"] as Json.Arr).items.size shouldBe 2
    }

    test("a hash that is not the server's text fails as ContentModified") {
        val (fx, uri) = opened()
        errorOf {
            fx.executeCommand(PlannerCommands.PLAN_EDITS, listOf(uri, sha256("other"), """{"op": "reset", "node": "name"}""", false)).get()
        }.code shouldBe ResponseErrorCode.ContentModified.value
    }

    test("a refused batch fails as a refusal, naming the op") {
        val (fx, uri) = opened()
        val error = errorOf {
            fx.executeCommand(
                PlannerCommands.PLAN_EDITS,
                listOf(uri, "", """[{"op": "set", "node": "version", "literal": "\"1\""}, {"op": "add", "node": "name"}]""", false),
            ).get()
        }
        error.code shouldBe ResponseErrorCode.RequestFailed.value
        error.data shouldBe ExtensionFailure.REFUSED
        error.message shouldStartWith "op 2 (add name): "
    }

    test("an op that does not decode is an invalid argument, not a refusal") {
        val (fx, uri) = opened()
        val error = errorOf { fx.executeCommand(PlannerCommands.PLAN_EDITS, listOf(uri, "", """{"op": "nonsense", "node": "x"}""", false)).get() }
        error.code shouldBe ResponseErrorCode.InvalidParams.value
        error.data shouldBe null
    }
})
