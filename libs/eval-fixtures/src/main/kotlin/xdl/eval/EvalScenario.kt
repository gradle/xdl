package xdl.eval

/**
 * A golden scenario of the evaluator: schemas, a configuration and the sources of its defaults, with the text that each
 * step must give. [EvalScenarioLoader] reads it from a YAML file. [EvalScenarioRunner.run] runs it, and its doc
 * comment gives the texts that each path of a scenario compares.
 *
 * An expected dump has the form of [EffectiveDefinitionDumper], and an expected text of diagnostics the form of
 * [EvalErrorFormatter].
 */
data class EvalScenario(
    /** The name of the YAML file of the scenario. */
    val file: String,
    val name: String,
    val schemas: List<NamedSchema>,
    /**
     * The configuration to evaluate, which may be null when [expected] is null. The runner locates its diagnostics in
     * the document `config`.
     */
    val config: String?,
    /** The expectation of the scenario, or null when [resolution] and warnings are its only expectations. */
    val expected: Expectation?,
    /** The text of the warnings of the registry ([SchemaRegistry.warnings]), or null when the scenario has none. */
    val expectedWarnings: String? = null,
    /**
     * A configuration source whose `[default]`-typed rules give the [DefaultsEnvironment] that the runner evaluates
     * [config] against. The runner locates its diagnostics in the document `defaults`.
     */
    val defaults: String? = null,
    /** The text of [DefaultsEnvironment.warnings], or null when the scenario has none. */
    val expectedDefaultsWarnings: String? = null,
    /**
     * The contributors that the [EvalScenarioRunner.ResolveContributors] hook composes into the [DefaultsEnvironment]
     * that the runner evaluates [config] against.
     */
    val contributors: List<ContributorSource>? = null,
    /** The text that the [EvalScenarioRunner.RenderResolution] hook must give for the [DefaultsEnvironment]. */
    val resolution: String? = null,
    /** The text of the warnings of the evaluation ([EvaluationResult.warnings]), or null when the scenario has none. */
    val expectedConfigWarnings: String? = null,
) {
    /**
     * What the registry build, the [DefaultsEnvironment] and the evaluation of a scenario must give: a [Definition],
     * [BuildErrors], [DefaultsErrors] or [EvalErrors]. The path of the scenario in [EvalScenarioRunner.run] depends on
     * it.
     */
    sealed interface Expectation

    /**
     * The `definition:` of a valid scenario. The registry build, the [DefaultsEnvironment] and the evaluation have no
     * error, and [dump] is the dump of the effective definition.
     */
    data class Definition(val dump: String) : Expectation

    /** The `buildErrors:` of an invalid scenario. [text] is the text of the errors of the registry build. */
    data class BuildErrors(val text: String) : Expectation

    /**
     * The `defaultsErrors:` of an invalid scenario. The registry builds, and [text] is the text of
     * [DefaultsEnvironment.errors]. The runner evaluates no configuration.
     */
    data class DefaultsErrors(val text: String) : Expectation

    /**
     * The `evalErrors:` of an invalid scenario. The registry build and the [DefaultsEnvironment] have no error, and
     * [text] is the text of the errors of the evaluation. [partialDefinition], the `partialDefinition:`, is the dump
     * of the effective definition that the evaluation gives with its errors ([EvaluationResult.definition]). It is null
     * when the scenario does not compare it.
     */
    data class EvalErrors(val text: String, val partialDefinition: String? = null) : Expectation

    /**
     * A contributor of [EvalScenario.contributors], as a scenario holds it (`docs/specs/composable-defaults-spec.md`
     * §2).
     */
    data class ContributorSource(
        /** The name of the document in which the runner locates the diagnostics of [source]. */
        val documentName: String,
        /** A configuration whose `[default]`- or `[String: default]`-typed rules are the rules of the contributor. */
        val source: String,
        /**
         * The layer of the contributor, which the runner passes to the [EvalScenarioRunner.ResolveContributors] hook as
         * the scenario writes it.
         */
        val layer: String,
        /**
         * The [documentName]s of the contributors that this one depends on, for the authority order. The runner passes
         * them to the [EvalScenarioRunner.ResolveContributors] hook as the scenario writes them.
         */
        val dependsOn: List<String> = emptyList(),
    )
}
