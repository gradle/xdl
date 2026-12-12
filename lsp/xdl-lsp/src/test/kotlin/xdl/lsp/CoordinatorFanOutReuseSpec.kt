package xdl.lsp

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import org.eclipse.lsp4j.Position
import xdl.lsp.support.CoordinatorFixture
import xdl.lsp.support.uriOf
import java.io.File
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The reuse, from one find-references request to the next, of the evaluations of a build's closed scripts, by the
 * rule of [CoordinatorCaches.fanOutEvaluationsFor].
 */
class CoordinatorFanOutReuseSpec : FunSpec({

    val schemaText = "root Lib {\n  lib {\n    version: Int\n  }\n}\n"

    fun write(ws: File, rel: String, text: String): File =
        File(ws, rel).apply { parentFile.mkdirs(); writeText(text) }

    test("a closed script is evaluated again for a request only once its text or its universe changed") {
        val fx = CoordinatorFixture().also { autoClose(AutoCloseable(it.coordinator::shutdown)) }
        val ws = tempdir().realpathed()
        val libDir = File(ws, "lib/src/main/xdl").apply { mkdirs() }
        val source = write(ws, "lib/src/main/xdl/lib.xdls", schemaText)
        val consumerRoot = File(ws, "consumer").apply { mkdirs() }
        val configA = write(ws, "consumer/a/build.gradle.xdl", "lib {\n  version 21\n}\n")
        val configB = write(ws, "consumer/b/build.gradle.xdl", "lib {\n  version 17\n}\n")
        fx.coordinator.commitManifests(
            "gradle",
            listOf(
                ContextManifest(
                    id = "schemas:lib", displayName = "schemas:lib", kind = "schemaSources",
                    selectors = listOf(FileSelector.SchemaSources(libDir.toPath(), listOf("*.xdls", "*.xdl"))),
                    members = listOf(MemberRef(uriOf(source), readOnly = false)),
                ),
                ContextManifest(
                    id = "build:consumer", displayName = "build:consumer", kind = "buildScripts",
                    selectors = listOf(FileSelector.ConfigScripts(consumerRoot.toPath())),
                    members = listOf(MemberRef(uriOf(source), readOnly = false)),
                ),
            ),
        )
        fx.awaitIdle()
        val evaluated = CopyOnWriteArrayList<Path>()
        fx.coordinator.fanOutEvaluationHook = { evaluated.add(it) }
        fun references() = fx.coordinator.computeReferences(uriOf(source), Position(2, 5), includeDeclaration = false)

        val first = references()
        withClue("precondition: both scripts evaluated, and their references found") {
            evaluated.map { it.fileName.toString() }.size shouldBe 2
            first.map { it.uri } shouldContainExactlyInAnyOrder listOf(uriOf(configA), uriOf(configB))
        }
        evaluated.clear()

        references() shouldBe first
        evaluated.shouldBeEmpty()

        configA.writeText("lib {\n  version 22\n}\n")
        references()
        evaluated shouldBe listOf(configA.toPath())
        evaluated.clear()

        // An edit of the schema, which builds a new universe.
        fx.openSchema(uriOf(source), schemaText.replace("version: Int", "version: Int\n    name: String?"))
        fx.awaitIdle()
        references()
        evaluated.map { it.fileName.toString() }.size shouldBe 2
    }

    test("a closed script is evaluated again for a request once its build's defaults changed") {
        val fx = CoordinatorFixture().also { autoClose(AutoCloseable(it.coordinator::shutdown)) }
        val ws = tempdir().realpathed()
        val schema = write(ws, "schemas/s.xdls", "root Settings {\n  settings {\n    defaults: [default]?\n  }\n}\n$schemaText")
        val configA = write(ws, "a/build.gradle.xdl", "lib {\n  version 21\n}\n")
        fx.coordinator.commitManifests(
            "gradle",
            listOf(
                ContextManifest(
                    id = "build:root", displayName = "build:root", kind = "buildScripts",
                    selectors = listOf(FileSelector.ConfigScripts(ws.toPath())),
                    members = listOf(MemberRef(uriOf(schema), readOnly = false)),
                    defaultsHosts = listOf(DefaultsHost(ws.toPath(), "settings.gradle.xdl", "settings")),
                ),
            ),
        )
        val settings = uriOf(File(ws, "settings.gradle.xdl"))
        fx.open(settings, "settings {\n  defaults [\n    lib { version 1 }\n  ]\n}\n")
        fx.awaitIdle()
        val evaluated = CopyOnWriteArrayList<Path>()
        fx.coordinator.fanOutEvaluationHook = { evaluated.add(it) }
        fun references() = fx.coordinator.computeReferences(uriOf(schema), Position(7, 5), includeDeclaration = false)
        references()
        withClue("precondition: the closed script evaluated") { evaluated shouldBe listOf(configA.toPath()) }
        evaluated.clear()

        fx.change(settings, "settings {\n  defaults [\n    lib { version 2 }\n  ]\n}\n", version = 2)
        fx.awaitIdle()
        references()

        evaluated shouldBe listOf(configA.toPath())
    }
})
