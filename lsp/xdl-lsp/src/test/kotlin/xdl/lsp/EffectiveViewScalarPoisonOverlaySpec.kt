package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.eclipse.lsp4j.InlayHint
import org.eclipse.lsp4j.TextDocumentItem
import java.io.File
import xdl.lsp.support.CoordinatorFixture
import xdl.lsp.support.fixtureWithSchema
import xdl.lsp.support.offsetToPosition
import xdl.lsp.support.uriOf

/**
 * The poison of a property whose defaults from two plugins conflict, in an opened effective view
 * (`docs/specs/effective-view.md` §3.6): the configuration's `C-DEFAULT-CONFLICT` diagnostic, and the ⚠ chip and the
 * hover that [EffectiveViewPoisonOverlay] adds to the view. The overlay adds them only while the view is current (see
 * `effectiveViewSurfaceSpans` in `Coordinator.kt`).
 */
class EffectiveViewScalarPoisonOverlaySpec : FunSpec({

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

    /** A stand-in for the Gradle bootstrap schema; see [xdl.lsp.support.writeSchemaFiles]. */
    val bootstrap = """
        root PluginDescriptor {
          plugin {
            defaults: [default]?
          }
        }
    """.trimIndent() + "\n"

    fun pluginDefaulting(id: String, version: String) =
        PluginDefault(id, "defaults [\n  javaLib { version \"$version\" }\n]", emptyList())

    fun conflictedFixture() = fixtureWithSchema(
        schema,
        listOf(pluginDefaulting("com.example.a", "from-a"), pluginDefaulting("com.example.b", "from-b")),
        bootstrap = bootstrap,
    )

    /**
     * The URI and the text of the effective view of [sourceUri], which the command writes under [stem] and [fx] opens.
     */
    fun openEffectiveView(fx: CoordinatorFixture, ws: File, sourceUri: String, stem: String): Pair<String, String> {
        fx.showEffectiveDefinition(sourceUri)
        val textFile = File(ws, ".gradle/xdl/lsp/effective/$stem.effective.xdl")
        val text = textFile.readText()
        val viewUri = uriOf(textFile)
        fx.coordinator.onDidOpen(TextDocumentItem(viewUri, "xdl", 1, text))
        fx.awaitIdle()
        return viewUri to text
    }

    test("a two-plugin scalar conflict's ⚠ re-anchors at the omitted property's parent record") {
        val (fx, ws) = conflictedFixture()
        val appUri = uriOf(File(ws, "app.gradle.xdl"))
        fx.open(appUri, "javaLib {\n  name \"app\"\n}\n")
        fx.awaitIdle()

        // The configuration's diagnostic carries the path of the poisoned property in its data.
        val conflict = (fx.client.published[appUri]?.lastOrNull() ?: emptyList()).firstOrNull {
            Diagnostics.messageText(it).contains("conflicting defaults for property 'version'")
        }
        conflict.shouldNotBeNull()
        Diagnostics.readConflictDiagnosticData(conflict.data).shouldNotBeNull().path shouldBe listOf("javaLib", "version")

        val (viewUri, text) = openEffectiveView(fx, ws, appUri, "app")
        // `version` is the poisoned property.
        text shouldNotContain "version"

        // The chip is after the opening `{` of the record that holds the property.
        val hints = fx.coordinator.computeInlayHints(viewUri)
        val warning = hints.firstOrNull { labelText(it) == "⚠" }
        warning.shouldNotBeNull()
        val bracePos = offsetToPosition(text, text.indexOf('{') + 1)
        warning.position shouldBe bracePos

        // The hover names the contributors, as for a poison span of the renderer.
        val hover = fx.coordinator.computeHover(viewUri, offsetToPosition(text, text.indexOf('{')))
        hover.shouldNotBeNull()
        hover.contents.right.value shouldContain
            "⚠ conflicting defaults: com.example.a = \"from-a\" vs com.example.b = \"from-b\" " +
            "(incomparable — neither depends on the other)"
    }

    test("a STALE view grows no ⚠ (sidecar generation behind the source's cached eval)") {
        val (fx, ws) = conflictedFixture()
        val appUri = uriOf(File(ws, "app.gradle.xdl"))
        fx.open(appUri, "javaLib {\n  name \"app\"\n}\n")
        fx.awaitIdle()

        val (viewUri, _) = openEffectiveView(fx, ws, appUri, "app")
        // The view is current.
        fx.coordinator.computeInlayHints(viewUri).map(::labelText) shouldContain "⚠"

        // The edit moves the source to version 2, past the generation of the view. The configuration keeps its
        // conflict diagnostic.
        fx.change(appUri, "javaLib {\n  name \"app2\"\n}\n", version = 2)
        fx.awaitIdle()

        val labels = fx.coordinator.computeInlayHints(viewUri).map(::labelText)
        (labels.none { it == "⚠" }) shouldBe true
        // The chips of the sidecar stay, and only the overlay depends on a current view.
        labels shouldContain "@ config"
    }
})

/** The text of the label of [h], a string or a list of parts. */
private fun labelText(h: InlayHint): String =
    if (h.label.isLeft) h.label.left else h.label.right.joinToString("") { it.value }
