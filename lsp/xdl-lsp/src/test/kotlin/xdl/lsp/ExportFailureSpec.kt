package xdl.lsp

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException
import org.eclipse.lsp4j.jsonrpc.messages.ResponseErrorCode
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import xdl.lsp.support.fixtureWithSchema
import xdl.lsp.support.uriOf

/**
 * The failure channel of the JSON exports ([ExportFailure]). A degraded export completes the
 * `workspace/executeCommand` request with a [ResponseErrorException], and with no payload.
 *
 * The tests of a missing argument run over [ExplainCommands.JSON_EXPORTS], so that a new export verb is checked with
 * no change to this spec.
 */
class ExportFailureSpec : FunSpec({

    val schema = """
        root JavaLibrary {
          javaLib {
            name: String
          }
        }
    """.trimIndent() + "\n"

    /** The error that [future] failed with. Fails the test when the command answered with a result. */
    fun errorOf(future: CompletableFuture<Any?>): org.eclipse.lsp4j.jsonrpc.messages.ResponseError {
        val thrown = runCatching { future.get() }.exceptionOrNull()
        withClue("expected a failed future, but the command answered with: ${runCatching { future.get() }.getOrNull()}") {
            (thrown is ExecutionException) shouldBe true
        }
        return thrown!!.cause.shouldBeInstanceOf<ResponseErrorException>().responseError
    }

    test("every JSON export reports a missing argument on the failure channel") {
        val (fx, _) = fixtureWithSchema(schema)

        for (command in ExplainCommands.JSON_EXPORTS) {
            withClue(command) {
                val error = errorOf(fx.coordinator.executeCommand(command, emptyList()))
                error.code shouldBe ResponseErrorCode.InvalidParams.value
                error.message shouldContain "missing"
                // The client prints the message, and `data` stays empty (see `ExportFailure`).
                error.data shouldBe null
            }
        }
    }

    test("an export needing a tree reports 'no effective definition' on the failure channel") {
        // Deliberate: the test leaves out `xdl.catalogJson` and `xdl.listScriptsJson`, which read no tree. A document
        // with no tree is not a degraded case for them.
        val (fx, ws) = fixtureWithSchema(schema)
        val uri = uriOf(File(ws, "nodef.gradle.xdl"))
        // No root has the block name `notARoot`, so the document has no effective definition.
        fx.open(uri, "notARoot {\n}\n")
        fx.awaitIdle()

        for (command in listOf(ExplainCommands.EFFECTIVE_JSON, ExplainCommands.CONTRIBUTIONS_JSON)) {
            withClue(command) {
                val error = errorOf(fx.coordinator.executeCommand(command, listOf(uri)))
                error.code shouldBe ResponseErrorCode.RequestFailed.value
                error.message shouldBe "no effective definition for this document"
                error.data shouldBe null
            }
        }
    }

    test("a degraded export yields no payload — nothing for the format gate to miss") {
        // Every result of an export carries the format marker, and a failure carries no payload (see `ExportFailure`).
        val (fx, _) = fixtureWithSchema(schema)

        for (command in ExplainCommands.JSON_EXPORTS) {
            withClue(command) {
                val result = runCatching { fx.coordinator.executeCommand(command, emptyList()).get() }
                result.isFailure shouldBe true
                result.getOrNull() shouldBe null
            }
        }
    }
})
