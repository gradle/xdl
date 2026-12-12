package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.eclipse.lsp4j.Hover
import org.eclipse.lsp4j.Location
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.TextEdit
import xdl.eval.QName
import xdl.lsp.support.CoordinatorFixture
import xdl.lsp.support.fixtureWithSchema
import xdl.lsp.support.offsetToPosition
import xdl.lsp.support.uriOf
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * The live preset fallback, [PresetSupport.liveInvocationEntry], which reads a head by the position it is written
 * at, through hover, goto, find-references and rename. Each context is a universe in which a schema name shadows a
 * preset: in the first a declaration, in the second a block name that two roots share.
 *
 * Every test opens a workspace of its own, since a rename also applies its edits of the schema to the registry.
 */
class PresetFallbackPositionSpec : FunSpec({

    val schema = """
        root Settings {
          settings {
            defaults: [default]?
            presets: [String: default]?
          }
        }
        root JavaLibrary {
          javaLib {
            javaVersion: Int = 11
          }
        }
        record Dep {
          version: String?
        }
        trait Dup { flag: Bool? }
        root Project with Dup {
          project {
            dep: Dep?
          }
        }
    """.trimIndent() + "\n"

    fun hoverText(hover: Hover?): String = hover?.contents?.right?.value.orEmpty()

    /** One universe, its settings document and a project document using it. */
    class Workspace(val fx: CoordinatorFixture, ws: File, val settings: String, val app: String) {
        val schemaUri = uriOf(File(ws, "schemas/s.xdls"))
        val settingsUri = uriOf(File(ws, "settings.gradle.xdl"))
        val appUri = uriOf(File(ws, "app.gradle.xdl"))

        private fun text(uri: String) = if (uri == settingsUri) settings else app

        /** [needle] inside [row] of [uri], as a cursor on its first character. */
        fun at(uri: String, row: String, needle: String): Position {
            val text = text(uri)
            val start = text.indexOf(row).also { check(it >= 0) { "'$row' not found" } }
            return offsetToPosition(text, start + row.indexOf(needle))
        }

        /** [needle] inside [row] of [uri], as a location. */
        fun location(uri: String, row: String, needle: String): Location {
            val start = at(uri, row, needle)
            return Location(uri, Range(start, Position(start.line, start.character + needle.length)))
        }

        fun hover(uri: String, position: Position) = hoverText(fx.coordinator.computeHover(uri, position))
        fun definition(uri: String, position: Position): Location? = fx.coordinator.computeDefinition(uri, position)
        fun references(uri: String, position: Position): List<Location> =
            fx.coordinator.computeReferences(uri, position, includeDeclaration = true)
        fun prepare(uri: String, position: Position): RenameInfo? = fx.coordinator.computePrepareRename(uri, position)

        /** The edits of a rename by document, from either form of its `WorkspaceEdit`. */
        fun rename(uri: String, position: Position): Map<String, List<TextEdit>> {
            val edit = fx.coordinator.computeRename(uri, position, "zz").get(10, TimeUnit.SECONDS)
            edit.changes?.takeIf { it.isNotEmpty() }?.let { return it }
            return edit.documentChanges.orEmpty().filter { it.isLeft }
                .associate { change -> change.left.textDocument.uri to change.left.edits.map { it.left } }
        }
    }

    fun workspace(schema: String, settings: String, app: String): Workspace {
        val (fx, ws) = fixtureWithSchema(schema)
        val w = Workspace(fx, ws, settings, app)
        fx.open(w.settingsUri, settings)
        fx.open(w.appUri, app)
        fx.awaitIdle()
        return w
    }

    context("a preset whose name a schema declaration shadows") {
        val settings = """
            settings {
              defaults [
                javaLib { javaVersion 17 }
                Dup { flag true }
              ]
              presets [
                javaLib: Dep { version "1" }
                Dup: Dep { version "2" }
                k: javaLib { javaVersion 21 }
              ]
            }
        """.trimIndent() + "\n"
        val app = "project {\n  dep javaLib {}\n}\n"

        fun fresh() = workspace(schema, settings, app)
        val javaLibrary = RefTarget.Decl(QName(listOf("JavaLibrary")), DeclKind.Root)

        fun Workspace.presetKey() = location(settingsUri, "javaLib: Dep", "javaLib")
        fun Workspace.dupKey() = location(settingsUri, "Dup: Dep", "Dup")
        fun Workspace.ambient() = location(settingsUri, "javaLib { javaVersion 17", "javaLib")
        fun Workspace.ambientTrait() = location(settingsUri, "Dup { flag", "Dup")
        fun Workspace.named() = location(settingsUri, "k: javaLib", "javaLib")
        fun Workspace.value() = location(appUri, "dep javaLib", "javaLib")

        test("an ambient head hovers and navigates as the root") {
            val w = fresh()
            val at = w.ambient().range.start
            w.hover(w.settingsUri, at).let { it shouldContain "**JavaLibrary** (root)"; it shouldNotContain "Preset" }
            w.definition(w.settingsUri, at)?.uri shouldBe w.schemaUri
        }

        test("an ambient head's references are the rule's, never the preset's") {
            val w = fresh()
            val refs = w.references(w.settingsUri, w.ambient().range.start)
            refs shouldContain w.ambient()
            refs shouldNotContain w.presetKey()
        }

        test("an ambient head renames the root's block name, never the preset") {
            val w = fresh()
            val at = w.ambient().range.start
            val info = w.prepare(w.settingsUri, at).shouldNotBeNull()
            info.target shouldBe javaLibrary
            info.facet shouldBe RenameFacet.BlockName

            val edits = w.rename(w.settingsUri, at)
            val blockName = schema.indexOf("javaLib {")
            edits.getValue(w.schemaUri).map { it.range } shouldContain
                Range(offsetToPosition(schema, blockName), offsetToPosition(schema, blockName + "javaLib".length))
            edits.getValue(w.settingsUri).map { it.range }.let {
                it shouldContain w.ambient().range
                it shouldNotContain w.presetKey().range
            }
        }

        test("an ambient trait head is the trait's, never the same-named preset's") {
            val w = fresh()
            val at = w.ambientTrait().range.start
            w.references(w.settingsUri, at) shouldNotContain w.dupKey()
            w.prepare(w.settingsUri, at).shouldNotBeNull().target shouldBe RefTarget.Decl(QName(listOf("Dup")), DeclKind.Trait)
        }

        test("a named rule's head naming a schema declaration is that declaration, never the preset") {
            val w = fresh()
            val at = w.named().range.start
            w.hover(w.settingsUri, at).let { it shouldContain "**JavaLibrary** (root)"; it shouldNotContain "Preset" }
            w.definition(w.settingsUri, at)?.uri shouldBe w.schemaUri
            w.references(w.settingsUri, at).let {
                it shouldContain w.named()
                it shouldNotContain w.presetKey()
            }
            w.prepare(w.settingsUri, at).shouldNotBeNull().target shouldBe javaLibrary
        }

        test("a value position still invokes the shadowed preset") {
            val w = fresh()
            val at = w.value().range.start
            w.hover(w.appUri, at) shouldContain "Preset 'javaLib'"
            w.definition(w.appUri, at) shouldBe w.presetKey()
            w.references(w.appUri, at) shouldContain w.presetKey()
            w.prepare(w.appUri, at).shouldNotBeNull().let { it.target shouldBe null; it.currentName shouldBe "javaLib" }
        }

        test("a preset's own reference set is its key and its invocations, no rule head") {
            val w = fresh()
            w.references(w.settingsUri, w.presetKey().range.start).let {
                it shouldContain w.presetKey()
                it shouldContain w.value()
                it shouldNotContain w.ambient()
                it shouldNotContain w.named()
            }
            w.references(w.settingsUri, w.dupKey().range.start) shouldNotContain w.ambientTrait()
        }
    }

    context("a preset named like a block name two roots share") {
        val shared = schema +
            "root AppOne {\n  app {\n    one: Int?\n  }\n}\n" +
            "root AppTwo {\n  app {\n    two: Int?\n  }\n}\n"
        val settings = """
            settings {
              defaults [
                app { one 1 }
              ]
              presets [
                app: Dep { version "1" }
                k: app { one 2 }
              ]
            }
        """.trimIndent() + "\n"
        val app = "project {\n  dep app {}\n}\n"

        fun fresh() = workspace(shared, settings, app)
        fun Workspace.presetKey() = location(settingsUri, "app: Dep", "app")

        // The build reports both heads as ambiguous. The language server resolves them to no declarer and not to the
        // preset.
        for ((position, row) in listOf("an ambient head" to "app { one 1", "a named rule's head" to "k: app")) {
            test("$position naming the shared block name is never read as the preset") {
                val w = fresh()
                val at = w.location(w.settingsUri, row, "app").range.start
                w.hover(w.settingsUri, at) shouldNotContain "Preset"
                w.definition(w.settingsUri, at) shouldNotBe w.presetKey()
                w.references(w.settingsUri, at) shouldNotContain w.presetKey()
                w.prepare(w.settingsUri, at) shouldBe null
                w.rename(w.settingsUri, at) shouldBe emptyMap()
            }
        }

        test("a value position still invokes the shadowed preset") {
            val w = fresh()
            val at = w.location(w.appUri, "dep app", "app").range.start
            w.hover(w.appUri, at) shouldContain "Preset 'app'"
            w.definition(w.appUri, at) shouldBe w.presetKey()
            w.references(w.appUri, at) shouldContain w.presetKey()
            w.prepare(w.appUri, at).shouldNotBeNull().target shouldBe null
        }
    }
})
