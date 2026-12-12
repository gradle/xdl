package xdl.eval

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import xdl.data.ParseResult
import xdl.data.Parser

/**
 * The leaf type of a schema default, which is the type that the same literal gets in a configuration (see `bind` in
 * `DefaultLiteral.kt`).
 *
 * The test is a Kotlin spec, since the golden dumps show the declared type of a refinement-typed property, not the type
 * of its value ([EffectiveDefinitionDumper]). `refinements.yaml` asserts the case of a union.
 */
class RefinementDefaultTypeSpec : FunSpec({

    val registry = run {
        val build = SchemaRegistry.build(
            listOf(
                NamedSchema(
                    "s.xdls",
                    """
                    type Port = Int where it in 1..65535
                    type V = Bool | Port

                    root App {
                      app {
                        defaultedRefinement: Port = 8080
                        suppliedRefinement: Port
                        defaultedUnion: V = 8080
                        suppliedUnion: V
                      }
                    }
                    """.trimIndent(),
                )
            )
        )
        check(build is RegistryBuildResult.Built) { "registry build failed: $build" }
        build.registry
    }

    fun evaluate(): EffectiveRecord {
        val parsed = Parser.parse(
            "config",
            """
            app {
              suppliedRefinement 8080
              suppliedUnion 8080
            }
            """.trimIndent() + "\n",
        )
        check(parsed is ParseResult.Valid) { "config parse failed: $parsed" }
        val result = Evaluator.evaluate(registry, parsed.file, parsed.sourceMap)
        result.errors shouldBe emptyList()
        return result.definition!!.record
    }

    fun leafType(record: EffectiveRecord, name: String): ResolvedType =
        record.properties.single { it.name == name }.value.type

    fun port(record: EffectiveRecord): ResolvedRefinement =
        record.properties.single { it.name == "suppliedRefinement" }.type as ResolvedRefinement

    test("a direct refinement-typed default stamps the refinement, not its base primitive") {
        val record = evaluate()
        port(record).aliasName.last shouldBe "Port"
        leafType(record, "defaultedRefinement") shouldBe port(record)
    }

    test("a union default accepted by a refinement branch stamps the refinement branch") {
        val record = evaluate()
        leafType(record, "defaultedUnion") shouldBe port(record)
    }

    test("the default path and the config path agree on the leaf type for the same literal") {
        val record = evaluate()
        leafType(record, "defaultedRefinement") shouldBe leafType(record, "suppliedRefinement")
        leafType(record, "defaultedUnion") shouldBe leafType(record, "suppliedUnion")
    }
})
