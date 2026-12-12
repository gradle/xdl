package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import org.eclipse.lsp4j.CodeActionKind
import org.eclipse.lsp4j.Diagnostic
import org.eclipse.lsp4j.DiagnosticSeverity
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.TextEdit
import xdl.eval.DiagnosticCodes

/**
 * The `Disambiguate as '<Branch>'` actions of [UnionBranchQuickFix] on an ambiguous record value, and the
 * diagnostics that get none.
 */
class UnionBranchQuickFixSpec : FunSpec({

    val uri = "file:///app.gradle.xdl"
    val range = Range(Position(1, 6), Position(3, 1))

    fun diag(
        branches: List<String>,
        message: String = "ambiguous record value matches branches [${branches.joinToString(", ")}]; clarify with 'BranchName { ... }'",
        source: String = Diagnostics.SOURCE_XDL_EVAL,
        severity: DiagnosticSeverity = DiagnosticSeverity.Error,
        code: String? = DiagnosticCodes.C_AMBIGUOUS_UNION_BRANCH,
    ): Diagnostic =
        Diagnostic(range, message, severity, source).apply {
            code?.let { setCode(it) }
            data = mapOf("kind" to "ambiguous-branches", "branches" to branches)
        }

    test("offers one 'Disambiguate as <Branch>' action per ambiguous branch, inserting at the brace") {
        val d = diag(listOf("Apt", "Boat"))
        val actions = UnionBranchQuickFix.actionsFor(uri, d)

        actions.map { it.title } shouldBe listOf("Disambiguate as 'Apt'", "Disambiguate as 'Boat'")
        actions.forEach {
            it.kind shouldBe CodeActionKind.QuickFix
            it.diagnostics shouldBe listOf(d)
        }
        actions[0].edit.changes[uri]!!.single() shouldBe TextEdit(Range(Position(1, 6), Position(1, 6)), "Apt ")
        actions[1].edit.changes[uri]!!.single() shouldBe TextEdit(Range(Position(1, 6), Position(1, 6)), "Boat ")
    }

    test("handles three or more candidate branches") {
        UnionBranchQuickFix.actionsFor(uri, diag(listOf("A", "B", "C")))
            .map { it.title } shouldBe listOf("Disambiguate as 'A'", "Disambiguate as 'B'", "Disambiguate as 'C'")
    }

    test("no action for a non-eval-source diagnostic") {
        val d = diag(listOf("A", "B"), source = Diagnostics.SOURCE_XDL_PARSE)
        UnionBranchQuickFix.actionsFor(uri, d) shouldBe emptyList()
    }

    test("no action for a warning-severity diagnostic") {
        UnionBranchQuickFix.actionsFor(uri, diag(listOf("A", "B"), severity = DiagnosticSeverity.Warning)) shouldBe emptyList()
    }

    test("no action without the code") {
        UnionBranchQuickFix.actionsFor(uri, diag(listOf("A", "B"), code = null)) shouldBe emptyList()
    }

    test("no action when the code is present but data is absent") {
        val d = Diagnostic(
            range,
            "ambiguous record value matches branches [A, B]; clarify with 'BranchName { ... }'",
            DiagnosticSeverity.Error,
            Diagnostics.SOURCE_XDL_EVAL,
        ).apply { setCode(DiagnosticCodes.C_AMBIGUOUS_UNION_BRANCH) }
        UnionBranchQuickFix.actionsFor(uri, d) shouldBe emptyList()
    }
})
