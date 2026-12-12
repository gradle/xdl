package xdl.eval

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.string.shouldContain
import xdl.data.ParseResult
import xdl.data.Parser

/** The layer of a projected default ([ResolvedDefault.layer]) in the dump. */
class LayerLabelSpec : FunSpec({

    val registry = run {
        val build = SchemaRegistry.build(
            listOf(
                NamedSchema(
                    "s.xdls",
                    """
                    root Host {
                      host {
                        version: String
                      }
                    }
                    """.trimIndent(),
                )
            )
        )
        check(build is RegistryBuildResult.Built) { "registry build failed: $build" }
        build.registry
    }

    test("a projected user-default dumps with its layer label") {
        val host = registry.resolveRoot("host")!!
        val versionType = host.rootProperties.first { it.name == "version" }.type
        val defaultValue = EffectivePrimitive(PrimitiveValue.Str("1.0"), versionType, 0, 0)
        val defaults = DefaultsEnvironment.of(
            mapOf(host to mapOf("version" to ResolvedDefault(defaultValue, ScopeKey.Root("host"), "defaults.xdl", 0, 0, "settings"))),
            emptyList(),
        )

        val parsed = Parser.parse("config", "host {\n}\n")
        check(parsed is ParseResult.Valid)
        val result = Evaluator.evaluate(registry, parsed.file, parsed.sourceMap, defaults)
        check(result.errors.isEmpty()) { "unexpected errors: ${result.errors}" }

        EffectiveDefinitionDumper.dump(result.definition!!) shouldContain
            "version: String = \"1.0\" (settings default for root host)"
    }
})
