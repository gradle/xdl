package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import org.eclipse.lsp4j.Position
import java.io.File
import xdl.lsp.support.CoordinatorFixture
import xdl.lsp.support.buildManifest
import xdl.lsp.support.fixtureWithSchema
import xdl.lsp.support.loc
import xdl.lsp.support.uriOf
import xdl.lsp.support.writeSchemaFiles

/**
 * The references of a composed property, which add to its textual occurrences each site that contributes to its
 * value (`contributionSitesAt` in `Coordinator.kt`).
 */
class ReferencesAsFoldSpec : FunSpec({

    // A composable `[String]?` property, `tags`, beside a scalar, `name`, and the `settings` root that hosts the rules.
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

    fun fixtureWithSchema() = fixtureWithSchema(composableSchema, bootstrap = bootstrap)

    test("references on a composed property name include the settings rule-body contribution, no duplicates") {
        val (fx, ws) = fixtureWithSchema()
        val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
        val appUri = uriOf(File(ws, "app.gradle.xdl"))

        fx.open(settingsUri, "settings {\n  defaults [\n    javaLib { tags { append [\"from-settings\"] } }\n  ]\n}\n")
        fx.open(appUri, "javaLib {\n  name \"app\"\n  tags { append [\"from-config\"] }\n}\n")
        fx.awaitIdle()

        // The cursor on `tags` in the configuration.
        val refs = fx.coordinator.computeReferences(appUri, Position(2, 3), includeDeclaration = false)

        // The occurrence in the configuration and the name `tags` in the settings rule body, with no second entry for
        // the assignment of that rule body (`contributionSitesAt`).
        refs shouldContainExactlyInAnyOrder listOf(
            loc(appUri, 2, 2, 2, 6),
            loc(settingsUri, 2, 14, 2, 18),
        )
    }

    context("composed-opening FoundNodes") {
        test("references at the composed value's opening bracket match the property-name results") {
            val (fx, ws) = fixtureWithSchema()
            val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
            val appUri = uriOf(File(ws, "app.gradle.xdl"))

            fx.open(settingsUri, "settings {\n  defaults [\n    javaLib { tags { append [\"from-settings\"] } }\n  ]\n}\n")
            fx.open(appUri, "javaLib {\n  name \"app\"\n  tags { append [\"from-config\"] }\n}\n")
            fx.awaitIdle()

            // The cursor on `tags`, then on the `{` that opens its op record.
            val atName = fx.coordinator.computeReferences(appUri, Position(2, 3), includeDeclaration = false)
            val atOpening = fx.coordinator.computeReferences(appUri, Position(2, 7), includeDeclaration = false)

            atOpening shouldContainExactlyInAnyOrder atName
        }

        test("references at a NESTED composition's opening bracket add no extra sites") {
            // The op record of `deps` writes two `put`s for the key `groovy`, with no rule. The value of `groovy` is
            // then a composed list nested in the composed map of `deps` (`docs/specs/composable-defaults-spec.md`
            // §6.5). A nested composition is the value of no property, and has no contribution site
            // (`contributionSitesAt` in `Coordinator.kt`).
            val ws = tempdir().realpathed()
            val fx = CoordinatorFixture()
            val schema = """
                root JavaLibrary {
                  javaLib {
                    name: String
                    deps: [String: [String]]?
                  }
                }
            """.trimIndent() + "\n"
            val schemaFile = File(ws, "schemas/s.xdls").apply { parentFile.mkdirs(); writeText(schema) }
            fx.coordinator.commitManifests("gradle", listOf(buildManifest(ws, schemaFile)))
            fx.awaitIdle()

            val appUri = uriOf(File(ws, "app.gradle.xdl"))
            val appText = "javaLib {\n  name \"app\"\n  deps { put [groovy: { append [\"a\"] }] put [groovy: { append [\"b\"] }] }\n}\n"
            fx.open(appUri, appText)
            fx.awaitIdle()

            val def = fx.coordinator.getEffectiveDefinition(appUri)
            checkNotNull(def) { "expected a cached effective definition for $appUri" }
            val depsValue = def.record.properties.first { it.name == "deps" }.value
            check(depsValue is xdl.eval.EffectiveComposedMap) { "expected 'deps' to project as a composed map, got $depsValue" }
            val groovyEntry = depsValue.entries.filterIsInstance<xdl.eval.CleanMapEntry>()
                .first { (it.key as? xdl.eval.EffectivePrimitive)?.value == xdl.eval.PrimitiveValue.Str("groovy") }
            val nestedList = groovyEntry.value
            check(nestedList is xdl.eval.EffectiveComposedList) {
                "expected 'groovy' to itself be a nested composed list (>1 fold point), got $nestedList"
            }
            // A fold of the two `put`s, and not of one.
            nestedList.elements.size shouldBe 2

            val parsed = xdl.data.Parser.parse(appUri, appText)
            check(parsed is xdl.data.ParseResult.Valid) { "expected app.xdl to parse cleanly" }
            val cursor = Positions.toLspPosition(parsed.sourceMap.resolve(nestedList.loc))

            fx.coordinator.computeReferences(appUri, cursor, includeDeclaration = false) shouldBe emptyList()
        }
    }

    test("references on a composed property name reach a cross-context plugin-sourced contribution") {
        val ws = tempdir().realpathed()
        val fx = CoordinatorFixture()
        val schemaFile = writeSchemaFiles(ws, composableSchema, bootstrap)

        // The live source of the plugin is in a plugin-sources context, which the textual walk of the references does
        // not reach (`fanOutFor` in `Coordinator.kt`).
        val pluginId = "com.example.lib"
        val schemasDir = File(ws, "build-logic/src/main/xdl").apply { mkdirs() }
        val pluginSrc = File(schemasDir, "$pluginId.xdl").apply {
            writeText("plugin {\n  defaults [\n    javaLib { tags { append [\"from-plugin\"] } }\n  ]\n}\n")
        }
        val pluginDefaults = PluginDefault(pluginId, "defaults [\n  javaLib { tags { append [\"from-plugin\"] } }\n]", emptyList())

        fx.coordinator.commitManifests(
            "gradle",
            listOf(
                buildManifest(ws, schemaFile, listOf(pluginDefaults)),
                ContextManifest(
                    id = "schemas:build-logic", displayName = "schemas:build-logic", kind = "schemaSources",
                    selectors = listOf(FileSelector.SchemaSources(schemasDir.toPath(), listOf("*.xdls", "*.xdl"))),
                ),
            ),
        )
        fx.awaitIdle()

        val appUri = uriOf(File(ws, "app.gradle.xdl"))
        fx.open(appUri, "javaLib {\n  name \"app\"\n  tags { append [\"from-config\"] }\n}\n")
        fx.awaitIdle()

        val refs = fx.coordinator.computeReferences(appUri, Position(2, 3), includeDeclaration = false)

        val pluginSrcUri = uriOf(pluginSrc)
        refs.any { it.uri == appUri } shouldBe true
        // The name `tags` in the rule body of the plugin source, at line 2, column 14.
        refs.any { it.uri == pluginSrcUri && it.range.start.line == 2 && it.range.start.character == 14 } shouldBe true
        refs.size shouldBe refs.distinct().size
    }

    context("binary-plugin navigability") {
        test("references on a composed property name reach a BINARY plugin's MATERIALIZED contribution") {
            val ws = tempdir().realpathed()
            val fx = CoordinatorFixture()
            val schemaFile = writeSchemaFiles(ws, composableSchema, bootstrap)

            // A plugin with no live source in the workspace. The server writes its defaults to a file of the scratch
            // area (`PluginDefaultsScratch`).
            val pluginId = "com.example.binary"
            val pluginDefaults =
                PluginDefault(pluginId, "defaults [\n  javaLib { tags { append [\"from-plugin\"] } }\n]", emptyList())

            fx.coordinator.commitManifests("gradle", listOf(buildManifest(ws, schemaFile, listOf(pluginDefaults))))
            fx.awaitIdle()

            val appUri = uriOf(File(ws, "app.gradle.xdl"))
            fx.open(appUri, "javaLib {\n  name \"app\"\n  tags { append [\"from-config\"] }\n}\n")
            fx.awaitIdle()

            val refs = fx.coordinator.computeReferences(appUri, Position(2, 3), includeDeclaration = false)

            val materializedUri = uriOf(File(ws, ".gradle/xdl/lsp/plugin-defaults/$pluginId.xdl"))
            refs.any { it.uri == appUri } shouldBe true
            // The file holds the defaults of the plugin, which start at column 0, under the head
            // `xdl.gradle.bootstrap.plugin`:
            //
            //   0: xdl.gradle.bootstrap.plugin {
            //   1: defaults [
            //   2:   javaLib { tags { append ["from-plugin"] } }
            //   3: ]
            //   4: }
            //
            // `tags` starts at column 12 of line 2.
            refs.any {
                it.uri == materializedUri && it.range.start.line == 2 && it.range.start.character == 12
            } shouldBe true
            refs.size shouldBe refs.distinct().size
        }
    }

    test("references on a scalar (non-composed) property stay unchanged (pin)") {
        val (fx, ws) = fixtureWithSchema()
        val appUri = uriOf(File(ws, "app.gradle.xdl"))

        fx.open(appUri, "javaLib {\n  name \"app\"\n}\n")
        fx.awaitIdle()

        // The cursor on `name`.
        val refs = fx.coordinator.computeReferences(appUri, Position(1, 3), includeDeclaration = false)
        refs shouldContainExactlyInAnyOrder listOf(loc(appUri, 1, 2, 1, 6))
    }
})
