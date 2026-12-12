package xdl.lsp.client

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldStartWith
import xdl.lsp.support.WebAppFixture
import xdl.lsp.support.shortSocketDir
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * The structured-edit verbs `model`, `edit` and `undo` (`docs/specs/edit-planner-for-agents.md` §4.3), run from the
 * installed client against the installed server, whose image carries the edit planner. The tests assert what the
 * client writes and prints, and its exit codes for a refusal and for a stale text.
 */
class StructuredEditSpec : FunSpec({

    val enabled = serverBinary != null && clientBinary != null
    val scratch = mutableListOf<File>()

    afterSpec {
        scratch.forEach { dir -> dir.walkBottomUp().forEach { runCatching { it.delete() } } }
    }

    /**
     * Runs [body] with a workspace that holds the WebApp schema and `good.xdl`, which an installed server serves, and
     * with a runner of the installed client.
     */
    fun withServer(body: (ws: File, run: (List<String>) -> ClientRun) -> Unit) {
        val ws = WebAppFixture.writeWorkspace(createTempDirectory().also { scratch += it })
        val socketDir = shortSocketDir().also { scratch += it }
        val socket = SocketPath.forKey(keyOf(ws), socketEnv(socketDir))
        val serverLog = File(socketDir, "server.log")
        val server = ProcessBuilder(serverBinary!!.absolutePath, "--socket", socket.toString())
            .redirectOutput(ProcessBuilder.Redirect.appendTo(serverLog))
            .redirectError(ProcessBuilder.Redirect.appendTo(serverLog))
            .start()
        try {
            awaitSocket(socket.toFile(), serverLog = serverLog)
            body(ws) { args -> runClientBinary(args, socketDir) }
        } finally {
            destroyTree(server)
            server.waitFor(10, TimeUnit.SECONDS)
        }
    }

    fun sha256(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    val setPort = """{"op": "set", "node": "port", "literal": "9090"}"""

    test("model --dump prints the hash of the text and the model as text").config(enabled = enabled) {
        withServer { ws, run ->
            val (code, out) = run(listOf("model", "--root", ws.path, "--dump", File(ws, "good.xdl").path))
            code shouldBe 0
            out shouldStartWith "textSha ${sha256(WebAppFixture.goodConfig)}\n"
            out shouldContain "port"
        }
    }

    test("model prints the JSON model, behind the format gate").config(enabled = enabled) {
        withServer { ws, run ->
            val (code, out) = run(listOf("model", "--root", ws.path, File(ws, "good.xdl").path))
            code shouldBe 0
            Json.formatOf(out) shouldBe Json.EXPORT_FORMAT
        }
    }

    test("edit writes the planned text and prints the answer without the edits").config(enabled = enabled) {
        withServer { ws, run ->
            val file = File(ws, "good.xdl")
            val (code, out, err) = run(listOf("edit", "--root", ws.path, file.path, setPort))
            code shouldBe 0
            file.readText() shouldContain "port 9090"
            out shouldContain "\"written\": true"
            out shouldContain "\"resultSha\": \"${sha256(file.readText())}\""
            out.contains("\"edits\"") shouldBe false
            err shouldBe ""
        }
    }

    test("edit takes its options before the verb, and the textSha before or after the ops").config(enabled = enabled) {
        withServer { ws, run ->
            val file = File(ws, "good.xdl")
            val (code, _) = run(listOf("--root", ws.path, "edit", file.path, setPort, sha256(file.readText())))
            code shouldBe 0
            file.readText() shouldContain "port 9090"
        }
    }

    test("edit --dry-run writes nothing and prints the edits").config(enabled = enabled) {
        withServer { ws, run ->
            val file = File(ws, "good.xdl")
            val (code, out) = run(listOf("edit", "--root", ws.path, "--dry-run", file.path, setPort))
            code shouldBe 0
            file.readText() shouldBe WebAppFixture.goodConfig
            out shouldContain "\"written\": false"
            out shouldContain "\"edits\""
        }
    }

    test("a refused edit exits 3 with the reason on stderr and writes nothing").config(enabled = enabled) {
        withServer { ws, run ->
            val file = File(ws, "good.xdl")
            val (code, out, err) = run(listOf("edit", "--root", ws.path, file.path, """{"op": "set", "node": "port", "literal": "\"x\""}"""))
            code shouldBe 3
            out shouldBe ""
            err shouldStartWith "xdl-lsp-client: "
            file.readText() shouldBe WebAppFixture.goodConfig
        }
    }

    test("an edit against a textSha the file no longer has exits 4 and writes nothing").config(enabled = enabled) {
        withServer { ws, run ->
            val file = File(ws, "good.xdl")
            val (code, _, err) = run(listOf("edit", "--root", ws.path, file.path, sha256("another text"), setPort))
            code shouldBe 4
            err shouldContain "changed"
            file.readText() shouldBe WebAppFixture.goodConfig
        }
    }

    test("undo puts the file back as it was before the edit").config(enabled = enabled) {
        withServer { ws, run ->
            val file = File(ws, "good.xdl")
            run(listOf("edit", "--root", ws.path, file.path, setPort)).code shouldBe 0
            val (code, out) = run(listOf("undo", "--root", ws.path, file.path, sha256(file.readText())))
            code shouldBe 0
            out shouldContain "\"restored\": true"
            file.readText() shouldBe WebAppFixture.goodConfig
        }
    }

    test("undo exits 4 and restores nothing once the file has changed after the edit").config(enabled = enabled) {
        withServer { ws, run ->
            val file = File(ws, "good.xdl")
            run(listOf("edit", "--root", ws.path, file.path, setPort)).code shouldBe 0
            val resultSha = sha256(file.readText())
            file.appendText("// a change of the user\n")
            run(listOf("undo", "--root", ws.path, file.path, resultSha)).code shouldBe 4
            file.readText() shouldContain "a change of the user"
        }
    }
})
