package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import xdl.data.ParseResult as DataParseResult
import xdl.data.Parser as DataParser
import xdl.eval.Evaluator
import xdl.lsp.support.LspDoc
import xdl.lsp.support.buildRegistry
import xdl.text.SourceMap

/**
 * The inlay hints of a cached tree whose ranges pass the end of a document that shrank after the evaluation.
 * [InlayHintProvider.compute] places the ghost of a schema default at the closing brace of its record, and does not
 * let the `IllegalArgumentException` of [SourceMap.resolve] reach the request when that offset is past the end.
 *
 * The server reads such a tree for hover, goto-definition and completion. Inlay hints take only a current tree
 * (`docs/specs/language-server.md` §4.4), so for them the guard is defensive.
 */
class InlayHintStaleTreeSpec : FunSpec({

    test("compute does not throw when a stale definition's ranges outlive a shrunken document") {
        val registry = buildRegistry(
            listOf(
                LspDoc(
                    "file:///s.xdls",
                    "root T {\n  t {\n    required: Int\n    version: String = \"1.0\"\n  }\n}\n",
                ),
            ),
        )
        // Only `required` is written in the configuration, so `version` is the ghost of a schema default, whose hint is
        // at the record's closing brace.
        val config = "t {\n  required 1\n}\n"
        val parsed = DataParser.parse("file:///app.xdl", config)
        check(parsed is DataParseResult.Valid) { "fixture config must parse cleanly" }
        val definition = Evaluator.evaluate(registry, parsed.file, parsed.sourceMap).definition
        checkNotNull(definition) { "fixture config must evaluate to a non-null definition" }

        // A document that shrank after the evaluation. The end of the record, and the ghost's anchor before it, are
        // past the end of the truncated text.
        val truncated = config.take(10)
        val staleSourceMap = SourceMap.build(truncated)
        val truncatedLineCount = truncated.count { it == '\n' } + 1

        val hints = InlayHintProvider.compute(
            definition,
            staleSourceMap,
            registry,
            SchemaIndex.EMPTY,
            registry,
            setOf(InlayHintProvider.Class.Defaults),
        )

        // The test is for the absence of a throw. The hints that `compute` places are inside the truncated document.
        hints.forEach { hint ->
            (hint.position.line < truncatedLineCount) shouldBe true
        }
    }
})
