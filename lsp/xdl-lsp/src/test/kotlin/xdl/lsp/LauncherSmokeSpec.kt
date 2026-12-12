package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import org.eclipse.lsp4j.DidOpenTextDocumentParams
import org.eclipse.lsp4j.InitializeParams
import org.eclipse.lsp4j.InitializedParams
import org.eclipse.lsp4j.TextDocumentItem
import org.eclipse.lsp4j.launch.LSPLauncher
import org.junit.jupiter.api.Assumptions
import xdl.lsp.support.InProcessClient
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * One JSON-RPC exchange with the server through its installed launcher, `bin/xdl-lsp`, which the in-process tests of
 * the other specs do not run. A fault of the launcher script, of the classpath or of the framing on standard input
 * and output fails this spec.
 *
 * The test is skipped when the launcher is not executable, as when `installDist` has not run.
 */
class LauncherSmokeSpec : FunSpec({

    test("launcher boots and answers initialize + didOpen with diagnostics") {
        val isWindows = System.getProperty("os.name").startsWith("Windows", ignoreCase = true)
        val launcher = if (isWindows) {
            File("build/install/xdl-lsp/bin/xdl-lsp.bat")
        } else {
            File("build/install/xdl-lsp/bin/xdl-lsp")
        }
        Assumptions.assumeTrue(launcher.canExecute()) {
            "launcher not built; expected ${launcher.absolutePath}. Run :xdl-lsp:installDist."
        }

        val process = ProcessBuilder(launcher.absolutePath)
            .redirectError(ProcessBuilder.Redirect.INHERIT)
            .start()

        try {
            val client = InProcessClient()
            val launcherObj = LSPLauncher.createClientLauncher(
                client,
                process.inputStream,
                process.outputStream,
            )
            launcherObj.startListening()
            val server = launcherObj.remoteProxy

            server.initialize(
                InitializeParams().apply {
                    processId = ProcessHandle.current().pid().toInt()
                }
            ).get(10, TimeUnit.SECONDS)
            server.initialized(InitializedParams())

            val uri = "file:///broken.xdl"
            server.textDocumentService.didOpen(
                DidOpenTextDocumentParams(
                    TextDocumentItem(uri, "xdl", 1, "foo {\n  x = 1\n}\n")
                )
            )

            val diags = client.awaitPublishCount(uri, 1, timeoutMillis = 10_000)
            diags.size shouldBe 1
            diags.single().source shouldBe "xdl-parse"

            server.shutdown().get(5, TimeUnit.SECONDS)
            server.exit()

            val exited = process.waitFor(10, TimeUnit.SECONDS)
            exited shouldBe true
            process.exitValue() shouldBe 0
        } finally {
            if (process.isAlive) process.destroyForcibly()
        }
    }
})
