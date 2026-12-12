package xdl.defaults

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import xdl.data.ParseResult
import xdl.data.Parser
import xdl.eval.DiagnosticCodes
import xdl.eval.NamedSchema
import xdl.eval.RegistryBuildResult
import xdl.eval.SchemaRegistry

/**
 * The range of the `W-DEFAULT-REDUNDANT` warning, the assignment that repeats a contribution
 * (`docs/specs/composable-defaults-spec.md` §12.6). A golden scenario compares only the start of a warning, as
 * `file:line:column`, and this test compares the text of the range.
 */
class DefaultsRedundancyRangeSpec : FunSpec({

    val registry = run {
        val build = SchemaRegistry.build(
            listOf(
                NamedSchema(
                    "s.xdls",
                    """
                    package demo
                    trait Component { publishJavadoc: Bool? }
                    trait Tags { tags: [String]? }
                    root JavaLibrary with Component {
                      javaLibrary {
                        name: String
                      }
                    }
                    root Lib with Tags {
                      lib {
                        name: String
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

    /** The ranges of the `W-DEFAULT-REDUNDANT` warnings of the rules of [source]. */
    fun redundancyRanges(documentName: String, source: String): List<Pair<Int, Int>> {
        val parsed = Parser.parse(documentName, source)
        check(parsed is ParseResult.Valid) { "config failed to parse: $parsed" }
        val inputs = DefaultsComposer.extract(documentName, parsed.file, registry)
        val environment = DefaultsComposer.resolve(registry, inputs, "settings").environment
        return environment.warnings
            .filter { it.code == DiagnosticCodes.W_DEFAULT_REDUNDANT }
            .map { it.loc to it.endLoc }
    }

    test("a redundant SCALAR assignment's range is exactly its own PropertyAssignment text") {
        val source = """
            host {
              defaults [
                Component { publishJavadoc true }
                Component { publishJavadoc true }
              ]
            }
        """.trimIndent()

        val ranges = redundancyRanges("defaults", source)
        ranges.size shouldBe 1
        val (loc, endLoc) = ranges.single()
        source.substring(loc, endLoc) shouldBe "publishJavadoc true"
    }

    test("a redundant CONTAINER assignment's range is exactly its own, longer, PropertyAssignment text") {
        val source = """
            host {
              defaults [
                Tags { tags { append ["build", "test", "lint"] } }
                Tags { tags { append ["build", "test", "lint"] } }
              ]
            }
        """.trimIndent()

        val ranges = redundancyRanges("defaults", source)
        ranges.size shouldBe 1
        val (loc, endLoc) = ranges.single()
        source.substring(loc, endLoc) shouldBe """tags { append ["build", "test", "lint"] }"""
    }
})
