package xdl.fmt.cli

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.writeText

/** The command line of `xdl-fmt`. */
class MainSpec : FunSpec({

    context("stdin") {

        test("input formats and writes to stdout") {
            val stdout = StringBuilder()
            val stderr = StringBuilder()
            val exit = run(
                args = arrayOf("--lang", "xdl"),
                stdin = "javaLib {version 17  }\n",
                stdout = stdout,
                stderr = stderr,
            )
            exit shouldBe 0
            stdout.toString() shouldBe "javaLib { version 17 }\n"
        }

        test("--check exits 0 when input is already canonical") {
            val stdout = StringBuilder()
            val stderr = StringBuilder()
            val exit = run(
                args = arrayOf("--lang", "xdl", "--check"),
                stdin = "javaLib {\n  version 17\n}\n",
                stdout = stdout,
                stderr = stderr,
            )
            exit shouldBe 0
            stdout.toString() shouldBe ""
        }

        test("--check exits 1 when input would change") {
            val stdout = StringBuilder()
            val stderr = StringBuilder()
            val exit = run(
                args = arrayOf("--lang", "xdl", "--check"),
                stdin = "javaLib {version 17  }\n",
                stdout = stdout,
                stderr = stderr,
            )
            exit shouldBe 1
        }

        test("without --lang fails with usage error (exit 2)") {
            val stdout = StringBuilder()
            val stderr = StringBuilder()
            val exit = run(
                args = arrayOf(),
                stdin = "javaLib {version 17  }\n",
                stdout = stdout,
                stderr = stderr,
            )
            exit shouldBe 2
            stderr.toString() shouldContain "--lang is required"
        }

        test("input that does not parse prints nothing on stdout and its parse error on stderr (exit 2)") {
            val stdout = StringBuilder()
            val stderr = StringBuilder()
            val exit = run(
                args = arrayOf("--lang", "xdl"),
                stdin = BROKEN_XDL,
                stdout = stdout,
                stderr = stderr,
            )
            exit shouldBe 2
            stdout.toString() shouldBe ""
            stderr.toString() shouldBe "xdl-fmt: <stdin>:2:1: unexpected end of input; expected '}'\n"
        }

        test("--check on input that does not parse exits 2 with its parse error") {
            val stdout = StringBuilder()
            val stderr = StringBuilder()
            val exit = run(
                args = arrayOf("--lang", "xdl", "--check"),
                stdin = BROKEN_XDL,
                stdout = stdout,
                stderr = stderr,
            )
            exit shouldBe 2
            stdout.toString() shouldBe ""
            stderr.toString() shouldBe "xdl-fmt: <stdin>:2:1: unexpected end of input; expected '}'\n"
        }

        test("a line break in a parse error is written as \\r and \\n, on one line") {
            val stderr = StringBuilder()
            val exit = run(
                args = arrayOf("--lang", "xdl"),
                stdin = "javaLib { r\"a\r\nb\" }\n",
                stdout = StringBuilder(),
                stderr = stderr,
            )
            exit shouldBe 2
            stderr.toString() shouldBe "xdl-fmt: <stdin>:1:11: expected a property name, got 'r\"a\\r\\nb\"'\n"
        }
    }

    context("file") {

        test("input infers language from extension and writes to stdout") {
            val tmp = Files.createTempFile("xdl-fmt-test", ".xdl")
            tmp.writeText("javaLib {version 17  }\n")
            try {
                val stdout = StringBuilder()
                val stderr = StringBuilder()
                val exit = run(
                    args = arrayOf(tmp.toString()),
                    stdin = "",
                    stdout = stdout,
                    stderr = stderr,
                )
                exit shouldBe 0
                stdout.toString() shouldBe "javaLib { version 17 }\n"
            } finally {
                Files.deleteIfExists(tmp)
            }
        }

        test("-w rewrites in place") {
            val tmp = Files.createTempFile("xdl-fmt-test", ".xdl")
            tmp.writeText("javaLib {version 17  }\n")
            try {
                val exit = run(
                    args = arrayOf("-w", tmp.toString()),
                    stdin = "",
                    stdout = StringBuilder(),
                    stderr = StringBuilder(),
                )
                exit shouldBe 0
                Files.readString(tmp) shouldBe "javaLib { version 17 }\n"
            } finally {
                Files.deleteIfExists(tmp)
            }
        }

        test("--check on a file that would change exits 1 and lists the path") {
            val tmp = Files.createTempFile("xdl-fmt-test", ".xdl")
            tmp.writeText("javaLib {version 17  }\n")
            try {
                val stderr = StringBuilder()
                val exit = run(
                    args = arrayOf("--check", tmp.toString()),
                    stdin = "",
                    stdout = StringBuilder(),
                    stderr = stderr,
                )
                exit shouldBe 1
                stderr.toString() shouldContain tmp.toString()
            } finally {
                Files.deleteIfExists(tmp)
            }
        }

        test("with unsupported extension fails with usage error") {
            val tmp = Files.createTempFile("xdl-fmt-test", ".txt")
            tmp.writeText("anything\n")
            try {
                val stderr = StringBuilder()
                val exit = run(
                    args = arrayOf(tmp.toString()),
                    stdin = "",
                    stdout = StringBuilder(),
                    stderr = stderr,
                )
                exit shouldBe 2
                stderr.toString() shouldContain "cannot infer language"
            } finally {
                Files.deleteIfExists(tmp)
            }
        }

        test("a file that does not parse prints nothing on stdout and its parse error on stderr (exit 2)") {
            withFiles("broken.xdl" to BROKEN_XDL) { dir ->
                val broken = dir.resolve("broken.xdl")
                val stdout = StringBuilder()
                val stderr = StringBuilder()
                val exit = run(
                    args = arrayOf(broken.toString()),
                    stdin = "",
                    stdout = stdout,
                    stderr = stderr,
                )
                exit shouldBe 2
                stdout.toString() shouldBe ""
                stderr.toString() shouldBe "xdl-fmt: $broken:2:1: unexpected end of input; expected '}'\n"
            }
        }

        test("-w leaves a file that does not parse unchanged (exit 2)") {
            withFiles("broken.xdl" to BROKEN_XDL) { dir ->
                val broken = dir.resolve("broken.xdl")
                val stderr = StringBuilder()
                val exit = run(
                    args = arrayOf("-w", broken.toString()),
                    stdin = "",
                    stdout = StringBuilder(),
                    stderr = stderr,
                )
                exit shouldBe 2
                Files.readString(broken) shouldBe BROKEN_XDL
                stderr.toString() shouldBe "xdl-fmt: $broken:2:1: unexpected end of input; expected '}'\n"
            }
        }

        test("--check on a file that does not parse exits 2 with its parse error, and does not list its path") {
            withFiles("broken.xdl" to BROKEN_XDL) { dir ->
                val broken = dir.resolve("broken.xdl")
                val stderr = StringBuilder()
                val exit = run(
                    args = arrayOf("--check", broken.toString()),
                    stdin = "",
                    stdout = StringBuilder(),
                    stderr = stderr,
                )
                exit shouldBe 2
                stderr.toString() shouldBe "xdl-fmt: $broken:2:1: unexpected end of input; expected '}'\n"
            }
        }

        test("a schema that does not parse reports its parse error (exit 2)") {
            withFiles("broken.xdls" to "record A {\n  x: \n}\n") { dir ->
                val broken = dir.resolve("broken.xdls")
                val stderr = StringBuilder()
                val exit = run(
                    args = arrayOf("--check", broken.toString()),
                    stdin = "",
                    stdout = StringBuilder(),
                    stderr = stderr,
                )
                exit shouldBe 2
                stderr.toString() shouldBe "xdl-fmt: $broken:3:1: expected a type, got '}'\n"
            }
        }
    }

    context("several files") {

        test("--check reports a file that does not parse and lists a file that would change, in order (exit 2)") {
            withFiles("ok.xdl" to CANONICAL_XDL, "broken.xdl" to BROKEN_XDL, "ugly.xdl" to UGLY_XDL) { dir ->
                val broken = dir.resolve("broken.xdl")
                val ugly = dir.resolve("ugly.xdl")
                val stderr = StringBuilder()
                val exit = run(
                    args = arrayOf("--check", dir.resolve("ok.xdl").toString(), broken.toString(), ugly.toString()),
                    stdin = "",
                    stdout = StringBuilder(),
                    stderr = stderr,
                )
                exit shouldBe 2
                stderr.toString() shouldBe
                    "xdl-fmt: $broken:2:1: unexpected end of input; expected '}'\n" +
                    "$ugly\n"
            }
        }

        test("-w rewrites a file that would change and leaves a file that does not parse (exit 2)") {
            withFiles("ugly.xdl" to UGLY_XDL, "broken.xdl" to BROKEN_XDL) { dir ->
                val ugly = dir.resolve("ugly.xdl")
                val broken = dir.resolve("broken.xdl")
                val exit = run(
                    args = arrayOf("-w", ugly.toString(), broken.toString()),
                    stdin = "",
                    stdout = StringBuilder(),
                    stderr = StringBuilder(),
                )
                exit shouldBe 2
                Files.readString(ugly) shouldBe CANONICAL_XDL
                Files.readString(broken) shouldBe BROKEN_XDL
            }
        }

        test("printing leaves out a file that does not parse and prints the others (exit 2)") {
            withFiles("ugly.xdl" to UGLY_XDL, "broken.xdl" to BROKEN_XDL, "ok.xdl" to CANONICAL_XDL) { dir ->
                val stdout = StringBuilder()
                val exit = run(
                    args = arrayOf(
                        dir.resolve("ugly.xdl").toString(),
                        dir.resolve("broken.xdl").toString(),
                        dir.resolve("ok.xdl").toString(),
                    ),
                    stdin = "",
                    stdout = stdout,
                    stderr = StringBuilder(),
                )
                exit shouldBe 2
                stdout.toString() shouldBe CANONICAL_XDL + CANONICAL_XDL
            }
        }
    }

    test("--write and --check are mutually exclusive") {
        val stderr = StringBuilder()
        val exit = run(
            args = arrayOf("-w", "--check", "any.xdl"),
            stdin = "",
            stdout = StringBuilder(),
            stderr = stderr,
        )
        exit shouldBe 2
        stderr.toString() shouldContain "mutually exclusive"
    }

    test("--help prints usage and exits 0") {
        val stdout = StringBuilder()
        val exit = run(
            args = arrayOf("--help"),
            stdin = "",
            stdout = stdout,
            stderr = StringBuilder(),
        )
        exit shouldBe 0
        stdout.toString() shouldContain "Usage:"
    }
})

private const val BROKEN_XDL = "javaLib {version 17  \n"
private const val UGLY_XDL = "javaLib {version 17  }\n"

/** The canonical form of [UGLY_XDL]. */
private const val CANONICAL_XDL = "javaLib { version 17 }\n"

private fun withFiles(vararg files: Pair<String, String>, body: (Path) -> Unit) {
    val dir = Files.createTempDirectory("xdl-fmt-test")
    try {
        for ((name, text) in files) dir.resolve(name).writeText(text)
        body(dir)
    } finally {
        dir.toFile().deleteRecursively()
    }
}
