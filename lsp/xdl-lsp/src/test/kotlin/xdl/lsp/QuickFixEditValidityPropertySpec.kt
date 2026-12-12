package xdl.lsp

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.kotest.property.Arb
import io.kotest.property.arbitrary.bind
import io.kotest.property.arbitrary.boolean
import io.kotest.property.arbitrary.choice
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.enum
import io.kotest.property.arbitrary.list
import io.kotest.property.checkAll
import org.eclipse.lsp4j.Diagnostic
import org.eclipse.lsp4j.DiagnosticSeverity
import org.eclipse.lsp4j.TextEdit
import xdl.data.ParseResult
import xdl.data.Parser
import xdl.eval.DiagnosticCodes
import xdl.eval.Evaluator
import xdl.eval.NamedSchema
import xdl.eval.RegistryBuildResult
import xdl.eval.SchemaRegistry
import xdl.text.SourceMap

/**
 * The text that two quick fixes write, over generated bodies: the insertion of [MissingPropertyQuickFix], through
 * [RecordPropertyInsertion.insertProperty], and the deletion of [RedundantDefaultQuickFix], through
 * [widenRedundantDeletion]. Each test applies the edit as a client does, by its offsets with no parse in between.
 *
 * After the insertion, the text parses and names the property. In a single-line body with a trailing comma, the
 * insertion writes `,,`, which the parser of `:xdl-data` accepts (`consumeSeparators` in `ParserImpl`). After the
 * deletion, the text parses, with no doubled comma, no new blank line and balanced brackets.
 */
class QuickFixEditValidityPropertySpec : FunSpec({

    context("MissingPropertyQuickFix / RecordPropertyInsertion.insertProperty") {
        val missingPropertyRegistry = run {
            val build = SchemaRegistry.build(
                listOf(NamedSchema("s.xdls", "root T { t { r: R } }\nrecord R { p: String\n  q: Int? }\n"))
            )
            check(build is RegistryBuildResult.Built) { "registry build failed: $build" }
            build.registry
        }

        test("MissingProperty insertion always yields a document that still parses and now names the property") {
            checkAll(200, arbMissingPropertyConfig) { text ->
                val fixtureParsed = Parser.parse("app.xdl", text)
                check(fixtureParsed is ParseResult.Valid) { "fixture failed to parse:\n$text" }
                val result = Evaluator.evaluate(missingPropertyRegistry, fixtureParsed.file, fixtureParsed.sourceMap)
                val definition = checkNotNull(result.definition) { "fixture produced no partial definition:\n$text / ${result.errors}" }
                val error = result.errors.singleOrNull { it.code == DiagnosticCodes.C_MISSING_PROPERTY }
                    ?: error("fixture didn't trigger exactly one missing-property error:\n$text / ${result.errors}")
                val diagnostic = Diagnostics.fromEvalError(error, fixtureParsed.sourceMap)

                val actions = MissingPropertyQuickFix.actionsFor("file:///app.xdl", diagnostic, text, fixtureParsed.sourceMap, definition)
                actions shouldHaveSize 1
                val edit = actions.single().edit.changes.getValue("file:///app.xdl").single()
                val applied = applyEdit(text, edit, fixtureParsed.sourceMap)

                withClue("original:\n$text\napplied:\n$applied") {
                    Parser.parse("app.xdl", applied).shouldBeInstanceOf<ParseResult.Valid>()
                    Regex("\\bp\\b").containsMatchIn(applied) shouldBe true
                }
            }
        }
    }

    context("RedundantDefaultQuickFix / widenRedundantDeletion") {
        test("widenRedundantDeletion always yields a still-parsing, brace-balanced, non-doubled-separator result") {
            checkAll(300, arbWidenCase) { case ->
                val fixtureParsed = Parser.parse("app.xdl", case.text)
                check(fixtureParsed is ParseResult.Valid) { "fixture failed to parse:\n${case.text}" }
                val sourceMap = fixtureParsed.sourceMap
                val range = Positions.rangeFor(case.loc, case.endLoc, sourceMap)
                val diagnostic = Diagnostic(
                    range,
                    "redundant default (${DiagnosticCodes.W_DEFAULT_REDUNDANT})",
                    DiagnosticSeverity.Warning,
                    Diagnostics.SOURCE_XDL_EVAL,
                ).apply { setCode(DiagnosticCodes.W_DEFAULT_REDUNDANT) }

                val actions = RedundantDefaultQuickFix.actionsFor("file:///app.xdl", diagnostic, case.text, sourceMap)
                actions shouldHaveSize 1
                val edit = actions.single().edit.changes.getValue("file:///app.xdl").single()
                val applied = applyEdit(case.text, edit, sourceMap)

                withClue("original:\n${case.text}\napplied:\n$applied") {
                    Parser.parse("app.xdl", applied).shouldBeInstanceOf<ParseResult.Valid>()
                    applied.contains(",,") shouldBe false
                    blankLineCount(applied) shouldBe blankLineCount(case.text)
                    applied.count { it == '{' } shouldBe applied.count { it == '}' }
                    applied.count { it == '[' } shouldBe applied.count { it == ']' }
                }
            }
        }
    }
})

// region Shared helpers
/** [text] with [edit] applied by its offsets, as a client applies a `WorkspaceEdit` of one change. */
private fun applyEdit(text: String, edit: TextEdit, sourceMap: SourceMap): String {
    val start = sourceMap.offsetOfLspPosition(edit.range.start)
    val end = sourceMap.offsetOfLspPosition(edit.range.end)
    return text.substring(0, start) + edit.newText + text.substring(end)
}

/** The number of lines of [text] that hold only whitespace. A final newline ends the last line, and starts none. */
private fun blankLineCount(text: String): Int = text.removeSuffix("\n").split("\n").count { it.isBlank() }
// endregion

// region MissingProperty generators
// Bodies of the record value of `r`, in none of which the required `p` is written, so that each gives one
// missing-property error. The optional `q` is written in some, for the branches of
// `RecordPropertyInsertion.insertProperty` at a body that is not empty.

private enum class RBodyShape {
    EMPTY_TIGHT, EMPTY_PADDED, EMPTY_MULTILINE, EMPTY_MULTILINE_BLANK,
    NONEMPTY_SINGLE, NONEMPTY_SINGLE_TRAILING_COMMA, NONEMPTY_MULTI, NONEMPTY_MULTI_TRAILING_COMMA,
}

private fun renderRBody(shape: RBodyShape, closeIndent: String): String = when (shape) {
    RBodyShape.EMPTY_TIGHT -> "{}"
    RBodyShape.EMPTY_PADDED -> "{ }"
    RBodyShape.EMPTY_MULTILINE -> "{\n$closeIndent}"
    RBodyShape.EMPTY_MULTILINE_BLANK -> "{\n\n$closeIndent}"
    RBodyShape.NONEMPTY_SINGLE -> "{ q 5 }"
    // The only item has a trailing comma before `}`, after which the insertion writes `,,`.
    RBodyShape.NONEMPTY_SINGLE_TRAILING_COMMA -> "{ q 5, }"
    RBodyShape.NONEMPTY_MULTI -> "{\n$closeIndent  q 5\n$closeIndent}"
    RBodyShape.NONEMPTY_MULTI_TRAILING_COMMA -> "{\n$closeIndent  q 5,\n$closeIndent}"
}

private val arbIndent: Arb<String> = Arb.element(listOf("  ", "    ", "\t"))
private val arbRBodyShape: Arb<RBodyShape> = Arb.enum()

private val arbMissingPropertyConfig: Arb<String> = Arb.bind(
    Arb.boolean(), arbIndent, arbRBodyShape,
) { tSingleLine, indent, rShape ->
    val rBody = renderRBody(rShape, indent + "  ")
    if (tSingleLine) "t { r $rBody }\n" else "t {\n${indent}r $rBody\n}\n"
}
// endregion

// region widenRedundantDeletion generators
// One generator for each shape that the doc comment of `widenRedundantDeletion` gives. Each one computes the offsets
// of its target as it builds the text, since a sibling can have the text of the target.

private data class WidenCase(val text: String, val loc: Int, val endLoc: Int)

private val namePool = listOf("p", "flag", "count", "enabled", "n")
private val valuePool = listOf("true", "false", "1", "42", "0")
private val arbAssignment: Arb<String> = Arb.bind(Arb.element(namePool), Arb.element(valuePool)) { n, v -> "$n $v" }

/** A target that is the only item on its line, with sibling lines before and after it. */
private val arbAloneOnOwnLine: Arb<WidenCase> = Arb.bind(
    arbIndent, arbAssignment, Arb.list(arbAssignment, 0..2), Arb.list(arbAssignment, 0..2),
) { indent, target, before, after ->
    val sb = StringBuilder("C {\n")
    for (b in before) sb.append(indent).append(b).append('\n')
    sb.append(indent)
    val loc = sb.length
    sb.append(target)
    val endLoc = sb.length
    sb.append('\n')
    for (a in after) sb.append(indent).append(a).append('\n')
    sb.append("}\n")
    WidenCase(sb.toString(), loc, endLoc)
}

/** A target in a single-line body, followed by a sibling after a comma. */
private val arbCommaSibling: Arb<WidenCase> = Arb.bind(
    Arb.list(arbAssignment, 0..1), arbAssignment, arbAssignment,
) { before, target, after ->
    val prefix = "C { " + before.joinToString("") { "$it, " }
    val loc = prefix.length
    val endLoc = loc + target.length
    val text = "$prefix$target, $after }\n"
    WidenCase(text, loc, endLoc)
}

/** A target that is the only item of a single-line body, with one space on each side. */
private val arbPaddedSingleSpace: Arb<WidenCase> = Arb.bind(
    Arb.element(listOf("C", "Head", "Component")), arbAssignment,
) { head, target ->
    val prefix = "$head { "
    val loc = prefix.length
    val endLoc = loc + target.length
    WidenCase("$prefix$target }\n", loc, endLoc)
}

private val arbWidenCase: Arb<WidenCase> = Arb.choice(arbAloneOnOwnLine, arbCommaSibling, arbPaddedSingleSpace)
// endregion
