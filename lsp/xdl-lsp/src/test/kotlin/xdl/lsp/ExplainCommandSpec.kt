package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.eclipse.lsp4j.Position
import java.io.File
import kotlin.io.path.exists
import kotlin.io.path.readText
import xdl.eval.EffectiveViewRenderer
import xdl.lsp.support.fixtureWithSchema
import xdl.lsp.support.uriOf

/**
 * The commands `xdl.explainValue` and `xdl.showEffectiveDefinition`. The explanation of a property holds its instance,
 * in the dump of `docs/specs/composable-defaults-spec.md` §8, and the contributions of the defaults environment
 * ([ExplainValueRenderer]).
 */
class ExplainCommandSpec : FunSpec({

    val schema = """
        root Settings {
          settings {
            defaults: [default]?
            presets: [String: default]?
          }
        }
        root JavaLibrary {
          javaLib {
            name: String
            version: String?
            tags: [String]?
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

    test("explainValue on a composed list property renders the §8 element rows plus the environment's op records") {
        val pluginDefaults = listOf(
            PluginDefault("com.example.plugin", "defaults [\n  javaLib { tags { append [\"from-plugin\"] } }\n]", emptyList()),
        )
        val (fx, ws) = fixtureWithSchema(pluginDefaults)
        val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
        val appUri = uriOf(File(ws, "app.gradle.xdl"))

        fx.open(settingsUri, "settings {\n  defaults [\n    javaLib { tags { append [\"from-settings\"] } }\n  ]\n}\n")
        fx.open(appUri, "javaLib {\n  name \"app\"\n  tags { append [\"from-config\"] }\n}\n")
        fx.awaitIdle()

        // Inside `tags`, which starts at column 2 of line 2.
        val text = fx.explainValue(appUri, Position(2, 3))

        // The header.
        text shouldContain "`tags`"
        text shouldContain "root JavaLibrary"

        // The instance, in the order of the fold from low to high, where the plugin's and the settings' elements
        // come before the configuration's append.
        text shouldContain "[0]: \"from-plugin\""
        text shouldContain "[1]: \"from-settings\""
        text shouldContain "[2]: \"from-config\""

        // The contributions of the environment, each as the op record that its author writes, with its document and
        // its layer.
        text shouldContain "Contributions (fold order, low → high):"
        text shouldContain "{ append [\"from-plugin\"] }"
        text shouldContain "{ append [\"from-settings\"] }"
        // The origin of the binary plugin's rule is the full URI of the file that holds its defaults text (see
        // `PluginDefaultsScratch`).
        text shouldContain uriOf(File(ws, ".gradle/xdl/lsp/plugin-defaults/com.example.plugin.xdl"))
        text shouldContain "plugin"
        text shouldContain "settings.gradle.xdl"
        text shouldContain "settings"
        // The configuration's append is in the instance, and not among the contributions of the environment.
        text.lines().count { it.contains("append") && it.contains("{") } shouldBe 2
    }

    test("explainValue on a composed list property renders the window: line with the FULL flooring origin") {
        // `com.example.b` depends on `com.example.a`, so b's `reset` floors a's `append`, in the `plugin` layer of both
        // (see `AuthorityOrder.reachability` in `:xdl-defaults`).
        val pluginDefaults = listOf(
            PluginDefault("com.example.a", "defaults [\n  javaLib { tags { append [\"from-a\"] } }\n]", emptyList()),
            PluginDefault("com.example.b", "defaults [\n  javaLib { tags { reset [\"from-b\"] } }\n]", listOf("com.example.a")),
        )
        val (fx, ws) = fixtureWithSchema(pluginDefaults)
        val appUri = uriOf(File(ws, "app.gradle.xdl"))

        fx.open(appUri, "javaLib {\n  name \"app\"\n  tags { append [\"from-config\"] }\n}\n")
        fx.awaitIdle()

        // Inside `tags`, which starts at column 2 of line 2.
        val text = fx.explainValue(appUri, Position(2, 3))

        // The instance holds the reset's seed and the configuration's append, and not the floored append. The test
        // reads only the instance, before `---`, since the contributions after it number their rows too.
        val instanceSection = text.substringBefore("---")
        instanceSection shouldContain "[0]: \"from-b\""
        instanceSection shouldContain "[1]: \"from-config\""
        instanceSection.lines().count { it.trimStart().startsWith("[") } shouldBe 2

        // The window line names the full URI of the file of `com.example.b` (see `windowClipSuffix` in
        // `ExplainValueRenderer.kt`).
        val floorOrigin = uriOf(File(ws, ".gradle/xdl/lsp/plugin-defaults/com.example.b.xdl"))
        text shouldContain "window: floored at $floorOrigin, plugin ('reset') — 1 contribution below unobserved"
    }

    test("explainValue on a scalar property renders the instance line plus the environment cell's one-liner") {
        val (fx, ws) = fixtureWithSchema()
        val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
        val appUri = uriOf(File(ws, "app.gradle.xdl"))

        fx.open(settingsUri, "settings {\n  defaults [\n    javaLib { version \"17\" }\n  ]\n}\n")
        fx.open(appUri, "javaLib {\n  name \"app\"\n  version \"18\"\n}\n")
        fx.awaitIdle()

        // Inside `version`, which starts at column 2 of line 2.
        val text = fx.explainValue(appUri, Position(2, 3))

        text shouldContain "`version`"
        // The dump writes no `?`, since a property's optionality is a fact of its declaration and not of its
        // `ResolvedType`.
        text shouldContain "version: String = \"18\" (config)"
        text shouldContain "Contributions (fold order, low → high):"
        text shouldContain "\"17\" (settings)"
    }

    test("explainValue on a preset-supplied composed property names the preset link — target, definition doc, and what it overrode") {
        // See `docs/specs/presets-spec.md` §7 and §10.
        val (fx, ws) = fixtureWithSchema()
        val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
        val appUri = uriOf(File(ws, "app.gradle.xdl"))

        // The preset's rule appends one element to `tags`, and the configuration appends a second, so the property has
        // a written range for the cursor. A property that only the preset sets is a ghost, which no cursor reaches
        // (see `presetNameFor` in `ExplainValueRenderer.kt`).
        fx.open(
            settingsUri,
            "settings {\n  presets [\n    java17Lib: javaLib { name \"x\" tags { append [\"from-preset\"] } }\n  ]\n}\n",
        )
        val appText = "java17Lib {\n  tags { append [\"from-config\"] }\n}\n"
        fx.open(appUri, appText)
        fx.awaitIdle()

        val cursor = xdl.lsp.support.offsetToPosition(appText, appText.indexOf("tags") + 1)
        val text = fx.explainValue(appUri, cursor)

        // The instance.
        text shouldContain "[0]: \"from-preset\" (${uriOf(File(ws, "settings.gradle.xdl"))}, settings preset 'java17Lib')"
        text shouldContain "[1]: \"from-config\" (config)"
        // The line of the preset, with its target, its document and its layer.
        text shouldContain "via preset 'java17Lib' → root javaLib (settings.gradle.xdl, settings)"
        // The contributions are the cell of the preset's layer, which wins, and not those of the ambient environment,
        // which has none.
        text shouldContain "Contributions (fold order, low → high):"
        text shouldContain "{ append [\"from-preset\"] }"
        text.contains("no user-provided defaults") shouldBe false
    }

    test("explainValue at a position with no enclosing property returns the nothing-to-explain text") {
        val (fx, ws) = fixtureWithSchema()
        val appUri = uriOf(File(ws, "app.gradle.xdl"))

        fx.open(appUri, "javaLib {\n  name \"app\"\n}\n")
        fx.awaitIdle()

        // Column 0 of line 0 is on the block name `javaLib`, in no written property.
        val text = fx.explainValue(appUri, Position(0, 0))
        text shouldBe ExplainValueRenderer.NOTHING_TO_EXPLAIN
    }

    test("showEffectiveDefinition returns the EffectiveViewRenderer's rendered .xdl text") {
        val (fx, ws) = fixtureWithSchema()
        val appUri = uriOf(File(ws, "app.gradle.xdl"))

        fx.open(appUri, "javaLib {\n  name \"app\"\n  version \"18\"\n}\n")
        fx.awaitIdle()

        val text = fx.showEffectiveDefinition(appUri)
        text shouldBe EffectiveViewRenderer.render(fx.coordinator.getEffectiveDefinition(appUri)!!).text
    }

    test("explainValue writes a scratch file under .gradle/xdl/lsp/explain and requests showDocument on it") {
        val (fx, ws) = fixtureWithSchema()
        val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
        val appUri = uriOf(File(ws, "app.gradle.xdl"))

        fx.open(settingsUri, "settings {\n  defaults [\n    javaLib { version \"17\" }\n  ]\n}\n")
        fx.open(appUri, "javaLib {\n  name \"app\"\n  version \"18\"\n}\n")
        fx.awaitIdle()

        val text = fx.explainValue(appUri, Position(2, 3))

        val scratchFile = File(ws, ".gradle/xdl/lsp/explain/app.gradle.xdl.version.txt").toPath()
        check(scratchFile.exists()) { "expected a scratch file at $scratchFile" }
        scratchFile.readText() shouldBe text

        val expectedUri = uriOf(scratchFile.toFile())
        fx.client.shownDocuments shouldContain expectedUri
    }
})
