package xdl.eval

import xdl.data.ast.Value

/**
 * An evaluator of one value at a time against an expected type. The resolution of a rule evaluates the rule's body
 * with it, against the declared types of the rule's target scope (`docs/specs/defaults-as-typed-data.md` §0). No
 * defaults apply in the value, except the layer of a preset that it references (`docs/specs/presets-spec.md` §14).
 *
 * A handle comes from [Evaluator.bodyEvaluator]. The errors of [evaluateStandalone] and of the two extractions add up
 * in the handle until [takeErrors] drains them. One handle can serve every rule of a [DefaultsInput], and the caller
 * then drains the errors once at the end. A caller may also leave the errors of a handle undrained.
 *
 * A handle is not thread-safe. A caller takes a new one for each resolution and shares none, since evaluations run in
 * parallel and [DefaultsRuleResolver.resolve] takes handles during them.
 */
interface BodyEvaluator {
    /** The value that [value] evaluates to against [expected], or null on an error. Adds its errors to the handle. */
    fun evaluateStandalone(value: Value, expected: ResolvedType): EffectiveValue?

    /**
     * The errors added since the last call. Each has the document name of a configuration, `"config"`, which the
     * caller replaces with the name of the rule's document.
     */
    fun takeErrors(): List<EvalError>

    /**
     * The [ListDescriptor] of [value] in the body of a rule (`docs/specs/composable-defaults-spec.md` §4), or null on
     * an error. Adds its errors to the handle. A literal `[ … ]` is a `seed` (§0). `parseListOpRecord` in
     * `EvaluatorImpl` checks an op record `{ … }` here as in the configuration, and evaluates each payload against
     * [expected].
     *
     * The descriptor has [ListDescriptor.isConfigDescriptor] false, also when the evaluator extracts the nested
     * container value of a configuration's map with this function. The descriptor of a property of the configuration
     * comes from another extraction, which sets it true.
     */
    fun extractListDescriptor(value: Value, expected: ResolvedList): ListDescriptor?

    /** The same as [extractListDescriptor], for a map. */
    fun extractMapDescriptor(value: Value, expected: ResolvedMap): MapDescriptor?
}
