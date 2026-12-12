package xdl.lsp.client

import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.shouldBe
import java.io.File

/** The choice of the `xdl-lsp` that the client starts, by the rule of [ServerExecutable]. */
class ServerExecutableSpec : FunSpec({

    fun file(path: File): File = path.apply { parentFile.mkdirs(); writeText("") }

    test("the jar of the client in a lib whose sibling bin holds xdl-lsp names that script") {
        val tools = File(tempdir(), "tools")
        val jar = file(File(tools, "lib/xdl-lsp-client-0.1.0.jar"))
        val script = file(File(tools, "bin/xdl-lsp"))
        file(File(tools, "bin/xdl-lsp.bat"))

        ServerExecutable.besideClient(jar, windows = false) shouldBe script
    }

    test("on Windows the script is xdl-lsp.bat") {
        val tools = File(tempdir(), "tools")
        val jar = file(File(tools, "lib/xdl-lsp-client-0.1.0.jar"))
        file(File(tools, "bin/xdl-lsp"))
        val script = file(File(tools, "bin/xdl-lsp.bat"))

        ServerExecutable.besideClient(jar, windows = true) shouldBe script
    }

    test("a bin with only the script of the other platform names no script") {
        val unix = File(tempdir(), "unix")
        val unixJar = file(File(unix, "lib/xdl-lsp-client-0.1.0.jar"))
        file(File(unix, "bin/xdl-lsp"))
        val windows = File(tempdir(), "windows")
        val windowsJar = file(File(windows, "lib/xdl-lsp-client-0.1.0.jar"))
        file(File(windows, "bin/xdl-lsp.bat"))

        ServerExecutable.besideClient(unixJar, windows = true) shouldBe null
        ServerExecutable.besideClient(windowsJar, windows = false) shouldBe null
    }

    test("the install image of the client alone, with no xdl-lsp in its bin, names no script") {
        val image = File(tempdir(), "xdl-lsp-client")
        val jar = file(File(image, "lib/xdl-lsp-client-0.1.0.jar"))
        file(File(image, "bin/xdl-lsp-client"))

        ServerExecutable.besideClient(jar, windows = false) shouldBe null
    }

    test("a jar in a directory that is not named lib names no script") {
        val root = tempdir()
        val jar = file(File(root, "jars/xdl-lsp-client-0.1.0.jar"))
        file(File(root, "bin/xdl-lsp"))

        ServerExecutable.besideClient(jar, windows = false) shouldBe null
    }

    test("a classes directory names no script") {
        val root = tempdir()
        // A directory where the jar of an installation would be, with a launcher in `bin`.
        val classes = File(root, "lib/main").apply { mkdirs() }
        file(File(root, "bin/xdl-lsp"))

        ServerExecutable.besideClient(classes, windows = false) shouldBe null
    }

    test("run from the classes directory of its project, the client starts the xdl-lsp on PATH") {
        ServerExecutable.path() shouldBe if (isWindows) "xdl-lsp.bat" else "xdl-lsp"
    }
})
