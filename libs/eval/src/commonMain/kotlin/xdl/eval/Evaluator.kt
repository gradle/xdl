package xdl.eval

import xdl.annotations.StableContract
import xdl.text.SourceMap
import xdl.data.ast.ConfigFile
import xdl.eval.internal.EvaluatorImpl

/**
 * The evaluator of a configuration against a [SchemaRegistry]. Concurrent calls can share one registry, since each
 * call runs on an evaluator instance of its own and only reads the registry (`docs/specs/schema-registry.md` §7.1).
 */
@StableContract
object Evaluator {
    /**
     * The evaluation of [configFile] against [registry], with the [defaults] that apply to it. [defaultsRuleResolver]
     * gives each quoted rule of the configuration its [EffectiveDefaultsEntry]. Without one, the evaluator leaves a
     * quoted rule out of the effective tree. [presetResolver] resolves a head that names no schema declaration against
     * the presets (`docs/specs/presets-spec.md` §6.1). A mistake of the configuration is a located error of the result
     * ([EvaluationResult.errors]).
     *
     * A caller applies the bootstrap-ordering restriction of `docs/specs/presets-spec.md` §6.2 by passing no
     * [presetResolver]. The evaluator does not read [sourceMap]. A diagnostic carries offsets, which its consumer
     * resolves with the source map it holds.
     *
     * Deliberate: a mistake of the configuration is not an exception, which would end the call at the first mistake
     * with no result. The result holds each located error that the evaluation finds, and a partial
     * [definition][EvaluationResult.definition] that the caller can still read.
     */
    fun evaluate(
        registry: SchemaRegistry,
        configFile: ConfigFile,
        sourceMap: SourceMap,
        defaults: DefaultsEnvironment = DefaultsEnvironment.EMPTY,
        defaultsRuleResolver: DefaultsRuleResolver? = null,
        presetResolver: PresetResolver = NoPresets,
    ): EvaluationResult = EvaluatorImpl(registry, configFile, defaults, defaultsRuleResolver, presetResolver).evaluate()

    /**
     * The [evaluate] of [configFile] for a first pass, in which [registry] does not hold every schema that the
     * configuration uses yet (`platforms/dsl/docs/xdl/gradle-scripting-language.md` §4.3). [only] names the properties
     * of the root body that the pass evaluates:
     *
     * - The pass evaluates a property in [only] in full, its nested bodies included, so that it reports an error inside
     *   the property.
     * - The pass skips a declared property outside [only], and does not check it for a missing required property. A
     *   default of the second pass can supply its required properties.
     * - The pass does not report an unknown name outside [only]. It can be the block of a schema that a later pass
     *   adds.
     *
     * Deliberate: no default materializes a record, an extension or a union branch in this pass. A materialized body
     * could report a missing required property that the second pass supplies. The first pass would then fail on a
     * configuration that the second pass accepts.
     */
    fun evaluateSelectingNested(
        registry: SchemaRegistry,
        configFile: ConfigFile,
        sourceMap: SourceMap,
        only: Set<String>,
        defaults: DefaultsEnvironment = DefaultsEnvironment.EMPTY,
        defaultsRuleResolver: DefaultsRuleResolver? = null,
        presetResolver: PresetResolver = NoPresets,
    ): EvaluationResult = EvaluatorImpl(registry, configFile, defaults, defaultsRuleResolver, presetResolver).evaluate(only)

    /**
     * A [BodyEvaluator] over [registry], which evaluates a quoted rule body against the declared types of its target
     * scope. No defaults apply in the body, except the layer of a preset that it invokes, which [presetResolver]
     * resolves (`docs/specs/presets-spec.md` §14).
     *
     * An ambient rule body takes [NoPresets], so a preset name in it is the ordinary error of an unknown name
     * (`docs/specs/presets-spec.md` §14). A named rule body takes a resolver of the earlier presets in the
     * order of composition, so that one preset can invoke another.
     */
    fun bodyEvaluator(registry: SchemaRegistry, presetResolver: PresetResolver = NoPresets): BodyEvaluator =
        EvaluatorImpl(registry, ConfigFile(emptyList(), 0, 0), DefaultsEnvironment.EMPTY, presetResolver = presetResolver)
}
