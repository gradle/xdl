package xdl.eval.internal

import xdl.eval.DidYouMean
import xdl.eval.EffectivePrimitive
import xdl.eval.EffectiveValue
import xdl.eval.PrimitiveValue
import xdl.eval.renderResolvedLiteral
import xdl.eval.renderResolvedLiteralBody
import xdl.eval.ResolvedBoolLiteral
import xdl.eval.ResolvedComparison
import xdl.eval.ResolvedComparisonOp
import xdl.eval.symbol
import xdl.eval.ResolvedFloatLiteral
import xdl.eval.ResolvedIntLiteral
import xdl.eval.ResolvedLiteral
import xdl.eval.ResolvedMatches
import xdl.eval.ResolvedPredicate
import xdl.eval.ResolvedPredicateSubject
import xdl.eval.ResolvedRangeMembership
import xdl.eval.ResolvedRefinement
import xdl.eval.ResolvedSetMembership
import xdl.eval.ResolvedStringLiteral
import xdl.eval.ResolvedSymbolLiteral

/**
 * The length, in characters, of the longest input that a `matches` refinement matches. A longer input violates the
 * refinement, and the checker does not run the pattern on it (`docs/specs/schema-registry.md` §6.3).
 *
 * A pattern that [SafeRegexLint] accepts can still take a time that grows fast with the input (§6.5). `a*a*a*b` is
 * cubic. With `java.util.regex` on JDK 17, its match against 1,000 `a` and a `!` took 554 ms. An input at the cap is
 * about eight times as long, and by the cubic growth its match would take about five minutes.
 */
internal const val MAX_MATCH_INPUT_LENGTH = 8 * 1024

/**
 * The test of a value against the predicate of a refinement, and the words of a violation. The evaluator calls it for a
 * value of the configuration, and the registry build for a default of the schema, through [DefaultLiteral] for the
 * test. The value is an [EffectivePrimitive] of the kind of the base, since each caller checks it against the base
 * primitive first.
 *
 * The checker compiles no pattern. The registry build compiles each into [ResolvedMatches.compiled], and reports one
 * that does not compile.
 */
internal object RefinementChecker {

    fun satisfies(value: EffectiveValue, predicate: ResolvedPredicate): Boolean {
        if (value !is EffectivePrimitive) return false
        return when (predicate) {
            is ResolvedComparison -> checkComparison(value, predicate)
            is ResolvedRangeMembership -> checkRangeMembership(value, predicate)
            is ResolvedSetMembership -> checkSetMembership(value, predicate)
            is ResolvedMatches -> checkMatches(value, predicate)
        }
    }

    private fun checkComparison(value: EffectivePrimitive, p: ResolvedComparison): Boolean {
        val lhs = subjectValue(value, p.subject) ?: return false
        return compareLiterals(lhs, p.value, p.op)
    }

    private fun checkRangeMembership(value: EffectivePrimitive, p: ResolvedRangeMembership): Boolean {
        val lhs = subjectValue(value, p.subject) ?: return false
        return compareLiterals(lhs, p.lo, ResolvedComparisonOp.GE) &&
            compareLiterals(lhs, p.hi, ResolvedComparisonOp.LE)
    }

    private fun checkSetMembership(value: EffectivePrimitive, p: ResolvedSetMembership): Boolean {
        val lhs = primitiveAsLiteral(value)
        return p.values.any { rhs -> lhs == rhs }
    }

    private fun checkMatches(value: EffectivePrimitive, p: ResolvedMatches): Boolean {
        val str = (value.value as? PrimitiveValue.Str)?.v ?: return false
        if (str.length > MAX_MATCH_INPUT_LENGTH) return false
        return p.compiled.matches(str)
    }

    private fun subjectValue(
        value: EffectivePrimitive,
        subject: ResolvedPredicateSubject,
    ): ResolvedLiteral? = when (subject) {
        ResolvedPredicateSubject.Value -> primitiveAsLiteral(value)
        ResolvedPredicateSubject.Length -> when (val v = value.value) {
            is PrimitiveValue.Str -> ResolvedIntLiteral(v.v.length.toLong())
            else -> null // the registry build rejects `length` on a base that is not `String`
        }
    }

    private fun primitiveAsLiteral(value: EffectivePrimitive): ResolvedLiteral = when (val v = value.value) {
        is PrimitiveValue.Bool -> ResolvedBoolLiteral(v.v)
        is PrimitiveValue.Int -> ResolvedIntLiteral(v.v)
        is PrimitiveValue.Float -> ResolvedFloatLiteral(v.v)
        is PrimitiveValue.Str -> ResolvedStringLiteral(v.v)
        is PrimitiveValue.Sym -> ResolvedSymbolLiteral(v.v)
    }

    private fun compareLiterals(
        lhs: ResolvedLiteral,
        rhs: ResolvedLiteral,
        op: ResolvedComparisonOp,
    ): Boolean {
        val cmp: Int = when {
            lhs is ResolvedIntLiteral && rhs is ResolvedIntLiteral -> lhs.value.compareTo(rhs.value)
            lhs is ResolvedFloatLiteral && rhs is ResolvedFloatLiteral -> lhs.value.compareTo(rhs.value)
            lhs is ResolvedStringLiteral && rhs is ResolvedStringLiteral -> lhs.value.compareTo(rhs.value)
            lhs is ResolvedSymbolLiteral && rhs is ResolvedSymbolLiteral -> lhs.value.compareTo(rhs.value)
            lhs is ResolvedBoolLiteral && rhs is ResolvedBoolLiteral -> lhs.value.compareTo(rhs.value)
            else -> return false
        }
        return when (op) {
            ResolvedComparisonOp.EQ -> cmp == 0
            ResolvedComparisonOp.NEQ -> cmp != 0
            ResolvedComparisonOp.LT -> cmp < 0
            ResolvedComparisonOp.LE -> cmp <= 0
            ResolvedComparisonOp.GT -> cmp > 0
            ResolvedComparisonOp.GE -> cmp >= 0
        }
    }

    /**
     * The candidates of the "did you mean" suffix of a violation of [predicate] by [value], as literals of the source.
     * [violationMessage] writes them in its suffix, and they fill the [xdl.eval.DiagnosticData.Suggestions] of the
     * diagnostic ([xdl.eval.DiagnosticCodes.C_DID_YOU_MEAN]). Two predicates have candidates:
     *
     * - a range on the value, whose candidate is the bound nearest to a value outside it. A range on the length has
     *   none, since the text to replace is the string and not its length;
     * - a set, whose candidates are the members that [DidYouMean] finds closest to the value.
     */
    fun suggestionNames(value: EffectiveValue, predicate: ResolvedPredicate): List<String> {
        if (value !is EffectivePrimitive) return emptyList()
        return when (predicate) {
            is ResolvedRangeMembership -> rangeBoundSuggestionNames(value, predicate)
            is ResolvedSetMembership -> setMembershipSuggestionNames(value, predicate)
            else -> emptyList()
        }
    }

    private fun suggestion(value: EffectiveValue, predicate: ResolvedPredicate): String? =
        DidYouMean.formatSuffix(suggestionNames(value, predicate))

    /**
     * The message of a violation of [refinement] by [value], such as
     * `value does not satisfy refinement 'Port': expected it in 1..65535; did you mean '65535'?`. [headline] names the
     * value, such as `default value` for a default of the schema.
     */
    fun violationMessage(
        value: EffectiveValue,
        refinement: ResolvedRefinement,
        headline: String = "value",
    ): String =
        "$headline does not satisfy refinement '${refinement.aliasName.last}': " +
            describe(refinement.predicate) +
            (suggestion(value, refinement.predicate) ?: "")

    private fun rangeBoundSuggestionNames(
        value: EffectivePrimitive,
        p: ResolvedRangeMembership,
    ): List<String> {
        if (p.subject != ResolvedPredicateSubject.Value) return emptyList()
        val lhs = primitiveAsLiteral(value)
        val nearest: ResolvedLiteral = when {
            !compareLiterals(lhs, p.lo, ResolvedComparisonOp.GE) -> p.lo
            !compareLiterals(lhs, p.hi, ResolvedComparisonOp.LE) -> p.hi
            else -> return emptyList()
        }
        return listOf(literalText(nearest))
    }

    private fun setMembershipSuggestionNames(
        value: EffectivePrimitive,
        p: ResolvedSetMembership,
    ): List<String> {
        val unknownBody = literalBody(primitiveAsLiteral(value))
        val bodyToLiteral = mutableMapOf<String, ResolvedLiteral>()
        for (i in p.values.indices) {
            val lit = p.values[i]
            bodyToLiteral.getOrPut(literalBody(lit)) { lit }
        }
        // `DidYouMean` compares the bodies, with no `:` of a symbol and no quotes of a string. A suggestion is the
        // literal of its body, so that it is text that parses.
        return DidYouMean.suggestNames(unknownBody, bodyToLiteral.keys)
            .map { body -> literalText(bodyToLiteral.getValue(body)) }
    }

    private fun literalBody(lit: ResolvedLiteral): String = renderResolvedLiteralBody(lit)

    fun describe(p: ResolvedPredicate): String = when (p) {
        is ResolvedComparison -> "expected ${subjectText(p.subject)} ${p.op.symbol} ${literalText(p.value)}"
        is ResolvedRangeMembership ->
            "expected ${subjectText(p.subject)} in ${literalText(p.lo)}..${literalText(p.hi)}"
        is ResolvedSetMembership ->
            "expected it in [${p.values.joinToString(", ") { literalText(it) }}]"
        is ResolvedMatches -> "expected it to match \"${p.pattern}\""
    }

    private fun subjectText(s: ResolvedPredicateSubject): String = when (s) {
        ResolvedPredicateSubject.Value -> "it"
        ResolvedPredicateSubject.Length -> "length"
    }

    private fun literalText(lit: ResolvedLiteral): String = renderResolvedLiteral(lit)
}
