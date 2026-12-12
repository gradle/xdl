package xdl.defaults

import io.kotest.core.spec.style.FunSpec
import xdl.data.ParseResult
import xdl.data.Parser
import xdl.eval.Evaluator
import xdl.eval.NamedSchema
import xdl.eval.RegistryBuildResult
import xdl.eval.SchemaRegistry

/**
 * The poison of the list value of a map key that two incomparable contributors of the plugin layer write differently
 * (`docs/specs/composable-defaults-spec.md` §6.5). The poison has its warning at the composition and its error at a
 * use. The layers are the ladder of §2, without `schema` and `config`.
 */
class OwnerBugReproSpec : FunSpec({
    val layers = Layers.of(listOf(LayerId("plugin"), LayerId("settings"), LayerId("project"), LayerId("init")))

    test("two incomparable plugin-layer contributors putting different values at the same map key poison + warn") {
        val schemaSrc = """
            package demo
            root T { t { map: [String: [String]] } }
            root Host { host { defaults: [default]? } }
        """.trimIndent()

        val build = SchemaRegistry.build(listOf(NamedSchema("schema.xdls", schemaSrc)))
        check(build is RegistryBuildResult.Built) { "schema build failed: $build" }
        val registry = build.registry

        fun pluginContribs(documentName: String, body: String): List<Contribution> {
            val parsed = Parser.parse(documentName, body)
            check(parsed is ParseResult.Valid) { "plugin doc '$documentName' failed to parse: $parsed" }
            return DefaultsComposer.contributionsFor(
                documentName, parsed.file, registry, LayerId("plugin"), ContributorId(documentName),
            )
        }

        val pluginA = pluginContribs(
            "plugin-a",
            """
            host {
              defaults [
                t { map { put ["foo": ["bar"]] } }
              ]
            }
            """.trimIndent(),
        )
        val pluginB = pluginContribs(
            "plugin-b",
            """
            host {
              defaults [
                t { map { put ["foo": ["baz"]] } }
              ]
            }
            """.trimIndent(),
        )

        val contributions = pluginA + pluginB
        val resolution = DefaultsComposer.resolve(contributions, layers, AuthorityOrder.NONE, registry)

        println("=== OwnerBugReproSpec: resolution.environment.warnings ===")
        resolution.environment.warnings.forEach { println("WARNING: ${it.documentName}: ${it.message}") }
        println("=== OwnerBugReproSpec: resolution.environment.errors ===")
        resolution.environment.errors.forEach { println("ERROR: ${it.documentName}: ${it.message}") }

        check(resolution.environment.warnings.isNotEmpty()) {
            "expected a W-class conflicting-defaults warning from the :xdl-defaults fold, got none"
        }

        val configSrc = "t { }"
        val parsedConfig = Parser.parse("config", configSrc)
        check(parsedConfig is ParseResult.Valid)
        val evalResult = Evaluator.evaluate(
            registry, parsedConfig.file, parsedConfig.sourceMap, resolution.environment,
            defaultsRuleResolver = DefaultsComposer.ruleResolver,
        )

        println("=== OwnerBugReproSpec: config eval errors ===")
        evalResult.errors.forEach { println("EVAL ERROR: ${it.documentName}: ${it.message}") }

        check(evalResult.errors.isNotEmpty()) {
            "expected a located C-error projecting the poisoned map key 'foo', got none. definition=${evalResult.definition}"
        }
    }
})
