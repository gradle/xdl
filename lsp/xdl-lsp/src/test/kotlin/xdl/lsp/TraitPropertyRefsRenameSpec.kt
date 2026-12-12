package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import org.eclipse.lsp4j.Location
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.TextEdit
import org.eclipse.lsp4j.WorkspaceEdit
import xdl.lsp.support.CrossFileFixture
import xdl.lsp.support.crossFileFixture
import xdl.lsp.support.loc

/**
 * Find-references and rename from a cursor in a configuration, on a property that a trait supplies. Both requests
 * key the property to the trait ([SchemaDecls.propertyOwner]), and reach its declaration and each scope that carries
 * the trait. A rename then edits the schema and every configuration together.
 */
class TraitPropertyRefsRenameSpec : FunSpec({

    // Two roots that carry `Versioned`, and a configuration of each in which `version` is written.
    val schema =
        "trait Versioned {\n" +          // 0
            "  version: Int\n" +          // 1, `version` at columns 2 to 9
            "}\n" +                       // 2
            "root A with Versioned {\n" + // 3
            "  a {\n" +                   // 4
            "    name: String\n" +        // 5
            "  }\n" +                     // 6
            "}\n" +                       // 7
            "root B with Versioned {\n" + // 8
            "  b {\n" +                   // 9
            "    title: String\n" +       // 10
            "  }\n" +                     // 11
            "}\n"                         // 12
    val aConfig = "a {\n  name \"x\"\n  version 1\n}\n"   // `version` at line 2, columns 2 to 9
    val bConfig = "b {\n  title \"y\"\n  version 2\n}\n"  // `version` at line 2, columns 2 to 9

    fun fixture() = crossFileFixture(
        "file:///s.xdls" to schema,
        "file:///a.xdl" to aConfig,
        "file:///b.xdl" to bConfig,
    )

    fun referencesAt(fixture: CrossFileFixture, uri: String, line: Int, character: Int): List<Location> {
        val sm = fixture.xdlDocs.first { it.uri == uri }.sourceMap
        val cursor = sm.offsetOfLspPosition(Position(line, character))
        val xdl = fixture.xdlDocs.first { it.uri == uri }
        val found = fixture.effectiveDefinitions[uri]?.let { EffectiveValueFinder.find(it, cursor) }
        val target = FindReferences.targetAt(
            uri, cursor, fixture.registry, fixture.index, fixture.schemas,
            xdl.file, xdl.sourceMap, xdl.descriptorRole, found, DocReferenceIndex.of(fixture.registry),
        ) ?: return emptyList()
        return FindReferences.referencesTo(
            target, fixture.schemas, fixture.xdlDocs, fixture.effectiveDefinitions,
            true, fixture.registry, { fixture.registry },
            DocReferenceIndex.of(fixture.registry), { fixture.index },
        )
    }

    fun renameAt(fixture: CrossFileFixture, uri: String, line: Int, character: Int, newName: String): WorkspaceEdit {
        val xdl = fixture.xdlDocs.first { it.uri == uri }
        val cursor = xdl.sourceMap.offsetOfLspPosition(Position(line, character))
        val info = Rename.prepareAt(
            uri, cursor, fixture.registry, fixture.index, fixture.schemas,
            xdl.file, xdl.sourceMap, xdl.descriptorRole, fixture.effectiveDefinitions[uri],
            docRefs = DocReferenceIndex.of(fixture.registry),
        ) ?: return WorkspaceEdit(emptyMap())
        return Rename.computeEdits(
            info, newName, fixture.schemas, fixture.xdlDocs, fixture.effectiveDefinitions, { fixture.registry },
            DocReferenceIndex.of(fixture.registry),
        ) { fixture.index }
    }

    fun edit(sl: Int, sc: Int, el: Int, ec: Int, text: String) =
        TextEdit(Range(Position(sl, sc), Position(el, ec)), text)

    test("find-references on a trait property from a config reaches the trait decl + every using scope") {
        val refs = referencesAt(fixture(), "file:///a.xdl", 2, 4) // cursor on `version` in a.xdl
        refs shouldContainExactlyInAnyOrder listOf(
            loc("file:///s.xdls", 1, 2, 1, 9),   // trait Versioned's `version` PropertyDecl
            loc("file:///a.xdl", 2, 2, 2, 9),   // a.xdl usage
            loc("file:///b.xdl", 2, 2, 2, 9),   // b.xdl usage (the OTHER scope carrying the trait)
        )
    }

    test("rename a trait property from a config edits the trait decl + every scope's usages") {
        val edit = renameAt(fixture(), "file:///a.xdl", 2, 4, "rev")
        edit.changes["file:///s.xdls"]!! shouldContainExactlyInAnyOrder listOf(edit(1, 2, 1, 9, "rev"))
        edit.changes["file:///a.xdl"]!! shouldContainExactlyInAnyOrder listOf(edit(2, 2, 2, 9, "rev"))
        edit.changes["file:///b.xdl"]!! shouldContainExactlyInAnyOrder listOf(edit(2, 2, 2, 9, "rev"))
    }

    test("find-references on an OWN-body property stays scoped to its declaring root") {
        // A property of the root's own body, which no trait supplies.
        val refs = referencesAt(fixture(), "file:///a.xdl", 1, 4) // cursor on `name` in a.xdl
        refs shouldContainExactlyInAnyOrder listOf(
            loc("file:///s.xdls", 5, 4, 5, 8),   // root A's `name` PropertyDecl
            loc("file:///a.xdl", 1, 2, 1, 6),   // a.xdl usage only
        )
    }
})
