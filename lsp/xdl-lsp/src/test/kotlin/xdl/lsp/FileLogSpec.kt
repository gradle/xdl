package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.io.File
import java.nio.file.Path
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * The log file of the server, [FileLog], in the parts that a reader of the file depends on: the format of a line,
 * the append across a restart, and a path that does not work, which leaves no log file and does not stop the server.
 */
class FileLogSpec : FunSpec({

    // Deliberate: the test spells the format of the timestamp again, and does not read it from `FileLog`. The format is
    // a contract with the reader of the file, and a change to it fails this test.
    val stampFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS")

    fun logPath(name: String = "xdl-lsp.log"): Path = File(tempdir(), name).toPath()

    /** The lines of [path], without the banner that each opening of the file writes. */
    fun body(path: Path): List<String> = path.toFile().readLines().drop(1)

    test("info and warn tee through LogPublisher even with no client attached") {
        val path = logPath()
        val log = FileLog.open(path)!!
        // With no client, `LogPublisher` sends no `window/logMessage`, and the file still gets the message.
        val publisher = LogPublisher(log) { null }

        publisher.info("multiverse: watched manifest changed — reloading universes")
        publisher.warn("multiverse: universe 'abc' is missing; skipped")
        log.close()

        val lines = body(path)
        lines.size shouldBe 2
        lines[0] shouldContain " INFO multiverse: watched manifest changed — reloading universes"
        lines[1] shouldContain " WARN multiverse: universe 'abc' is missing; skipped"
        // Each line opens with a local timestamp in `stampFormat`.
        for (line in lines) LocalDateTime.parse(line.substringBefore(' '), stampFormat)
    }

    test("opening writes a startup banner naming the pid, so a tail shows liveness at once") {
        val path = logPath()
        FileLog.open(path)!!.close()

        val banner = path.toFile().readLines().single()
        banner shouldContain " INFO xdl-lsp: file logging started"
        banner shouldContain "pid ${ProcessHandle.current().pid()}"
    }

    test("a multi-line message keeps its continuation lines, indented under the first") {
        val path = logPath()
        val log = FileLog.open(path)!!

        log.info("multiverse: 2 universe(s)\n  · buildScripts 'root': 1 selector(s)")
        log.close()

        val lines = body(path)
        lines.size shouldBe 2
        lines[0] shouldContain " INFO multiverse: 2 universe(s)"
        // A continuation line is indented under the timestamp, with no timestamp of its own.
        lines[1] shouldBe "      · buildScripts 'root': 1 selector(s)"
    }

    test("reopening the same path appends — a server restart continues the file") {
        val path = logPath()
        FileLog.open(path)!!.let { it.info("first run"); it.close() }
        FileLog.open(path)!!.let { it.info("second run"); it.close() }

        val text = path.toFile().readText()
        text shouldContain "first run"
        text shouldContain "second run"
        (text.indexOf("first run") < text.indexOf("second run")) shouldBe true
    }

    test("an unwritable path degrades to no sink instead of throwing") {
        // A file stands where a directory of the path would have to be.
        val blocker = File(tempdir(), "not-a-dir").apply { writeText("x") }
        FileLog.open(File(blocker, "nested/xdl-lsp.log").toPath()).shouldBeNull()
    }

    test("a nonexistent parent directory is created rather than refused") {
        val path = File(tempdir(), "nested/deeper/xdl-lsp.log").toPath()
        FileLog.open(path)!!.close()
        path.toFile().exists() shouldBe true
    }

    context("log-file resolution") {
        test("the flag wins over the environment variable") {
            FileLog.resolvePath(arrayOf("--log-file", "/tmp/flag.log")) { "/tmp/env.log" } shouldBe
                Path.of("/tmp/flag.log")
        }

        test("the environment variable serves when the flag is absent") {
            FileLog.resolvePath(arrayOf("--socket", "/tmp/s.sock")) {
                if (it == "XDL_LSP_LOG_FILE") "/tmp/env.log" else null
            } shouldBe Path.of("/tmp/env.log")
        }

        test("neither means no file logging") {
            FileLog.resolvePath(arrayOf("--socket", "/tmp/s.sock")) { null }.shouldBeNull()
        }

        test("a blank environment value is not a path") {
            FileLog.resolvePath(emptyArray()) { "  " }.shouldBeNull()
        }

        test("a dangling --log-file disables logging rather than crashing") {
            // A `--log-file` with no path does not fall back to the environment variable either.
            FileLog.resolvePath(arrayOf("--log-file")) { "/tmp/env.log" }.shouldBeNull()
        }
    }
})
