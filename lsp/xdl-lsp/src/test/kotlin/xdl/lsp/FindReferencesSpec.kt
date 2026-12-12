package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import org.eclipse.lsp4j.Location
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.Range
import xdl.lsp.support.CrossFileFixture
import xdl.lsp.support.crossFileFixture

/**
 * The references that [FindReferences] reports, over hand-built sets of schemas and configurations. Each test asserts
 * the set of locations in any order, since [FindReferences] gives them in no defined order.
 */
class FindReferencesSpec : FunSpec({

    fun targetAt(fixture: CrossFileFixture, uri: String, line: Int, character: Int): RefTarget? {
        val schema = fixture.schemas.firstOrNull { it.uri == uri }
        val xdl = fixture.xdlDocs.firstOrNull { it.uri == uri }
        val sourceMap = schema?.sourceMap ?: xdl?.sourceMap ?: return null
        val cursor = sourceMap.offsetOfLspPosition(Position(line, character))
        val found = fixture.effectiveDefinitions[uri]?.let { EffectiveValueFinder.find(it, cursor) }
        return FindReferences.targetAt(
            uri, cursor, fixture.registry, fixture.index, fixture.schemas,
            xdl?.file, xdl?.sourceMap, xdl?.descriptorRole, found, DocReferenceIndex.of(fixture.registry),
        )
    }

    fun referencesAt(
        fixture: CrossFileFixture,
        uri: String,
        line: Int,
        character: Int,
        includeDeclaration: Boolean = true,
    ): List<Location> {
        val target = targetAt(fixture, uri, line, character) ?: return emptyList()
        return FindReferences.referencesTo(
            target, fixture.schemas, fixture.xdlDocs, fixture.effectiveDefinitions,
            includeDeclaration, fixture.registry, { fixture.registry },
            DocReferenceIndex.of(fixture.registry), { fixture.index },
        )
    }

    fun loc(uri: String, sl: Int, sc: Int, el: Int, ec: Int) =
        Location(uri, Range(Position(sl, sc), Position(el, ec)))

    test("references on a record decl name include the decl and all schema TypeRefs") {
        val s = crossFileFixture(
            "file:///s.xdls" to
                "record Library {\n  group: String\n}\n" +
                "type LibraryNotation = String | Library\n" +
                "root T {\n  t {\n    lib: Library\n  }\n}\n",
        )

        val refs = referencesAt(s, "file:///s.xdls", 0, 7) // on the declared name `Library`
        refs shouldContainExactlyInAnyOrder listOf(
            loc("file:///s.xdls", 0, 7, 0, 14),       // the declared name
            loc("file:///s.xdls", 3, 32, 3, 39),      // the reference in the union
            loc("file:///s.xdls", 6, 9, 6, 16),       // the reference in a property type
        )
    }

    test("references on a TypeRef resolve to the same set as the decl name") {
        val s = crossFileFixture(
            "file:///s.xdls" to
                "record Library {\n  group: String\n}\n" +
                "type LibraryNotation = String | Library\n",
        )

        // On `Library` in the union, on line 3.
        val refs = referencesAt(s, "file:///s.xdls", 3, 35)
        refs shouldContainExactlyInAnyOrder listOf(
            loc("file:///s.xdls", 0, 7, 0, 14),
            loc("file:///s.xdls", 3, 32, 3, 39),
        )
    }

    test("references on a record include matching typed-record names in xdl docs") {
        val s = crossFileFixture(
            "file:///s.xdls" to
                "record Pizza {\n  name: String\n}\n" +
                // A typed record value, such as `p Pizza { … }`, is valid only for a union.
                "type Food = String | Pizza\n" +
                "root T {\n  t {\n    p: Food\n  }\n}\n",
            "file:///app1.xdl" to "t {\n  p Pizza {\n    name \"a\"\n  }\n}\n",
            "file:///app2.xdl" to "t {\n  p Pizza {\n    name \"b\"\n  }\n}\n",
        )

        val refs = referencesAt(s, "file:///s.xdls", 0, 7) // on `Pizza`
        refs shouldContainExactlyInAnyOrder listOf(
            loc("file:///s.xdls", 0, 7, 0, 12),       // the declared name
            loc("file:///s.xdls", 3, 21, 3, 26),      // the reference in the union branch
            loc("file:///app1.xdl", 1, 4, 1, 9),     // the head of the typed record in `app1.xdl`
            loc("file:///app2.xdl", 1, 4, 1, 9),     // the head of the typed record in `app2.xdl`
        )
    }

    test("references on a root include the block name declaration and xdl body uses") {
        val s = crossFileFixture(
            "file:///s.xdls" to "root JavaLibrary {\n  javaLib {\n    version: Int\n  }\n}\n",
            "file:///app.xdl" to "javaLib {\n  version 17\n}\n",
        )

        val refs = referencesAt(s, "file:///s.xdls", 0, 9)
        refs shouldContainExactlyInAnyOrder listOf(
            loc("file:///s.xdls", 0, 5, 0, 16),       // the root's declared name
            loc("file:///s.xdls", 1, 2, 1, 9),        // block name declaration
            loc("file:///app.xdl", 0, 0, 0, 7),      // the block name of the configuration's body
        )
    }

    test("cursor on the xdl body block name resolves to the same root references") {
        val s = crossFileFixture(
            "file:///s.xdls" to "root JavaLibrary {\n  javaLib {\n  }\n}\n",
            "file:///app.xdl" to "javaLib {\n}\n",
        )

        val refs = referencesAt(s, "file:///app.xdl", 0, 3)
        refs shouldContainExactlyInAnyOrder listOf(
            loc("file:///s.xdls", 0, 5, 0, 16),
            loc("file:///s.xdls", 1, 2, 1, 9),
            loc("file:///app.xdl", 0, 0, 0, 7),
        )
    }

    test("references on a trait include schema TypeRefs in with and for clauses") {
        val s = crossFileFixture(
            "file:///s.xdls" to
                "trait JvmLibrary\n" +
                "root T with JvmLibrary {\n  t {\n  }\n}\n" +
                "extension Deps for JvmLibrary {\n  deps {\n  }\n}\n",
        )

        val refs = referencesAt(s, "file:///s.xdls", 0, 6)
        refs shouldContainExactlyInAnyOrder listOf(
            loc("file:///s.xdls", 0, 6, 0, 16),       // the trait's declared name
            loc("file:///s.xdls", 1, 12, 1, 22),      // root's `with` clause
            loc("file:///s.xdls", 5, 19, 5, 29),      // extension's `for` clause
        )
    }

    test("references on an extension include xdl activations only when value is a block") {
        val s = crossFileFixture(
            "file:///s.xdls" to
                "trait T\n" +
                "root Root with T {\n  tmpl {\n  }\n}\n" +
                "extension Deps for T {\n  deps {\n  }\n}\n",
            "file:///app.xdl" to
                "tmpl {\n" +
                "  deps {\n" +
                "  }\n" +
                "}\n",
        )

        val refs = referencesAt(s, "file:///s.xdls", 5, 10)
        refs shouldContainExactlyInAnyOrder listOf(
            loc("file:///s.xdls", 5, 10, 5, 14),
            loc("file:///s.xdls", 6, 2, 6, 6),
            loc("file:///app.xdl", 1, 2, 1, 6),
        )
    }

    test("references on a type alias include schema TypeRefs to it") {
        val s = crossFileFixture(
            "file:///s.xdls" to
                "type LibraryNotation = String\n" +
                "root T {\n  t {\n    lib: LibraryNotation\n  }\n}\n",
        )

        val refs = referencesAt(s, "file:///s.xdls", 0, 5)
        refs shouldContainExactlyInAnyOrder listOf(
            loc("file:///s.xdls", 0, 5, 0, 20),
            loc("file:///s.xdls", 3, 9, 3, 24),
        )
    }

    test("includeDeclaration=false omits the decl identifier and block name declaration") {
        val s = crossFileFixture(
            "file:///s.xdls" to "root JavaLibrary {\n  javaLib {\n  }\n}\n",
            "file:///app.xdl" to "javaLib {\n}\n",
        )

        val refs = referencesAt(s, "file:///s.xdls", 0, 9, includeDeclaration = false)
        refs shouldContainExactlyInAnyOrder listOf(
            loc("file:///app.xdl", 0, 0, 0, 7),
        )
    }

    test("references on a root property include schema decl + xdl property assignments") {
        val s = crossFileFixture(
            "file:///s.xdls" to "root T {\n  t {\n    version: Int\n    name: String\n  }\n}\n",
            "file:///app1.xdl" to "t {\n  version 1\n  name \"a\"\n}\n",
            "file:///app2.xdl" to "t {\n  version 2\n  name \"b\"\n}\n",
        )

        // Cursor on `version: Int` in the schema.
        val refs = referencesAt(s, "file:///s.xdls", 2, 6)
        refs shouldContainExactlyInAnyOrder listOf(
            loc("file:///s.xdls", 2, 4, 2, 11),       // the property's name in the schema
            loc("file:///app1.xdl", 1, 2, 1, 9),     // app1's `version 1` assignment
            loc("file:///app2.xdl", 1, 2, 1, 9),     // app2's `version 2` assignment
        )
    }

    test("cursor on a xdl property assignment resolves to the same set as the schema decl") {
        val s = crossFileFixture(
            "file:///s.xdls" to "root T {\n  t {\n    version: Int\n  }\n}\n",
            "file:///app.xdl" to "t {\n  version 17\n}\n",
        )

        val refs = referencesAt(s, "file:///app.xdl", 1, 4)
        refs shouldContainExactlyInAnyOrder listOf(
            loc("file:///s.xdls", 2, 4, 2, 11),
            loc("file:///app.xdl", 1, 2, 1, 9),
        )
    }

    test("references on a record property include all typed-record + anonymous-block uses") {
        val s = crossFileFixture(
            "file:///s.xdls" to
                "root T {\n  t {\n    p: PizzaNotation\n  }\n}\n" +
                "type PizzaNotation = String | Pizza\n" +
                "record Pizza {\n  name: String\n}\n",
            "file:///app1.xdl" to "t {\n  p Pizza {\n    name \"a\"\n  }\n}\n",
            "file:///app2.xdl" to "t {\n  p {\n    name \"b\"\n  }\n}\n",
        )

        // On `name: String` in the record declaration, on line 7.
        val refs = referencesAt(s, "file:///s.xdls", 7, 4)
        refs shouldContainExactlyInAnyOrder listOf(
            loc("file:///s.xdls", 7, 2, 7, 6),         // the property in the schema
            loc("file:///app1.xdl", 2, 4, 2, 8),       // in a typed record, which the union admits
            loc("file:///app2.xdl", 2, 4, 2, 8),       // in an anonymous block
        )
    }

    test("references on a trait property include uses in every opted-in scope") {
        val s = crossFileFixture(
            "file:///s.xdls" to
                "trait JvmLib {\n  jvmTarget: Int\n}\n" +
                "root T with JvmLib {\n  t {\n  }\n}\n" +
                "root U with JvmLib {\n  u {\n  }\n}\n",
            "file:///t.xdl" to "t {\n  jvmTarget 21\n}\n",
            "file:///u.xdl" to "u {\n  jvmTarget 17\n}\n",
        )

        val refs = referencesAt(s, "file:///s.xdls", 1, 4)  // on `jvmTarget: Int` in the trait
        refs shouldContainExactlyInAnyOrder listOf(
            loc("file:///s.xdls", 1, 2, 1, 11),
            loc("file:///t.xdl", 1, 2, 1, 11),
            loc("file:///u.xdl", 1, 2, 1, 11),
        )
    }

    test("references on a property differentiate between same-named properties on different scopes") {
        val s = crossFileFixture(
            "file:///s.xdls" to
                "root T {\n  t {\n    version: Int\n  }\n}\n" +
                "record Pizza {\n  version: String\n}\n",
            "file:///app.xdl" to "t {\n  version 17\n}\n",
        )

        // On the root's `version: Int`, which is not the record's `version: String`.
        val refs = referencesAt(s, "file:///s.xdls", 2, 4)
        refs shouldContainExactlyInAnyOrder listOf(
            loc("file:///s.xdls", 2, 4, 2, 11),
            loc("file:///app.xdl", 1, 2, 1, 9),
        )
    }

    test("cursor on whitespace yields no references") {
        val s = crossFileFixture(
            "file:///s.xdls" to "root JavaLibrary {\n  javaLib {\n  }\n}\n",
        )

        targetAt(s, "file:///s.xdls", 0, 4) shouldBe null
    }

    test("references on xdl extension activation cursor include schema decl and block name") {
        val s = crossFileFixture(
            "file:///s.xdls" to
                "trait T\n" +
                "root Root with T {\n  tmpl {\n  }\n}\n" +
                "extension Deps for T {\n  deps {\n  }\n}\n",
            "file:///app.xdl" to "tmpl {\n  deps {\n  }\n}\n",
        )

        val refs = referencesAt(s, "file:///app.xdl", 1, 3)
        refs shouldContainExactlyInAnyOrder listOf(
            loc("file:///s.xdls", 5, 10, 5, 14),  // the extension's declared name `Deps`
            loc("file:///s.xdls", 6, 2, 6, 6),    // body block name `deps`
            loc("file:///app.xdl", 1, 2, 1, 6),  // the activation in the configuration
        )
    }

    test("references on extension activated inside an anon block at list-of-union position") {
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

        // On the activation of `sbom` in the anonymous block. Only the cached tree gives the branch of the union that
        // the block is, the branch that `SBom` applies to.
        val refs = referencesAt(s, "file:///app.xdl", 4, 7)
        refs shouldContainExactlyInAnyOrder listOf(
            loc("file:///s.xdls", 10, 10, 10, 14),  // the extension's declared name `SBom`
            loc("file:///s.xdls", 11, 2, 11, 6),    // body block name `sbom`
            loc("file:///app.xdl", 4, 6, 4, 10),   // the activation in the configuration
        )
    }

    test("references on outer scope property do not include same-named inner scope occurrence") {
        val s = crossFileFixture(
            "file:///s.xdls" to
                "root T {\n  t {\n    foo: Int = 0\n    inner: R\n  }\n}\n" +
                "record R {\n  foo: String\n}\n",
            "file:///app.xdl" to "t {\n  foo 5\n  inner {\n    foo \"x\"\n  }\n}\n",
        )

        // On `T`'s `foo: Int`, which is not the `foo "x"` in `inner { ... }`.
        val refs = referencesAt(s, "file:///s.xdls", 2, 5)
        refs shouldContainExactlyInAnyOrder listOf(
            loc("file:///s.xdls", 2, 4, 2, 7),
            loc("file:///app.xdl", 1, 2, 1, 5),
        )
    }

    test("references on inner scope property do not include same-named outer scope occurrence") {
        val s = crossFileFixture(
            "file:///s.xdls" to
                "root T {\n  t {\n    foo: Int = 0\n    inner: R\n  }\n}\n" +
                "record R {\n  foo: String\n}\n",
            "file:///app.xdl" to "t {\n  foo 5\n  inner {\n    foo \"x\"\n  }\n}\n",
        )

        // On `R`'s `foo: String`, which is not the `foo 5` of the root's body.
        val refs = referencesAt(s, "file:///s.xdls", 7, 3)
        refs shouldContainExactlyInAnyOrder listOf(
            loc("file:///s.xdls", 7, 2, 7, 5),
            loc("file:///app.xdl", 3, 4, 3, 7),
        )
    }

    context("defaults declarations") {
        val defaultsSchema =
            "root Settings {\n  settings {\n    defaults: [default]?\n  }\n}\n" +
                "root JavaLibrary {\n  javaLib {\n    name: String\n    version: String?\n  }\n}\n"

        test("references on a root-default entry head include each config that received it") {
            val s = crossFileFixture(
                "file:///s.xdls" to defaultsSchema,
                "file:///settings.gradle.xdl" to "settings {\n  defaults [\n    javaLib { version \"9\" }\n  ]\n}\n",
                "file:///app1.gradle.xdl" to "javaLib {\n  name \"a\"\n}\n",
                "file:///app2.gradle.xdl" to "javaLib {\n  name \"b\"\n}\n",
                withDefaults = true,
            )
            // Cursor on the `javaLib` entry head inside the defaults block.
            val refs = referencesAt(s, "file:///settings.gradle.xdl", 2, 4)
            refs shouldContainExactlyInAnyOrder listOf(
                loc("file:///settings.gradle.xdl", 2, 4, 2, 11), // the entry head (declaration)
                loc("file:///app1.gradle.xdl", 0, 0, 0, 7),      // app1's javaLib instance
                loc("file:///app2.gradle.xdl", 0, 0, 0, 7),      // app2's javaLib instance
            )
        }

        test("references narrowed to one entry-body property point at that property's declaration") {
            val s = crossFileFixture(
                "file:///s.xdls" to defaultsSchema,
                "file:///settings.gradle.xdl" to "settings {\n  defaults [\n    javaLib { version \"9\" }\n  ]\n}\n",
                "file:///app.gradle.xdl" to "javaLib {\n  name \"a\"\n}\n",
                withDefaults = true,
            )
            // Cursor on the `version` property inside the entry body.
            val refs = referencesAt(s, "file:///settings.gradle.xdl", 2, 14)
            refs shouldContainExactlyInAnyOrder listOf(
                loc("file:///settings.gradle.xdl", 2, 14, 2, 21), // the property name (declaration)
                loc("file:///app.gradle.xdl", 0, 0, 0, 7),        // app's javaLib instance
            )
        }

        test("a for-trait default resolves its ScopeKey the same way the evaluator does") {
            val s = crossFileFixture(
                "file:///s.xdls" to
                    "root Settings {\n  settings {\n    defaults: [default]?\n  }\n}\n" +
                    "root App with Component {\n  app {\n    name: String\n  }\n}\n" +
                    "trait Component { audited: Bool? }\n",
                "file:///settings.gradle.xdl" to "settings {\n  defaults [\n    Component { audited true }\n  ]\n}\n",
                "file:///app.gradle.xdl" to "app {\n  name \"x\"\n}\n",
                withDefaults = true,
            )
            // On the rule head `Component`. The head matches the instance when its `ScopeKey` equals the
            // `UserDefault.source` of the projected ghost `audited`.
            val refs = referencesAt(s, "file:///settings.gradle.xdl", 2, 4)
            refs shouldContainExactlyInAnyOrder listOf(
                loc("file:///settings.gradle.xdl", 2, 4, 2, 13), // `Component` head (declaration)
                loc("file:///app.gradle.xdl", 0, 0, 0, 3),       // app's instance
            )
        }

        test("cursor on a defaults entry value (not head/property) yields no references") {
            val s = crossFileFixture(
                "file:///s.xdls" to defaultsSchema,
                "file:///settings.gradle.xdl" to "settings {\n  defaults [\n    javaLib { version \"9\" }\n  ]\n}\n",
                withDefaults = true,
            )
            // On the literal `"9"`, which is neither a rule head nor a property name.
            targetAt(s, "file:///settings.gradle.xdl", 2, 23) shouldBe null
        }

        test("references on an extension-default entry head include each config that activated it") {
            val s = crossFileFixture(
                "file:///s.xdls" to
                    "root Settings {\n  settings {\n    defaults: [default]?\n  }\n}\n" +
                    "root Service with Component {\n  service {\n    port: Int\n  }\n}\n" +
                    "trait Component { tag: String? }\n" +
                    "extension Metrics for Component {\n  metrics {\n    enabled: Bool?\n  }\n}\n",
                "file:///settings.gradle.xdl" to "settings {\n  defaults [\n    metrics { enabled true }\n  ]\n}\n",
                "file:///app.gradle.xdl" to "service {\n  port 8080\n  metrics { }\n}\n",
                withDefaults = true,
            )
            // On the rule head `metrics`, whose key is `ScopeKey.Extension("metrics")`.
            val refs = referencesAt(s, "file:///settings.gradle.xdl", 2, 4)
            refs shouldContainExactlyInAnyOrder listOf(
                loc("file:///settings.gradle.xdl", 2, 4, 2, 11), // the extension entry head (declaration)
                loc("file:///app.gradle.xdl", 2, 2, 2, 9),        // the metrics activation that received it
            )
        }

        test("a for-Record default reports each distinct receiving site, not one collapsed anchor") {
            val s = crossFileFixture(
                "file:///s.xdls" to
                    "root Settings {\n  settings {\n    defaults: [default]?\n  }\n}\n" +
                    "record Library {\n  module: String\n  ref: String?\n}\n" +
                    "root Catalog {\n  catalog {\n    a: Library\n    b: Library\n  }\n}\n",
                "file:///settings.gradle.xdl" to "settings {\n  defaults [\n    Library { ref \"1.0\" }\n  ]\n}\n",
                "file:///cat.gradle.xdl" to "catalog {\n  a { module \"x\" }\n  b { module \"y\" }\n}\n",
                withDefaults = true,
            )
            // On the rule head `Library`. The two instances of `Library` in one catalog are two references.
            val refs = referencesAt(s, "file:///settings.gradle.xdl", 2, 4)
            refs shouldContainExactlyInAnyOrder listOf(
                loc("file:///settings.gradle.xdl", 2, 4, 2, 11), // the entry head (declaration)
                loc("file:///cat.gradle.xdl", 1, 4, 1, 5),       // a's Library instance (its `{`)
                loc("file:///cat.gradle.xdl", 2, 4, 2, 5),       // b's Library instance (its `{`)
            )
        }
    }

    context("defaults-block occurrences reached from a schema decl") {
        // The occurrences that a rename of the declaration rewrites.

        test("references on a record decl include the for-head and nested typed-record name in defaults") {
            val s = crossFileFixture(
                "file:///s.xdls" to
                    "root Settings {\n  settings {\n    defaults: [default]?\n  }\n}\n" +
                    "record Library {\n  module: String\n  ref: String?\n}\n" +
                    "type Dep = String | Library\n" +
                    "root Catalog {\n  catalog {\n    a: Dep\n  }\n}\n",
                "file:///settings.gradle.xdl" to
                    "settings {\n  defaults [\n    Library { ref \"1.0\" }\n" +
                    "    catalog { a Library { module \"x\" } }\n  ]\n}\n",
                withDefaults = true,
            )

            // Cursor on the `Library` record declaration.
            val refs = referencesAt(s, "file:///s.xdls", 5, 9)
            refs shouldContainExactlyInAnyOrder listOf(
                loc("file:///s.xdls", 5, 7, 5, 14),                // the record declaration
                loc("file:///s.xdls", 9, 20, 9, 27),               // the reference in the union `String | Library`
                loc("file:///settings.gradle.xdl", 2, 4, 2, 11),  // the `Library` rule head
                loc("file:///settings.gradle.xdl", 3, 16, 3, 23), // the nested `Library` typed-record name
            )
        }

        test("references on an extension decl include the defaults head") {
            val s = crossFileFixture(
                "file:///s.xdls" to
                    "root Settings {\n  settings {\n    defaults: [default]?\n  }\n}\n" +
                    "root Service with Component {\n  service {\n    port: Int\n  }\n}\n" +
                    "trait Component { tag: String? }\n" +
                    "extension Metrics for Component {\n  metrics {\n    enabled: Bool?\n  }\n}\n",
                "file:///settings.gradle.xdl" to
                    "settings {\n  defaults [\n    metrics { enabled true }\n  ]\n}\n",
                withDefaults = true,
            )

            // Cursor on the extension declaration name `Metrics`.
            val refs = referencesAt(s, "file:///s.xdls", 11, 12)
            refs shouldContainExactlyInAnyOrder listOf(
                loc("file:///s.xdls", 11, 10, 11, 17),             // the extension's declared name
                loc("file:///s.xdls", 12, 2, 12, 9),               // the extension body block name
                loc("file:///settings.gradle.xdl", 2, 4, 2, 11),  // the `metrics` rule head
            )
        }

        test("references on a property include its occurrence in a defaults body") {
            val s = crossFileFixture(
                "file:///s.xdls" to
                    "root Settings {\n  settings {\n    defaults: [default]?\n  }\n}\n" +
                    "root JavaLibrary {\n  javaLib {\n    name: String\n    version: String?\n  }\n}\n",
                "file:///settings.gradle.xdl" to
                    "settings {\n  defaults [\n    javaLib { version \"9\" }\n  ]\n}\n",
                withDefaults = true,
            )

            // Cursor on the `version` property declaration.
            val refs = referencesAt(s, "file:///s.xdls", 8, 6)
            refs shouldContainExactlyInAnyOrder listOf(
                loc("file:///s.xdls", 8, 4, 8, 11),                // the property declaration
                loc("file:///settings.gradle.xdl", 2, 14, 2, 21), // the defaults body `version`
            )
        }
    }

    context("`for` targets") {
        // See `docs/specs/extension-targets.md` §6.

        val forRootSchema =
            "root Server {\n" +                 // line 0, `Server` at columns 5 to 11
                "  server {\n" +                    // line 1, the block name at columns 2 to 8
                "  }\n" +                           // line 2
                "}\n" +                             // line 3
                "extension Metrics for Server {\n" + // line 4, `Server` at columns 22 to 28
                "  metrics {\n" +                   // line 5
                "  }\n" +                           // line 6
                "}\n"                               // line 7

        test("references on a root include the for clauses naming it") {
            val s = crossFileFixture(
                "file:///s.xdls" to forRootSchema,
                "file:///app.xdl" to "server {\n  metrics {\n  }\n}\n",
            )
            val expected = listOf(
                loc("file:///s.xdls", 0, 5, 0, 11),   // the root's declared name
                loc("file:///s.xdls", 1, 2, 1, 8),    // block name declaration
                loc("file:///s.xdls", 4, 22, 4, 28),  // the extension's `for` clause
                loc("file:///app.xdl", 0, 0, 0, 6),  // the block name of the configuration's body
            )
            referencesAt(s, "file:///s.xdls", 0, 10) shouldContainExactlyInAnyOrder expected
            // The `for` mention gives the same set.
            referencesAt(s, "file:///s.xdls", 4, 24) shouldContainExactlyInAnyOrder expected
        }

        val forExtensionSchema =
            "trait T\n" +                             // line 0
                "root Root with T {\n" +          // line 1
                "  tmpl {\n" +                        // line 2
                "  }\n" +                             // line 3
                "}\n" +                               // line 4
                "extension Deps for T {\n" +          // line 5, `Deps` at columns 10 to 14
                "  deps {\n" +                        // line 6, the block name at columns 2 to 6
                "  }\n" +                             // line 7
                "}\n" +                               // line 8
                "extension Snapshots for Deps {\n" +  // line 9, `Deps` at columns 24 to 28
                "  snapshots {\n" +                   // line 10
                "  }\n" +                             // line 11
                "}\n"                                 // line 12

        test("references on an extension include the for clauses naming it") {
            val s = crossFileFixture(
                "file:///s.xdls" to forExtensionSchema,
                "file:///app.xdl" to "tmpl {\n  deps {\n    snapshots {\n    }\n  }\n}\n",
            )
            val expected = listOf(
                loc("file:///s.xdls", 5, 10, 5, 14),  // the extension's declared name
                loc("file:///s.xdls", 6, 2, 6, 6),    // body block name
                loc("file:///s.xdls", 9, 24, 9, 28),  // `Snapshots`' `for` clause
                loc("file:///app.xdl", 1, 2, 1, 6),  // the activation in the configuration, which spells the block name
            )
            referencesAt(s, "file:///s.xdls", 5, 11) shouldContainExactlyInAnyOrder expected
            referencesAt(s, "file:///s.xdls", 9, 26) shouldContainExactlyInAnyOrder expected
        }

        val forRecordSchema =
            "record Lib {\n" +                    // line 0, `Lib` at columns 7 to 10
                "  name: String\n" +              // line 1
                "}\n" +                           // line 2
                "extension Meta for Lib {\n" +    // line 3, `Lib` at columns 19 to 22
                "  meta {\n" +                    // line 4
                "  }\n" +                         // line 5
                "}\n" +                           // line 6
                "root T {\n" +                // line 7
                "  t {\n" +                       // line 8
                "    lib: Lib\n" +                // line 9, `Lib` at columns 9 to 12
                "  }\n" +                         // line 10
                "}\n"                             // line 11

        test("references on a record include the for clause naming it beside its property-type uses") {
            val s = crossFileFixture("file:///s.xdls" to forRecordSchema)
            val expected = listOf(
                loc("file:///s.xdls", 0, 7, 0, 10),   // the record's declared name
                loc("file:///s.xdls", 3, 19, 3, 22),  // the extension's `for` clause
                loc("file:///s.xdls", 9, 9, 9, 12),   // the property type
            )
            referencesAt(s, "file:///s.xdls", 0, 8) shouldContainExactlyInAnyOrder expected
            referencesAt(s, "file:///s.xdls", 3, 20) shouldContainExactlyInAnyOrder expected
        }

        // The declaration and its `for` mention spell one name in one declaration, and each is reported once.
        val selfTargetSchema =
            "extension E for E {\n" +   // line 0, `E` at columns 10 to 11 and 16 to 17
                "  e {\n" +             // line 1, the block name at columns 2 to 3
                "  }\n" +               // line 2
                "}\n"                   // line 3

        test("references on a self-targeting extension report its own for mention") {
            val s = crossFileFixture("file:///s.xdls" to selfTargetSchema)
            val expected = listOf(
                loc("file:///s.xdls", 0, 10, 0, 11),  // the declaration
                loc("file:///s.xdls", 0, 16, 0, 17),  // its own `for` clause
                loc("file:///s.xdls", 1, 2, 1, 3),    // body block name
            )
            referencesAt(s, "file:///s.xdls", 0, 10) shouldContainExactlyInAnyOrder expected
            referencesAt(s, "file:///s.xdls", 0, 16) shouldContainExactlyInAnyOrder expected
        }

        test("a for clause in another document of the universe is a reference to the root") {
            val s = crossFileFixture(
                "file:///a.xdls" to "package a\nroot Server {\n  server {\n  }\n}\n",
                "file:///e.xdls" to "import a\nextension Metrics for Server {\n  metrics {\n  }\n}\n",
            )
            val expected = listOf(
                loc("file:///a.xdls", 1, 5, 1, 11),   // the root's declared name
                loc("file:///a.xdls", 2, 2, 2, 8),    // block name declaration
                loc("file:///e.xdls", 1, 22, 1, 28),  // the import-resolved `for` clause
            )
            referencesAt(s, "file:///a.xdls", 1, 10) shouldContainExactlyInAnyOrder expected
            referencesAt(s, "file:///e.xdls", 1, 24) shouldContainExactlyInAnyOrder expected
        }
    }
})
