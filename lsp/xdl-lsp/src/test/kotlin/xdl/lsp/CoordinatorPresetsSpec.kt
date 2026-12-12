package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldContain as shouldContainItem
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.eclipse.lsp4j.CompletionItemKind
import org.eclipse.lsp4j.Diagnostic
import org.eclipse.lsp4j.DiagnosticSeverity
import org.eclipse.lsp4j.Position
import xdl.eval.EffectiveDefinitionDumper
import xdl.lsp.renderOrigin
import xdl.lsp.support.fixtureWithSchema
import xdl.lsp.support.offsetToPosition
import xdl.lsp.support.uriOf
import java.io.File

private const val CURSOR = "<>"

/**
 * The features of the server for presets (`docs/specs/presets-spec.md` §10): the evaluation of a document that
 * invokes one, completion at the positions of §6.2 and at the head of a named rule (§17.3), hover and goto.
 *
 * The schema has a root, a record and an extension, a head of each kind. A second root, `PythonLibrary`, gives two
 * plugins two heads for one preset name, which poisons the name.
 */
class CoordinatorPresetsSpec : FunSpec({

    val schema = """
        trait Jvmable { placeholder: Bool? }
        extension Audit for Jvmable {
          audit {
            level: Int = 1
          }
        }
        extension Metrics for Jvmable {
          metrics {
            rate: Int = 1
          }
        }
        record Jvm {
          memory: Int = 512
        }
        record Gpu {
          model: String = "x"
        }
        type Runtime = Jvm | Gpu
        record Outer {
          jvm: Jvm?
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
            debug: Bool = true
          }
        }
        root PythonLibrary {
          pyLib {
            pyVersion: String = "3.11"
          }
        }
        root Project with Jvmable {
          project {
            jvm: Jvm?
            runtime: Runtime?
            jvmList: [Jvm]?
            catalog: [String: Jvm]?
            outer: Outer?
          }
        }
    """.trimIndent() + "\n"

    /** The stand-in of the Gradle bootstrap schema; see [xdl.lsp.support.writeSchemaFiles]. */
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

    fun latestDiags(fx: xdl.lsp.support.CoordinatorFixture, uri: String): List<Diagnostic> =
        fx.client.published[uri]?.lastOrNull() ?: emptyList()

    fun hoverText(hover: org.eclipse.lsp4j.Hover?): String =
        hover?.contents?.let { if (it.isRight) it.right.value else "" } ?: ""

    /** The labels of the completion at the [CURSOR] in [markedApp], a project document opened without the marker. */
    fun bodyCompletionLabels(settingsText: String, markedApp: String): List<String> {
        val (fx, ws) = fixtureWithSchema()
        val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
        val appUri = uriOf(File(ws, "app.gradle.xdl"))
        val cursorOffset = markedApp.indexOf(CURSOR)
        check(cursorOffset >= 0) { "the app text must carry a '$CURSOR' cursor marker" }
        val appText = markedApp.replaceFirst(CURSOR, "")
        fx.open(settingsUri, settingsText)
        fx.open(appUri, appText)
        fx.awaitIdle()
        return fx.coordinator.computeCompletion(appUri, offsetToPosition(appText, cursorOffset)).map { it.label }
    }

    context("overlay plumbing") {
        test("a project doc evaluates clean with preset-supplied values via the overlay") {
            val (fx, ws) = fixtureWithSchema()
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val appUri = uriOf(File(ws, "app.gradle.xdl"))
            fx.open(settingsUri, "settings {\n  presets [\n    java17Lib: javaLib { javaVersion 17 }\n  ]\n}\n")
            fx.open(appUri, "java17Lib {}\n")
            fx.awaitIdle()

            latestDiags(fx, appUri).filter { it.severity == DiagnosticSeverity.Error } shouldBe emptyList()
            val def = fx.coordinator.getEffectiveDefinition(appUri)
            check(def != null) { "expected a cached effective definition for $appUri" }
            EffectiveDefinitionDumper.dump(def) shouldContain
                "javaVersion: Int = 17 (settings preset 'java17Lib' for root javaLib)"
        }

        test("ownDefaults surfaces a preset diagnostic on a hostless (fallback) context (D3)") {
            val ws = tempdir().realpathed()
            val fx = xdl.lsp.support.CoordinatorFixture()
            fx.openSchema(uriOf(File(ws, "s.xdls")), schema)
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            // A key that is not an identifier, an error at the key (`docs/specs/presets-spec.md` §4). The context has
            // no host, so only `ownDefaults` reads the `presets` slot.
            fx.open(settingsUri, "settings {\n  presets [\n    \"bad name\": javaLib { javaVersion 17 }\n  ]\n}\n")
            fx.awaitIdle()

            val diags = latestDiags(fx, settingsUri)
            diags.any { Diagnostics.messageText(it).contains("is not an invocable identifier") } shouldBe true
        }
    }

    context("completion at the three invocation positions") {
        test("top-level completion offers a root-headed preset name and excludes a shadowed one") {
            val (fx, ws) = fixtureWithSchema()
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val appUri = uriOf(File(ws, "app.gradle.xdl"))
            fx.open(
                settingsUri,
                "settings {\n  presets [\n" +
                    "    java17Lib: javaLib { javaVersion 17 }\n" +
                    "    javaLib: javaLib { javaVersion 8 }\n" + // shadowed by the root's block name
                    "  ]\n}\n",
            )
            fx.open(appUri, "")
            fx.awaitIdle()

            val items = fx.coordinator.computeCompletion(appUri, Position(0, 0))
            val presetItem = items.firstOrNull { it.label == "java17Lib" }
            check(presetItem != null) { "expected a 'java17Lib' completion item; got ${items.map { it.label }}" }
            presetItem.detail shouldBe "preset → root javaLib"
            presetItem.kind shouldBe CompletionItemKind.Class

            // Only the root's item has the label `javaLib`.
            items.none { it.label == "javaLib" && it.detail?.startsWith("preset") == true } shouldBe true
        }

        test("top-level completion excludes a whole-poisoned preset name") {
            val (fx, ws) = fixtureWithPlugins(
                PluginDefault("com.example.a", "presets [\n  toolLib: javaLib { javaVersion 17 }\n]", emptyList()),
                PluginDefault("com.example.b", "presets [\n  toolLib: pyLib { pyVersion \"3.9\" }\n]", emptyList()),
            )
            val appUri = uriOf(File(ws, "app.gradle.xdl"))
            fx.open(appUri, "")
            fx.awaitIdle()

            val items = fx.coordinator.computeCompletion(appUri, Position(0, 0))
            items.none { it.label == "toolLib" } shouldBe true
        }

        test("value-position completion offers a record-headed preset targeting the property's record type") {
            val (fx, ws) = fixtureWithSchema()
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val appUri = uriOf(File(ws, "app.gradle.xdl"))
            fx.open(settingsUri, "settings {\n  presets [\n    bigMem: Jvm { memory 4096 }\n  ]\n}\n")
            val appText = "project {\n  jvm \n}\n"
            fx.open(appUri, appText)
            fx.awaitIdle()

            val cursor = offsetToPosition(appText, appText.indexOf("jvm ") + "jvm ".length)
            val items = fx.coordinator.computeCompletion(appUri, cursor)
            val item = items.firstOrNull { it.label == "bigMem" }
            check(item != null) { "expected a 'bigMem' completion item; got ${items.map { it.label }}" }
            item.detail shouldBe "preset → record Jvm"
        }

        test("value-position completion offers a record-headed preset with a partial prefix typed") {
            val (fx, ws) = fixtureWithSchema()
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val appUri = uriOf(File(ws, "app.gradle.xdl"))
            fx.open(settingsUri, "settings {\n  presets [\n    bigMem: Jvm { memory 4096 }\n  ]\n}\n")
            val appText = "project {\n  jvm big\n}\n"
            fx.open(appUri, appText)
            fx.awaitIdle()

            val cursor = offsetToPosition(appText, appText.indexOf("jvm big") + "jvm big".length)
            val items = fx.coordinator.computeCompletion(appUri, cursor)
            items.any { it.label == "bigMem" } shouldBe true
        }

        test("value-position completion offers a record-headed preset for a union branch") {
            val (fx, ws) = fixtureWithSchema()
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val appUri = uriOf(File(ws, "app.gradle.xdl"))
            fx.open(settingsUri, "settings {\n  presets [\n    bigMem: Jvm { memory 4096 }\n  ]\n}\n")
            val appText = "project {\n  runtime \n}\n"
            fx.open(appUri, appText)
            fx.awaitIdle()

            val cursor = offsetToPosition(appText, appText.indexOf("runtime ") + "runtime ".length)
            val items = fx.coordinator.computeCompletion(appUri, cursor)
            items.any { it.label == "bigMem" } shouldBe true
        }

        test("value-position completion offers a record-headed preset inside a [T] list-typed property") {
            val (fx, ws) = fixtureWithSchema()
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val appUri = uriOf(File(ws, "app.gradle.xdl"))
            fx.open(settingsUri, "settings {\n  presets [\n    bigMem: Jvm { memory 4096 }\n  ]\n}\n")
            val appText = "project {\n  jvmList [\n    \n  ]\n}\n"
            fx.open(appUri, appText)
            fx.awaitIdle()

            val cursor = offsetToPosition(appText, appText.indexOf("[\n    \n") + "[\n    ".length)
            val items = fx.coordinator.computeCompletion(appUri, cursor)
            items.any { it.label == "bigMem" } shouldBe true
        }

        test("value-position completion offers a record-headed preset inside a [K:V] map-typed property") {
            val (fx, ws) = fixtureWithSchema()
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val appUri = uriOf(File(ws, "app.gradle.xdl"))
            fx.open(settingsUri, "settings {\n  presets [\n    bigMem: Jvm { memory 4096 }\n  ]\n}\n")
            val appText = "project {\n  catalog [\n    k: \n  ]\n}\n"
            fx.open(appUri, appText)
            fx.awaitIdle()

            val cursor = offsetToPosition(appText, appText.indexOf("k: ") + "k: ".length)
            val items = fx.coordinator.computeCompletion(appUri, cursor)
            items.any { it.label == "bigMem" } shouldBe true
        }

        test("value-position completion offers a record-headed preset for a property nested inside another record") {
            val (fx, ws) = fixtureWithSchema()
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val appUri = uriOf(File(ws, "app.gradle.xdl"))
            fx.open(settingsUri, "settings {\n  presets [\n    bigMem: Jvm { memory 4096 }\n  ]\n}\n")
            val appText = "project {\n  outer {\n    jvm \n  }\n}\n"
            fx.open(appUri, appText)
            fx.awaitIdle()

            val cursor = offsetToPosition(appText, appText.indexOf("jvm \n  }") + "jvm ".length)
            val items = fx.coordinator.computeCompletion(appUri, cursor)
            items.any { it.label == "bigMem" } shouldBe true
        }

        test("body-position completion offers an extension-headed preset applicable to the enclosing scope") {
            val (fx, ws) = fixtureWithSchema()
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val appUri = uriOf(File(ws, "app.gradle.xdl"))
            fx.open(settingsUri, "settings {\n  presets [\n    auditPack: Audit { level 5 }\n  ]\n}\n")
            val appText = "project {\n  \n}\n"
            fx.open(appUri, appText)
            fx.awaitIdle()

            val cursor = offsetToPosition(appText, appText.indexOf("  \n") + 2)
            val items = fx.coordinator.computeCompletion(appUri, cursor)
            val item = items.firstOrNull { it.label == "auditPack" }
            check(item != null) { "expected an 'auditPack' completion item; got ${items.map { it.label }}" }
            item.detail shouldBe "preset → extension audit"
        }
    }

    context("completion vs. double activation") {
        // A written activation or invocation of a preset hides each item that activates its extension again; see
        // `activatedExtensionNames` in `Completions.kt`.

        val twoPresetsOnTwoExtensions =
            "settings {\n  presets [\n" +
                "    auditPack: Audit { level 5 }\n" +
                "    metricsPack: Metrics { rate 5 }\n" +
                "  ]\n}\n"

        test("an extension-headed preset invocation suppresses both the preset and its target extension") {
            val labels = bodyCompletionLabels(
                twoPresetsOnTwoExtensions,
                "project {\n  auditPack {}\n  $CURSOR\n}\n",
            )
            labels.contains("audit") shouldBe false
            labels.contains("auditPack") shouldBe false
            // Another extension and its preset.
            labels shouldContainItem "metrics"
            labels shouldContainItem "metricsPack"
        }

        test("a literal extension activation suppresses a preset that targets the same extension") {
            val labels = bodyCompletionLabels(
                twoPresetsOnTwoExtensions,
                "project {\n  audit {}\n  $CURSOR\n}\n",
            )
            labels.contains("auditPack") shouldBe false
            labels.contains("audit") shouldBe false
            labels shouldContainItem "metrics"
            labels shouldContainItem "metricsPack"
        }

        test("two presets on the same extension: invoking one suppresses the other") {
            val labels = bodyCompletionLabels(
                "settings {\n  presets [\n" +
                    "    auditPack: Audit { level 5 }\n" +
                    "    auditAlt: Audit { level 9 }\n" +
                    "  ]\n}\n",
                "project {\n  auditPack {}\n  $CURSOR\n}\n",
            )
            labels.contains("auditAlt") shouldBe false
            labels.contains("audit") shouldBe false
        }

        test("an activation written BELOW the cursor suppresses just the same (the probe scans past it)") {
            val labels = bodyCompletionLabels(
                twoPresetsOnTwoExtensions,
                "project {\n  $CURSOR\n  auditPack {}\n}\n",
            )
            labels.contains("audit") shouldBe false
            labels.contains("auditPack") shouldBe false
            labels shouldContainItem "metricsPack"
        }

        test("a property assignment sharing a preset's name does not suppress that preset's target") {
            // `jvm` is a property of `project` and a preset on `Audit`. In the body, `jvm { memory 1024 }` assigns the
            // property and invokes no preset.
            val labels = bodyCompletionLabels(
                "settings {\n  presets [\n    jvm: Audit { level 5 }\n  ]\n}\n",
                "project {\n  jvm { memory 1024 }\n  $CURSOR\n}\n",
            )
            labels shouldContainItem "audit"
        }
    }

    context("completion inside an invoked preset's own body") {
        // A body whose head names a preset completes against the preset's target. The schema is in a package, and
        // a container op is written in the record-headed preset. `Audit` gives an extension head.
        val javaLibrarySchema = """
            package my

            root Settings {
              settings {
                defaults: [default]?
                presets: [String: default]?
              }
            }
            trait Auditable {}
            extension Audit for Auditable {
              audit {
                level: Int = 1
              }
            }
            root JavaLibrary with Auditable {
              javaLib {
                javaVersion: Int = 17
                dependencies: Dependencies?
              }
            }
            record Dependencies {
              api: [String]
            }
        """.trimIndent() + "\n"

        fun fixtureWithJavaLibrarySchema() = fixtureWithSchema(javaLibrarySchema)

        val settingsWithBothPresets =
            "settings {\n  presets [\n" +
                "    java21Lib: javaLib { javaVersion 21 }\n" +
                "    settingsDeps: Dependencies { api { append [\"settings\"] } }\n" +
                "  ]\n}\n"

        test("body completion inside a root-headed preset's own invocation body offers the target's properties") {
            val (fx, ws) = fixtureWithJavaLibrarySchema()
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val appUri = uriOf(File(ws, "app.gradle.xdl"))
            fx.open(settingsUri, settingsWithBothPresets)
            val appText = "java21Lib {\n  \n}\n"
            fx.open(appUri, appText)
            fx.awaitIdle()

            val cursor = offsetToPosition(appText, appText.indexOf("  \n") + 2)
            val items = fx.coordinator.computeCompletion(appUri, cursor)
            val labels = items.map { it.label }
            labels shouldContainItem "javaVersion"
            labels shouldContainItem "dependencies"
        }

        test("value-position completion inside a root-headed preset's body offers a record preset alongside the ordinary record snippet") {
            val (fx, ws) = fixtureWithJavaLibrarySchema()
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val appUri = uriOf(File(ws, "app.gradle.xdl"))
            fx.open(settingsUri, settingsWithBothPresets)
            val appText = "java21Lib {\n  dependencies \n}\n"
            fx.open(appUri, appText)
            fx.awaitIdle()

            val cursor = offsetToPosition(appText, appText.indexOf("dependencies ") + "dependencies ".length)
            val items = fx.coordinator.computeCompletion(appUri, cursor)
            val labels = items.map { it.label }
            labels shouldContainItem "settingsDeps"
            labels shouldContainItem "Dependencies"
            items.first { it.label == "settingsDeps" }.detail shouldBe "preset → record Dependencies"
        }

        test("body completion inside a record-headed preset used as a typed-record value offers the target record's properties") {
            val (fx, ws) = fixtureWithJavaLibrarySchema()
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val appUri = uriOf(File(ws, "app.gradle.xdl"))
            fx.open(settingsUri, settingsWithBothPresets)
            val appText = "javaLib {\n  dependencies settingsDeps {\n    \n  }\n}\n"
            fx.open(appUri, appText)
            fx.awaitIdle()

            val cursor = offsetToPosition(appText, appText.indexOf("    \n") + 4)
            val items = fx.coordinator.computeCompletion(appUri, cursor)
            items.map { it.label } shouldContainItem "api"
        }

        test("body completion resolves a record-headed preset nested inside a root-headed preset's own body (nested depth)") {
            val (fx, ws) = fixtureWithJavaLibrarySchema()
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val appUri = uriOf(File(ws, "app.gradle.xdl"))
            fx.open(settingsUri, settingsWithBothPresets)
            val appText = "java21Lib {\n  dependencies settingsDeps {\n    \n  }\n}\n"
            fx.open(appUri, appText)
            fx.awaitIdle()

            val cursor = offsetToPosition(appText, appText.indexOf("    \n") + 4)
            val items = fx.coordinator.computeCompletion(appUri, cursor)
            items.map { it.label } shouldContainItem "api"
        }

        test("body completion inside an extension-headed preset's own activation body offers the extension's properties") {
            // The activation position, which `resolveExtensionActivationScope` in `Completions.kt` resolves.
            val (fx, ws) = fixtureWithJavaLibrarySchema()
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val appUri = uriOf(File(ws, "app.gradle.xdl"))
            fx.open(
                settingsUri,
                "settings {\n  presets [\n" +
                    "    java21Lib: javaLib { javaVersion 21 }\n" +
                    "    auditPack: audit { level 3 }\n" +
                    "  ]\n}\n",
            )
            val appText = "java21Lib {\n  auditPack {\n    \n  }\n}\n"
            fx.open(appUri, appText)
            fx.awaitIdle()

            val cursor = offsetToPosition(appText, appText.indexOf("    \n") + 4)
            val items = fx.coordinator.computeCompletion(appUri, cursor)
            items.map { it.label } shouldContainItem "level"
        }

        test("the schema-named equivalents keep completing identically once the preset table fallback is in place") {
            val (fx, ws) = fixtureWithJavaLibrarySchema()
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val appUri = uriOf(File(ws, "app.gradle.xdl"))
            fx.open(settingsUri, settingsWithBothPresets)
            val appText = "javaLib {\n  \n}\n"
            fx.open(appUri, appText)
            fx.awaitIdle()

            val cursor = offsetToPosition(appText, appText.indexOf("  \n") + 2)
            val items = fx.coordinator.computeCompletion(appUri, cursor)
            val labels = items.map { it.label }
            labels shouldContainItem "javaVersion"
            labels shouldContainItem "dependencies"
        }
    }

    context("rule-authoring generalizations inside `[String: default]`") {
        test("rule-body completion inside a presets map entry offers the target scope's own properties") {
            val (fx, ws) = fixtureWithSchema()
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val text = "settings {\n  presets [\n    java17Lib: javaLib {  }\n  ]\n}\n"
            fx.open(settingsUri, text)
            fx.awaitIdle()

            val cursor = offsetToPosition(text, text.indexOf("javaLib {  }") + "javaLib { ".length)
            val items = fx.coordinator.computeCompletion(settingsUri, cursor)
            val labels = items.map { it.label }
            labels shouldContainItem "javaVersion"
            labels shouldContainItem "debug"
        }

        test("rule-head completion at a presets map value offers only concrete heads, no traits") {
            val (fx, ws) = fixtureWithSchema()
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val text = "settings {\n  presets [\n    x: \n  ]\n}\n"
            fx.open(settingsUri, text)
            fx.awaitIdle()

            val cursor = offsetToPosition(text, text.indexOf("x: ") + "x: ".length)
            val items = fx.coordinator.computeCompletion(settingsUri, cursor)
            val labels = items.map { it.label }
            labels shouldContainItem "javaLib"
            labels shouldContainItem "audit"
            labels shouldContainItem "Jvm"
            // A trait, which an ambient rule's head may name and a preset's may not (`docs/specs/presets-spec.md` §4).
            labels.contains("Jvmable") shouldBe false
        }
    }

    context("§17.3 head refinement: the named-rule head position widens to the live table") {
        /**
         * A fixture whose base preset is a plugin's. The settings document does not parse while its head is unwritten,
         * and then contributes no preset to the table.
         */
        fun fixtureWithBasePreset() = fixtureWithPlugins(
            PluginDefault("com.example.a", "presets [\n  bigMem: Jvm { memory 4096 }\n]", emptyList()),
        )

        test("rule-head completion at a presets map value offers live preset names alongside schema heads") {
            val (fx, ws) = fixtureWithBasePreset()
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val text = "settings {\n  presets [\n    tuned: \n  ]\n}\n"
            fx.open(settingsUri, text)
            fx.awaitIdle()

            val cursor = offsetToPosition(text, text.indexOf("tuned: ") + "tuned: ".length)
            val items = fx.coordinator.computeCompletion(settingsUri, cursor)
            val labels = items.map { it.label }
            // The heads that the schema declares (`docs/specs/presets-spec.md` §6.1).
            labels shouldContainItem "javaLib"
            labels shouldContainItem "Jvm"
            // A preset of the table, with the kind of the scope its entry resolved to
            // (`docs/specs/presets-spec.md` §17.3).
            val item = items.firstOrNull { it.label == "bigMem" }
            check(item != null) { "expected a 'bigMem' rule-head item; got $labels" }
            item.kind shouldBe CompletionItemKind.Struct
            item.detail shouldBe "preset → record Jvm"
            // The name that this rule defines, whose refinement would be a cycle (`docs/specs/presets-spec.md` §17.3).
            labels.contains("tuned") shouldBe false
        }

        test("rule-head completion offers a partially-typed preset name") {
            val (fx, ws) = fixtureWithBasePreset()
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val text = "settings {\n  presets [\n    tuned: big\n  ]\n}\n"
            fx.open(settingsUri, text)
            fx.awaitIdle()

            val cursor = offsetToPosition(text, text.indexOf("tuned: big") + "tuned: big".length)
            val items = fx.coordinator.computeCompletion(settingsUri, cursor)
            items.map { it.label } shouldContainItem "bigMem"
        }

        test("a shadowed preset name is never offered at a rule head (it is un-refinable, §17.3)") {
            // A head `Jvm` names the record, which shadows the preset of that name
            // (`docs/specs/presets-spec.md` §6.1).
            val (fx, ws) = fixtureWithPlugins(
                PluginDefault("com.example.a", "presets [\n  Jvm: javaLib { javaVersion 17 }\n]", emptyList()),
            )
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val text = "settings {\n  presets [\n    tuned: \n  ]\n}\n"
            fx.open(settingsUri, text)
            fx.awaitIdle()

            val cursor = offsetToPosition(text, text.indexOf("tuned: ") + "tuned: ".length)
            val items = fx.coordinator.computeCompletion(settingsUri, cursor)
            val jvmItems = items.filter { it.label == "Jvm" }
            jvmItems.map { it.detail } shouldBe listOf("record Jvm")
        }

        test("ambient rule-head completion never offers preset names (§17.3: ambient heads stay concrete)") {
            val (fx, ws) = fixtureWithBasePreset()
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val text = "settings {\n  defaults [\n    \n  ]\n}\n"
            fx.open(settingsUri, text)
            fx.awaitIdle()

            val cursor = offsetToPosition(text, text.indexOf("defaults [") + "defaults [".length)
            val items = fx.coordinator.computeCompletion(settingsUri, cursor)
            val labels = items.map { it.label }
            // The heads of an ambient rule, traits among them, and no preset (`docs/specs/presets-spec.md` §17.3).
            labels shouldContainItem "javaLib"
            labels shouldContainItem "Jvmable"
            labels.contains("bigMem") shouldBe false
        }
    }

    context("§17.3: a refined extension-headed preset inherits its base's target") {
        // The target of the refined preset is its base's (`docs/specs/presets-spec.md` §17.3), which
        // `activatedExtensionNames` in `Completions.kt` reads from the table.

        val refinedExtensionPresets =
            "settings {\n  presets [\n" +
                "    auditPack: Audit { level 5 }\n" +
                "    strictAudit: auditPack { level 9 }\n" +
                "    metricsPack: Metrics { rate 5 }\n" +
                "  ]\n}\n"

        test("invoking a refined extension-headed preset suppresses its inherited target and every sibling") {
            val labels = bodyCompletionLabels(
                refinedExtensionPresets,
                "project {\n  strictAudit {}\n  $CURSOR\n}\n",
            )
            labels.contains("audit") shouldBe false
            labels.contains("auditPack") shouldBe false
            labels.contains("strictAudit") shouldBe false
            // Another extension and its preset.
            labels shouldContainItem "metrics"
            labels shouldContainItem "metricsPack"
        }

        test("a literal extension activation suppresses a refined preset targeting that same extension") {
            val labels = bodyCompletionLabels(
                refinedExtensionPresets,
                "project {\n  audit {}\n  $CURSOR\n}\n",
            )
            labels.contains("strictAudit") shouldBe false
            labels.contains("auditPack") shouldBe false
            labels shouldContainItem "metricsPack"
        }
    }

    context("hover and goto-definition on an invocation head") {
        test("hover on a top-level invocation head names the preset, its target, and the definition site") {
            val (fx, ws) = fixtureWithSchema()
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val appUri = uriOf(File(ws, "app.gradle.xdl"))
            fx.open(settingsUri, "settings {\n  presets [\n    java17Lib: javaLib { javaVersion 17 }\n  ]\n}\n")
            fx.open(appUri, "java17Lib {}\n")
            fx.awaitIdle()

            val hover = fx.coordinator.computeHover(appUri, Position(0, 3))
            val text = hoverText(hover)
            text shouldContain "Preset 'java17Lib'"
            text shouldContain "root `javaLib`"
            text shouldContain "settings.gradle.xdl"
            // The sections of the preset come before the hover of its root.
            val presetIndex = text.indexOf("Preset 'java17Lib'")
            val baseIndex = text.indexOf("**JavaLibrary** (root)")
            check(presetIndex >= 0 && baseIndex >= 0) { "expected both the preset title and the base root header in:\n$text" }
            (presetIndex < baseIndex) shouldBe true
        }

        test("a schema-named head keeps its ordinary hover, unaffected by the preset table") {
            val (fx, ws) = fixtureWithSchema()
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val appUri = uriOf(File(ws, "app.gradle.xdl"))
            fx.open(settingsUri, "settings {\n  presets [\n    java17Lib: javaLib { javaVersion 17 }\n  ]\n}\n")
            fx.open(appUri, "javaLib {\n  javaVersion 8\n}\n")
            fx.awaitIdle()

            val hover = fx.coordinator.computeHover(appUri, Position(0, 3))
            val text = hoverText(hover)
            text shouldContain "(root)"
            text.contains("Preset") shouldBe false
        }

        test("goto-definition on an invocation head lands on the map-entry key in the defining document") {
            val (fx, ws) = fixtureWithSchema()
            val settingsFile = File(ws, "settings.gradle.xdl")
            val settingsUri = uriOf(settingsFile)
            val appUri = uriOf(File(ws, "app.gradle.xdl"))
            val settingsText = "settings {\n  presets [\n    java17Lib: javaLib { javaVersion 17 }\n  ]\n}\n"
            fx.open(settingsUri, settingsText)
            fx.open(appUri, "java17Lib {}\n")
            fx.awaitIdle()

            val location = fx.coordinator.computeDefinition(appUri, Position(0, 3))
            check(location != null) { "expected a goto-definition location for the java17Lib invocation head" }
            location.uri shouldBe settingsUri
            val keyStart = settingsText.indexOf("java17Lib:")
            val keyPos = offsetToPosition(settingsText, keyStart)
            location.range.start shouldBe keyPos
        }

        test("goto-definition on a refined preset HEAD lands on the base's map-entry key") {
            // The head names the base preset (`docs/specs/presets-spec.md` §17.3). The cached tree has no node for it,
            // so goto reads it from the parse (`PresetSupport.liveInvocationEntry`).
            val (fx, ws) = fixtureWithSchema()
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val settingsText = "settings {\n  presets [\n" +
                "    bigMem: Jvm { memory 4096 }\n" +
                "    tuned: bigMem { memory 8192 }\n" +
                "  ]\n}\n"
            fx.open(settingsUri, settingsText)
            fx.awaitIdle()

            // The refinement composes with no error.
            latestDiags(fx, settingsUri).filter { it.severity == DiagnosticSeverity.Error } shouldBe emptyList()

            val headOffset = settingsText.indexOf("tuned: bigMem") + "tuned: ".length
            val location = fx.coordinator.computeDefinition(settingsUri, offsetToPosition(settingsText, headOffset))
            check(location != null) { "expected a goto-definition location for the refined 'bigMem' head" }
            location.uri shouldBe settingsUri
            location.range.start shouldBe offsetToPosition(settingsText, settingsText.indexOf("bigMem:"))
        }

        test("goto-definition on a CONCRETE rule head still lands on the schema declaration") {
            // A head that names a declaration reads the schema before the table (`docs/specs/presets-spec.md` §6.1).
            val (fx, ws) = fixtureWithSchema()
            val schemaUri = uriOf(File(ws, "schemas/s.xdls"))
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val settingsText = "settings {\n  presets [\n    bigMem: Jvm { memory 4096 }\n  ]\n}\n"
            fx.open(settingsUri, settingsText)
            fx.awaitIdle()

            val headOffset = settingsText.indexOf("Jvm {")
            val location = fx.coordinator.computeDefinition(settingsUri, offsetToPosition(settingsText, headOffset))
            check(location != null) { "expected a goto-definition location for the concrete 'Jvm' head" }
            location.uri shouldBe schemaUri
        }

        test("hover on a poisoned invocation head states the conflict") {
            val (fx, ws) = fixtureWithPlugins(
                PluginDefault("com.example.a", "presets [\n  toolLib: javaLib { javaVersion 17 }\n]", emptyList()),
                PluginDefault("com.example.b", "presets [\n  toolLib: pyLib { pyVersion \"3.9\" }\n]", emptyList()),
            )
            val appUri = uriOf(File(ws, "app.gradle.xdl"))
            fx.open(appUri, "toolLib {}\n")
            fx.awaitIdle()

            val hover = fx.coordinator.computeHover(appUri, Position(0, 3))
            val text = hoverText(hover)
            text shouldContain "Preset 'toolLib'"
            text shouldContain "conflicting defaults"
        }

        test("a head naming a shared root block name is never read as the preset of that name") {
            // A block name that two roots share shadows the preset of that name (`docs/specs/presets-spec.md` §6.1).
            val (fx, ws) = fixtureWithSchema(
                schema + "root AppOne {\n  app {\n    one: Int?\n  }\n}\n" +
                    "root AppTwo {\n  app {\n    two: Int?\n  }\n}\n",
            )
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val appUri = uriOf(File(ws, "app.gradle.xdl"))
            val emptyUri = uriOf(File(ws, "empty.gradle.xdl"))
            fx.open(settingsUri, "settings {\n  presets [\n    app: javaLib { javaVersion 17 }\n  ]\n}\n")
            fx.open(appUri, "app {}\n")
            fx.open(emptyUri, "")
            fx.awaitIdle()

            hoverText(fx.coordinator.computeHover(appUri, Position(0, 1))).contains("Preset") shouldBe false
            fx.coordinator.computeDefinition(appUri, Position(0, 1))?.uri.let { (it == settingsUri) shouldBe false }
            fx.coordinator.computeCompletion(emptyUri, Position(0, 0)).none { it.label == "app" } shouldBe true
        }

        test("renderOrigin labels a preset-supplied cell with the preset name, not 'defaults'") {
            val withoutPreset = renderOrigin("settings.gradle.xdl", "settings")
            withoutPreset shouldBe "settings.gradle.xdl"

            val withPreset = renderOrigin("settings.gradle.xdl", "settings", "java21Lib")
            withPreset shouldBe "settings.gradle.xdl (settings preset 'java21Lib')"

            val pluginWithoutPreset = renderOrigin("com.example.plugin.xdl", "plugin")
            pluginWithoutPreset shouldBe "com.example.plugin.xdl (plugin defaults)"

            val pluginWithPreset = renderOrigin("com.example.plugin.xdl", "plugin", "java21Lib")
            pluginWithPreset shouldBe "com.example.plugin.xdl (plugin preset 'java21Lib')"
        }

        test("hover on a plugin-preset invocation head labels its own bundled default with the preset name") {
            // The cells of this preset's bundle carry no preset name; see `withDefaultsSection` in `:xdl-lsp-core`.
            val (fx, ws) = fixtureWithPlugins(
                PluginDefault("com.example.preset-plugin", "presets [\n  java21Lib: javaLib { javaVersion 21 }\n]", emptyList()),
            )
            val appUri = uriOf(File(ws, "app.gradle.xdl"))
            fx.open(appUri, "java21Lib {}\n")
            fx.awaitIdle()

            val hover = fx.coordinator.computeHover(appUri, Position(0, 3))
            val text = hoverText(hover)
            text shouldContain "Preset 'java21Lib'"
            text shouldContain "Defaults in effect:"
            text shouldContain "javaVersion = 21"
            text shouldContain "(plugin preset 'java21Lib')"
            text shouldNotContain "(plugin defaults)"
        }
    }
})
