package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.TextEdit
import org.eclipse.lsp4j.WorkspaceEdit
import xdl.data.ParseResult as DataParseResult
import xdl.data.Parser as DataParser
import xdl.defaults.DefaultsComposer
import xdl.eval.DefaultsEnvironment
import xdl.eval.Evaluator
import xdl.lsp.support.CrossFileFixture
import xdl.lsp.support.applyTextEdits
import xdl.lsp.support.crossFileFixture

/** The edits of a rename across the schemas and the configurations that name its target ([Rename]). */
class RenameSpec : FunSpec({

    fun prepareAt(fixture: CrossFileFixture, uri: String, line: Int, character: Int): RenameInfo? {
        val schema = fixture.schemas.firstOrNull { it.uri == uri }
        val xdl = fixture.xdlDocs.firstOrNull { it.uri == uri }
        val sourceMap = schema?.sourceMap ?: xdl?.sourceMap ?: return null
        val cursor = sourceMap.offsetOfLspPosition(Position(line, character))
        return Rename.prepareAt(
            uri, cursor, fixture.registry, fixture.index, fixture.schemas,
            xdl?.file, xdl?.sourceMap, xdl?.descriptorRole, fixture.effectiveDefinitions[uri],
            docRefs = DocReferenceIndex.of(fixture.registry),
        )
    }

    fun renameAt(fixture: CrossFileFixture, uri: String, line: Int, character: Int, newName: String): WorkspaceEdit {
        val info = prepareAt(fixture, uri, line, character) ?: return WorkspaceEdit(emptyMap())
        return Rename.computeEdits(
            info, newName, fixture.schemas, fixture.xdlDocs, fixture.effectiveDefinitions, { fixture.registry },
            DocReferenceIndex.of(fixture.registry),
        ) { fixture.index }
    }

    fun edit(start: Position, end: Position, text: String) = TextEdit(Range(start, end), text)

    test("rename a record renames decl, schema TypeRefs, and typed-record names in xdl") {
        val s = crossFileFixture(
            "file:///s.xdls" to
                "record Library {\n  group: String\n}\n" +
                "type LibraryNotation = String | Library\n" +
                // A union, since a typed record value selects a branch of a union (`README.md`, "Typed Record
                // Definition").
                "root T {\n  t {\n    lib: LibraryNotation\n  }\n}\n",
            "file:///app.xdl" to "t {\n  lib Library {\n    group \"a\"\n  }\n}\n",
        )

        val edit = renameAt(s, "file:///s.xdls", 0, 7, "Lib")
        edit.changes["file:///s.xdls"]!! shouldContainExactlyInAnyOrder listOf(
            edit(Position(0, 7), Position(0, 14), "Lib"),
            edit(Position(3, 32), Position(3, 39), "Lib"),
        )
        edit.changes["file:///app.xdl"]!! shouldContainExactlyInAnyOrder listOf(
            edit(Position(1, 6), Position(1, 13), "Lib"),
        )
    }

    test("rename on a multi-part TypeRef edits only the last segment") {
        val s = crossFileFixture(
            "file:///s.xdls" to
                "package org.foo\n" +
                "record Library {\n  group: String\n}\n",
            "file:///t.xdls" to
                "import org.foo\n" +
                "root T {\n  t {\n    lib: org.foo.Library\n  }\n}\n",
        )

        // The cursor on the segment `Library` of `org.foo.Library` in `t.xdls`.
        val edit = renameAt(s, "file:///t.xdls", 3, 19, "Lib")

        edit.changes["file:///s.xdls"]!! shouldContainExactlyInAnyOrder listOf(
            edit(Position(1, 7), Position(1, 14), "Lib"),
        )
        edit.changes["file:///t.xdls"]!! shouldContainExactlyInAnyOrder listOf(
            // The segment `Library`, and not the qualifier `org.foo.`.
            edit(Position(3, 17), Position(3, 24), "Lib"),
        )
    }

    test("rename a root decl name does not touch its block name or xdl uses") {
        val s = crossFileFixture(
            "file:///s.xdls" to "root JavaLibrary {\n  javaLib {\n    version: Int\n  }\n}\n",
            "file:///app.xdl" to "javaLib {\n  version 17\n}\n",
        )

        val edit = renameAt(s, "file:///s.xdls", 0, 9, "JavaLib")
        edit.changes["file:///s.xdls"]!! shouldContainExactlyInAnyOrder listOf(
            edit(Position(0, 5), Position(0, 16), "JavaLib"),
        )
        // The block name, which `app.xdl` writes, is another name of the root.
        edit.changes["file:///app.xdl"] shouldBe null
    }

    test("rename a root block name renames declaration and all xdl body uses") {
        val s = crossFileFixture(
            "file:///s.xdls" to "root JavaLibrary {\n  javaLib {\n    version: Int\n  }\n}\n",
            "file:///a.xdl" to "javaLib {\n  version 1\n}\n",
            "file:///b.xdl" to "javaLib {\n  version 2\n}\n",
        )

        val edit = renameAt(s, "file:///s.xdls", 1, 4, "myLib")
        edit.changes["file:///s.xdls"]!! shouldContainExactlyInAnyOrder listOf(
            edit(Position(1, 2), Position(1, 9), "myLib"),
        )
        edit.changes["file:///a.xdl"]!! shouldContainExactlyInAnyOrder listOf(
            edit(Position(0, 0), Position(0, 7), "myLib"),
        )
        edit.changes["file:///b.xdl"]!! shouldContainExactlyInAnyOrder listOf(
            edit(Position(0, 0), Position(0, 7), "myLib"),
        )
    }

    test("rename from cursor on a xdl body name renames the block name symbol") {
        val s = crossFileFixture(
            "file:///s.xdls" to "root JavaLibrary {\n  javaLib {\n  }\n}\n",
            "file:///app.xdl" to "javaLib {\n}\n",
        )

        val edit = renameAt(s, "file:///app.xdl", 0, 3, "myLib")
        edit.changes.keys shouldBe setOf("file:///s.xdls", "file:///app.xdl")
    }

    test("rename an extension decl name only edits the decl") {
        val s = crossFileFixture(
            "file:///s.xdls" to
                "trait T\n" +
                "root Root with T {\n  tmpl {\n  }\n}\n" +
                "extension Deps for T {\n  deps {\n  }\n}\n",
            "file:///app.xdl" to "tmpl {\n  deps {\n  }\n}\n",
        )

        val edit = renameAt(s, "file:///s.xdls", 5, 10, "Dependencies")
        edit.changes["file:///s.xdls"]!! shouldContainExactlyInAnyOrder listOf(
            edit(Position(5, 10), Position(5, 14), "Dependencies"),
        )
        edit.changes["file:///app.xdl"] shouldBe null
    }

    test("rename an extension block name renames declaration and xdl activations") {
        val s = crossFileFixture(
            "file:///s.xdls" to
                "trait T\n" +
                "root Root with T {\n  tmpl {\n  }\n}\n" +
                "extension Deps for T {\n  deps {\n  }\n}\n",
            "file:///app.xdl" to "tmpl {\n  deps {\n  }\n}\n",
        )

        val edit = renameAt(s, "file:///s.xdls", 6, 4, "dependencies")
        edit.changes["file:///s.xdls"]!! shouldContainExactlyInAnyOrder listOf(
            edit(Position(6, 2), Position(6, 6), "dependencies"),
        )
        edit.changes["file:///app.xdl"]!! shouldContainExactlyInAnyOrder listOf(
            edit(Position(1, 2), Position(1, 6), "dependencies"),
        )
    }

    test("invalid identifier produces an empty edit") {
        val s = crossFileFixture(
            "file:///s.xdls" to "record Library {\n  group: String\n}\n",
        )
        val edit = renameAt(s, "file:///s.xdls", 0, 7, "123-bad")
        edit.changes shouldBe emptyMap()
    }

    test("rename to the same name produces an empty edit") {
        val s = crossFileFixture(
            "file:///s.xdls" to "record Library {\n  group: String\n}\n",
        )
        val edit = renameAt(s, "file:///s.xdls", 0, 7, "Library")
        edit.changes shouldBe emptyMap()
    }

    test("prepareRename returns the cursor identifier range and current name") {
        val s = crossFileFixture(
            "file:///s.xdls" to "record Library {\n  group: String\n}\n",
        )
        val info = prepareAt(s, "file:///s.xdls", 0, 9) // cursor inside "Library"
        info shouldBe RenameInfo(
            cursorRange = Range(Position(0, 7), Position(0, 14)),
            currentName = "Library",
            target = RefTarget.Decl(xdl.eval.QName(listOf("Library")), DeclKind.Record),
            facet = RenameFacet.DeclName,
        )
    }

    test("rename a root property edits the schema decl and every xdl assignment") {
        val s = crossFileFixture(
            "file:///s.xdls" to "root T {\n  t {\n    version: Int\n  }\n}\n",
            "file:///a.xdl" to "t {\n  version 1\n}\n",
            "file:///b.xdl" to "t {\n  version 2\n}\n",
        )

        val edit = renameAt(s, "file:///s.xdls", 2, 6, "ver")
        edit.changes["file:///s.xdls"]!! shouldContainExactlyInAnyOrder listOf(
            edit(Position(2, 4), Position(2, 11), "ver"),
        )
        edit.changes["file:///a.xdl"]!! shouldContainExactlyInAnyOrder listOf(
            edit(Position(1, 2), Position(1, 9), "ver"),
        )
        edit.changes["file:///b.xdl"]!! shouldContainExactlyInAnyOrder listOf(
            edit(Position(1, 2), Position(1, 9), "ver"),
        )
    }

    test("rename from cursor on a xdl property assignment renames the same set") {
        val s = crossFileFixture(
            "file:///s.xdls" to "root T {\n  t {\n    version: Int\n  }\n}\n",
            "file:///app.xdl" to "t {\n  version 17\n}\n",
        )

        val edit = renameAt(s, "file:///app.xdl", 1, 4, "ver")
        edit.changes.keys shouldBe setOf("file:///s.xdls", "file:///app.xdl")
    }

    test("rename a trait property edits the trait + every opted-in scope's uses") {
        val s = crossFileFixture(
            "file:///s.xdls" to
                "trait JvmLib {\n  jvmTarget: Int\n}\n" +
                "root T with JvmLib {\n  t {\n  }\n}\n" +
                "root U with JvmLib {\n  u {\n  }\n}\n",
            "file:///t.xdl" to "t {\n  jvmTarget 21\n}\n",
            "file:///u.xdl" to "u {\n  jvmTarget 17\n}\n",
        )

        val edit = renameAt(s, "file:///s.xdls", 1, 4, "jvm")
        edit.changes["file:///s.xdls"]!! shouldContainExactlyInAnyOrder listOf(
            edit(Position(1, 2), Position(1, 11), "jvm"),
        )
        edit.changes["file:///t.xdl"]!! shouldContainExactlyInAnyOrder listOf(
            edit(Position(1, 2), Position(1, 11), "jvm"),
        )
        edit.changes["file:///u.xdl"]!! shouldContainExactlyInAnyOrder listOf(
            edit(Position(1, 2), Position(1, 11), "jvm"),
        )
    }

    test("rename a property does not touch same-named properties on other scopes") {
        val s = crossFileFixture(
            "file:///s.xdls" to
                "root T {\n  t {\n    version: Int\n  }\n}\n" +
                "record R {\n  version: String\n}\n",
            "file:///app.xdl" to "t {\n  version 17\n}\n",
        )

        // The cursor on the `version` of the root.
        val edit = renameAt(s, "file:///s.xdls", 2, 4, "ver")
        edit.changes["file:///s.xdls"]!! shouldContainExactlyInAnyOrder listOf(
            edit(Position(2, 4), Position(2, 11), "ver"),
        )
        // The `version` of `R`, at line 5, has no edit.
        val schemaEdits = edit.changes["file:///s.xdls"]!!.map { it.range }
        schemaEdits.none { it.start == Position(5, 2) } shouldBe true
        edit.changes["file:///app.xdl"]!! shouldContainExactlyInAnyOrder listOf(
            edit(Position(1, 2), Position(1, 9), "ver"),
        )
    }

    test("rename extension activated inside an anon block at list-of-union position") {
        val s = crossFileFixture(
            "file:///s.xdls" to
                "root T {\n  t {\n    items: [Notation]?\n  }\n}\n" +
                "type Notation = Symbol | Item\n" +
                "record Item with HasSbom {\n  on: Symbol\n}\n" +
                "trait HasSbom\n" +
                "extension SBom for HasSbom {\n  sbom {\n  }\n}\n",
            "file:///app.xdl" to
                "t {\n" +
                "  items [\n" +
                "    {\n" +
                "      on :foo\n" +
                "      sbom {\n" +
                "      }\n" +
                "    },\n" +
                "  ]\n" +
                "}\n",
        )

        val edit = renameAt(s, "file:///app.xdl", 4, 7, "bom")
        edit.changes["file:///s.xdls"]!! shouldContainExactlyInAnyOrder listOf(
            edit(Position(11, 2), Position(11, 6), "bom"),
        )
        edit.changes["file:///app.xdl"]!! shouldContainExactlyInAnyOrder listOf(
            edit(Position(4, 6), Position(4, 10), "bom"),
        )
    }

    test("rename initiated from a union branch renames the referenced record everywhere") {
        // A union branch hovers as the branch, and is still an occurrence of the declaration it names. In this test
        // and the next, the rename reads the branch as that occurrence.
        val s = crossFileFixture(
            "file:///s.xdls" to
                "record Library {\n  group: String\n}\n" +
                "type LibraryNotation =\n  /// The full form.\n  Library |\n  String\n",
        )

        val expected = listOf(
            edit(Position(0, 7), Position(0, 14), "Lib"),
            edit(Position(5, 2), Position(5, 9), "Lib"),
        )
        // From the branch, then from the declaration.
        renameAt(s, "file:///s.xdls", 5, 4, "Lib")
            .changes["file:///s.xdls"]!! shouldContainExactlyInAnyOrder expected
        renameAt(s, "file:///s.xdls", 0, 9, "Lib")
            .changes["file:///s.xdls"]!! shouldContainExactlyInAnyOrder expected
    }

    test("prepareRename on a primitive union branch returns null") {
        val s = crossFileFixture(
            "file:///s.xdls" to
                "record Library {\n  group: String\n}\n" +
                "type LibraryNotation =\n  Library |\n  /// A plain name.\n  String\n",
        )
        prepareAt(s, "file:///s.xdls", 6, 4) shouldBe null // the `String` branch names no decl
    }

    test("prepareRename returns null on whitespace") {
        val s = crossFileFixture(
            "file:///s.xdls" to "record Library {\n  group: String\n}\n",
        )
        prepareAt(s, "file:///s.xdls", 0, 6) shouldBe null  // between "record" and "Library"
    }

    test("rename outer scope property leaves same-named inner scope occurrence untouched") {
        val s = crossFileFixture(
            "file:///s.xdls" to
                "root T {\n  t {\n    foo: Int = 0\n    inner: R\n  }\n}\n" +
                "record R {\n  foo: String\n}\n",
            "file:///app.xdl" to "t {\n  foo 5\n  inner {\n    foo \"x\"\n  }\n}\n",
        )

        // The cursor on the outer `foo` of `T`. The declaration of `R.foo` and the inner `foo "x"` have no edit.
        val edit = renameAt(s, "file:///s.xdls", 2, 5, "bar")
        edit.changes["file:///s.xdls"]!! shouldContainExactlyInAnyOrder listOf(
            edit(Position(2, 4), Position(2, 7), "bar"),
        )
        edit.changes["file:///app.xdl"]!! shouldContainExactlyInAnyOrder listOf(
            edit(Position(1, 2), Position(1, 5), "bar"),
        )
    }

    test("rename inner scope property leaves same-named outer scope occurrence untouched") {
        val s = crossFileFixture(
            "file:///s.xdls" to
                "root T {\n  t {\n    foo: Int = 0\n    inner: R\n  }\n}\n" +
                "record R {\n  foo: String\n}\n",
            "file:///app.xdl" to "t {\n  foo 5\n  inner {\n    foo \"x\"\n  }\n}\n",
        )

        // The cursor on the `foo` of `R`. The declaration of `T.foo` and the outer `foo 5` have no edit.
        val edit = renameAt(s, "file:///s.xdls", 7, 3, "bar")
        edit.changes["file:///s.xdls"]!! shouldContainExactlyInAnyOrder listOf(
            edit(Position(7, 2), Position(7, 5), "bar"),
        )
        edit.changes["file:///app.xdl"]!! shouldContainExactlyInAnyOrder listOf(
            edit(Position(3, 4), Position(3, 7), "bar"),
        )
    }

    context("`[default]` rule lists") {
        // The occurrences in the rules of a defaults host, which a rename rewrites with the others.
        val extDefaultsSchema =
            "root Settings {\n  settings {\n    defaults: [default]?\n  }\n}\n" +
                "root Service with Component {\n  service {\n    port: Int\n  }\n}\n" +
                "trait Component { tag: String? }\n" +
                "extension Metrics for Component {\n  metrics {\n    enabled: Bool?\n  }\n}\n"

        test("rename an extension block name (from schema) also rewrites the defaults-block head") {
            val s = crossFileFixture(
                "file:///s.xdls" to extDefaultsSchema,
                "file:///settings.gradle.xdl" to
                    "settings {\n  defaults [\n    metrics { enabled true }\n  ]\n}\n",
                "file:///app.gradle.xdl" to "service {\n  port 8080\n  metrics { }\n}\n",
                withDefaults = true,
            )

            // The cursor on `metrics`, the block name of the extension, in the schema.
            val edit = renameAt(s, "file:///s.xdls", 12, 4, "gauges")
            edit.changes["file:///s.xdls"]!! shouldContainExactlyInAnyOrder listOf(
                edit(Position(12, 2), Position(12, 9), "gauges"),
            )
            edit.changes["file:///app.gradle.xdl"]!! shouldContainExactlyInAnyOrder listOf(
                edit(Position(2, 2), Position(2, 9), "gauges"),
            )
            // The rule head.
            edit.changes["file:///settings.gradle.xdl"]!! shouldContainExactlyInAnyOrder listOf(
                edit(Position(2, 4), Position(2, 11), "gauges"),
            )
        }

        test("rename initiated from an extension defaults head propagates everywhere") {
            val s = crossFileFixture(
                "file:///s.xdls" to extDefaultsSchema,
                "file:///settings.gradle.xdl" to
                    "settings {\n  defaults [\n    metrics { enabled true }\n  ]\n}\n",
                "file:///app.gradle.xdl" to "service {\n  port 8080\n  metrics { }\n}\n",
                withDefaults = true,
            )

            // The cursor on `metrics`, the rule head.
            val edit = renameAt(s, "file:///settings.gradle.xdl", 2, 6, "gauges")
            edit.changes["file:///s.xdls"]!! shouldContainExactlyInAnyOrder listOf(
                edit(Position(12, 2), Position(12, 9), "gauges"),
            )
            edit.changes["file:///app.gradle.xdl"]!! shouldContainExactlyInAnyOrder listOf(
                edit(Position(2, 2), Position(2, 9), "gauges"),
            )
            edit.changes["file:///settings.gradle.xdl"]!! shouldContainExactlyInAnyOrder listOf(
                edit(Position(2, 4), Position(2, 11), "gauges"),
            )
        }

        val tmplDefaultsSchema =
            "root Settings {\n  settings {\n    defaults: [default]?\n  }\n}\n" +
                "root JavaLibrary {\n  javaLib {\n    name: String\n    version: String?\n  }\n}\n"

        test("rename a root block name also rewrites the RootDefault head") {
            val s = crossFileFixture(
                "file:///s.xdls" to tmplDefaultsSchema,
                "file:///settings.gradle.xdl" to
                    "settings {\n  defaults [\n    javaLib { version \"9\" }\n  ]\n}\n",
                "file:///app.gradle.xdl" to "javaLib {\n  name \"a\"\n}\n",
                withDefaults = true,
            )

            // The cursor on `javaLib`, the block name of the root, in the schema.
            val edit = renameAt(s, "file:///s.xdls", 6, 4, "lib")
            edit.changes["file:///s.xdls"]!! shouldContainExactlyInAnyOrder listOf(
                edit(Position(6, 2), Position(6, 9), "lib"),
            )
            edit.changes["file:///app.gradle.xdl"]!! shouldContainExactlyInAnyOrder listOf(
                edit(Position(0, 0), Position(0, 7), "lib"),
            )
            edit.changes["file:///settings.gradle.xdl"]!! shouldContainExactlyInAnyOrder listOf(
                edit(Position(2, 4), Position(2, 11), "lib"),
            )
        }

        test("rename a property also rewrites a defaults-block body property of the same scope") {
            val s = crossFileFixture(
                "file:///s.xdls" to tmplDefaultsSchema,
                "file:///settings.gradle.xdl" to
                    "settings {\n  defaults [\n    javaLib { version \"9\" }\n  ]\n}\n",
                "file:///app.gradle.xdl" to "javaLib {\n  name \"a\"\n  version \"1\"\n}\n",
                withDefaults = true,
            )

            // The cursor on the declaration of the property `version` in the schema.
            val edit = renameAt(s, "file:///s.xdls", 8, 6, "ver")
            edit.changes["file:///s.xdls"]!! shouldContainExactlyInAnyOrder listOf(
                edit(Position(8, 4), Position(8, 11), "ver"),
            )
            edit.changes["file:///app.gradle.xdl"]!! shouldContainExactlyInAnyOrder listOf(
                edit(Position(2, 2), Position(2, 9), "ver"),
            )
            edit.changes["file:///settings.gradle.xdl"]!! shouldContainExactlyInAnyOrder listOf(
                edit(Position(2, 14), Position(2, 21), "ver"),
            )
        }

        test("rename a trait also rewrites the for-trait defaults head") {
            val s = crossFileFixture(
                "file:///s.xdls" to
                    "root Settings {\n  settings {\n    defaults: [default]?\n  }\n}\n" +
                    "root App with Component {\n  app {\n    name: String\n  }\n}\n" +
                    "trait Component { audited: Bool? }\n",
                "file:///settings.gradle.xdl" to
                    "settings {\n  defaults [\n    Component { audited true }\n  ]\n}\n",
                withDefaults = true,
            )

            // The cursor on the declaration of the trait `Component`.
            val edit = renameAt(s, "file:///s.xdls", 10, 8, "Tracked")
            edit.changes["file:///s.xdls"]!! shouldContainExactlyInAnyOrder listOf(
                edit(Position(5, 14), Position(5, 23), "Tracked"), // the `with Component` TypeRef
                edit(Position(10, 6), Position(10, 15), "Tracked"), // the trait declaration
            )
            edit.changes["file:///settings.gradle.xdl"]!! shouldContainExactlyInAnyOrder listOf(
                edit(Position(2, 4), Position(2, 13), "Tracked"),
            )
        }

        test("rename a record also rewrites the for-record defaults head") {
            val s = crossFileFixture(
                "file:///s.xdls" to
                    "root Settings {\n  settings {\n    defaults: [default]?\n  }\n}\n" +
                    "record Library {\n  module: String\n  ref: String?\n}\n" +
                    "root Catalog {\n  catalog {\n    a: Library\n  }\n}\n",
                "file:///settings.gradle.xdl" to
                    "settings {\n  defaults [\n    Library { ref \"1.0\" }\n  ]\n}\n",
                withDefaults = true,
            )

            // The cursor on the declaration of the record `Library`.
            val edit = renameAt(s, "file:///s.xdls", 5, 9, "Lib")
            edit.changes["file:///s.xdls"]!! shouldContainExactlyInAnyOrder listOf(
                edit(Position(5, 7), Position(5, 14), "Lib"),   // the record declaration
                edit(Position(11, 7), Position(11, 14), "Lib"), // the `a: Library` TypeRef
            )
            edit.changes["file:///settings.gradle.xdl"]!! shouldContainExactlyInAnyOrder listOf(
                edit(Position(2, 4), Position(2, 11), "Lib"),
            )
        }

        test("renaming one trait of an intersection touches only that for-head member") {
            val s = crossFileFixture(
                "file:///s.xdls" to
                    "root Settings {\n  settings {\n    defaults: [default]?\n  }\n}\n" +
                    "root App with A & B {\n  app {\n    name: String\n  }\n}\n" +
                    "trait A { x: Bool? }\n" +
                    "trait B { y: Bool? }\n",
                "file:///settings.gradle.xdl" to
                    "settings {\n  defaults [\n    A & B { x true }\n  ]\n}\n",
                withDefaults = true,
            )

            // The cursor on the declaration of the trait `A`.
            val edit = renameAt(s, "file:///s.xdls", 10, 6, "Aud")
            edit.changes["file:///s.xdls"]!! shouldContainExactlyInAnyOrder listOf(
                edit(Position(5, 14), Position(5, 15), "Aud"), // the `with A` TypeRef
                edit(Position(10, 6), Position(10, 7), "Aud"), // the trait declaration
            )
            // The `A` of `A & B`, and not the `B`.
            edit.changes["file:///settings.gradle.xdl"]!! shouldContainExactlyInAnyOrder listOf(
                edit(Position(2, 4), Position(2, 5), "Aud"),
            )
        }

        // Two traits that both declare `p`, each carried by a root of its own, and no root that carries both.
        val intersectionPropSchema =
            "root Settings {\n  settings {\n    defaults: [default]?\n  }\n}\n" +
                "root AppA with A {\n  appA {\n    name: String\n  }\n}\n" +
                "root AppB with B {\n  appB {\n    name: String\n  }\n}\n" +
                "trait A { p: Bool? }\n" +
                "trait B { p: Bool? }\n"

        test("a rule head `A & B` that applies to no scope is inert — its body slot isn't reached") {
            val s = crossFileFixture(
                "file:///s.xdls" to intersectionPropSchema,
                "file:///settings.gradle.xdl" to
                    "settings {\n  defaults [\n    A & B { p true }\n  ]\n}\n",
                withDefaults = true,
            )

            // The rule `A & B` applies to no scope, so its `p` belongs to neither trait. The cursor is on the `p` of
            // `A`.
            val edit = renameAt(s, "file:///s.xdls", 15, 10, "pa")
            edit.changes["file:///s.xdls"]!! shouldContainExactlyInAnyOrder listOf(
                edit(Position(15, 10), Position(15, 11), "pa"),
            )
            edit.changes["file:///settings.gradle.xdl"] shouldBe null
        }

        test("rename a record also rewrites a nested typed-record name inside a defaults body") {
            val s = crossFileFixture(
                "file:///s.xdls" to
                    "root Settings {\n  settings {\n    defaults: [default]?\n  }\n}\n" +
                    "record Library {\n  module: String\n  ref: String?\n}\n" +
                    "type Dep = String | Library\n" +
                    "root Catalog {\n  catalog {\n    a: Dep\n  }\n}\n",
                "file:///settings.gradle.xdl" to
                    "settings {\n  defaults [\n    catalog {\n      a Library { module \"x\" }\n    }\n  ]\n}\n",
                withDefaults = true,
            )

            // The cursor on the declaration of the record `Library`.
            val edit = renameAt(s, "file:///s.xdls", 5, 9, "Lib")
            edit.changes["file:///s.xdls"]!! shouldContainExactlyInAnyOrder listOf(
                edit(Position(5, 7), Position(5, 14), "Lib"),   // the record declaration
                edit(Position(9, 20), Position(9, 27), "Lib"),  // the `String | Library` union TypeRef
            )
            // The typed record `Library` nested in the rule body.
            edit.changes["file:///settings.gradle.xdl"]!! shouldContainExactlyInAnyOrder listOf(
                edit(Position(3, 8), Position(3, 15), "Lib"),
            )
        }

        test("rename a nested-record property also rewrites its occurrence inside a defaults body") {
            val s = crossFileFixture(
                "file:///s.xdls" to
                    "root Settings {\n  settings {\n    defaults: [default]?\n  }\n}\n" +
                    "record RootProject {\n  name: String\n}\n" +
                    "root Project {\n  project {\n    rootProject: RootProject\n  }\n}\n",
                "file:///settings.gradle.xdl" to
                    "settings {\n  defaults [\n    project {\n      rootProject { name \"from-default\" }\n    }\n  ]\n}\n",
                withDefaults = true,
            )

            // The cursor on the declaration of the property `name` of the record `RootProject`.
            val edit = renameAt(s, "file:///s.xdls", 6, 3, "title")
            edit.changes["file:///s.xdls"]!! shouldContainExactlyInAnyOrder listOf(
                edit(Position(6, 2), Position(6, 6), "title"),
            )
            // The `name` nested in the rule body.
            edit.changes["file:///settings.gradle.xdl"]!! shouldContainExactlyInAnyOrder listOf(
                edit(Position(3, 20), Position(3, 24), "title"),
            )
        }

        test("rename descends an anonymous block under a union-typed slot via structural inference") {
            val s = crossFileFixture(
                "file:///s.xdls" to
                    "root Settings {\n  settings {\n    defaults: [default]?\n  }\n}\n" +
                    "record Library {\n  module: String\n  ref: String?\n}\n" +
                    "type Dep = String | Library\n" +
                    "root Catalog {\n  catalog {\n    dep: Dep\n  }\n}\n",
                "file:///settings.gradle.xdl" to
                    "settings {\n  defaults [\n    catalog {\n      dep Library { module \"x\" }\n    }\n  ]\n}\n",
                withDefaults = true,
            )

            // `dep Library { module "x" }` selects the branch `Library` of `Dep` by its head. The cursor is on the
            // declaration of `module`.
            val edit = renameAt(s, "file:///s.xdls", 6, 4, "mod")
            edit.changes["file:///s.xdls"]!! shouldContainExactlyInAnyOrder listOf(
                edit(Position(6, 2), Position(6, 8), "mod"),
            )
            edit.changes["file:///settings.gradle.xdl"]!! shouldContainExactlyInAnyOrder listOf(
                edit(Position(3, 20), Position(3, 26), "mod"),
            )
        }

        test("rename leaves an AMBIGUOUS union anonymous block untouched (no false positive)") {
            val s = crossFileFixture(
                "file:///s.xdls" to
                    "root Settings {\n  settings {\n    defaults: [default]?\n  }\n}\n" +
                    "record A {\n  x: String\n}\n" +
                    "record B {\n  x: String\n}\n" +
                    "type U = A | B\n" +
                    "root T {\n  t {\n    u: U\n  }\n}\n",
                "file:///settings.gradle.xdl" to
                    "settings {\n  defaults [\n    t {\n      u { x \"v\" }\n    }\n  ]\n}\n",
                withDefaults = true,
            )

            // Both branches of `U` declare `x`, so the anonymous body `u { x "v" }` selects neither. The cursor is on
            // the `x` of `A`.
            val edit = renameAt(s, "file:///s.xdls", 6, 2, "y")
            edit.changes["file:///s.xdls"]!! shouldContainExactlyInAnyOrder listOf(
                edit(Position(6, 2), Position(6, 3), "y"),
            )
            edit.changes["file:///settings.gradle.xdl"] shouldBe null
        }
    }

    context("`for` targets") {
        // See `docs/specs/extension-targets.md` §6. A record has one name, and is renamed in its property types and
        // its `for` clauses alike.
        val forRootSchema =
            "root Server {\n" +                 // 0, `Server` at columns 5 to 11
                "  server {\n" +                    // 1, the block name at columns 2 to 8
                "  }\n" +                           // 2
                "}\n" +                             // 3
                "extension Metrics for Server {\n" + // 4, the `for` target at columns 22 to 28
                "  metrics {\n" +                   // 5
                "  }\n" +                           // 6
                "}\n"                               // 7
        val forRootConfig = "server {\n  metrics {\n  }\n}\n"

        test("rename a root decl name rewrites its for mentions and leaves the block name alone") {
            val s = crossFileFixture("file:///s.xdls" to forRootSchema, "file:///app.xdl" to forRootConfig)
            val edit = renameAt(s, "file:///s.xdls", 0, 10, "Host")
            edit.changes["file:///s.xdls"]!! shouldContainExactlyInAnyOrder listOf(
                edit(Position(0, 5), Position(0, 11), "Host"),   // the declaration
                edit(Position(4, 22), Position(4, 28), "Host"),  // the extension's `for` clause
            )
            edit.changes["file:///app.xdl"] shouldBe null // the body spells the block name
        }

        test("rename initiated from a for target renames the root's declared name everywhere") {
            val s = crossFileFixture("file:///s.xdls" to forRootSchema, "file:///app.xdl" to forRootConfig)
            prepareAt(s, "file:///s.xdls", 4, 24) shouldBe RenameInfo(
                cursorRange = Range(Position(4, 22), Position(4, 28)),
                currentName = "Server",
                target = RefTarget.Decl(xdl.eval.QName(listOf("Server")), DeclKind.Root),
                facet = RenameFacet.DeclName,
            )
            val edit = renameAt(s, "file:///s.xdls", 4, 24, "Host")
            edit.changes["file:///s.xdls"]!! shouldContainExactlyInAnyOrder listOf(
                edit(Position(0, 5), Position(0, 11), "Host"),
                edit(Position(4, 22), Position(4, 28), "Host"),
            )
            edit.changes["file:///app.xdl"] shouldBe null
        }

        test("rename a root block name does not touch a for mention of its declared name") {
            val s = crossFileFixture("file:///s.xdls" to forRootSchema, "file:///app.xdl" to forRootConfig)
            val edit = renameAt(s, "file:///s.xdls", 1, 4, "host")
            edit.changes["file:///s.xdls"]!! shouldContainExactlyInAnyOrder listOf(
                edit(Position(1, 2), Position(1, 8), "host"),
            )
            edit.changes["file:///app.xdl"]!! shouldContainExactlyInAnyOrder listOf(
                edit(Position(0, 0), Position(0, 6), "host"),
            )
        }

        val forExtensionSchema =
            "trait T\n" +                             // 0
                "root Root with T {\n" +          // 1
                "  tmpl {\n" +                        // 2
                "  }\n" +                             // 3
                "}\n" +                               // 4
                "extension Deps for T {\n" +          // 5, `Deps` at columns 10 to 14
                "  deps {\n" +                        // 6, the block name at columns 2 to 6
                "  }\n" +                             // 7
                "}\n" +                               // 8
                "extension Snapshots for Deps {\n" +  // 9, the `for` target at columns 24 to 28
                "  snapshots {\n" +                   // 10
                "  }\n" +                             // 11
                "}\n"                                 // 12
        val forExtensionConfig = "tmpl {\n  deps {\n    snapshots {\n    }\n  }\n}\n"

        test("rename an extension decl name rewrites a for clause naming it, from either end") {
            val s = crossFileFixture("file:///s.xdls" to forExtensionSchema, "file:///app.xdl" to forExtensionConfig)
            val expected = listOf(
                edit(Position(5, 10), Position(5, 14), "Dependencies"),  // the declaration
                edit(Position(9, 24), Position(9, 28), "Dependencies"),  // `Snapshots`' `for` clause
            )
            for ((line, character) in listOf(5 to 11, 9 to 26)) {
                val edit = renameAt(s, "file:///s.xdls", line, character, "Dependencies")
                edit.changes["file:///s.xdls"]!! shouldContainExactlyInAnyOrder expected
                edit.changes["file:///app.xdl"] shouldBe null // the activation spells the block name
            }
        }

        test("rename an extension block name does not touch a for mention of its declared name") {
            val s = crossFileFixture("file:///s.xdls" to forExtensionSchema, "file:///app.xdl" to forExtensionConfig)
            val edit = renameAt(s, "file:///s.xdls", 6, 4, "dependencies")
            edit.changes["file:///s.xdls"]!! shouldContainExactlyInAnyOrder listOf(
                edit(Position(6, 2), Position(6, 6), "dependencies"),
            )
            edit.changes["file:///app.xdl"]!! shouldContainExactlyInAnyOrder listOf(
                edit(Position(1, 2), Position(1, 6), "dependencies"),
            )
        }

        val forRecordSchema =
            "record Lib {\n" +                    // 0, `Lib` at columns 7 to 10
                "  name: String\n" +              // 1
                "}\n" +                           // 2
                "extension Meta for Lib {\n" +    // 3, the `for` target at columns 19 to 22
                "  meta {\n" +                    // 4
                "  }\n" +                         // 5
                "}\n" +                           // 6
                "root T {\n" +                // 7
                "  t {\n" +                       // 8
                "    lib: Lib\n" +                // 9, `Lib` at columns 9 to 12
                "  }\n" +                         // 10
                "}\n"                             // 11

        test("rename a record from its for mention rewrites the decl, the property type and the clause") {
            val s = crossFileFixture("file:///s.xdls" to forRecordSchema)
            val expected = listOf(
                edit(Position(0, 7), Position(0, 10), "Library"),
                edit(Position(3, 19), Position(3, 22), "Library"),
                edit(Position(9, 9), Position(9, 12), "Library"),
            )
            renameAt(s, "file:///s.xdls", 3, 20, "Library").changes["file:///s.xdls"]!! shouldContainExactlyInAnyOrder expected
            renameAt(s, "file:///s.xdls", 0, 8, "Library").changes["file:///s.xdls"]!! shouldContainExactlyInAnyOrder expected
        }

        test("rename a self-targeting extension rewrites its own for mention") {
            val s = crossFileFixture("file:///s.xdls" to "extension E for E {\n  e {\n  }\n}\n")
            val expected = listOf(
                edit(Position(0, 10), Position(0, 11), "Audit"),
                edit(Position(0, 16), Position(0, 17), "Audit"),
            )
            renameAt(s, "file:///s.xdls", 0, 10, "Audit").changes["file:///s.xdls"]!! shouldContainExactlyInAnyOrder expected
            renameAt(s, "file:///s.xdls", 0, 16, "Audit").changes["file:///s.xdls"]!! shouldContainExactlyInAnyOrder expected
        }

        test("rename from a qualified for target in another document edits only the name segment") {
            val s = crossFileFixture(
                "file:///a.xdls" to "package a\nroot Server {\n  server {\n  }\n}\n",
                "file:///e.xdls" to "extension Metrics for a.Server {\n  metrics {\n  }\n}\n",
            )
            // The cursor on the segment `Server` of `a.Server`. The prepare range is that segment and not the whole
            // name, since a client fills its rename box from the range, and the rename keeps the qualifier.
            prepareAt(s, "file:///e.xdls", 0, 26)!!.cursorRange shouldBe Range(Position(0, 24), Position(0, 30))
            val edit = renameAt(s, "file:///e.xdls", 0, 26, "Host")
            edit.changes["file:///a.xdls"]!! shouldContainExactlyInAnyOrder listOf(
                edit(Position(1, 5), Position(1, 11), "Host"),
            )
            edit.changes["file:///e.xdls"]!! shouldContainExactlyInAnyOrder listOf(
                edit(Position(0, 24), Position(0, 30), "Host"), // never the `a.` qualifier
            )
        }
    }

    context("a rule head renames the name it SPELLS") {
        // A rule head names a root or an extension by its block name or by its declared name, and by its declared
        // name when qualified (`docs/specs/defaults-as-typed-data.md` §3.1).
        val spelledHeadsSchema = "package a\n" +
            "root Settings {\n  settings {\n    defaults: [default]?\n  }\n}\n" +
            "root JavaLibrary with Component {\n  javaLib {\n    name: String?\n    version: String?\n    group: String?\n  }\n}\n" +
            "trait Component { tag: String? }\n" +
            "extension Metrics for Component {\n  metrics {\n    enabled: Bool?\n  }\n}\n"
        val spelledHeadsSettings = "settings {\n  defaults [\n" +
            "    a.JavaLibrary { version \"9\" }\n" +
            "    JavaLibrary { name \"n\" }\n" +
            "    javaLib { group \"g\" }\n" +
            "    a.Metrics { enabled true }\n" +
            "  ]\n}\n"

        fun spelledHeads() = crossFileFixture(
            "file:///s.xdls" to spelledHeadsSchema,
            "file:///settings.gradle.xdl" to spelledHeadsSettings,
            "file:///app.gradle.xdl" to "javaLib {\n  name \"a\"\n}\n",
        )

        val typeNameEdits = mapOf(
            "file:///s.xdls" to listOf(edit(Position(6, 5), Position(6, 16), "JavaLib")),
            "file:///settings.gradle.xdl" to listOf(
                edit(Position(2, 6), Position(2, 17), "JavaLib"),  // `a.JavaLibrary`, whose qualifier stays
                edit(Position(3, 4), Position(3, 15), "JavaLib"),
            ),
        )

        test("rename from a qualified root rule head renames the type and keeps the head resolving") {
            val s = spelledHeads()
            prepareAt(s, "file:///settings.gradle.xdl", 2, 4)!!.run {
                cursorRange shouldBe Range(Position(2, 6), Position(2, 17))
                currentName shouldBe "JavaLibrary"
            }

            val edit = renameAt(s, "file:///settings.gradle.xdl", 2, 4, "JavaLib")
            // The declared name and the heads that spell it, and not the block name or the head that spells it.
            edit.changes shouldBe typeNameEdits

            // After the edits, each head resolves, the qualified one by its new qname and the bare ones by their names.
            val schema = applyTextEdits(spelledHeadsSchema, edit.changes.getValue("file:///s.xdls"))
            val settings = applyTextEdits(spelledHeadsSettings, edit.changes.getValue("file:///settings.gradle.xdl"))
            val renamed = crossFileFixture("file:///s.xdls" to schema)
            val parsed = DataParser.parse("settings.gradle.xdl", settings) as DataParseResult.Valid
            Evaluator.evaluate(
                renamed.registry, parsed.file, parsed.sourceMap, DefaultsEnvironment.EMPTY,
                defaultsRuleResolver = DefaultsComposer.ruleResolver,
            ).errors shouldBe emptyList()
        }

        test("rename from a qualified extension rule head renames the type, not the block name") {
            val edit = renameAt(spelledHeads(), "file:///settings.gradle.xdl", 5, 4, "Gauges")
            edit.changes shouldBe mapOf(
                "file:///s.xdls" to listOf(edit(Position(14, 10), Position(14, 17), "Gauges")),
                "file:///settings.gradle.xdl" to listOf(edit(Position(5, 6), Position(5, 13), "Gauges")),
            )
        }

        test("a schema-side type-name rename rewrites the rule heads spelling the type name") {
            renameAt(spelledHeads(), "file:///s.xdls", 6, 10, "JavaLib").changes shouldBe typeNameEdits
        }

        test("a block name rename leaves the rule heads spelling the type name alone") {
            val expected = mapOf(
                "file:///s.xdls" to listOf(edit(Position(7, 2), Position(7, 9), "lib")),
                "file:///app.gradle.xdl" to listOf(edit(Position(0, 0), Position(0, 7), "lib")),
                "file:///settings.gradle.xdl" to listOf(edit(Position(4, 4), Position(4, 11), "lib")),
            )
            // From the block name in the schema, then from the rule head that spells it.
            renameAt(spelledHeads(), "file:///s.xdls", 7, 4, "lib").changes shouldBe expected
            renameAt(spelledHeads(), "file:///settings.gradle.xdl", 4, 6, "lib").changes shouldBe expected
        }
    }
})
