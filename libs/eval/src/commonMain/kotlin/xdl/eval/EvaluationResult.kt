package xdl.eval

import xdl.annotations.StableContract

@StableContract
data class EvaluationResult(
    /**
     * What the evaluator could build, also when [errors] is not empty. The evaluator leaves a property or an element
     * with an error out of it, and a poisoned leaf is a poison node in it. In a partial definition, a caller can still
     * find the body around a cursor.
     *
     * It is null only when the evaluator finds no root for the top-level body:
     *
     * - for an empty configuration, or several top-level bodies;
     * - for a head that is an unknown block name, a block name that several roots share, or a compound head;
     * - for a head that invokes a poisoned preset, or a preset that is not root-headed.
     */
    val definition: EffectiveDefinition?,
    val errors: List<EvalError>,
    /**
     * The W-class warnings of the evaluation (`docs/specs/composable-defaults-spec.md` §4), such as
     * `W-COMPOSE-NONEMPTY-EMPTY-SEED`.
     */
    val warnings: List<EvalWarning> = emptyList(),
)

/**
 * A warning of one evaluation, located in its configuration (a W-class diagnostic), such as a composed value that is
 * not empty after an empty seed. The warnings of a set of schemas, and of the composition of defaults over them, are
 * [RegistryWarning]s. It has the shape of [RegistryWarning] and [EvalError], so that [EvalErrorFormatter] formats it as
 * it formats them.
 */
data class EvalWarning(
    val loc: Int,
    val documentName: String,
    val message: String,
    /** The exclusive end of the range; see [EvalError.endLoc]. */
    val endLoc: Int = loc,
    /** The code of the warning ([DiagnosticCodes]). */
    val code: String? = null,
    /** The locations of the contributors the message names; see [EvalError.related]. */
    val related: List<RelatedLocation> = emptyList(),
)
