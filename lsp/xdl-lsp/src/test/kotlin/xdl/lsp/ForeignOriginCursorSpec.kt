package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith
import java.io.File
import xdl.lsp.support.fixtureWithSchema
import xdl.lsp.support.offsetToPosition
import xdl.lsp.support.uriOf

/**
 * The config-origin rule of `docs/specs/effective-view.md` §8.2 in the two walks that read a cursor,
 * [PropertyAtCursor] for `xdl.explainValue` and [EffectiveCompletionContext] for completion.
 *
 * In the fixture, the element of the settings rule spans offsets 53 to 92 of its document. The cursor is at offset 62
 * of the configuration, on `append` in its `deps`, inside no element written in the configuration.
 */
class ForeignOriginCursorSpec : FunSpec({

    val schema = """
        root Settings {
          settings {
            defaults: [default]?
          }
        }
        record Dep {
          name: String
          version: String
        }
        root JavaLibrary {
          javaLib {
            name: String
            deps: [Dep]?
          }
        }
    """.trimIndent() + "\n"

    val settingsText =
        "settings {\n" +
            "  defaults [\n" +
            "    javaLib { deps { append [{ version \"1.0\", name \"from-settings\" }] } }\n" +
            "  ]\n" +
            "}\n"
    val appText =
        "javaLib {\n" +
            "  name \"an-application-with-a-long-name\"\n" +
            "  deps { append [{ name \"local\", version \"2.0\" }] }\n" +
            "}\n"

    /** On `append` in the configuration's `deps`, outside its elements and inside the range of the settings element. */
    val cursorOffset = appText.indexOf("append") + 2

    test("explainValue resolves the config's own property, not a foreign element's") {
        val (fx, ws) = fixtureWithSchema(schema)
        val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
        val appUri = uriOf(File(ws, "app.gradle.xdl"))
        fx.open(settingsUri, settingsText)
        fx.open(appUri, appText)
        fx.awaitIdle()

        val explained = fx.explainValue(appUri, offsetToPosition(appText, cursorOffset))

        // A walk without the rule would explain the leaf `version` of the settings element.
        explained shouldStartWith "`deps`: `[Dep]` (root JavaLibrary)"
    }

    test("the completion-scope fallback does not enter a foreign element's record scope") {
        val (fx, ws) = fixtureWithSchema(schema)
        val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
        val appUri = uriOf(File(ws, "app.gradle.xdl"))
        fx.open(settingsUri, settingsText)
        fx.open(appUri, appText)
        fx.awaitIdle()

        val definition = fx.coordinator.getEffectiveDefinition(appUri)
        checkNotNull(definition) { "expected a cached effective definition for $appUri" }

        // A walk without the rule would give the scope of the record written in the settings rule.
        EffectiveCompletionContext.from(definition, cursorOffset) shouldBe CompletionContext.NotInBody
    }
})
