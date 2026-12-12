package xdl.lsp.client

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith
import java.io.File

/**
 * The byte comparison of the two copies of `ChannelStreams`, whose `package` line is the only allowed
 * difference. Why the file is a twin, and how to change it, is in its doc comment.
 *
 * The spec is in `:xdl-lsp-client`, which depends on `:xdl-lsp`. An edit to either copy runs it; see
 * `lsp/xdl-lsp-client/build.gradle.kts`.
 */
class ChannelStreamsTwinSpec : FunSpec({

    val repoRoot = File(System.getProperty("repoRoot") ?: error("repoRoot system property not set by the build"))
    val server = repoRoot.resolve("lsp/xdl-lsp/src/main/kotlin/xdl/lsp/ChannelStreams.kt")
    val client = repoRoot.resolve("lsp/xdl-lsp-client/src/main/kotlin/xdl/lsp/client/ChannelStreams.kt")

    fun body(file: File, packageLine: String): String {
        val text = file.readText()
        withClue("$file must declare `$packageLine`") { text shouldStartWith packageLine }
        return text.removePrefix(packageLine)
    }

    test("the two ChannelStreams copies are byte-identical apart from their package line") {
        check(server.isFile) { "missing twin: $server" }
        check(client.isFile) { "missing twin: $client" }

        withClue(
            "ChannelStreams drifted between :xdl-lsp and :xdl-lsp-client.\n" +
                "They are a deliberate byte-identical twin: copy the edited file over the other and\n" +
                "change only its `package` line.\n  server: $server\n  client: $client",
        ) {
            body(client, "package xdl.lsp.client") shouldBe body(server, "package xdl.lsp")
        }
    }
})
