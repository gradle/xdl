package xdl.lsp

import org.eclipse.lsp4j.CodeAction
import org.eclipse.lsp4j.Diagnostic
import org.eclipse.lsp4j.DiagnosticSeverity
import xdl.data.ParseResult
import xdl.data.Parser
import xdl.eval.DiagnosticCodes
import xdl.eval.EffectiveDefinition
import xdl.text.SourceMap

/**
 * The quick fixes `Set 'P' to <value>` of a conflict of defaults at a use ([DiagnosticCodes.C_DEFAULT_CONFLICT]), one
 * for each distinct literal that a contributor set. Each writes `P <value>` in the body of the configuration, which
 * resolves the conflict as the error advises, and lets the author choose the value.
 *
 * The literals are the candidates of the payload ([xdl.eval.DiagnosticData.ConflictingDefaults],
 * `docs/specs/composable-defaults-spec.md` §14). A contributor gives one only when its value is one literal, and the
 * error at a poisoned leaf gives none. A client that drops `data` gets no fix.
 *
 * Deliberate: it takes the error, and not the warning of the poison ([DiagnosticCodes.W_DEFAULT_CONFLICT]). The
 * warning is in the document of the defaults, where an insertion would edit the wrong document.
 */
internal object DefaultsConflictQuickFix {

    fun actionsFor(
        uri: String,
        diagnostic: Diagnostic,
        text: String,
        sourceMap: SourceMap,
        definition: EffectiveDefinition,
    ): List<CodeAction> {
        if (!Diagnostics.isEvalDiagnostic(
                diagnostic, DiagnosticSeverity.Error,
                DiagnosticCodes.C_DEFAULT_CONFLICT, DiagnosticCodes.C_DEFAULT_CONFLICT_LEAF,
            )
        ) {
            return emptyList()
        }
        val info = Diagnostics.readConflictDiagnosticData(diagnostic.data) ?: return emptyList()
        val property = info.property
        val values = info.candidates.filter(::isValidLiteral).distinct()
        if (values.isEmpty()) return emptyList()

        val owner = RecordPropertyInsertion.ownerFor(definition, diagnostic, sourceMap) ?: return emptyList()

        return values.mapNotNull { value ->
            val edit = RecordPropertyInsertion.insertProperty(uri, owner, property, value, text, sourceMap)
                ?: return@mapNotNull null
            RecordPropertyInsertion.quickFix("Set '$property' to $value", diagnostic, edit)
        }
    }

    /**
     * Whether the candidate [s] can be written as the value of a property: a primitive literal, or a container
     * literal that the parser accepts ([isValidContainerLiteral]).
     */
    private fun isValidLiteral(s: String): Boolean = isPrimitiveLiteral(s) || isValidContainerLiteral(s)

    /** Whether [s] has the form of a primitive literal, as [xdl.eval.renderPrimitiveLiteral] writes one. */
    private fun isPrimitiveLiteral(s: String): Boolean =
        s == "true" || s == "false" ||
            (s.length >= 2 && s.startsWith('"') && s.endsWith('"')) ||
            (s.length >= 2 && s.startsWith(':')) ||
            NUMBER.matches(s)

    private val NUMBER = Regex("""-?\d[\d.]*([eE][+-]?\d+)?""")

    /**
     * Whether the parser of the configuration language reads [s] as the value of the only property of a body, as in
     * `x { p <s> }`. A candidate with an unbalanced bracket or quote does not parse. A candidate with a comma or a
     * newline outside its brackets gives a second property, since either separates two properties in a body.
     *
     * Deliberate: it runs the parser, and not a grammar of literals of its own, which would have to follow the parser.
     * It parses one snippet for each distinct candidate of a diagnostic, outside the evaluation.
     */
    private fun isValidContainerLiteral(s: String): Boolean {
        val parsed = Parser.parse(LITERAL_CHECK_DOCUMENT, "x {\n  $LITERAL_CHECK_PROPERTY $s\n}")
        if (parsed !is ParseResult.Valid) return false
        val body = parsed.file.bodies.singleOrNull() ?: return false
        return body.properties.singleOrNull()?.name?.name == LITERAL_CHECK_PROPERTY
    }

    private const val LITERAL_CHECK_DOCUMENT = "quick-fix-literal-check"

    /** The property that [isValidContainerLiteral]'s snippet assigns the candidate to. */
    private const val LITERAL_CHECK_PROPERTY = "p"
}
