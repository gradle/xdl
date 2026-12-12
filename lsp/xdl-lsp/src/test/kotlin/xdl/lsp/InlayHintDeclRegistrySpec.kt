package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import xdl.data.ParseResult as DataParseResult
import xdl.data.Parser as DataParser
import xdl.eval.Evaluator
import xdl.lsp.support.LspDoc
import xdl.lsp.support.buildIndex
import xdl.lsp.support.buildRegistry

/**
 * The tooltip of an extension's `+ext` chip, the extension's hover ([SchemaDecls.formatScopeHover]), which reads the
 * declaration and the registry of the current [Universe] (see `LinkCtx` in `InlayHintProvider.kt`). The walk that
 * places the chip reads the registry that the tree was evaluated against. The two registries differ after an edit
 * of a schema rebuilds the universe, and before the configuration is evaluated again.
 */
class InlayHintDeclRegistrySpec : FunSpec({

    fun schema(target: String) = """
        root Service {
          service {
            port: Int
          }
        }
        root Other {
          other {
          }
        }
        extension Metrics for $target {
          metrics {
            interval: Int = 10
          }
        }
    """.trimIndent()

    test("an extension chip's tooltip reads the current universe, not the evaluated-against one") {
        val evalDocs = listOf(LspDoc("file:///s.xdls", schema("Service")))
        val currentDocs = listOf(LspDoc("file:///s.xdls", schema("Other")))
        val evalRegistry = buildRegistry(evalDocs)
        val declRegistry = buildRegistry(currentDocs)
        val index = buildIndex(currentDocs)

        val parsed = DataParser.parse("file:///app.xdl", "service {\n  port 8080\n}\n")
        check(parsed is DataParseResult.Valid) { "fixture config must parse cleanly" }
        val definition = Evaluator.evaluate(evalRegistry, parsed.file, parsed.sourceMap).definition
        checkNotNull(definition) { "fixture config must evaluate to a non-null definition" }

        // In the registry that the tree was evaluated against, `metrics` applies, and the walk places its chip.
        val hints = InlayHintProvider.compute(
            definition, parsed.sourceMap, evalRegistry, index, declRegistry,
            setOf(InlayHintProvider.Class.Extensions),
        )

        hints shouldHaveSize 1
        val parts = hints.single().label.right
        parts shouldHaveSize 1
        parts[0].value shouldBe "+metrics"
        parts[0].tooltip.left shouldBe "**Metrics** (extension)\n\n- for `Other`\n- applies to: `other`"
    }
})
