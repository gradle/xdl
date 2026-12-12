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
 * The termination of the materialization of records and extensions from defaults over a schema with a cycle, which
 * the two guards of `docs/specs/composable-defaults-spec.md` §7.2 bound. Each test asserts that the evaluation returns
 * with no error, and a `StackOverflowError` fails it.
 */
class DefaultsTerminationSpec : FunSpec({

    fun eval(schema: String, defaults: String, config: String): List<String> {
        val build = SchemaRegistry.build(listOf(NamedSchema("schema.xdls", schema.trimIndent())))
        check(build is RegistryBuildResult.Built) { "registry build failed: $build" }
        val reg = build.registry
        val defParsed = Parser.parse("defaults", defaults.trimIndent())
        check(defParsed is ParseResult.Valid)
        val env: DefaultsEnvironment =
            DefaultsComposer.resolve(reg, DefaultsComposer.extract("defaults", defParsed.file, reg), "settings").environment
        val cfgParsed = Parser.parse("config", config.trimIndent())
        check(cfgParsed is ParseResult.Valid)
        val result = Evaluator.evaluate(reg, cfgParsed.file, cfgParsed.sourceMap, env)
        return result.errors.map { it.message }
    }

    test("B1 — a self-referential record reached through a UNION branch terminates") {
        // `Node` reaches itself through `NodeOrInt`, and `next` is not written in the configuration.
        val errors = eval(
            """
            package d
            type NodeOrInt = Node | Int
            record Node { next: NodeOrInt? }
            root T { t { top: Node? } }
            root Host { host { defaults: [default]? } }
            """,
            """
            host { defaults [ Node { next Node { } } ] }
            """,
            "t { top { } }",
        )
        errors shouldBe emptyList()
    }

    test("B2 — a self-applicable extension activated once by a root-headed rule terminates") {
        // TODO: Make this test fail when the descent guard (`defaultDescentPath` in `EvaluatorImpl`) is removed. Today
        // no rule path activates `E` inside `E` (`docs/specs/composable-defaults-spec.md` §7.2), so nothing cycles, and
        // the test passes whatever the guard does.
        val errors = eval(
            """
            package d
            trait Tag { placeholder: Bool? }
            extension E with Tag for Tag { e { x: Int = 1 } }
            root Root with Tag { root { name: String? } }
            root Host { host { defaults: [default]? } }
            """,
            """
            host { defaults [ root { e { x 5 } } ] }
            """,
            "root { }",
        )
        errors shouldBe emptyList()
    }

    test("B2b — a TRAIT-head rule fanning onto a self-applicable extension's own scope terminates") {
        // The rule `Tag { e { x 5 } }` reaches the body of `E` too, since `E` carries `Tag`, and activates `E` inside
        // it. `defaultDescentPath` in `EvaluatorImpl` bounds this descent.
        val errors = eval(
            """
            package d
            trait Tag { placeholder: Bool? }
            extension E with Tag for Tag { e { x: Int = 1 } }
            root Root with Tag { root { name: String? } }
            root Host { host { defaults: [default]? } }
            """,
            """
            host { defaults [ Tag { e { x 5 } } ] }
            """,
            "root { }",
        )
        errors shouldBe emptyList()
    }

    test("B3 — a record materialized on a root and inside an extension body terminates") {
        // TODO: Make this test fail when the descent guard is removed. Today `R` carries no trait, so `Ext` does not
        // apply to it, and no rule path activates `Ext` inside `Ext`. Nothing cycles, and the test passes whatever the
        // guard does.
        val errors = eval(
            """
            package d
            trait Tag { placeholder: Bool? }
            record R { p: String? }
            extension Ext with Tag for Tag { ext { child: R? } }
            root Root with Tag { root { r: R? } }
            root Host { host { defaults: [default]? } }
            """,
            """
            host { defaults [ root { r { } ext { child { p "x" } } } ] }
            """,
            "root { r { } }",
        )
        errors shouldBe emptyList()
    }
})
