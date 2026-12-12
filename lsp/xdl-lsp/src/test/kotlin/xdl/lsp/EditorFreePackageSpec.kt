package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import java.io.File

/**
 * The absence of the visual editor from the `xdl-lsp` package, whose image carries only the edit planner and the two
 * modules it runs (`docs/specs/visual-editor-model.md` §2). The planner, `:xdl-lsp-planner`, is a server
 * extension ([xdl.lsp.extension.ServerExtension]) that only the image adds (`lsp/xdl-lsp/build.gradle.kts`). The
 * visual editor's own support, `:xdl-lsp-editor`, stays outside. A dependency or an import that brings more of the
 * editor in fails this spec.
 */
class EditorFreePackageSpec : FunSpec({

    // Gradle runs a test task in the module's directory, by default.
    val moduleDir = File("").absoluteFile

    test("no main source of :xdl-lsp references the editor") {
        val offenders = File(moduleDir, "src/main").walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .filter { file -> file.readText().let { "xdl.editor" in it || "xdl-editor" in it } }
            .map { it.relativeTo(moduleDir).path }
            .toList()
        offenders.shouldBeEmpty()
        File(moduleDir, "build.gradle.kts").readText().contains("xdl-editor") shouldBe false
    }

    test("no xdl-editor module is on :xdl-lsp's runtime classpath") {
        // The test classpath holds the main runtime classpath and the test dependencies, and neither may bring the
        // editor in.
        System.getProperty("java.class.path").split(File.pathSeparator)
            .filter { "xdl-editor" in File(it).name || "xdl-lsp-editor" in it }
            .shouldBeEmpty()
        runCatching { Class.forName("xdl.editor.EditorModelBuilder") }.isFailure shouldBe true
    }

    test("the installed image holds the planner and no other part of the editor") {
        // The test task depends on `installDist`, and passes the version of the build as the system property
        // `xdlVersion` (`lsp/xdl-lsp/build.gradle.kts`).
        val lib = File(moduleDir, "build/install/xdl-lsp/lib")
        check(lib.isDirectory) { "installDist has not run: $lib" }
        val version = System.getProperty("xdlVersion").shouldNotBeNull()
        val names = lib.listFiles()!!.map { it.name }
        names.filter { "xdl-editor" in it || "xdl-lsp-planner" in it || "xdl-lsp-editor" in it || "xdl-lsp-gradle" in it }
            .sorted() shouldBe listOf(
                "xdl-editor-core-jvm-$version.jar", "xdl-editor-model-jvm-$version.jar", "xdl-lsp-planner-$version.jar",
            )
        File(moduleDir, "build/install/xdl-lsp/bin/xdl-lsp").readText()
            .contains("lib/xdl-lsp-planner-$version.jar") shouldBe true
    }
})
