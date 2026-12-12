package xdl.defaults

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import xdl.data.ParseResult
import xdl.data.Parser
import xdl.eval.NamedSchema
import xdl.eval.RegistryBuildResult
import xdl.eval.SchemaRegistry

/**
 * The rule that a rule body assigns no `[default]`-typed property (`docs/specs/defaults-as-typed-data.md` §3.3), which
 * `DefaultsEntryResolver.walkBody` checks.
 */
class DefaultsClosureSpec : FunSpec({

    val registry = run {
        val build = SchemaRegistry.build(
            listOf(
                NamedSchema(
                    "s.xdls",
                    """
                    root Widget {
                      widget {
                        size: Int = 1
                        inner: [default]?
                      }
                    }
                    root Host {
                      host {
                        defaults: [default]?
                      }
                    }
                    """.trimIndent(),
                )
            )
        )
        check(build is RegistryBuildResult.Built) { "registry build failed: $build" }
        build.registry
    }

    fun extractRule(src: String) = run {
        val parsed = Parser.parse("doc", src)
        check(parsed is ParseResult.Valid) { "config failed to parse: $parsed" }
        DefaultsComposer.extract("doc", parsed.file, registry).single().rules.single()
    }

    test("a rule body assigning a [default]-typed property is a located C-DEFAULT error") {
        val rule = extractRule(
            """
                host {
                  defaults [
                    widget {
                      size 5
                      inner []
                    }
                  ]
                }
            """.trimIndent(),
        )
        val result = DefaultsEntryResolver(registry).resolveRuleList("doc", listOf(rule))

        result.entries.firstOrNull()?.contributions?.map { it.name } shouldBe listOf("size")
        result.errors.size shouldBe 1
        result.errors.single().message shouldContain
            "a defaults rule may not assign '[default]'-typed property 'inner' (no defaults-about-defaults)"
    }

    test("a rule body that never touches a [default]-typed property is unaffected") {
        val rule = extractRule(
            """
                host {
                  defaults [
                    widget {
                      size 5
                    }
                  ]
                }
            """.trimIndent(),
        )
        val result = DefaultsEntryResolver(registry).resolveRuleList("doc", listOf(rule))

        result.errors shouldBe emptyList()
        result.entries.firstOrNull()?.contributions?.map { it.name } shouldBe listOf("size")
    }
})
