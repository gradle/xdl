package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.eclipse.lsp4j.Position
import java.io.File
import xdl.lsp.support.CoordinatorFixture
import xdl.lsp.support.fixtureWithSchema
import xdl.lsp.support.uriOf

/**
 * The defaults of a property in the editor, which are those of its position and not those of its owner's type
 * (`docs/specs/composable-defaults-spec.md` §7.2, [DefaultsPosition]), in each surface that reads them.
 *
 * The two rules of the settings host disagree on purpose. A read by the owner's type then gives a wrong value, and not
 * a missing section:
 *
 * ```configuration
 * defaults [
 *   t { dep { version "1" note "from-t" } e { x 2 } }
 *   Dep { version "3" }
 * ]
 * ```
 *
 * The `dep` of `t` reads `version = "1"`, and is the only position with a `note` (§7.2). The `dep` of `u` and an
 * element of `deps` under `t` read `version = "3"` and no `note`.
 */
class RulePathDefaultsSpec : FunSpec({

    val schema = """
        root Settings {
          settings {
            defaults: [default]?
          }
        }
        record Dep {
          version: String = "0"
          note: String = "n"
        }
        root T {
          t {
            name: String
            dep: Dep?
            deps: [Dep]?
          }
        }
        root U {
          u {
            name: String
            dep: Dep?
          }
        }
        extension E for T {
          e {
            x: Int = 0
          }
        }
    """.trimIndent() + "\n"

    val settingsSource =
        "settings {\n" +
            "  defaults [\n" +
            "    t { dep { version \"1\" note \"from-t\" } e { x 2 } }\n" +
            "    Dep { version \"3\" }\n" +
            "  ]\n" +
            "}\n"

    fun hoverText(hover: org.eclipse.lsp4j.Hover?): String =
        hover?.contents?.let { if (it.isRight) it.right.value else "" } ?: ""

    /**
     * A fixture with the shared settings host and a `.gradle.xdl` document of [configText] open, and the URI of that
     * document.
     */
    fun fixture(configText: String): Pair<CoordinatorFixture, String> {
        val (fx, ws) = fixtureWithSchema(schema)
        val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
        val appUri = uriOf(File(ws, "app.gradle.xdl"))
        fx.open(settingsUri, settingsSource)
        fx.open(appUri, configText)
        fx.awaitIdle()
        return fx to appUri
    }

    test("hovering a nested record body under its root head shows the root-headed rule's default") {
        val (fx, appUri) = fixture("t {\n  name \"app\"\n  dep {\n  }\n}\n")
        // The cursor on the `{` of the `dep` body.
        val text = hoverText(fx.coordinator.computeHover(appUri, Position(2, 6)))

        text shouldContain "Defaults in effect:"
        text shouldContain "`version = \"1\"`"
        text shouldContain "`note = \"from-t\"`"
        text shouldNotContain "\"3\""
    }

    test("hovering the same record type under a DIFFERENT root shows only the record-headed rule") {
        // The control, where only the rule headed `Dep` reaches the `dep` body.
        val (fx, appUri) = fixture("u {\n  name \"app\"\n  dep {\n  }\n}\n")
        val text = hoverText(fx.coordinator.computeHover(appUri, Position(2, 6)))

        text shouldContain "Defaults in effect:"
        text shouldContain "`version = \"3\"`"
        text shouldNotContain "\"1\""
        text shouldNotContain "from-t"
    }

    test("a config value inside a nested record names the position's default in its overrides clause") {
        // Only the rule headed `t` writes `note`, so the value overrides a default under `t` and none under `u`.
        val (fxT, tUri) = fixture("t {\n  name \"app\"\n  dep {\n    note \"9\"\n  }\n}\n")
        // The cursor on `note`.
        val underT = hoverText(fxT.coordinator.computeHover(tUri, Position(3, 5)))
        underT shouldContain "= \"9\" — config"
        underT shouldContain "overrides `settings.gradle.xdl` (settings default)"

        val (fxU, uUri) = fixture("u {\n  name \"app\"\n  dep {\n    note \"9\"\n  }\n}\n")
        val underU = hoverText(fxU.coordinator.computeHover(uUri, Position(3, 5)))
        underU shouldContain "= \"9\" — config"
        underU shouldNotContain "overrides"
    }

    test("explainValue at a nested leaf reports the cell reaching that position") {
        val (fxT, tUri) = fixture("t {\n  name \"app\"\n  dep {\n    version \"9\"\n  }\n}\n")
        fxT.explainValue(tUri, Position(3, 5)) shouldContain "\"1\""

        val (fxU, uUri) = fixture("u {\n  name \"app\"\n  dep {\n    version \"9\"\n  }\n}\n")
        fxU.explainValue(uUri, Position(3, 5)) shouldContain "\"3\""
    }

    test("contributionsJson reports the position's contribution for a nested record and an extension body") {
        // The paths include one in the body of the extension that the rule headed `t` activates.
        val (fx, appUri) = fixture("t {\n  name \"app\"\n  dep {\n  }\n  e {\n  }\n}\n")
        val json = fx.coordinator
            .executeCommand(ExplainCommands.CONTRIBUTIONS_JSON, listOf(appUri)).get() as String

        json shouldContain "\"dep.version\""
        json shouldContain "\"dep.note\""
        json shouldContain "\"e.x\""
        // The three contributions are those of the rule headed `t`, and none has the scope `record Dep`.
        json shouldContain "\"value\": \"\\\"1\\\"\""
        json shouldContain "\"value\": \"\\\"from-t\\\"\""
        json shouldContain "\"value\": \"2\""
        json shouldNotContain "\"value\": \"\\\"3\\\"\""
        json shouldNotContain "\"scope\": \"record Dep\""
    }

    test("a list element restarts the path, so only the record-headed rule reaches it") {
        val (fx, appUri) = fixture("t {\n  name \"app\"\n  deps [\n    {\n    }\n  ]\n}\n")
        // The cursor on the `{` of the element.
        val text = hoverText(fx.coordinator.computeHover(appUri, Position(3, 4)))

        text shouldContain "Defaults in effect:"
        text shouldContain "`version = \"3\"`"
        text shouldNotContain "\"1\""
        text shouldNotContain "from-t"
    }
})
