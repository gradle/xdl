package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.eclipse.lsp4j.CodeActionContext
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.TextDocumentItem
import xdl.lsp.support.CoordinatorFixture
import xdl.lsp.support.fixtureWithSchema
import xdl.lsp.support.offsetToPosition
import xdl.lsp.support.uriOf
import java.io.File

/**
 * The features served on the `<plugin-id>.xdl` that [PluginDefaultsScratch] writes, a document of the class
 * [DocClass.PluginScratch]. The tests assert that it is neither edited nor evaluated, on its open and on a later
 * dispatch, and that hover and goto still serve it.
 */
class CoordinatorPluginScratchSpec : FunSpec({

    val pluginId = "com.example.lib"

    /** A settings host, which these tests do not write, and the root that the plugin's default writes into. */
    val schema = """
        root Settings {
          settings {
            defaults: [default]?
          }
        }
        root JavaLibrary {
          javaLib {
            name: String
            version: String?
          }
        }
    """.trimIndent() + "\n"

    /** The stand-in of the Gradle bootstrap schema; see [xdl.lsp.support.writeSchemaFiles]. */
    val bootstrap = """
        root PluginDescriptor {
          plugin {
            defaults: [default]?
          }
        }
    """.trimIndent() + "\n"

    /**
     * The fixture, the workspace and the scratch file of a build whose only plugin is a binary plugin with a
     * `version` default. The evaluation of `app.gradle.xdl` writes the scratch file
     * (`Coordinator.pluginContributions`).
     */
    fun committedScratch(): Triple<CoordinatorFixture, File, File> {
        val pluginDefault = PluginDefault(pluginId, "defaults [\n  javaLib { version \"plugin-ver\" }\n]", emptyList())
        val (fx, ws) = fixtureWithSchema(schema, listOf(pluginDefault), bootstrap = bootstrap)
        val appUri = uriOf(File(ws, "app.gradle.xdl"))
        fx.open(appUri, "javaLib {\n  name \"app\"\n}\n")
        fx.awaitIdle()

        val scratchFile = File(ws, ".gradle/xdl/lsp/plugin-defaults/$pluginId.xdl")
        check(scratchFile.isFile) { "expected the plugin default to materialize a scratch file" }
        return Triple(fx, ws, scratchFile)
    }

    test("an opened materialized plugin-defaults scratch file declines completion, references, rename, code actions, and formatting") {
        val (fx, _, scratchFile) = committedScratch()
        val scratchUri = uriOf(scratchFile)
        val text = scratchFile.readText()
        fx.coordinator.onDidOpen(TextDocumentItem(scratchUri, "xdl", 1, text))
        fx.awaitIdle()

        (fx.client.published[scratchUri]?.flatten() ?: emptyList()).shouldBeEmpty()

        val versionPos = offsetToPosition(text, text.indexOf("version"))
        fx.coordinator.computeCompletion(scratchUri, versionPos).shouldBeEmpty()
        fx.coordinator.computeReferences(scratchUri, versionPos, includeDeclaration = false).shouldBeEmpty()
        fx.coordinator.computeRename(scratchUri, versionPos, "renamed").get().changes.isNullOrEmpty() shouldBe true
        fx.coordinator.computeCodeActions(scratchUri, CodeActionContext(emptyList())).shouldBeEmpty()
        fx.coordinator.computeFormatting(scratchUri).shouldBeEmpty()
    }

    test("a materialized scratch file is never validated, even via a re-dispatch path") {
        val (fx, ws, scratchFile) = committedScratch()
        val scratchUri = uriOf(scratchFile)
        fx.coordinator.onDidOpen(TextDocumentItem(scratchUri, "xdl", 1, scratchFile.readText()))
        fx.awaitIdle()

        // An unclaimed schema rebuilds the fallback context, the home of the scratch file. The rebuild dispatches
        // each open `.xdl` of that context again, except one that is not evaluable
        // (`Coordinator.rebuildDirtyAndReevaluate`).
        val stray = File(ws, "stray.xdls").apply { writeText("package x\nrecord R {\n  a: String\n}\n") }
        fx.coordinator.onDidOpen(TextDocumentItem(uriOf(stray), "xdls", 1, stray.readText()))
        fx.awaitIdle()

        (fx.client.published[scratchUri]?.flatten() ?: emptyList()).shouldBeEmpty()
    }

    test("goto-to-a-plugin-contribution lands in the materialized file, and hovering inside it still works") {
        val (fx, ws, scratchFile) = committedScratch()
        val appUri = uriOf(File(ws, "app.gradle.xdl"))
        val scratchUri = uriOf(scratchFile)

        // The hint of the plugin's default on the unwritten `version` navigates to the scratch file.
        fx.coordinator.setInlayHintClasses(setOf(InlayHintProvider.Class.Defaults))
        fx.coordinator.setInlayHintPreserveLocations(true)
        val hints = fx.coordinator.computeInlayHints(appUri)
        val locations = hints.flatMap { if (it.label.isRight) it.label.right else emptyList() }.mapNotNull { it.location }
        locations.any { it.uri == scratchUri } shouldBe true

        // No selector claims the scratch file, so its hover reads the fallback universe (see `PluginDefaultsScratch`).
        // Unclaimed copies of the two schemas fill that universe. The descriptor is in the bootstrap's package, which
        // the qualified head of the scratch file names.
        fx.openSchema(uriOf(File(ws, "loose/s.xdls")), schema)
        fx.openSchema(uriOf(File(ws, "loose/bootstrap.xdls")), "package xdl.gradle.bootstrap\n\n$bootstrap")
        fx.awaitIdle()

        val text = scratchFile.readText()
        fx.coordinator.onDidOpen(TextDocumentItem(scratchUri, "xdl", 1, text))
        fx.awaitIdle()

        // The cursor is on the last segment of the top-level head, which the hover resolves with no evaluated tree.
        val pluginPos = offsetToPosition(text, text.indexOf("plugin"))
        val hover = fx.coordinator.computeHover(scratchUri, pluginPos)
        hover.shouldNotBeNull()
    }
})
