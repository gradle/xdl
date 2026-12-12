package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import org.eclipse.lsp4j.Location
import org.eclipse.lsp4j.Position
import java.io.File
import xdl.lsp.support.fixtureWithSchema
import xdl.lsp.support.uriOf
import xdl.text.SourceMap

/**
 * The config-origin rule of `docs/specs/effective-view.md` §8.2 in [ResolvedRefs], which find-references and rename
 * read. The tests check its two parts: a ghost property, and an element or an entry that a rule contributed to a
 * container written in the configuration.
 *
 * Each test reads the text that each reported range covers in its document, and asserts that it is the identifier,
 * since the numbers of a range in the wrong document can look right.
 */
class ForeignOriginRefsSpec : FunSpec({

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
            depMap: [String: Dep]?
          }
        }
    """.trimIndent() + "\n"

    /** The text that each of [locations] covers in [texts]. A range of the wrong document gives other text. */
    fun slices(locations: List<Location>, texts: Map<String, String>): List<String> =
        locations.map { location ->
            val text = texts.getValue(location.uri)
            val sm = SourceMap.build(text)
            val start = sm.offsetOfLspPosition(location.range.start)
            val end = sm.offsetOfLspPosition(location.range.end)
            text.substring(start, end)
        }

    test("a foreign element inside a composed list is not reported in the consuming document") {
        val (fx, ws) = fixtureWithSchema(schema)
        val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
        val appUri = uriOf(File(ws, "app.gradle.xdl"))

        // `version` is at a different offset in each document, so an offset of one document covers other text in the
        // other.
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
        fx.open(settingsUri, settingsText)
        fx.open(appUri, appText)
        fx.awaitIdle()

        // On `version` in the configuration's `Dep` element.
        val cursor = Position(2, appText.lines()[2].indexOf("version") + 1)
        val refs = fx.coordinator.computeReferences(appUri, cursor, includeDeclaration = false)

        slices(refs, mapOf(appUri to appText, settingsUri to settingsText)).toSet() shouldBe setOf("version")
        refs.count { it.uri == appUri } shouldBe 1
        refs.count { it.uri == settingsUri } shouldBe 1
    }

    test("a GHOST [Dep] property the config never wrote is not walked for occurrences") {
        val (fx, ws) = fixtureWithSchema(schema)
        val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
        val appUri = uriOf(File(ws, "app.gradle.xdl"))

        val settingsText =
            "settings {\n" +
                "  defaults [\n" +
                "    javaLib { deps [{ version \"1.0\", name \"from-settings\" }] }\n" +
                "  ]\n" +
                "}\n"
        // No `deps` is written in the configuration, and the property is a ghost whose element ranges are in the
        // settings document.
        val appText = "javaLib {\n  name \"an-application-with-a-long-name\"\n}\n"
        fx.open(settingsUri, settingsText)
        fx.open(appUri, appText)
        fx.awaitIdle()

        // On `version` in the settings rule's body, the only place in which it is written.
        val cursor = Position(2, settingsText.lines()[2].indexOf("version") + 1)
        val refs = fx.coordinator.computeReferences(settingsUri, cursor, includeDeclaration = false)

        slices(refs, mapOf(appUri to appText, settingsUri to settingsText)).toSet() shouldBe setOf("version")
        refs.count { it.uri == appUri } shouldBe 0
    }

    test("a GHOST [String: Dep] property the config never wrote is not walked for occurrences") {
        // A map that only a lone `seed` sets keeps the written name range of each leaf, in the defaults document (see
        // `plainRecordValue` in `ContainerProjection.kt` of `:xdl-eval`). The check of a ghost property leaves it out.
        // A map that composes gives each contributed leaf the range of a ghost already (`mergedLeafNameRange` there).
        val (fx, ws) = fixtureWithSchema(schema)
        val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
        val appUri = uriOf(File(ws, "app.gradle.xdl"))

        val settingsText =
            "settings {\n" +
                "  defaults [\n" +
                "    javaLib { depMap [a: { version \"1.0\", name \"from-settings\" }] }\n" +
                "  ]\n" +
                "}\n"
        val appText = "javaLib {\n  name \"an-application-with-a-long-name\"\n}\n"
        fx.open(settingsUri, settingsText)
        fx.open(appUri, appText)
        fx.awaitIdle()

        val cursor = Position(2, settingsText.lines()[2].indexOf("version") + 1)
        val refs = fx.coordinator.computeReferences(settingsUri, cursor, includeDeclaration = false)

        slices(refs, mapOf(appUri to appText, settingsUri to settingsText)).toSet() shouldBe setOf("version")
        refs.count { it.uri == appUri } shouldBe 0
    }

    test("rename of a record property edits only real occurrences") {
        val (fx, ws) = fixtureWithSchema(schema)
        val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
        val appUri = uriOf(File(ws, "app.gradle.xdl"))
        val schemaUri = uriOf(File(ws, "schemas/s.xdls"))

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
        fx.open(settingsUri, settingsText)
        fx.open(appUri, appText)
        fx.awaitIdle()

        val cursor = Position(2, appText.lines()[2].indexOf("version") + 1)
        val edit = fx.coordinator.computeRename(appUri, cursor, "revision").get()
        val changes = edit.changes ?: emptyMap()

        val texts = mapOf(appUri to appText, settingsUri to settingsText, schemaUri to File(ws, "schemas/s.xdls").readText())
        for ((uri, edits) in changes) {
            val text = texts.getValue(uri)
            val sm = SourceMap.build(text)
            for (e in edits) {
                val start = sm.offsetOfLspPosition(e.range.start)
                val end = sm.offsetOfLspPosition(e.range.end)
                text.substring(start, end) shouldBe "version"
            }
        }
        (changes[appUri]?.size ?: 0) shouldBe 1
    }
})
