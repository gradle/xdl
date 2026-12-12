package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.eclipse.lsp4j.InlayHint
import org.eclipse.lsp4j.TextDocumentItem
import java.io.File
import xdl.lsp.support.CoordinatorFixture
import xdl.lsp.support.fixtureWithSchema
import xdl.lsp.support.offsetToPosition
import xdl.lsp.support.uriOf

/**
 * The provenance of an extension activation in an opened effective view (`docs/specs/effective-view.md` §5): the
 * label of the extension's chip for one activation site and for several, find-references at its head, and its hover.
 * The schema adds a trait-gated extension to the fixture of [EffectiveViewSurfacesSpec], which the configuration, a
 * rule or both activate.
 */
class EffectiveViewExtensionActivationSurfacesSpec : FunSpec({

    val schema = """
        root Settings {
          settings {
            defaults: [default]?
          }
        }
        root JavaLibrary with Buildable {
          javaLib {
            name: String
          }
        }
        trait Buildable
        extension Checkstyle for Buildable {
          checkstyle {
            version: String = "10.0"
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

    fun fixtureWithSchema(pluginDefaults: List<PluginDefault> = emptyList()) =
        fixtureWithSchema(schema, pluginDefaults, bootstrap = bootstrap)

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

    fun labelText(h: InlayHint): String = if (h.label.isLeft) h.label.left else h.label.right.joinToString("") { it.value }

    test("a config-written extension activation renders '@ config', navigable to the config site; references return exactly it") {
        val (fx, ws) = fixtureWithSchema()
        val appUri = uriOf(File(ws, "app.gradle.xdl"))
        fx.open(appUri, "javaLib {\n  name \"app\"\n  checkstyle {\n  }\n}\n")
        fx.awaitIdle()

        val (viewUri, viewText) = openEffectiveView(fx, ws, appUri, "app")
        val hints = fx.coordinator.computeInlayHints(viewUri)
        // `name` is also written in the configuration, and its chip reads `@ config` too. The extension's chip is the
        // chip after `checkstyle`.
        val checkstyleChipPos = offsetToPosition(viewText, viewText.indexOf("checkstyle") + "checkstyle".length)
        val extensionHint = hints.single { it.position == checkstyleChipPos }
        labelText(extensionHint) shouldBe "@ config"

        val checkstylePos = offsetToPosition(viewText, viewText.indexOf("checkstyle"))
        val refs = fx.coordinator.computeReferences(viewUri, checkstylePos, includeDeclaration = false)
        refs.size shouldBe 1
        refs.single().uri shouldBe appUri

        val hover = fx.coordinator.computeHover(viewUri, checkstylePos)
        hover.shouldNotBeNull()
        hover.contents.right.value shouldContain "activated by config"
    }

    test("a settings-only (defaults-only) activation renders '@ settings.gradle.xdl'; references return exactly the rule site") {
        val (fx, ws) = fixtureWithSchema()
        val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
        val appUri = uriOf(File(ws, "app.gradle.xdl"))
        fx.open(settingsUri, "settings {\n  defaults [\n    Buildable { checkstyle { } }\n  ]\n}\n")
        fx.open(appUri, "javaLib {\n  name \"app\"\n}\n") // a configuration with no `checkstyle` written in it
        fx.awaitIdle()

        val (viewUri, viewText) = openEffectiveView(fx, ws, appUri, "app")
        val hints = fx.coordinator.computeInlayHints(viewUri)
        val labels = hints.map(::labelText)
        labels shouldContain "@ settings.gradle.xdl"

        val checkstylePos = offsetToPosition(viewText, viewText.indexOf("checkstyle"))
        val refs = fx.coordinator.computeReferences(viewUri, checkstylePos, includeDeclaration = false)
        refs.size shouldBe 1
        refs.single().uri shouldBe settingsUri

        val hover = fx.coordinator.computeHover(viewUri, checkstylePos)
        hover.shouldNotBeNull()
        hover.contents.right.value shouldContain "activated by settings.gradle.xdl, settings"
    }

    test("config plus a settings rule plus a plugin rule (three sites) renders '@ 3 activation sites' with showReferences; hover lists all three") {
        val pluginDefaults = listOf(
            PluginDefault("com.example.plugin", "defaults [\n  Buildable { checkstyle { } }\n]", emptyList()),
        )
        val (fx, ws) = fixtureWithSchema(pluginDefaults)
        val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
        val appUri = uriOf(File(ws, "app.gradle.xdl"))
        fx.open(settingsUri, "settings {\n  defaults [\n    Buildable { checkstyle { } }\n  ]\n}\n")
        fx.open(appUri, "javaLib {\n  name \"app\"\n  checkstyle {\n  }\n}\n")
        fx.awaitIdle()

        val (viewUri, viewText) = openEffectiveView(fx, ws, appUri, "app")
        val hints = fx.coordinator.computeInlayHints(viewUri)
        val hint = hints.single { labelText(it) == "@ 3 activation sites" }
        val part = hint.label.right.single()
        val command = part.command.shouldNotBeNull()
        command.command shouldBe InlayHintCommands.SHOW_REFERENCES
        command.title shouldBe "3 references"
        // The fallback location of the label part is the configuration's site (see `extensionActivationHint` in
        // `EffectiveViewInlays.kt`).
        part.location.shouldNotBeNull()
        part.location!!.uri shouldBe appUri

        val checkstylePos = offsetToPosition(viewText, viewText.indexOf("checkstyle"))
        val refs = fx.coordinator.computeReferences(viewUri, checkstylePos, includeDeclaration = false)
        refs.size shouldBe 3
        refs.map { it.uri } shouldContain appUri
        refs.map { it.uri } shouldContain settingsUri
        refs.any { it.uri.contains("plugin-defaults") && it.uri.contains("com.example.plugin") } shouldBe true

        val hover = fx.coordinator.computeHover(viewUri, checkstylePos)
        hover.shouldNotBeNull()
        val text = hover.contents.right.value
        text shouldContain "activated by config"
        text shouldContain "activated by settings.gradle.xdl, settings"
        text shouldContain "plugin"
    }
})
