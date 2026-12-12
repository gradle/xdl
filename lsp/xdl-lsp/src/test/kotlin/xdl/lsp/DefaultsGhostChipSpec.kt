package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import xdl.lsp.support.CoordinatorFixture
import xdl.lsp.support.fixtureWithSchema
import xdl.lsp.support.uriOf
import java.io.File

/**
 * The ghost chips of [InlayHintProvider.Class.Defaults], the hints of the properties that only defaults supply. The
 * inputs are a map whose entries are folds of their own and a nested record not written in the configuration.
 */
class DefaultsGhostChipSpec : FunSpec({

    val schema = """
        root Settings {
          settings {
            defaults: [default]?
          }
        }
        record Dependencies {
          api: [String]
        }
        root JavaLibrary {
          javaLib {
            name: String
            dependencies: Dependencies?
            map: [String: [String]]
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

    /** Every Defaults-class hint's label parts, flattened one list per hint. */
    fun ghostChips(fx: CoordinatorFixture, uri: String): List<List<String>> {
        fx.coordinator.setInlayHintClasses(setOf(InlayHintProvider.Class.Defaults))
        return fx.coordinator.computeInlayHints(uri).map { h ->
            if (h.label.isRight) h.label.right.map { it.value } else listOf(h.label.left)
        }
    }

    /**
     * A plugin whose defaults put one key of `map` through an op record of the key, and append one element to
     * `dependencies.api`.
     */
    fun plugin(id: String, mapValue: String, apiValue: String) = PluginDefault(
        id,
        "defaults [\n  javaLib {\n" +
            "    dependencies { api { append [\"$apiValue\"] } }\n" +
            "    map { put [\"foo\": { append [\"$mapValue\"] }] }\n" +
            "  }\n]",
        emptyList(),
    )

    test("a composed map whose entries are per-key folds counts the nested contributions, not zero") {
        val (fx, ws) = fixtureWithSchema(schema, listOf(plugin("my-plugin", "bar", "one")), bootstrap = bootstrap)
        val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
        val appUri = uriOf(File(ws, "app.gradle.xdl"))
        fx.open(settingsUri, "settings {\n  defaults [\n    javaLib { dependencies { api { append [\"two\"] } } }\n  ]\n}\n")
        fx.open(appUri, "javaLib {\n  name \"x\"\n}\n")
        fx.awaitIdle()

        // The only contribution to the map is inside the fold of its entry.
        ghostChips(fx, appUri) shouldContain listOf("map ⊕1 defaults")
    }

    test("a ghost chip for a property of a defaults-supplied nested record is path-qualified") {
        val (fx, ws) = fixtureWithSchema(schema, listOf(plugin("my-plugin", "bar", "one")), bootstrap = bootstrap)
        val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
        val appUri = uriOf(File(ws, "app.gradle.xdl"))
        fx.open(settingsUri, "settings {\n  defaults [\n    javaLib { dependencies { api { append [\"two\"] } } }\n  ]\n}\n")
        fx.open(appUri, "javaLib {\n  name \"x\"\n}\n")
        fx.awaitIdle()

        // No `dependencies` is written in the configuration, so the chip of `api` sits beside the chip of `map`. Its
        // label carries its path (`collectDefaults` in `InlayHintProvider.kt`).
        val chips = ghostChips(fx, appUri)
        chips shouldContain listOf("dependencies.api ⊕2 defaults")
        chips.none { it.contains("api ⊕2 defaults") } shouldBe true
    }

    test("a fully poisoned composed map's ghost chip carries the ⚠ marker") {
        // Two plugins put the same key with different values, and neither depends on the other. The composition
        // poisons the entry, and the map has no contribution left, so the chip counts `⊕0`.
        val (fx, ws) = fixtureWithSchema(
            schema,
            listOf(plugin("com.example.a", "bar", "one"), plugin("com.example.b", "baz", "one")),
            bootstrap = bootstrap,
        )
        val appUri = uriOf(File(ws, "app.gradle.xdl"))
        fx.open(appUri, "javaLib {\n  name \"x\"\n}\n")
        fx.awaitIdle()

        ghostChips(fx, appUri).single { it.first().startsWith("map ") } shouldContain "⚠"
    }
})
