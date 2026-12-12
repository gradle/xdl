package xdl.eval

import xdl.annotations.StableContract

/**
 * An error located in a document. The registry build reports its errors, the R-class errors, in
 * [RegistryBuildResult.Errors]. An evaluation reports C-class errors in [EvaluationResult.errors], and so does the
 * build of a defaults environment when it reads the rules (`docs/specs/defaults-as-typed-data.md` §0).
 * [EvalErrorFormatter] writes errors as `file:line:column:message` lines.
 */
@StableContract
data class EvalError(
    val loc: Int,
    val documentName: String,
    val message: String,
    /**
     * The exclusive end of the range that the error covers. The default, [loc], gives a range of zero width. A producer
     * that has the span of the faulty text passes its end, so that the range covers the text and not one column.
     */
    val endLoc: Int = loc,
    /** The code of the error ([DiagnosticCodes]). */
    val code: String? = null,
    /**
     * One location for each contributor that the message of a poison names ([relatedLocations], and
     * `docs/specs/composable-defaults-spec.md` §14). For example, a location is the body of a conflicting default in
     * its document. It is empty for an error of another kind.
     */
    val related: List<RelatedLocation> = emptyList(),
    val data: DiagnosticData? = null,
)

/**
 * A location that a diagnostic relates to, such as the body of a conflicting default. Its document may differ from the
 * document of the diagnostic.
 */
data class RelatedLocation(
    val documentName: String,
    val loc: Int,
    val endLoc: Int,
    /** The label of the location ([relatedLocations]). */
    val message: String,
)

/**
 * One location for each of [contributors] whose document is known, with the label `conflicting default '<label>'`.
 * The producers of a poison diagnostic build their related locations here, so that the label and the skip are the same
 * for each. It skips a contributor with no document ([PoisonContributor.documentName]), since a user cannot open a
 * location with no document.
 */
fun relatedLocations(contributors: List<PoisonContributor>): List<RelatedLocation> =
    contributors.mapNotNull { c -> c.documentName?.let { RelatedLocation(it, c.loc, c.endLoc, "conflicting default '${c.label}'") } }
