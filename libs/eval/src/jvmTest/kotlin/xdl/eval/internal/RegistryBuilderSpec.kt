package xdl.eval.internal

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import xdl.eval.ExtensibleScope
import xdl.eval.NamedSchema
import xdl.eval.ParsedNamedSchema
import xdl.eval.QName
import xdl.eval.RegistryBuildResult
import xdl.eval.ResolvedRecord
import xdl.eval.ResolvedRoot
import xdl.schema.ParseResult
import xdl.schema.Parser

/**
 * The registry that [RegistryBuilder] builds, which the tests read through its views rather than through an
 * evaluation.
 */
class RegistryBuilderSpec : FunSpec({

    test("build consumes both source and pre-parsed schemas") {
        val source = NamedSchema("a.xdls", "root FromSource {\n  fromSource {\n  }\n}\n")
        val parsedPr = Parser.parse(
            "b.xdls",
            "root FromParsed {\n  fromParsed {\n  }\n}\n",
        ) as ParseResult.Valid
        val parsed = ParsedNamedSchema("b.xdls", parsedPr.file, parsedPr.sourceMap)

        val result = RegistryBuilder(schemas = listOf(source), preParsed = listOf(parsed)).build()

        check(result is RegistryBuildResult.Built) { "build failed: $result" }
        // `knownBlockNames` is sorted.
        result.registry.knownBlockNames() shouldBe listOf("fromParsed", "fromSource")
    }

    test("a closed carrier stays in the trait index and leaves the applicability index") {
        // See `docs/specs/extension-targets.md` §3.3. One test asserts both halves, since a single index for both would
        // pass a test of only one of them.
        val source = NamedSchema(
            "closed.xdls",
            """
            trait M

            closed root Shut with M {
              shut {
              }
            }

            root Open with M {
              open {
              }
            }

            extension E for M {
              e {
                v: Int?
              }
            }
            """.trimIndent() + "\n",
        )

        val result = RegistryBuilder(schemas = listOf(source)).build()
        check(result is RegistryBuildResult.Built) { "build failed: $result" }
        val registry = result.registry

        val m = registry.resolveTrait(QName(listOf("M")))!!
        val shut = registry.resolveRoot("shut")!!
        val open = registry.resolveRoot("open")!!
        val e = registry.allExtensions().single()

        shut.closed shouldBe true
        open.closed shouldBe false

        // In declaration order.
        registry.scopesWithTrait(m).filterIsInstance<ResolvedRoot>()
            .map { it.blockName } shouldContainExactly listOf("shut", "open")

        registry.extensionsFor(shut) shouldBe emptyList()
        registry.extensionsFor(open) shouldBe listOf(e)
        (shut in e.targetScopes) shouldBe false
        (open in e.targetScopes) shouldBe true
    }

    test("a trait beside a direct target constrains it instead of widening it") {
        // See `docs/specs/extension-targets.md` §2.3. The test asserts `targetScopes`, since an extension that applies
        // nowhere would also leave `U` with no extension.
        val source = NamedSchema(
            "mixed.xdls",
            """
            trait X

            root T with X {
              t {
              }
            }

            root U with X {
              u {
              }
            }

            extension E for T & X {
              e {
                v: Int?
              }
            }
            """.trimIndent() + "\n",
        )

        val result = RegistryBuilder(schemas = listOf(source)).build()
        check(result is RegistryBuildResult.Built) { "build failed: $result" }
        val registry = result.registry

        val t = registry.resolveRoot("t")!!
        val u = registry.resolveRoot("u")!!
        val e = registry.allExtensions().single()

        e.targetScopes shouldContainExactly listOf(t)
        registry.extensionsFor(t) shouldBe listOf(e)
        registry.extensionsFor(u) shouldBe emptyList()
    }

    test("an extension name shadows an import in its own package") {
        // See `existsAsAnyKind` in `RegistryBuilder`.
        val lib = NamedSchema("lib.xdls", "package lib\ntrait Component {\n  b: String?\n}\n")
        val app = NamedSchema(
            "app.xdls",
            """
            package app
            import lib

            trait Host

            extension Component for Host {
              comp {
              }
            }

            root T with Component {
              t {
              }
            }
            """.trimIndent() + "\n",
        )

        val result = RegistryBuilder(schemas = listOf(lib, app)).build()
        check(result is RegistryBuildResult.Errors) { "expected the local extension to win: $result" }
        result.errors.single().message shouldBe "'Component' is not a trait"
    }

    test("an extension and a record of one name in two imports are ambiguous") {
        // See `existsAsAnyKind` in `RegistryBuilder`.
        val a = NamedSchema("a.xdls", "package a\nrecord Component { x: Int }\n")
        val b = NamedSchema(
            "b.xdls",
            "package b\ntrait Host\nextension Component for Host {\n  comp {\n  }\n}\n",
        )
        val main = NamedSchema(
            "main.xdls",
            """
            package main

            import a
            import b

            root T {
              t {
                x: Component
              }
            }
            """.trimIndent() + "\n",
        )

        val result = RegistryBuilder(schemas = listOf(a, b, main)).build()
        check(result is RegistryBuildResult.Errors) { "expected an R5 ambiguity: $result" }
        result.errors.single().message shouldBe "ambiguous reference 'Component'; defined in 'a', 'b'"
    }

    test("a root sharing another's block name stays in the registry") {
        // See `docs/specs/root-block-names.md` §2.3.
        val a = NamedSchema(
            "a.xdls",
            """
            package a

            trait M

            root App with M {
              app {
                fromA: Int?
              }
            }

            extension ForM for M {
              forM {
              }
            }

            extension Direct for App {
              direct {
              }
            }
            """.trimIndent() + "\n",
        )
        val b = NamedSchema(
            "b.xdls",
            """
            package b

            root App {
              app {
                fromB: Int?
              }
            }
            """.trimIndent() + "\n",
        )

        val result = RegistryBuilder(schemas = listOf(a, b)).build()
        check(result is RegistryBuildResult.Built) { "build failed: $result" }
        val registry = result.registry

        val aApp = QName(listOf("a", "App"))
        val bApp = QName(listOf("b", "App"))
        val m = registry.resolveTrait(QName(listOf("a", "M")))!!
        val forM = registry.allExtensions().single { it.blockName == "forM" }
        val direct = registry.allExtensions().single { it.blockName == "direct" }

        val declarers = registry.rootsWithBlockName("app")
        declarers.map { it.qname } shouldContainExactly listOf(aApp, bApp)
        val (first, second) = declarers

        registry.resolveRootByQName(aApp) shouldBe first
        registry.resolveRootByQName(bApp) shouldBe second
        registry.rootsWithSimpleName("App") shouldContainExactly listOf(first, second)
        registry.allRoots() shouldContainExactly listOf(first, second)
        registry.resolveRoot("app") shouldBe null
        registry.knownBlockNames() shouldBe listOf("app")

        // The views of scopes hold the instances that the views above return.
        registry.scopesWithTrait(m) shouldContainExactly listOf<ExtensibleScope>(first)
        direct.targetScopes shouldContainExactly listOf<ExtensibleScope>(first)
        registry.extensionsFor(first) shouldContainExactly listOf(forM, direct)
        registry.extensionsFor(second) shouldBe emptyList()
    }

    test("a with-less record and extension are extensible scopes") {
        // See `docs/specs/extension-targets.md` §1.
        val source = NamedSchema(
            "open.xdls",
            """
            root T {
              t {
                r: R?
              }
            }

            record R {
            }

            extension Outer for T {
              outer {
              }
            }

            extension OnRecord for R {
              onRecord {
                v: Int?
              }
            }

            extension OnExtension for Outer {
              onExtension {
                v: Int?
              }
            }
            """.trimIndent() + "\n",
        )

        val result = RegistryBuilder(schemas = listOf(source)).build()
        check(result is RegistryBuildResult.Built) { "build failed: $result" }
        val registry = result.registry

        val r = registry.allRecords().single()
        val outer = registry.allExtensions().single { it.blockName == "outer" }
        val onRecord = registry.allExtensions().single { it.blockName == "onRecord" }
        val onExtension = registry.allExtensions().single { it.blockName == "onExtension" }

        r.traits shouldBe emptySet()
        outer.traits shouldBe emptySet()
        registry.extensionsFor(r) shouldBe listOf(onRecord)
        registry.extensionsFor(outer) shouldBe listOf(onExtension)
        onRecord.targetScopes shouldContainExactly listOf<ResolvedRecord>(r)
    }
})
