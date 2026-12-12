package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.eclipse.lsp4j.CompletionItem
import org.eclipse.lsp4j.Hover
import org.eclipse.lsp4j.Position
import java.io.File
import xdl.lsp.support.fixtureWithSchema
import xdl.lsp.support.offsetToPosition
import xdl.lsp.support.uriOf

/**
 * The surfaces of the XDL doc comment of a preset or a rule (`docs/specs/presets-spec.md` §13): completion, the hover
 * of an invocation head and of a preset's key, `xdl.explainValue` and the effective view.
 *
 * Deliberate: each test calls a request of [Coordinator], and none calls only the helper of a surface. A test of
 * a helper does not run the code between the request and the helper.
 */
class PresetDocsSpec : FunSpec({

    val schema = """
        trait Jvmable { placeholder: Bool? }
        extension Audit for Jvmable {
          audit {
            level: Int = 1
          }
        }
        record Jvm {
          memory: Int = 512
        }
        root Settings {
          settings {
            defaults: [default]?
            presets: [String: default]?
          }
        }
        root JavaLibrary {
          javaLib {
            javaVersion: Int = 11
            tags: [String]?
          }
        }
        root Project with Jvmable {
          project {
            jvm: Jvm?
          }
        }
    """.trimIndent() + "\n"

    /** A stand-in for the Gradle bootstrap schema; see [xdl.lsp.support.writeSchemaFiles]. */
    val bootstrap = """
        root PluginDescriptor {
          plugin {
            defaults: [default]?
            presets: [String: default]?
          }
        }
    """.trimIndent() + "\n"

    fun fixtureWithSchema() = fixtureWithSchema(schema, bootstrap = bootstrap)
    fun fixtureWithPlugins(vararg pluginDefaults: PluginDefault) = fixtureWithSchema(schema, pluginDefaults.toList(), bootstrap = bootstrap)

    fun hoverText(hover: Hover?): String =
        hover?.contents?.let { if (it.isRight) it.right.value else "" } ?: ""

    fun completionDoc(item: CompletionItem): String? {
        val doc = item.documentation ?: return null
        return if (doc.isLeft) doc.left else doc.right?.value
    }

    context("completion documentation at the three invocation positions") {
        test("top-level completion carries a documented root-headed preset's doc; an undocumented sibling has none") {
            val (fx, ws) = fixtureWithSchema()
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val appUri = uriOf(File(ws, "app.gradle.xdl"))
            fx.open(
                settingsUri,
                "settings {\n  presets [\n" +
                    "    /// A Java library pinned to 17, the house default.\n" +
                    "    java17Lib: javaLib { javaVersion 17 }\n" +
                    "    java8Lib: javaLib { javaVersion 8 }\n" +
                    "  ]\n}\n",
            )
            fx.open(appUri, "")
            fx.awaitIdle()

            val items = fx.coordinator.computeCompletion(appUri, Position(0, 0))
            val documented = items.firstOrNull { it.label == "java17Lib" }
            check(documented != null) { "expected a 'java17Lib' completion item; got ${items.map { it.label }}" }
            completionDoc(documented) shouldBe "A Java library pinned to 17, the house default."

            val undocumented = items.firstOrNull { it.label == "java8Lib" }
            check(undocumented != null) { "expected a 'java8Lib' completion item; got ${items.map { it.label }}" }
            undocumented.documentation.shouldBeNull()
        }

        test("value-position completion carries a documented record-headed preset's doc") {
            val (fx, ws) = fixtureWithSchema()
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val appUri = uriOf(File(ws, "app.gradle.xdl"))
            fx.open(
                settingsUri,
                "settings {\n  presets [\n" +
                    "    /// Extra memory for CI runners.\n" +
                    "    bigMem: Jvm { memory 4096 }\n" +
                    "  ]\n}\n",
            )
            val appText = "project {\n  jvm \n}\n"
            fx.open(appUri, appText)
            fx.awaitIdle()

            val cursor = offsetToPosition(appText, appText.indexOf("jvm ") + "jvm ".length)
            val items = fx.coordinator.computeCompletion(appUri, cursor)
            val item = items.firstOrNull { it.label == "bigMem" }
            check(item != null) { "expected a 'bigMem' completion item; got ${items.map { it.label }}" }
            completionDoc(item) shouldBe "Extra memory for CI runners."
        }

        test("activation-position completion carries a documented extension-headed preset's doc") {
            val (fx, ws) = fixtureWithSchema()
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val appUri = uriOf(File(ws, "app.gradle.xdl"))
            fx.open(
                settingsUri,
                "settings {\n  presets [\n" +
                    "    /// Verbose audit logging turned up.\n" +
                    "    auditPack: Audit { level 5 }\n" +
                    "  ]\n}\n",
            )
            val appText = "project {\n  \n}\n"
            fx.open(appUri, appText)
            fx.awaitIdle()

            val cursor = offsetToPosition(appText, appText.indexOf("  \n") + 2)
            val items = fx.coordinator.computeCompletion(appUri, cursor)
            val item = items.firstOrNull { it.label == "auditPack" }
            check(item != null) { "expected an 'auditPack' completion item; got ${items.map { it.label }}" }
            completionDoc(item) shouldBe "Verbose audit logging turned up."
        }

        test("rule-head completion carries a documented base preset's doc (§17.3 head refinement)") {
            // The head of a named rule, where a preset name completes too (`docs/specs/presets-spec.md` §17.3). The
            // base preset is at the plugin layer, since the settings text, with its empty head, does not parse.
            val (fx, ws) = fixtureWithPlugins(
                PluginDefault(
                    "com.example.a",
                    "presets [\n  /// Extra memory for CI runners.\n  bigMem: Jvm { memory 4096 }\n]",
                    emptyList(),
                ),
            )
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val text = "settings {\n  presets [\n    tuned: \n  ]\n}\n"
            fx.open(settingsUri, text)
            fx.awaitIdle()

            val cursor = offsetToPosition(text, text.indexOf("tuned: ") + "tuned: ".length)
            val items = fx.coordinator.computeCompletion(settingsUri, cursor)
            val item = items.firstOrNull { it.label == "bigMem" }
            check(item != null) { "expected a 'bigMem' rule-head item; got ${items.map { it.label }}" }
            completionDoc(item) shouldBe "Extra memory for CI runners."
        }
    }

    context("invocation-head hover") {
        test("invocation-head hover leads with the doc, before the target/definition-site block") {
            val (fx, ws) = fixtureWithSchema()
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val appUri = uriOf(File(ws, "app.gradle.xdl"))
            fx.open(
                settingsUri,
                "settings {\n  presets [\n" +
                    "    /// A Java library pinned to 17.\n" +
                    "    /// The house default for CI.\n" +
                    "    java17Lib: javaLib { javaVersion 17 }\n" +
                    "  ]\n}\n",
            )
            fx.open(appUri, "java17Lib {}\n")
            fx.awaitIdle()

            val hover = fx.coordinator.computeHover(appUri, Position(0, 3))
            val text = hoverText(hover)
            text shouldContain "A Java library pinned to 17.\nThe house default for CI."
            val docIndex = text.indexOf("A Java library pinned to 17.")
            val targetIndex = text.indexOf("target:")
            check(docIndex >= 0 && targetIndex >= 0) { "expected both the doc and 'target:' in:\n$text" }
            (docIndex < targetIndex) shouldBe true
        }

        test("an undocumented preset's invocation-head hover is unaffected") {
            val (fx, ws) = fixtureWithSchema()
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val appUri = uriOf(File(ws, "app.gradle.xdl"))
            fx.open(settingsUri, "settings {\n  presets [\n    java17Lib: javaLib { javaVersion 17 }\n  ]\n}\n")
            fx.open(appUri, "java17Lib {}\n")
            fx.awaitIdle()

            val hover = fx.coordinator.computeHover(appUri, Position(0, 3))
            val text = hoverText(hover)
            text shouldContain "Preset 'java17Lib'"
            text shouldContain "target:"
        }
    }

    context("the map-entry KEY hover at the declaration site") {
        test("hovering a documented preset's own map-entry key shows its doc and target") {
            val (fx, ws) = fixtureWithSchema()
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val settingsText = "settings {\n  presets [\n" +
                "    /// A Java library pinned to 17.\n" +
                "    java17Lib: javaLib { javaVersion 17 }\n" +
                "  ]\n}\n"
            fx.open(settingsUri, settingsText)
            fx.awaitIdle()

            val keyPos = offsetToPosition(settingsText, settingsText.indexOf("java17Lib:") + 2)
            val hover = fx.coordinator.computeHover(settingsUri, keyPos)
            val text = hoverText(hover)
            text shouldContain "Preset 'java17Lib'"
            text shouldContain "A Java library pinned to 17."
            text shouldContain "target: root `javaLib`"
            val docIndex = text.indexOf("A Java library pinned to 17.")
            val targetIndex = text.indexOf("target:")
            (docIndex < targetIndex) shouldBe true
            // The base hover is the hover of the key as a `String` value.
            val presetIndex = text.indexOf("Preset 'java17Lib'")
            val baseIndex = text.indexOf("`String` = \"java17Lib\"")
            check(presetIndex >= 0 && baseIndex >= 0) { "expected both the preset title and the base key hover in:\n$text" }
            (presetIndex < baseIndex) shouldBe true
        }

        test("hovering an undocumented preset's own map-entry key still shows target, with no doc paragraph") {
            val (fx, ws) = fixtureWithSchema()
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val settingsText = "settings {\n  presets [\n    java17Lib: javaLib { javaVersion 17 }\n  ]\n}\n"
            fx.open(settingsUri, settingsText)
            fx.awaitIdle()

            val keyPos = offsetToPosition(settingsText, settingsText.indexOf("java17Lib:") + 2)
            val hover = fx.coordinator.computeHover(settingsUri, keyPos)
            val text = hoverText(hover)
            text shouldContain "Preset 'java17Lib'"
            text shouldContain "target: root `javaLib`"
            text shouldContain "**Preset 'java17Lib'**\n\ntarget: root `javaLib`"
        }
    }

    context("explainValue's preset link") {
        test("explainValue's preset link line includes the doc when present") {
            val (fx, ws) = fixtureWithSchema()
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val appUri = uriOf(File(ws, "app.gradle.xdl"))
            fx.open(
                settingsUri,
                "settings {\n  presets [\n" +
                    "    /// A Java library pinned to 17.\n" +
                    "    java17Lib: javaLib { tags { append [\"from-preset\"] } }\n" +
                    "  ]\n}\n",
            )
            val appText = "java17Lib {\n  tags { append [\"from-config\"] }\n}\n"
            fx.open(appUri, appText)
            fx.awaitIdle()

            val cursor = offsetToPosition(appText, appText.indexOf("tags") + 1)
            val text = fx.explainValue(appUri, cursor)

            text shouldContain "via preset 'java17Lib' → root javaLib (settings.gradle.xdl, settings)"
            text shouldContain "A Java library pinned to 17."
        }
    }

    context("the effective view of a documented ambient defaults rule") {
        test("the effective view of the settings document shows the doc above a documented ambient defaults rule") {
            val (fx, ws) = fixtureWithSchema()
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            fx.open(
                settingsUri,
                "settings {\n  defaults [\n" +
                    "    /// Always keep debug builds fast.\n" +
                    "    javaLib { javaVersion 17 }\n" +
                    "  ]\n}\n",
            )
            fx.awaitIdle()

            val text = fx.showEffectiveDefinition(settingsUri)
            text shouldContain "/// Always keep debug builds fast."
        }
    }

    context("cross-context: a plugin-layer documented preset in the consuming build script") {
        test("a plugin-layer documented preset surfaces its doc through completion and hover in the consuming build script") {
            val (fx, ws) = fixtureWithPlugins(
                PluginDefault(
                    "com.example.preset-plugin",
                    "presets [\n  /// Shared plugin-provided Java library.\n  java21Lib: javaLib { javaVersion 21 }\n]",
                    emptyList(),
                ),
            )
            val appUri = uriOf(File(ws, "app.gradle.xdl"))
            fx.open(appUri, "")
            fx.awaitIdle()

            val items = fx.coordinator.computeCompletion(appUri, Position(0, 0))
            val item = items.firstOrNull { it.label == "java21Lib" }
            check(item != null) { "expected a 'java21Lib' completion item; got ${items.map { it.label }}" }
            completionDoc(item) shouldBe "Shared plugin-provided Java library."

            fx.change(appUri, "java21Lib {}\n", version = 2)
            fx.awaitIdle()

            val hover = fx.coordinator.computeHover(appUri, Position(0, 3))
            val text = hoverText(hover)
            text shouldContain "Shared plugin-provided Java library."
            val docIndex = text.indexOf("Shared plugin-provided Java library.")
            val targetIndex = text.indexOf("target:")
            check(docIndex >= 0 && targetIndex >= 0) { "expected both the doc and 'target:' in:\n$text" }
            (docIndex < targetIndex) shouldBe true
        }
    }
})
