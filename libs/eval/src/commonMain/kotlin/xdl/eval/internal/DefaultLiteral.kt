package xdl.eval.internal

import xdl.eval.EffectivePrimitive
import xdl.eval.ResolvedPrimitive
import xdl.eval.ResolvedRefinement
import xdl.eval.ResolvedType
import xdl.eval.ResolvedUnion
import xdl.schema.ast.LiteralValue

/**
 * The type that a default literal of a schema binds to. [RegistryBuilder] checks a default against its declared type
 * with it. [EvaluatorImpl] gives the same type to the value of a default that a configuration leaves out, so that the
 * two agree.
 *
 * A branch of a union accepts a literal as in a configuration (`branchAcceptsKind` in [EvaluatorImpl]). At most one
 * branch accepts a literal (`docs/specs/union-branches.md` §2.1). The `firstNotNullOfOrNull` of [bind] finds that
 * branch, and breaks no tie. A default is a primitive literal, which no container branch accepts.
 */
internal object DefaultLiteral {

    /**
     * Whether the kind of [literal] fits [type]. The registry reports a misfit of kind as a type mismatch, and a
     * predicate that refuses the literal as an error of its own.
     */
    fun kindMatches(literal: LiteralValue, type: ResolvedType): Boolean = when (type) {
        is ResolvedPrimitive -> type.kind == literal.primitiveKind
        is ResolvedUnion -> type.branches.any { kindMatches(literal, it) }
        is ResolvedRefinement -> kindMatches(literal, type.base)
        // A default is a primitive literal, the only default the schema parser accepts, and no other type accepts one.
        else -> false
    }

    /**
     * The leaf type, a [ResolvedPrimitive] or a [ResolvedRefinement], that [literal] binds to in [type], or null when
     * no branch accepts it. A refinement keeps its alias, as `applyRefinement` and `verifyRefinementBranch` in
     * [EvaluatorImpl] keep it for the same literal in a configuration.
     *
     * Deliberate: neither this function nor a caller unwraps a refinement to its [ResolvedRefinement.base]. A default
     * would then differ from the same literal written in a configuration. `valueEquals` reads the type, and so does a
     * reader of the tree, such as one that labels the branch of a union value.
     */
    fun bind(literal: LiteralValue, type: ResolvedType): ResolvedType? = when (type) {
        is ResolvedPrimitive -> type.takeIf { it.kind == literal.primitiveKind }
        is ResolvedUnion -> type.branches.firstNotNullOfOrNull { bind(literal, it) }
        is ResolvedRefinement ->
            type.takeIf {
                kindMatches(literal, it.base) &&
                    RefinementChecker.satisfies(effective(literal), it.predicate)
            }
        else -> null
    }

    /**
     * The first refinement in [type] whose base fits the kind of [literal]. When no branch accepts the literal and its
     * kind fits [type], the predicate of this refinement refused it, and the error names it.
     */
    fun firstKindCompatibleRefinement(literal: LiteralValue, type: ResolvedType): ResolvedRefinement? =
        when (type) {
            is ResolvedRefinement -> type.takeIf { kindMatches(literal, it.base) }
            is ResolvedUnion -> type.branches.firstNotNullOfOrNull { firstKindCompatibleRefinement(literal, it) }
            else -> null
        }

    fun effective(literal: LiteralValue): EffectivePrimitive =
        EffectivePrimitive(
            value = literal.toPrimitiveValue(),
            type = ResolvedPrimitive(literal.primitiveKind),
            loc = literal.loc, endLoc = literal.endLoc,
        )
}
