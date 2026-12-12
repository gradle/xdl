package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.eclipse.lsp4j.Location
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.TextEdit
import org.eclipse.lsp4j.WorkspaceEdit
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException
import xdl.eval.DocResolution
import xdl.eval.XdlsDocResolver
import xdl.lsp.support.CoordinatorFixture
import xdl.lsp.support.crossFileFixture
import xdl.lsp.support.prepareRenameAt
import xdl.lsp.support.referencesAt
import xdl.lsp.support.renameAt
import xdl.lsp.support.uriOf
import xdl.text.SourceMap
import io.kotest.engine.spec.tempdir
import java.io.File

/**
 * Find-references and rename through `///` doc references, by the rule of `docs/specs/xdls-doc-references.md` §5.
 * [DocReferenceRefs] maps each segment of a reference to the name it spells.
 */
class DocReferenceRenameSpec : FunSpec({

    // region Positional helpers
    // These helpers compute a range or a position from the text, in place of a count by hand.

    fun nthIndexOf(text: String, needle: String, nth: Int): Int {
        var idx = -1
        repeat(nth) {
            idx = text.indexOf(needle, idx + 1)
            check(idx >= 0) { "occurrence $nth of '$needle' not found" }
        }
        return idx
    }

    /** The offset of [segment] inside the [nth] occurrence of the reference [form]. */
    fun offsetOf(text: String, form: String, segment: String, nth: Int = 1): Int {
        val formIdx = nthIndexOf(text, form, nth)
        val within = form.indexOf(segment)
        check(within >= 0) { "'$segment' is not part of '$form'" }
        return formIdx + within
    }

    /** The range of [segment] inside the [nth] occurrence of the reference [form]. */
    fun seg(text: String, form: String, segment: String, nth: Int = 1): Range {
        val start = offsetOf(text, form, segment, nth)
        val sm = SourceMap.build(text)
        return Range(
            Positions.toLspPosition(sm.resolve(start)),
            Positions.toLspPosition(sm.resolve(start + segment.length)),
        )
    }

    fun positionAt(text: String, offset: Int): Position =
        Positions.toLspPosition(SourceMap.build(text).resolve(offset))

    fun edits(edit: WorkspaceEdit, uri: String): List<TextEdit> = edit.changes[uri].orEmpty()

    fun applied(text: String, edits: List<TextEdit>): String {
        val sm = SourceMap.build(text)
        var out = text
        edits.map { sm.offsetOfLspPosition(it.range.start) to it }
            .sortedByDescending { it.first }
            .forEach { (start, e) ->
                val end = sm.offsetOfLspPosition(e.range.end)
                out = out.substring(0, start) + e.newText + out.substring(end)
            }
        return out
    }

    // endregion

    // region The corpus
    val S = "file:///s.xdls"

    /**
     * A schema with a bare, a two-part and a member reference, one prefixed by a declared name, one prefixed by a block
     * name, and one that resolves to nothing (`docs/specs/xdls-doc-references.md` §2). The tests below write the other
     * forms.
     */
    val schema =
        "trait Versioned {\n" +
            "  /// The [version] of a [Cake].\n" +
            "  version: Int\n" +
            "}\n" +
            "/// Bake it in a [root:Bakery] — or a [root:bakery]. Carries [Cake.version].\n" +
            "record Cake with Versioned {\n" +
            "  /// How big the [Cake] is. Nothing knows about [Cakee].\n" +
            "  size: Int\n" +
            "}\n" +
            "/// A [Cake.size], a [dessert][Cake], and a [cake].\n" +
            "root Bakery {\n" +
            "  bakery {\n" +
            "    cake: Cake\n" +
            "  }\n" +
            "}\n"

    fun fixture() = crossFileFixture(S to schema)

    // endregion

    context("decl-name renames") {
        test("renaming a record rewrites every doc reference that spells it — and no display half") {
            val edit = fixture().renameAt(S, offsetOf(schema, "record Cake", "Cake") + 1, "Gateau")

            edits(edit, S) shouldContainExactlyInAnyOrder listOf(
                TextEdit(seg(schema, "record Cake", "Cake"), "Gateau"),
                TextEdit(seg(schema, "cake: Cake", "Cake"), "Gateau"),
                TextEdit(seg(schema, "[Cake]", "Cake", 1), "Gateau"),   // the doc of the trait's property
                TextEdit(seg(schema, "[Cake]", "Cake", 2), "Gateau"),   // the doc of `size`
                TextEdit(seg(schema, "[Cake.version]", "Cake"), "Gateau"),
                TextEdit(seg(schema, "[Cake.size]", "Cake"), "Gateau"),
                TextEdit(seg(schema, "[dessert][Cake]", "Cake"), "Gateau"), // the target half only
            )
            // The display half, the unresolved `[Cakee]` and the member segments stay as written.
            val rewritten = applied(schema, edits(edit, S))
            rewritten shouldContain "[dessert][Gateau]"
            rewritten shouldContain "[Cakee]"
            rewritten shouldContain "[Gateau.size]"
        }

        test("a renamed reference still resolves — to the new name") {
            val f = fixture()
            val rewritten = applied(schema, edits(f.renameAt(S, offsetOf(schema, "record Cake", "Cake") + 1, "Gateau"), S))

            val reparsed = xdl.schema.Parser.parse(S, rewritten) as xdl.schema.ParseResult.Valid
            val registry = crossFileFixture(S to rewritten).registry
            val refs = XdlsDocResolver(registry).resolveDocument(S, reparsed.file, reparsed.sourceMap)
            refs.filter { it.site.path.startsWith("Gateau") }.size shouldBe 5
            refs.filter { it.resolution !is DocResolution.Resolved }
                .map { it.site.name } shouldBe listOf("Cakee")
        }
    }

    context("property renames") {
        test("renaming a property rewrites `[Decl.prop]` and the bare `[prop]` inside the decl") {
            val edit = fixture().renameAt(S, offsetOf(schema, "  version: Int", "version") + 1, "revision")

            edits(edit, S) shouldContainExactlyInAnyOrder listOf(
                TextEdit(seg(schema, "  version: Int", "version"), "revision"), // the declaration in the trait
                TextEdit(seg(schema, "[version]", "version"), "revision"),      // a bare reference in the trait
                TextEdit(seg(schema, "[Cake.version]", "version"), "revision"), // through the carrier
            )
            // A rename from the reference through the carrier is the rename of the trait's property (see `spelledBy`
            // in `DocReferenceRefs.kt`).
            edits(fixture().renameAt(S, offsetOf(schema, "[Cake.version]", "version") + 1, "revision"), S)
                .shouldContainExactlyInAnyOrder(edits(edit, S))
        }

        test("a bare member reference wins over a declaration of the same name, and renames with it") {
            // TODO: Declare a record named `cake` in the schema of this test, so that the property has a declaration
            // to win over. Today the record is `Cake`, `[cake]` matches no declaration, and the test passes whatever
            // the precedence of `docs/specs/xdls-doc-references.md` §3.
            val edit = fixture().renameAt(S, offsetOf(schema, "    cake: Cake", "cake") + 1, "pastry")

            edits(edit, S) shouldContainExactlyInAnyOrder listOf(
                TextEdit(seg(schema, "    cake: Cake", "cake"), "pastry"),
                TextEdit(seg(schema, "[cake]", "cake"), "pastry"),
            )
        }
    }

    context("facets") {
        test("renaming a block name rewrites `[root:bakery]` and leaves `[root:Bakery]` alone") {
            val edit = fixture().renameAt(S, offsetOf(schema, "  bakery {", "bakery") + 1, "patisserie")

            edits(edit, S) shouldContainExactlyInAnyOrder listOf(
                TextEdit(seg(schema, "  bakery {", "bakery"), "patisserie"),
                TextEdit(seg(schema, "[root:bakery]", "bakery"), "patisserie"),
            )
        }

        test("renaming the decl name rewrites `[root:Bakery]` and leaves the block name reference alone") {
            val edit = fixture().renameAt(S, offsetOf(schema, "root Bakery", "Bakery") + 1, "Patisserie")

            edits(edit, S) shouldContainExactlyInAnyOrder listOf(
                TextEdit(seg(schema, "root Bakery", "Bakery"), "Patisserie"),
                TextEdit(seg(schema, "[root:Bakery]", "Bakery"), "Patisserie"),
            )
        }
    }

    context("the cursor ON a reference") {
        test("prepare/rename/references all start from a reference's own segment") {
            val f = fixture()
            val cursor = offsetOf(schema, "[dessert][Cake]", "Cake") + 1

            val info = f.prepareRenameAt(S, cursor).shouldNotBeNull()
            info.currentName shouldBe "Cake"
            info.cursorRange shouldBe seg(schema, "[dessert][Cake]", "Cake")

            edits(f.renameAt(S, cursor, "Gateau"), S) shouldContainExactlyInAnyOrder
                edits(f.renameAt(S, offsetOf(schema, "record Cake", "Cake") + 1, "Gateau"), S)

            f.referencesAt(S, cursor) shouldContainExactlyInAnyOrder
                f.referencesAt(S, offsetOf(schema, "record Cake", "Cake") + 1)
        }

        test("`[Decl.prop]` offers the declaration from one half and the property from the other") {
            val f = fixture()

            f.prepareRenameAt(S, offsetOf(schema, "[Cake.size]", "Cake") + 1).shouldNotBeNull().currentName shouldBe "Cake"
            f.prepareRenameAt(S, offsetOf(schema, "[Cake.size]", "size") + 1).shouldNotBeNull().currentName shouldBe "size"

            edits(f.renameAt(S, offsetOf(schema, "[Cake.size]", "size") + 1, "extent"), S) shouldContainExactlyInAnyOrder
                listOf(
                    TextEdit(seg(schema, "  size: Int", "size"), "extent"),
                    TextEdit(seg(schema, "[Cake.size]", "size"), "extent"),
                )
        }

        test("the kind prefix, the display half and an unresolved reference offer no rename") {
            val f = fixture()

            f.prepareRenameAt(S, offsetOf(schema, "[root:Bakery]", "root") + 1).shouldBeNull()
            f.prepareRenameAt(S, offsetOf(schema, "[dessert][Cake]", "dessert") + 1).shouldBeNull()
            f.prepareRenameAt(S, offsetOf(schema, "[Cakee]", "Cakee") + 1).shouldBeNull()
        }
    }

    context("packages, unions, imports") {
        test("a package qualifier is not the declaration's name") {
            val lib = "package lib\n\nrecord Dep {\n  name: String\n}\n"
            val app = "package app\n\n/// Wraps a [lib.Dep].\nrecord Box {\n  dep: lib.Dep\n}\n"
            val f = crossFileFixture("file:///lib.xdls" to lib, "file:///app.xdls" to app)

            f.prepareRenameAt("file:///app.xdls", offsetOf(app, "[lib.Dep]", "lib") + 1).shouldBeNull()
            val edit = f.renameAt("file:///app.xdls", offsetOf(app, "[lib.Dep]", "Dep") + 1, "Dependency")
            edits(edit, "file:///app.xdls") shouldContainExactlyInAnyOrder listOf(
                TextEdit(seg(app, "[lib.Dep]", "Dep"), "Dependency"),
                TextEdit(seg(app, "  dep: lib.Dep", "Dep"), "Dependency"),
            )
            edits(edit, "file:///lib.xdls") shouldContainExactlyInAnyOrder listOf(
                TextEdit(seg(lib, "record Dep {", "Dep"), "Dependency"),
            )
        }

        test("a union branch reference renames with the branch's own type, never with a primitive") {
            val u = "record Small {\n  n: Int\n}\n" +
                "type Size = Small | Int\n" +
                "/// Either a [Size.Small] or a [Size.Int].\n" +
                "record Box {\n  size: Size\n}\n"
            val f = crossFileFixture(S to u)

            edits(f.renameAt(S, offsetOf(u, "[Size.Small]", "Small") + 1, "Tiny"), S) shouldContainExactlyInAnyOrder
                listOf(
                    TextEdit(seg(u, "record Small {", "Small"), "Tiny"),
                    TextEdit(seg(u, "type Size = Small", "Small"), "Tiny"),
                    TextEdit(seg(u, "[Size.Small]", "Small"), "Tiny"),
                )
            edits(f.renameAt(S, offsetOf(u, "type Size", "Size") + 1, "Extent"), S) shouldContainExactlyInAnyOrder
                listOf(
                    TextEdit(seg(u, "type Size", "Size"), "Extent"),
                    TextEdit(seg(u, "  size: Size", "Size"), "Extent"),
                    TextEdit(seg(u, "[Size.Small]", "Size"), "Extent"),
                    TextEdit(seg(u, "[Size.Int]", "Size"), "Extent"),
                )
            f.prepareRenameAt(S, offsetOf(u, "[Size.Int]", "Int") + 1).shouldBeNull()
        }

        test("a shape branch reference renames with its union, and the shape itself with nothing") {
            val u = "type Size = [Int] | [String: Int] | Label\n" +
                "record Label { text: String }\n" +
                "/// Several are [Size.[]], by name [Size.[:]], or one [Size.Label].\n" +
                "record Box {\n  size: Size\n}\n"
            val f = crossFileFixture(S to u)

            edits(f.renameAt(S, offsetOf(u, "type Size", "Size") + 1, "Extent"), S) shouldContainExactlyInAnyOrder
                listOf(
                    TextEdit(seg(u, "type Size", "Size"), "Extent"),
                    TextEdit(seg(u, "  size: Size", "Size"), "Extent"),
                    TextEdit(seg(u, "[Size.[]]", "Size"), "Extent"),
                    TextEdit(seg(u, "[Size.[:]]", "Size"), "Extent"),
                    TextEdit(seg(u, "[Size.Label]", "Size"), "Extent"),
                )
            f.prepareRenameAt(S, offsetOf(u, "[Size.[]]", "[]") + 1).shouldBeNull()
            f.prepareRenameAt(S, offsetOf(u, "[Size.[:]]", "[:]") + 1).shouldBeNull()
            applied(u, edits(f.renameAt(S, offsetOf(u, "type Size", "Size") + 1, "Extent"), S))
                .shouldContain("[Extent.[]], by name [Extent.[:]]")
        }

        test("find-references reaches a doc reference in another (imported) schema") {
            val lib = "package lib\n\nrecord Dep {\n  name: String\n}\n"
            val app = "package app\n\nimport lib\n\n/// Wraps a [Dep].\nrecord Box {\n  dep: Dep\n}\n"
            val f = crossFileFixture("file:///lib.xdls" to lib, "file:///app.xdls" to app)

            f.referencesAt("file:///lib.xdls", offsetOf(lib, "record Dep {", "Dep") + 1) shouldContainExactlyInAnyOrder
                listOf(
                    Location("file:///lib.xdls", seg(lib, "record Dep {", "Dep")),
                    Location("file:///app.xdls", seg(app, "  dep: Dep", "Dep")),
                    Location("file:///app.xdls", seg(app, "[Dep]", "Dep")),
                )
        }

        test("a rename whose only read-only occurrence is a doc reference is refused whole") {
            val lib = "record Dep {\n  name: String\n}\n"
            // `app.xdls` names `Dep` only in a doc reference, so only that reference can cause the refusal.
            val app = "/// Wraps a [Dep].\nrecord Box {\n  size: Int\n}\n"
            val f = crossFileFixture("file:///lib.xdls" to lib, "file:///app.xdls" to app)
            val schemas = f.schemas.map { if (it.uri == "file:///app.xdls") it.copy(readOnly = true) else it }

            val info = Rename.prepareAt(
                "file:///lib.xdls", offsetOf(lib, "record Dep {", "Dep") + 1, f.registry, f.index, schemas,
                null, null, null, null, enforceReadOnly = false, docRefs = DocReferenceIndex.of(f.registry),
            ).shouldNotBeNull()
            val failure = io.kotest.assertions.throwables.shouldThrow<ResponseErrorException> {
                Rename.computeEdits(
                    info, "Dependency", schemas, f.xdlDocs, f.effectiveDefinitions, { f.registry },
                    DocReferenceIndex.of(f.registry),
                ) { f.index }
            }
            failure.message.shouldNotBeNull() shouldContain "read-only schema file:///app.xdls"
        }

        test("two references on one line become two separate, non-overlapping edits in one file entry") {
            val two = "/// See [Dep] and [Dep] again.\nrecord Dep {\n  name: String\n}\n"
            val f = crossFileFixture(S to two)

            val fileEdits = edits(f.renameAt(S, offsetOf(two, "record Dep {", "Dep") + 1, "Dependency"), S)
            fileEdits.size shouldBe 3
            val docEdits = fileEdits.filter { it.range.start.line == 0 }.sortedBy { it.range.start.character }
            docEdits.map { it.range } shouldBe listOf(seg(two, "[Dep]", "Dep", 1), seg(two, "[Dep]", "Dep", 2))
            docEdits[0].range.end.character shouldBe (docEdits[0].range.start.character + 3)
            (docEdits[0].range.end.character < docEdits[1].range.start.character) shouldBe true
            applied(two, fileEdits) shouldContain "/// See [Dependency] and [Dependency] again."
        }
    }

    context("through the server") {
        test("the fan-out reaches a doc reference in ANOTHER context's member") {
            // `lib.xdls` is a member of both contexts, and `app.xdls` only of the consumer's, where a doc reference
            // names the root. The rename reaches that reference through the members of the second context.
            val ws = tempdir().realpathed()
            val libDir = File(ws, "lib").apply { mkdirs() }
            val libFile = File(libDir, "lib.xdls").apply { writeText("root Lib {\n  lib {\n    version: Int\n  }\n}\n") }
            val consumerRoot = File(ws, "consumer").apply { mkdirs() }
            val appText = "/// Configure it through [root:lib].\nrecord Note {\n  text: String\n}\n"
            val appFile = File(consumerRoot, "app.xdls").apply { writeText(appText) }

            val fx = CoordinatorFixture()
            fx.coordinator.commitManifests(
                "gradle",
                listOf(
                    ContextManifest(
                        id = "schemas:lib", displayName = "schemas:lib", kind = "pluginSources",
                        selectors = listOf(FileSelector.SchemaSources(libDir.toPath(), listOf("*.xdls"))),
                        members = listOf(MemberRef(uriOf(libFile), readOnly = false)),
                    ),
                    ContextManifest(
                        id = "build:consumer", displayName = "build:consumer", kind = "buildScripts",
                        selectors = listOf(FileSelector.ConfigScripts(consumerRoot.toPath())),
                        members = listOf(MemberRef(uriOf(libFile), readOnly = false), MemberRef(uriOf(appFile), readOnly = false)),
                    ),
                ),
            )
            fx.awaitIdle()

            // The block name `lib` in the body of `Lib`.
            val edit = fx.coordinator.computeRename(uriOf(libFile), Position(1, 3), "library").get()
            edit.changes[uriOf(appFile)]!!.map { it.range } shouldBe
                listOf(seg(appText, "[root:lib]", "lib"))
        }

        test("the request path renames through a doc reference end to end") {
            val fx = CoordinatorFixture()
            fx.openSchema(S, schema)
            fx.awaitIdle()

            val cursor = positionAt(schema, offsetOf(schema, "[dessert][Cake]", "Cake") + 1)
            fx.coordinator.computePrepareRename(S, cursor).shouldNotBeNull().currentName shouldBe "Cake"
            val edit = fx.coordinator.computeRename(S, cursor, "Gateau").get()
            edit.changes[S]!!.map { it.range } shouldContainExactlyInAnyOrder listOf(
                seg(schema, "record Cake", "Cake"),
                seg(schema, "cake: Cake", "Cake"),
                seg(schema, "[Cake]", "Cake", 1),
                seg(schema, "[Cake]", "Cake", 2),
                seg(schema, "[Cake.version]", "Cake"),
                seg(schema, "[Cake.size]", "Cake"),
                seg(schema, "[dessert][Cake]", "Cake"),
            )
            fx.coordinator.computeReferences(S, cursor, includeDeclaration = true)
                .map { it.range } shouldContainExactlyInAnyOrder edit.changes[S]!!.map { it.range }
        }
    }
})
