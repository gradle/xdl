package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import xdl.lsp.support.CoordinatorFixture
import xdl.lsp.support.fixtureWithSchema
import xdl.lsp.support.uriOf
import java.io.File

/**
 * The cached tree of a configuration whose text parses to no body (see `effectiveCache` in `CoordinatorCaches.kt`,
 * which gives the reason). The cache keeps the last good tree when the text does not parse or names no root, and drops
 * it when the text is empty, blank or only comments.
 */
class EvalCacheEvictionSpec : FunSpec({

    val schema = """
        root T {
          t {
            name: String
            version: String = "1.0"
          }
        }
    """.trimIndent() + "\n"

    val config = "t {\n  name \"x\"\n}\n"

    /** The label parts of each hint of the `Defaults` class in [uri]. Sets the classes of [fx] to that class only. */
    fun ghostChips(fx: CoordinatorFixture, uri: String): List<List<String>> {
        fx.coordinator.setInlayHintClasses(setOf(InlayHintProvider.Class.Defaults))
        return fx.coordinator.computeInlayHints(uri).map { h ->
            if (h.label.isRight) h.label.right.map { it.value } else listOf(h.label.left)
        }
    }

    /** The fixture and the URI of [config], opened, after a check that it has ghost chips and a cached tree. */
    fun openWithChips(): Pair<CoordinatorFixture, String> {
        val (fx, ws) = fixtureWithSchema(schema)
        val appUri = uriOf(File(ws, "app.gradle.xdl"))
        fx.open(appUri, config)
        fx.awaitIdle()
        ghostChips(fx, appUri).shouldNotBeEmpty()
        fx.coordinator.getEffectiveDefinition(appUri).shouldNotBeNull()
        return fx to appUri
    }

    test("emptying a config evicts its cached tree so no ghost chips survive") {
        val (fx, appUri) = openWithChips()

        fx.change(appUri, "", version = 2)
        fx.awaitIdle()

        fx.coordinator.computeInlayHints(appUri) shouldBe emptyList()
        fx.coordinator.getEffectiveDefinition(appUri).shouldBeNull()
    }

    test("a whitespace-only config evicts too — it is the same zero-bodies parse") {
        val (fx, appUri) = openWithChips()

        fx.change(appUri, "\n\n", version = 2)
        fx.awaitIdle()

        fx.coordinator.computeInlayHints(appUri) shouldBe emptyList()
        fx.coordinator.getEffectiveDefinition(appUri).shouldBeNull()
    }

    test("a comments-only config evicts too — still zero bodies") {
        val (fx, appUri) = openWithChips()

        fx.change(appUri, "// gone for now\n", version = 2)
        fx.awaitIdle()

        fx.coordinator.computeInlayHints(appUri) shouldBe emptyList()
        fx.coordinator.getEffectiveDefinition(appUri).shouldBeNull()
    }

    test("an unparseable config keeps the last good tree") {
        val (fx, appUri) = openWithChips()

        // A text that does not parse, as in the middle of an edit. The test reads the cache and not the chips, since
        // inlay hints read only a tree current at the document's version.
        fx.change(appUri, "t {\n", version = 2)
        fx.awaitIdle()

        fx.coordinator.getEffectiveDefinition(appUri).shouldNotBeNull()
    }

    test("a parse-OK body with an unknown head keeps the last good tree") {
        val (fx, appUri) = openWithChips()

        // A text that parses and names no root, as in the middle of a rename.
        fx.change(appUri, "nosuch {\n}\n", version = 2)
        fx.awaitIdle()

        fx.coordinator.getEffectiveDefinition(appUri).shouldNotBeNull()
    }

    test("restoring the body after an eviction re-populates the cache") {
        val (fx, appUri) = openWithChips()

        fx.change(appUri, "", version = 2)
        fx.awaitIdle()
        fx.coordinator.getEffectiveDefinition(appUri).shouldBeNull()

        fx.change(appUri, config, version = 3)
        fx.awaitIdle()

        ghostChips(fx, appUri).shouldNotBeEmpty()
        fx.coordinator.getEffectiveDefinition(appUri).shouldNotBeNull()
    }
})
