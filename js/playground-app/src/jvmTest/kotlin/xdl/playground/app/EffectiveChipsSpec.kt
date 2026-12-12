package xdl.playground.app

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import xdl.playground.CONFIG_DOC
import xdl.playground.SCHEMA_DOC
import xdl.playground.semanticConfigTokens
import xdl.playground.validate

/**
 * The lines and the chips of the effective-view pane ([effectiveLines]), over a trimmed copy of the sample pair. The
 * copy keeps the shapes of [SCHEMA_SAMPLE] and [CONFIG_SAMPLE], without the declarations that this class asserts
 * nothing about. [SamplesSpec] checks the sample pair.
 *
 * Deliberate: the fixture is a copy, and not the sample pair. Each edit of the samples would otherwise change the
 * expected lists, since the tests list every chip of every line.
 */
class EffectiveChipsSpec : FunSpec({

    val schema = """
        trait JavaComponent {
          javaVersion: Int
        }

        trait HotReloadable

        trait Defaults {
          defaults: [default]?
        }

        trait Presets {
          presets: [String: default]?
        }

        root JavaLibrary with JavaComponent {
          javaLib {}
        }

        root WebApp with JavaComponent & HotReloadable & Defaults & Presets {
          webApp {
            port: Port = 8080
          }
        }

        /// Configure hot-reload behavior for a hot-reloadable java component.
        extension HotReloadExtension for JavaComponent & HotReloadable {
          hotReload {
            /// How long to wait after a change before the component is hot-reloaded?
            reloadDelayMs: Int = 0
            /// What happens to in-memory state when the component reloads.
            state: HotReloadState = :preserve
          }
        }

        /// In-memory state policy across a hot reload.
        type HotReloadState = Symbol where it in [:preserve, :clear, :migrate]

        /// Valid TCP port range — an `Int` in `1..65535`, **inclusive**. Example:
        /// ```
        /// port 8080
        /// ```
        type Port = Int where it in 1..65535
    """.trimIndent() + "\n"

    val config = """
        webApp {
          javaVersion 17
          defaults [
            hotReload { reloadDelayMs 200 },
          ]
          presets [
            /// Development-tuned hot reload: near-instant refresh.
            fast: hotReload { reloadDelayMs 50 },
          ]
          // the preset's bundle projects into the effective definition
          fast {}
        }
    """.trimIndent() + "\n"

    val view = validate(schema, config).effectiveView!!
    val lines = effectiveLines(view, semanticConfigTokens(view.text))

    fun EffectiveLine.rendered() = segments.joinToString("") { it.text }
    fun lineText(i: Int) = lines[i].rendered()

    test("the model's lines reproduce the rendered text exactly") {
        lines.joinToString("\n") { l -> l.segments.joinToString("") { it.text } } shouldBe view.text.removeSuffix("\n")
    }

    test("every chip lands on the line its span anchors in, one per line") {
        val annotated = lines.withIndex().filter { it.value.chips.isNotEmpty() }
        annotated.map { it.value.chips.size }.toSet() shouldBe setOf(1)
        annotated.map { "${lineText(it.index).trim()}  ⟵  ${it.value.chips[0].label}" } shouldBe listOf(
            "port 8080  ⟵  @ schema default",
            "javaVersion 17  ⟵  @ config",
            "defaults [  ⟵  @ config",
            "reloadDelayMs 200  ⟵  @ config",
            "presets [  ⟵  @ config",
            "reloadDelayMs 50  ⟵  @ config",
            "hotReload {  ⟵  @ activated",
            "reloadDelayMs 50  ⟵  @ preset 'fast'",
            "state :preserve  ⟵  @ schema default",
        )
    }

    test("a schema-default chip navigates to the declaration that carries the default") {
        val port = lines.first { it.rendered().trim().startsWith("port ") }.chips.single()
        val target = port.target!!
        target.documentName shouldBe SCHEMA_DOC
        schema.substring(target.start, target.end) shouldBe "port"
        // The hover of the chip; see `propertyChip`.
        port.title shouldBe "default"
    }

    test("a preset chip navigates to the preset's definition, not its invocation") {
        val chip = lines.last { it.rendered().trim() == "reloadDelayMs 50" }.chips.single()
        chip.label shouldBe "@ preset 'fast'"
        chip.title shouldBe "playground preset 'fast' for extension hotReload"
        val target = chip.target!!
        target.documentName shouldBe CONFIG_DOC
        config.substring(target.start, target.end) shouldBe "reloadDelayMs 50"
    }

    test("an activated extension's chip navigates to the config site that activated it") {
        val chip = lines.first { it.rendered().trim() == "hotReload {" && it.chips.isNotEmpty() }.chips.single()
        val target = chip.target!!
        target.documentName shouldBe CONFIG_DOC
        config.substring(target.start, target.end) shouldBe "fast"
    }

    test("property and extension names link to their schema declarations") {
        val named = lines.flatMap { it.segments }.filter { it.link != null }
        // Every rendered name links to its declaration, in the rule bodies of `defaults [ … ]` and `presets [ … ]` too
        // (`docs/specs/effective-view.md` §4).
        named.map { it.text } shouldBe listOf(
            "port", "javaVersion", "defaults", "reloadDelayMs", "presets", "reloadDelayMs",
            "hotReload", "reloadDelayMs", "state",
        )
        named.forEach { it.link!!.documentName shouldBe SCHEMA_DOC }
        // The block name of the extension links to the declared name, and not to the `extension` keyword.
        val ext = named.first { it.text == "hotReload" }.link!!
        schema.substring(ext.start, ext.end) shouldBe "HotReloadExtension"
    }

    test("a name link never swallows more than the name") {
        lines.flatMap { it.segments }.filter { it.link != null }.forEach { it.text.trim() shouldBe it.text }
    }

    test("a composed container that would fit on one line still gets a line per element") {
        // See `docs/specs/effective-view.md` §3.3.
        val composedSchema = """
            trait Taggable {
              tags: [String]?
              defaults: [default]?
            }

            root App with Taggable {
              app {}
            }
        """.trimIndent() + "\n"
        val composedConfig = """
            app {
              defaults [
                app { tags { append ["a", "z"] } },
              ]
              tags { append ["b"] remove ["a"] }
            }
        """.trimIndent() + "\n"
        val v = validate(composedSchema, composedConfig).effectiveView!!
        val ls = effectiveLines(v, semanticConfigTokens(v.text))
        ls.map { it.rendered().trimEnd() + "  |" + it.chips.joinToString("  ") { c -> c.label } } shouldBe listOf(
            "app {  |",
            "  tags [  |composed  ⊖1",
            "    \"z\",  |@ append config.xdl",
            "    \"b\",  |@ append config",
            "  ]  |",
            "  defaults [  |@ config",
            "    app {  |",
            "      tags [  |@ config",
            "        \"a\",  |@ append config",
            "        \"z\",  |@ append config",
            "      ]  |",
            "    },  |",
            "  ]  |",
            "}  |",
        )
        // The `composed` chip and the `⊖1` chip, both on the line of the `[`; see `docs/specs/effective-view.md` §4.
        ls.map { it.chips.size }.maxOrNull() shouldBe 2
    }

    test("the view is a formatter-canonical document, so the pane can be read as one") {
        view.text shouldNotBe ""
        xdl.playground.formatConfigText(view.text) shouldBe view.text
    }
})
