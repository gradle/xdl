package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.WorkspaceEdit
import xdl.lsp.support.CrossFileFixture
import xdl.lsp.support.crossFileFixture

/**
 * The refusal of a rename that would edit a read-only schema ([ParsedSchema.readOnly]), at its prepare and at its
 * edits ([Rename.computeEdits]).
 */
class RenameReadOnlySpec : FunSpec({

    val LIB = "file:///lib.xdls"

    // `lib.xdls` declares the record `Library`, which a property type of `app.xdls` and a typed record of `app.xdl`
    // name. The tests mark `lib.xdls` read-only, and the two others stay editable.
    fun fixture() = crossFileFixture(
        LIB to "record Library {\n  group: String\n}\n",
        "file:///app.xdls" to "root T {\n  tmpl {\n    lib: Library\n  }\n}\n",
        "file:///app.xdl" to "tmpl {\n  lib Library {\n    group \"a\"\n  }\n}\n",
    )

    fun CrossFileFixture.readOnlyLib(): List<ParsedSchema> =
        schemas.map { if (it.uri == LIB) it.copy(readOnly = true) else it }

    fun prepareAt(f: CrossFileFixture, schemas: List<ParsedSchema>, uri: String, line: Int, ch: Int): RenameInfo? {
        val sm = schemas.firstOrNull { it.uri == uri }?.sourceMap
            ?: f.xdlDocs.firstOrNull { it.uri == uri }?.sourceMap ?: return null
        val xdl = f.xdlDocs.firstOrNull { it.uri == uri }
        return Rename.prepareAt(
            uri, sm.offsetOfLspPosition(Position(line, ch)), f.registry, f.index, schemas,
            xdl?.file, xdl?.sourceMap, xdl?.descriptorRole, f.effectiveDefinitions[uri],
            docRefs = DocReferenceIndex.of(f.registry),
        )
    }

    fun renameAt(f: CrossFileFixture, schemas: List<ParsedSchema>, uri: String, line: Int, ch: Int, newName: String): WorkspaceEdit {
        val info = prepareAt(f, schemas, uri, line, ch) ?: return WorkspaceEdit(emptyMap())
        return Rename.computeEdits(
            info, newName, schemas, f.xdlDocs, f.effectiveDefinitions, { f.registry },
            DocReferenceIndex.of(f.registry),
        ) { f.index }
    }

    test("rename of a symbol declared in a read-only schema is refused (no edit)") {
        val f = fixture()
        // The cursor on the declaration of `Library`.
        renameAt(f, f.readOnlyLib(), LIB, 0, 9, "Lib").changes shouldBe emptyMap()
    }

    test("rename from an editable TypeRef whose declaration is read-only is refused (no edit)") {
        val f = fixture()
        // The cursor on the property type `Library` in `app.xdls`.
        renameAt(f, f.readOnlyLib(), "file:///app.xdls", 2, 12, "Lib").changes shouldBe emptyMap()
    }

    test("prepareRename returns null when the declaration is read-only") {
        val f = fixture()
        prepareAt(f, f.readOnlyLib(), LIB, 0, 9) shouldBe null                  // cursor in the read-only file
        prepareAt(f, f.readOnlyLib(), "file:///app.xdls", 2, 12) shouldBe null  // editable file, read-only decl
    }

    test("rename of an editable symbol still works when a read-only schema is present") {
        val f = fixture()
        // The cursor on `tmpl`, the block name of the root `T` in `app.xdls`.
        renameAt(f, f.readOnlyLib(), "file:///app.xdls", 1, 4, "demo").changes.keys shouldBe
            setOf("file:///app.xdls", "file:///app.xdl")
    }

    test("rename of a trait-contributed property from a config is refused when the trait is read-only") {
        // The read-only trait `Versioned` supplies `version` to an editable root. The rename of a property that a
        // trait supplies keys to that trait.
        val f = crossFileFixture(
            LIB to "trait Versioned {\n  version: Int\n}\n",
            "file:///app.xdls" to "root A with Versioned {\n  a {\n    name: String\n  }\n}\n",
            "file:///app.xdl" to "a {\n  name \"x\"\n  version 1\n}\n",
        )
        prepareAt(f, f.readOnlyLib(), "file:///app.xdl", 2, 4) shouldBe null
        renameAt(f, f.readOnlyLib(), "file:///app.xdl", 2, 4, "rev").changes shouldBe emptyMap()
    }
})
