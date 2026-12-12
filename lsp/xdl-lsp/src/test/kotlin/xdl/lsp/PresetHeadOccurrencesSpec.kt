package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.eclipse.lsp4j.Location
import org.eclipse.lsp4j.TextEdit
import xdl.eval.QName
import xdl.lsp.support.crossFileFixture
import xdl.lsp.support.offsetOf
import xdl.lsp.support.prepareRenameAt
import xdl.lsp.support.rangeOf
import xdl.lsp.support.referencesAt
import xdl.lsp.support.renameAt

/**
 * The head of a named rule (`presets [ fast: a.JavaLibrary { … } ]`) as an occurrence of the declaration it names,
 * for find-references and rename. They read it as `:xdl-defaults`' `resolvePresetHead` does, over the concrete kinds
 * only: root, extension and record. Its last segment spells the declared name or the block name, which gives the
 * [RenameFacet]. A head that names another preset (`docs/specs/presets-spec.md` §17.3) is not an occurrence of a
 * declaration.
 */
class PresetHeadOccurrencesSpec : FunSpec({

    val schemaUri = "file:///a.xdls"
    val settingsUri = "file:///settings.gradle.xdl"
    val appUri = "file:///app.gradle.xdl"

    val schema = """
        package a

        root Settings {
          settings {
            presets: [String: default]?
          }
        }

        root JavaLibrary {
          javaLib {
            version: String?
          }
        }

        extension HotReload for JavaLibrary {
          hotReload {
            enabled: Bool?
          }
        }

        record Dep { version: String? }
    """.trimIndent() + "\n"

    val settings = """
        settings {
          presets [
            fast: a.JavaLibrary { version "1" }
            quick: javaLib { version "2" }
            hot: a.HotReload { enabled true }
            warm: hotReload { enabled false }
            depp: a.Dep { version "3" }
            bare: Dep { version "4" }
            refined: quick { version "5" }
          ]
        }
    """.trimIndent() + "\n"

    val app = "javaLib {\n  version \"x\"\n  hotReload { enabled true }\n}\n"

    fun fixture() = crossFileFixture(schemaUri to schema, settingsUri to settings, appUri to app)

    /** A preset head: the [row] it is on, the head as [written], and the name that its last segment [spells]. */
    data class Head(val row: String, val written: String, val spells: String, val target: RefTarget.Decl, val facet: RenameFacet) {
        val offset get() = settings.offsetOf(row, written)
        val lastSegment get() = Location(settingsUri, settings.rangeOf(row, spells))
    }

    val javaLibrary = RefTarget.Decl(QName(listOf("a", "JavaLibrary")), DeclKind.Root)
    val hotReload = RefTarget.Decl(QName(listOf("a", "HotReload")), DeclKind.Extension)
    val dep = RefTarget.Decl(QName(listOf("a", "Dep")), DeclKind.Record)

    val fast = Head("fast: a.JavaLibrary", "a.JavaLibrary", "JavaLibrary", javaLibrary, RenameFacet.DeclName)
    val quick = Head("quick: javaLib", "javaLib", "javaLib", javaLibrary, RenameFacet.BlockName)
    val hot = Head("hot: a.HotReload", "a.HotReload", "HotReload", hotReload, RenameFacet.DeclName)
    val warm = Head("warm: hotReload", "hotReload", "hotReload", hotReload, RenameFacet.BlockName)
    val depp = Head("depp: a.Dep", "a.Dep", "Dep", dep, RenameFacet.DeclName)
    val bare = Head("bare: Dep", "Dep", "Dep", dep, RenameFacet.DeclName)
    val heads = listOf(fast, quick, hot, warm, depp, bare)

    /** The occurrences of each declaration: in the schema, at a top-level body of the app, and at its preset heads. */
    val occurrences = mapOf(
        javaLibrary to listOf(
            Location(schemaUri, schema.rangeOf("root JavaLibrary", "JavaLibrary")),
            Location(schemaUri, schema.rangeOf("javaLib {", "javaLib")),
            Location(schemaUri, schema.rangeOf("for JavaLibrary", "JavaLibrary")),
            Location(appUri, app.rangeOf("javaLib {", "javaLib")),
            fast.lastSegment,
            quick.lastSegment,
        ),
        hotReload to listOf(
            Location(schemaUri, schema.rangeOf("extension HotReload", "HotReload")),
            Location(schemaUri, schema.rangeOf("hotReload {", "hotReload")),
            Location(appUri, app.rangeOf("hotReload {", "hotReload")),
            hot.lastSegment,
            warm.lastSegment,
        ),
        dep to listOf(
            Location(schemaUri, schema.rangeOf("record Dep", "Dep")),
            depp.lastSegment,
            bare.lastSegment,
        ),
    )

    for (head in heads) {
        test("find-references at '${head.row}' reports every occurrence of what it names, itself included") {
            fixture().referencesAt(settingsUri, head.offset) shouldContainExactlyInAnyOrder
                occurrences.getValue(head.target)
        }

        test("a rename prepared at '${head.row}' offers the name its last segment spells") {
            val info = fixture().prepareRenameAt(settingsUri, head.offset).shouldNotBeNull()

            info.target shouldBe head.target
            info.facet shouldBe head.facet
            info.currentName shouldBe head.spells
            info.cursorRange shouldBe head.lastSegment.range
        }

        test("a rename started at '${head.row}' edits that head") {
            fixture().renameAt(settingsUri, head.offset, "Zz").changes.getValue(settingsUri) shouldContain
                TextEdit(head.lastSegment.range, "Zz")
        }
    }

    /** The edits a rename from [offset] of [uri] makes in the settings document. */
    fun settingsEdits(uri: String, offset: Int): List<TextEdit> =
        fixture().renameAt(uri, offset, "Zz").changes[settingsUri].orEmpty()

    fun editsOf(vararg heads: Head) = heads.map { TextEdit(it.lastSegment.range, "Zz") }

    test("a block-name rename rewrites exactly the preset heads spelling the block name") {
        settingsEdits(schemaUri, schema.offsetOf("javaLib {")) shouldContainExactlyInAnyOrder editsOf(quick)
        settingsEdits(schemaUri, schema.offsetOf("hotReload {")) shouldContainExactlyInAnyOrder editsOf(warm)
    }

    test("a type-name rename rewrites exactly the preset heads spelling the type name") {
        settingsEdits(schemaUri, schema.offsetOf("root JavaLibrary", "JavaLibrary")) shouldContainExactlyInAnyOrder
            editsOf(fast)
        settingsEdits(schemaUri, schema.offsetOf("extension HotReload", "HotReload")) shouldContainExactlyInAnyOrder
            editsOf(hot)
    }

    test("a record rename rewrites both of its preset heads") {
        settingsEdits(schemaUri, schema.offsetOf("record Dep", "Dep")) shouldContainExactlyInAnyOrder editsOf(depp, bare)
    }

    test("a refinement head names a preset, so it is no schema occurrence") {
        // `quick` names no schema declaration. It reaches `JavaLibrary` only through the preset `quick`.
        fixture().prepareRenameAt(settingsUri, settings.offsetOf("refined: quick", "quick")) shouldBe null
    }

    test("the live lane marks a preset head as a NAMED rule head, read concrete-only") {
        val fx = fixture()
        val doc = fx.xdlDocs.single { it.uri == settingsUri }
        val slots = RuleSlots.of(doc.file, fx.registry, doc.descriptorRole)
        fun element(head: Head) = NamedElementFinder.find(doc.file, head.offset, doc.sourceMap, slots).shouldNotBeNull()

        element(quick) shouldBe NamedElement.RuleHeadName("javaLib", quick.lastSegment.range, RuleSlot.Named, compound = false)
        HoverProvider.compute(element(quick), fx.registry, fx.index)!!.contents.right.value shouldContain "**a.JavaLibrary**"
        DefinitionProvider.compute(element(depp), fx.registry, fx.index) shouldBe
            Location(schemaUri, schema.rangeOf("record Dep", "Dep"))

        // A head naming another preset names no declaration here; the preset table answers it.
        val refined = NamedElementFinder.find(doc.file, settings.offsetOf("refined: quick", "quick"), doc.sourceMap, slots)!!
        HoverProvider.compute(refined, fx.registry, fx.index) shouldBe null
    }
})
