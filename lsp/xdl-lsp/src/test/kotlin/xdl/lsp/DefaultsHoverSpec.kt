package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.eclipse.lsp4j.Position
import java.io.File
import xdl.data.ParseResult as DataParseResult
import xdl.data.Parser as DataParser
import xdl.eval.DefaultsEnvironment
import xdl.eval.EffectiveComposedMap
import xdl.eval.EffectivePoison
import xdl.eval.EffectivePrimitive
import xdl.eval.PoisonContributor
import xdl.eval.PoisonedMapEntry
import xdl.eval.PrimitiveKind
import xdl.eval.PrimitiveValue
import xdl.eval.ResolvedMap
import xdl.eval.ResolvedPrimitive
import xdl.lsp.support.fixtureWithSchema
import xdl.lsp.support.offsetToPosition
import xdl.lsp.support.uriOf

/**
 * The hovers that show defaults: the "Defaults in effect" section of a root head (`withDefaultsSection` in
 * `:xdl-lsp-core`), the overrides clause of a written property, and the table and lines of a composed container
 * ([EffectiveValueHover]). The fixtures have the shape of those of [CoordinatorDefaultsSpec], a settings host and
 * the defaults of plugins.
 */
class DefaultsHoverSpec : FunSpec({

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

    /** The stand-in for the Gradle bootstrap schema; see [xdl.lsp.support.writeSchemaFiles]. */
    val bootstrap = """
        root PluginDescriptor {
          plugin {
            defaults: [default]?
          }
        }
    """.trimIndent() + "\n"

    fun fixtureWithSchema() = fixtureWithSchema(schema, bootstrap = bootstrap)

    fun hoverText(hover: org.eclipse.lsp4j.Hover?): String =
        hover?.contents?.let { if (it.isRight) it.right.value else "" } ?: ""

    test("hovering the root head shows a 'Defaults in effect' section naming the settings-host default") {
        val (fx, ws) = fixtureWithSchema()
        val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
        val appUri = uriOf(File(ws, "app.gradle.xdl"))

        fx.open(settingsUri, "settings {\n  defaults [\n    javaLib { version \"17\" }\n  ]\n}\n")
        fx.open(appUri, "javaLib {\n  name \"app\"\n}\n")
        fx.awaitIdle()

        val hover = fx.coordinator.computeHover(appUri, Position(0, 3))
        val text = hoverText(hover)
        text shouldContain "Defaults in effect:"
        text shouldContain "`version = \"17\"` — from `settings.gradle.xdl`"
    }

    test("hovering the root head with no applicable defaults leaves the hover unchanged (no section)") {
        val (fx, ws) = fixtureWithSchema()
        val appUri = uriOf(File(ws, "app.gradle.xdl"))

        // No settings host is open, and none is on disk.
        fx.open(appUri, "javaLib {\n  name \"app\"\n}\n")
        fx.awaitIdle()

        val hover = fx.coordinator.computeHover(appUri, Position(0, 3))
        val text = hoverText(hover)
        text shouldNotContain "Defaults in effect"
        text shouldBe "**JavaLibrary** (root)"
    }

    test("a plugin-contributed default's origin names the plugin (binary/external plugin fallback)") {
        val pluginDefaults = PluginDefault(
            "com.example.plugin",
            "defaults [\n  javaLib { version \"17\" }\n]",
            emptyList(),
        )
        val (fx, ws) = fixtureWithSchema(schema, listOf(pluginDefaults), bootstrap = bootstrap)

        val appUri = uriOf(File(ws, "app.gradle.xdl"))
        fx.open(appUri, "javaLib {\n  name \"app\"\n}\n")
        fx.awaitIdle()

        val hover = fx.coordinator.computeHover(appUri, Position(0, 3))
        val text = hoverText(hover)
        text shouldContain "Defaults in effect:"
        // The plugin has no live source in the workspace, so the server writes its defaults to a file named after
        // its id (`PluginDefaultsScratch`). `renderOrigin` names that file as any other.
        text shouldContain "`version = \"17\"` — from `com.example.plugin.xdl (plugin defaults)`"
    }

    test("hovering a config-written property that shadows a settings default shows value, config provenance, and the overriding origin") {
        val (fx, ws) = fixtureWithSchema()
        val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
        val appUri = uriOf(File(ws, "app.gradle.xdl"))

        fx.open(settingsUri, "settings {\n  defaults [\n    javaLib { version \"17\" }\n  ]\n}\n")
        fx.open(appUri, "javaLib {\n  name \"app\"\n  version \"18\"\n}\n")
        fx.awaitIdle()

        val hover = fx.coordinator.computeHover(appUri, Position(2, 3))
        val text = hoverText(hover)
        text shouldBe "**JavaLibrary.version**: `String?` = \"18\" — config; overrides `settings.gradle.xdl` (settings default)"
    }

    test("hovering a config-written property with no applicable default shows value and config provenance with no overrides clause") {
        val (fx, ws) = fixtureWithSchema()
        val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
        val appUri = uriOf(File(ws, "app.gradle.xdl"))

        fx.open(settingsUri, "settings {\n  defaults [\n    javaLib { version \"17\" }\n  ]\n}\n")
        fx.open(appUri, "javaLib {\n  name \"app\"\n  version \"18\"\n}\n")
        fx.awaitIdle()

        val hover = fx.coordinator.computeHover(appUri, Position(1, 3))
        val text = hoverText(hover)
        text shouldBe "**JavaLibrary.name**: `String` = \"app\" — config"
        text shouldNotContain "overrides"
    }

    /**
     * A schema with a list and a map that compose. Each property that a test hovers is written in the configuration,
     * since only a written property has the range of its name (`EffectiveProperty.nameLoc`).
     */
    val composableSchema = """
        root Settings {
          settings {
            defaults: [default]?
          }
        }
        root JavaLibrary {
          javaLib {
            name: String
            tags: [String]?
            versions: [String: String]?
          }
        }
    """.trimIndent() + "\n"

    fun composableFixtureWithSchema() = fixtureWithSchema(composableSchema)

    context("composed-container property hover") {
        test("hovering a composed list property renders the §4.1 fenced composition table") {
            val (fx, ws) = composableFixtureWithSchema()
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val appUri = uriOf(File(ws, "app.gradle.xdl"))

            fx.open(settingsUri, "settings {\n  defaults [\n    javaLib { tags { append [\"from-settings\"] } }\n  ]\n}\n")
            fx.open(appUri, "javaLib {\n  name \"app\"\n  tags { append [\"from-config\"] }\n}\n")
            fx.awaitIdle()

            val hover = fx.coordinator.computeHover(appUri, Position(2, 3))
            val text = hoverText(hover)
            // The origin is the name of the file, without its path (`docBasename` in `:xdl-lsp-core`).
            text shouldBe """
                **JavaLibrary.tags**: `[String]?` — composed from 2 contributions

                ```
                [0]: "from-settings" (settings.gradle.xdl, settings) — append
                [1]: "from-config" (config) — append
                ```
            """.trimIndent()
        }

        test("a config 'remove' of a contributed element renders the removed: sidecar") {
            val (fx, ws) = composableFixtureWithSchema()
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val appUri = uriOf(File(ws, "app.gradle.xdl"))

            fx.open(settingsUri, "settings {\n  defaults [\n    javaLib { tags { append [\"from-settings\"] } }\n  ]\n}\n")
            fx.open(
                appUri,
                "javaLib {\n  name \"app\"\n  tags { append [\"from-config\"] remove [\"from-settings\"] }\n}\n",
            )
            fx.awaitIdle()

            val hover = fx.coordinator.computeHover(appUri, Position(2, 3))
            val text = hoverText(hover)
            text shouldBe """
                **JavaLibrary.tags**: `[String]?` — composed from 2 contributions

                ```
                [0]: "from-config" (config) — append
                removed: "from-settings" (removed by config; added by settings.gradle.xdl, settings)
                ```
            """.trimIndent()
        }

        test("a composed list beyond 8 elements caps the hover rows and reports the remainder") {
            val (fx, ws) = composableFixtureWithSchema()
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val appUri = uriOf(File(ws, "app.gradle.xdl"))

            val tenTags = (0..9).joinToString(", ") { "\"t$it\"" }
            fx.open(settingsUri, "settings {\n  defaults [\n    javaLib { tags { append [$tenTags] } }\n  ]\n}\n")
            fx.open(appUri, "javaLib {\n  name \"app\"\n  tags { append [\"from-config\"] }\n}\n")
            fx.awaitIdle()

            val hover = fx.coordinator.computeHover(appUri, Position(2, 3))
            val text = hoverText(hover)
            // Deliberate: the text is concatenated, not a raw string with `trimIndent()`. The rows interpolated into a
            // raw string would start at column 0, and `trimIndent()` would then strip no indentation.
            val expectedRows = (0..7).joinToString("\n") { "[$it]: \"t$it\" (settings.gradle.xdl, settings) — append" }
            val expected = "**JavaLibrary.tags**: `[String]?` — composed from 2 contributions" +
                "\n\n```\n$expectedRows\n… 3 more contributions\n```"
            text shouldBe expected
        }
    }

    context("the `window:` hover line") {
        // The line reads the window of the fold at the projection, with the configuration's descriptor on top
        // (`EffectiveComposition.windowClip`). The `reset` of the configuration floors the `append` of the settings
        // below it, which the count of the header leaves out.

        test("config's own 'reset' floors a settings contribution — hover renders the window: line") {
            val (fx, ws) = composableFixtureWithSchema()
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val appUri = uriOf(File(ws, "app.gradle.xdl"))

            fx.open(settingsUri, "settings {\n  defaults [\n    javaLib { tags { append [\"from-settings\"] } }\n  ]\n}\n")
            fx.open(appUri, "javaLib {\n  name \"app\"\n  tags { reset [\"only\"] }\n}\n")
            fx.awaitIdle()

            val hover = fx.coordinator.computeHover(appUri, Position(2, 3))
            val text = hoverText(hover)
            text shouldBe """
                **JavaLibrary.tags**: `[String]?` — composed from 1 contribution

                ```
                [0]: "only" (config) — seed
                window: floored at config ('reset') — 1 contribution below unobserved
                ```
            """.trimIndent()
        }

        test("an ordinary append compose (no seal) renders no window: line") {
            val (fx, ws) = composableFixtureWithSchema()
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val appUri = uriOf(File(ws, "app.gradle.xdl"))

            fx.open(settingsUri, "settings {\n  defaults [\n    javaLib { tags { append [\"from-settings\"] } }\n  ]\n}\n")
            fx.open(appUri, "javaLib {\n  name \"app\"\n  tags { append [\"from-config\"] }\n}\n")
            fx.awaitIdle()

            val hover = fx.coordinator.computeHover(appUri, Position(2, 3))
            val text = hoverText(hover)
            text shouldNotContain "window:"
        }
    }

    context("\"Defaults in effect\" stops dropping non-scalar cells") {
        test("a scope with a composed list cell renders its contribution count in 'Defaults in effect'") {
            val (fx, ws) = composableFixtureWithSchema()
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val appUri = uriOf(File(ws, "app.gradle.xdl"))

            // Only the settings host writes `tags`.
            fx.open(settingsUri, "settings {\n  defaults [\n    javaLib { tags { append [\"from-settings\"] } }\n  ]\n}\n")
            fx.open(appUri, "javaLib {\n  name \"app\"\n}\n")
            fx.awaitIdle()

            val hover = fx.coordinator.computeHover(appUri, Position(0, 3))
            val text = hoverText(hover)
            text shouldContain "Defaults in effect:"
            text shouldContain "`tags` = [1 contribution]"
        }

        test("a scope with a poisoned cell renders a conflicting-defaults warning naming both contributors") {
            // Two applied plugins, neither of which depends on the other, write different values for `version`.
            val pluginDefaults = listOf(
                PluginDefault("com.example.a", "defaults [\n  javaLib { version \"from-a\" }\n]", emptyList()),
                PluginDefault("com.example.b", "defaults [\n  javaLib { version \"from-b\" }\n]", emptyList()),
            )
            val (fx, ws) = fixtureWithSchema(schema, pluginDefaults, bootstrap = bootstrap)

            val appUri = uriOf(File(ws, "app.gradle.xdl"))
            fx.open(appUri, "javaLib {\n  name \"app\"\n}\n")
            fx.awaitIdle()

            val hover = fx.coordinator.computeHover(appUri, Position(0, 3))
            val text = hoverText(hover)
            text shouldContain "Defaults in effect:"
            text shouldContain "`version` — ⚠ conflicting defaults ("
            text shouldContain "com.example.a = \"from-a\""
            text shouldContain "com.example.b = \"from-b\""
            text shouldContain " vs "
        }

        test("the no-applicable-defaults hover stays byte-identical (no section) with the new cell kinds in play") {
            val (fx, ws) = fixtureWithSchema()
            val appUri = uriOf(File(ws, "app.gradle.xdl"))

            fx.open(appUri, "javaLib {\n  name \"app\"\n}\n")
            fx.awaitIdle()

            val hover = fx.coordinator.computeHover(appUri, Position(0, 3))
            val text = hoverText(hover)
            text shouldNotContain "Defaults in effect"
            text shouldBe "**JavaLibrary** (root)"
        }
    }

    context("composition FoundNodes") {
        test("hovering a composed list's opening bracket renders the same header + table as the property hover") {
            val (fx, ws) = composableFixtureWithSchema()
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val appUri = uriOf(File(ws, "app.gradle.xdl"))
            val appText = "javaLib {\n  name \"app\"\n  tags { append [\"from-config\"] }\n}\n"

            fx.open(settingsUri, "settings {\n  defaults [\n    javaLib { tags { append [\"from-settings\"] } }\n  ]\n}\n")
            fx.open(appUri, appText)
            fx.awaitIdle()

            val bracePos = offsetToPosition(appText, appText.indexOf('{', appText.indexOf("tags")))
            val hover = fx.coordinator.computeHover(appUri, bracePos)
            val text = hoverText(hover)
            // The opening shows the type of the value, with no `?`, which belongs to the declaration of the property.
            text shouldBe """
                `[String]` — composed from 2 contributions

                ```
                [0]: "from-settings" (settings.gradle.xdl, settings) — append
                [1]: "from-config" (config) — append
                ```
            """.trimIndent()
        }

        test("hovering a config-origin composed list element renders the one-line element hover") {
            val (fx, ws) = composableFixtureWithSchema()
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val appUri = uriOf(File(ws, "app.gradle.xdl"))
            val appText = "javaLib {\n  name \"app\"\n  tags { append [\"from-config\"] }\n}\n"

            fx.open(settingsUri, "settings {\n  defaults [\n    javaLib { tags { append [\"from-settings\"] } }\n  ]\n}\n")
            fx.open(appUri, appText)
            fx.awaitIdle()

            val elementPos = offsetToPosition(appText, appText.indexOf("\"from-config\"") + 2)
            val hover = fx.coordinator.computeHover(appUri, elementPos)
            hoverText(hover) shouldBe "[1]: \"from-config\" — appended by config"
        }

        test("hovering a composed map's opening bracket renders the header + table") {
            val (fx, ws) = composableFixtureWithSchema()
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val appUri = uriOf(File(ws, "app.gradle.xdl"))
            val appText = "javaLib {\n  name \"app\"\n  versions { put [a: \"from-config-a\"] }\n}\n"

            fx.open(settingsUri, "settings {\n  defaults [\n    javaLib { versions { put [b: \"from-settings-b\"] } }\n  ]\n}\n")
            fx.open(appUri, appText)
            fx.awaitIdle()

            val bracePos = offsetToPosition(appText, appText.indexOf('{', appText.indexOf("versions")))
            val hover = fx.coordinator.computeHover(appUri, bracePos)
            val text = hoverText(hover)
            // The entries are in insertion order (`docs/specs/map-ordering-spec.md` §1), so `b` of the settings
            // comes before `a` of the configuration.
            text shouldBe """
                `[String: String]` — composed from 2 contributions

                ```
                "b": "from-settings-b" (settings.gradle.xdl, settings) — put
                "a": "from-config-a" (config) — put
                ```
            """.trimIndent()
        }

        test("hovering a config-origin composed map entry's VALUE renders the one-line entry hover") {
            val (fx, ws) = composableFixtureWithSchema()
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val appUri = uriOf(File(ws, "app.gradle.xdl"))
            val appText = "javaLib {\n  name \"app\"\n  versions { put [a: \"from-config-a\"] }\n}\n"

            fx.open(settingsUri, "settings {\n  defaults [\n    javaLib { versions { put [b: \"from-settings-b\"] } }\n  ]\n}\n")
            fx.open(appUri, appText)
            fx.awaitIdle()

            val valuePos = offsetToPosition(appText, appText.indexOf("\"from-config-a\"") + 2)
            val hover = fx.coordinator.computeHover(appUri, valuePos)
            hoverText(hover) shouldBe "`\"a\"`: \"from-config-a\" — put by config"
        }

        test("hovering a config-origin composed map entry's KEY renders the same one-line entry hover") {
            val (fx, ws) = composableFixtureWithSchema()
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val appUri = uriOf(File(ws, "app.gradle.xdl"))
            val appText = "javaLib {\n  name \"app\"\n  versions { put [a: \"from-config-a\"] }\n}\n"

            fx.open(settingsUri, "settings {\n  defaults [\n    javaLib { versions { put [b: \"from-settings-b\"] } }\n  ]\n}\n")
            fx.open(appUri, appText)
            fx.awaitIdle()

            val keyPos = offsetToPosition(appText, appText.indexOf("[a:") + 1)
            val hover = fx.coordinator.computeHover(appUri, keyPos)
            hoverText(hover) shouldBe "`\"a\"`: \"from-config-a\" — put by config"
        }

        test("hovering a config-origin composed map entry that OVERRIDES a settings entry names the overridden origin") {
            val (fx, ws) = composableFixtureWithSchema()
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val appUri = uriOf(File(ws, "app.gradle.xdl"))
            // Different values for the key `a` are written in the settings and in the configuration.
            val appText = "javaLib {\n  name \"app\"\n  versions { put [a: \"from-config-a\"] }\n}\n"

            fx.open(settingsUri, "settings {\n  defaults [\n    javaLib { versions { put [a: \"from-settings-a\"] } }\n  ]\n}\n")
            fx.open(appUri, appText)
            fx.awaitIdle()

            val valuePos = offsetToPosition(appText, appText.indexOf("\"from-config-a\"") + 2)
            val hover = fx.coordinator.computeHover(appUri, valuePos)
            hoverText(hover) shouldBe "`\"a\"`: \"from-config-a\" — put by config; overrides `settings.gradle.xdl` (settings)"
        }
    }

    context("the poison nodes, rendered from a hand-built FoundNode") {
        // A poisoned entry or value carries the range of a rule's document, or none, where a cursor in the
        // configuration does not reach it (see `findInPoisonedMapEntry` and `classifyValue` in
        // `EffectiveValueFinder.kt`). The tests call `EffectiveValueHover.compute` on a hand-built `FoundNode` instead
        // of a cursor.

        val stringType = ResolvedPrimitive(PrimitiveKind.String)

        fun paddedSourceMap(): xdl.text.SourceMap {
            // A text longer than every offset of the hand-built nodes, so that `Positions.rangeFor` clamps none.
            val parsed = DataParser.parse("file:///app.xdl", "t {\n  v \"" + "x".repeat(90) + "\"\n}\n")
            check(parsed is DataParseResult.Valid)
            return parsed.sourceMap
        }

        test("PoisonEntry renders the conflicting-defaults one-liner with contributors and detail") {
            val mapType = ResolvedMap(stringType, stringType)
            val poisonedKey = EffectivePrimitive(PrimitiveValue.Str("conflict"), stringType, 10, 18)
            val entry = PoisonedMapEntry(
                poisonedKey,
                listOf(PoisonContributor("com.example.a = \"from-a\""), PoisonContributor("com.example.b = \"from-b\"")),
                "incomparable — neither depends on the other",
            )
            val map = EffectiveComposedMap(entries = listOf(entry), removed = emptyList(), type = mapType, loc = 0, endLoc = 40)
            val found = FoundNode.PoisonEntry(map, entry)

            val hover = EffectiveValueHover.compute(found, paddedSourceMap(), SchemaIndex.build(emptyList()), DefaultsEnvironment.EMPTY)
            hoverText(hover) shouldBe
                "⚠ conflicting defaults: com.example.a = \"from-a\" vs com.example.b = \"from-b\" " +
                "(incomparable — neither depends on the other)"
        }

        test("PoisonValue renders the conflicting-defaults one-liner with contributors and detail") {
            val poison = EffectivePoison(
                listOf(PoisonContributor("com.example.a = \"from-a\""), PoisonContributor("com.example.b = \"from-b\"")),
                "incomparable — neither depends on the other",
                stringType,
                10,
                18,
            )
            val found = FoundNode.PoisonValue(poison)

            val hover = EffectiveValueHover.compute(found, paddedSourceMap(), SchemaIndex.build(emptyList()), DefaultsEnvironment.EMPTY)
            hoverText(hover) shouldBe
                "⚠ conflicting defaults: com.example.a = \"from-a\" vs com.example.b = \"from-b\" " +
                "(incomparable — neither depends on the other)"
        }
    }
})
