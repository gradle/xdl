package xdl.defaults

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import xdl.data.ParseResult
import xdl.data.Parser
import xdl.eval.DefaultsEnvironment
import xdl.eval.Evaluator
import xdl.eval.NamedSchema
import xdl.eval.RegistryBuildResult
import xdl.eval.SchemaRegistry

/**
 * The rule of [Evaluator.evaluateSelectingNested] that no default materializes a record in the first pass. The full
 * evaluation materializes the record, and reports its missing required property.
 */
class DefaultsPass1SelectingSpec : FunSpec({

    val schema = NamedSchema(
        "schema.xdls",
        """
        root Settings {
          settings {
            pluginManagement: PluginManagement?
            rootProject: RootProject?
          }
        }
        record PluginManagement { nested: Nested? }
        record Nested { req: String }
        record RootProject { name: String }
        root Host { host { defaults: [default]? } }
        """.trimIndent(),
    )

    // An empty body is written for `pluginManagement.nested` in a rule, with no value for its required `req`. The
    // presence of `nested` is at `(Settings, [pluginManagement:PluginManagement])`.
    val defaultsSource = """
        host {
          defaults [
            settings { pluginManagement { nested { } } }
          ]
        }
    """.trimIndent()

    fun setup(): Pair<SchemaRegistry, DefaultsEnvironment> {
        val build = SchemaRegistry.build(listOf(schema))
        check(build is RegistryBuildResult.Built) { "registry build failed: $build" }
        val reg = build.registry
        val parsed = Parser.parse("defaults", defaultsSource)
        check(parsed is ParseResult.Valid)
        val env = DefaultsComposer.resolve(reg, DefaultsComposer.extract("defaults", parsed.file, reg), "settings").environment
        return reg to env
    }

    val config = """
        settings {
          pluginManagement { }
        }
    """.trimIndent()

    test("pass-1 selecting mode does NOT presence-materialize a nested record in a selected block") {
        val (reg, env) = setup()
        val parsed = Parser.parse("config", config)
        check(parsed is ParseResult.Valid)
        val result = Evaluator.evaluateSelectingNested(
            reg, parsed.file, parsed.sourceMap, only = setOf("pluginManagement", "plugins"),
            defaults = env,
        )
        result.errors shouldBe emptyList()
    }

    test("pass-2 (full evaluation) DOES materialize the nested record and enforces missing-required") {
        val (reg, env) = setup()
        val parsed = Parser.parse("config", config)
        check(parsed is ParseResult.Valid)
        val result = Evaluator.evaluate(reg, parsed.file, parsed.sourceMap, env)
        // `nested` is optional, and the presence of the rule materializes it (`docs/specs/composable-defaults-spec.md`
        // §7.2).
        result.errors.any { it.message == "missing required property 'req' on 'Nested'" } shouldBe true
    }
})
