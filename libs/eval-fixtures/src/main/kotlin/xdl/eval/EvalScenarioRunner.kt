package xdl.eval

import io.kotest.matchers.shouldBe
import xdl.data.ast.ConfigFile
import xdl.data.ParseResult as DataParseResult
import xdl.data.Parser as DataParser
import xdl.text.SourceMap as DataSourceMap

/**
 * The runner of a [golden scenario][EvalScenario] of the evaluator. It builds the registry, the [DefaultsEnvironment]
 * and the effective definition of a scenario. It compares their dumps and diagnostics with the text that the scenario
 * holds. It is public so that the modules that depend on this one run their scenarios with one runner and in one
 * golden format.
 *
 * The extraction of rules and the composition of defaults are not in `:xdl-eval`, and the runner takes them as hooks
 * ([CollectDefaults], [BuildDefaults] and [ResolveContributors]). This module depends on no module that implements
 * them. A module that the composition depends on can then use the runner with no dependency on the composition.
 */
object EvalScenarioRunner {

    /** See [EvalScenario.defaults]. */
    private const val DEFAULTS_DOCUMENT_NAME = "defaults"

    /**
     * The hook that builds the [DefaultsEnvironment] of a scenario's `defaults:` from the rules that [CollectDefaults]
     * extracted from it.
     */
    fun interface BuildDefaults {
        fun build(registry: SchemaRegistry, inputs: List<DefaultsInput>): DefaultsEnvironment
    }

    /**
     * The hook that extracts the rules of a scenario's parsed `defaults:` as [DefaultsInput]s. The runner gives it the
     * registry, since the extraction finds the `[default]`-typed properties by their types
     * (`docs/specs/defaults-as-typed-data.md` §4.2).
     */
    fun interface CollectDefaults {
        fun collect(documentName: String, file: ConfigFile, registry: SchemaRegistry): List<DefaultsInput>
    }

    /**
     * A contributor of [EvalScenario.contributors] as the runner passes it to [ResolveContributors]. Its properties
     * other than [parsedFile] are those of [EvalScenario.ContributorSource].
     */
    data class ContributorSpec(
        val documentName: String,
        val parsedFile: ConfigFile,
        val layer: String,
        val dependsOn: List<String>,
    )

    /**
     * The hook that composes the contributors of a scenario's `contributors:` into one [DefaultsEnvironment]. The
     * runner passes them in their order in the scenario.
     */
    fun interface ResolveContributors {
        fun resolve(registry: SchemaRegistry, contributors: List<ContributorSpec>): DefaultsEnvironment
    }

    /**
     * The hook that renders the [DefaultsEnvironment] of a scenario as text, which [run] compares with the scenario's
     * `resolution:` ([EvalScenario.resolution]).
     */
    fun interface RenderResolution {
        fun render(env: DefaultsEnvironment): String
    }

    /**
     * The hook that gives the [PresetResolver] of the evaluation of a scenario's configuration
     * (`docs/specs/presets-spec.md` §6).
     *
     * Deliberate: it is a hook, and not a [PresetResolver] that [run] takes. A caller can then build the resolver from
     * the composition of `contributors:` that its [ResolveContributors] makes during [run].
     * [ResolveContributors.resolve] returns only the [DefaultsEnvironment] of that composition. See [run] for the order
     * in which it calls the hooks.
     */
    fun interface PresetResolverHook {
        fun get(): PresetResolver
    }

    /**
     * The [DefaultsEnvironment] of a scenario, with the source map of each document it comes from, by document name.
     * The runner locates the diagnostics of the environment with these maps.
     */
    private class BuiltDefaults(
        val environment: DefaultsEnvironment,
        val sourceMaps: Map<String, DataSourceMap>,
    )

    /**
     * Runs [scenario] and compares what the run builds with what the scenario holds, with the matchers of kotest. It
     * builds the registry first. The steps that follow, the path of the run, depend on the expectation of the scenario
     * ([EvalScenario.Expectation]):
     *
     * - beside `buildErrors:`, it compares only the errors of the registry build;
     * - on every other path, it compares the warnings of the registry, then builds the [DefaultsEnvironment] and
     *   compares its warnings;
     * - beside `defaultsErrors:`, it then compares the errors of the environment, and nothing more;
     * - with no expectation, it requires an environment with no error, and compares `resolution:`;
     * - beside `definition:` and `evalErrors:`, it requires an environment with no error, and compares `resolution:`
     *   when the scenario has one. It then evaluates the configuration. It compares the warnings of the evaluation,
     *   then its definition, or its errors and the `partialDefinition:` when the scenario has one.
     *
     * Each hook has a default, with which a scenario composes no defaults. It passes [ruleResolver], and the resolver
     * that [presetResolver] gives, to [Evaluator.evaluate]. It calls each hook during the call, on the calling thread.
     * It calls [renderResolution] and [presetResolver] after it builds the environment.
     *
     * TODO: Pass no scenario that holds an expectation its path does not compare, or a key that the loader does not
     * read. Today [EvalScenarioLoader.loadFile] accepts both, for example `resolution:` beside `defaultsErrors:` and
     * the misspelled `defaultWarnings:`. It also reads an optional key that holds a value other than a string as
     * absent. The scenario then passes whatever the key holds.
     *
     * TODO: Locate each diagnostic in the source of the document it comes from. Today the runner finds the source map
     * of a diagnostic only by its document name. [EvalErrorFormatter.format] locates a diagnostic of the document
     * `config` in the configuration, whose source map is empty beside `buildErrors:` and `defaultsErrors:`. There, an
     * error at an offset above 0 in a schema or a contributor named `config` makes the runner throw an
     * [IllegalArgumentException]. A contributor or the `defaults:` source replaces the source map of an earlier
     * document with the same name. The runner locates an error of the evaluation only in a schema or in the
     * configuration. An error in a document of another name, such as a contributor, then throws an
     * [IllegalStateException].
     *
     * @throws AssertionError when a text that the path of [scenario] compares is not the text that [scenario] holds.
     * @throws IllegalStateException when [scenario] takes another path than its expectation names, lacks a key its
     * path reads, or has a source that does not parse.
     */
    fun run(
        scenario: EvalScenario,
        collectDefaults: CollectDefaults = CollectDefaults { _, _, _ -> emptyList() },
        buildDefaults: BuildDefaults = BuildDefaults { _, _ -> DefaultsEnvironment.EMPTY },
        ruleResolver: DefaultsRuleResolver? = null,
        resolveContributors: ResolveContributors = ResolveContributors { _, _ -> DefaultsEnvironment.EMPTY },
        renderResolution: RenderResolution = RenderResolution { "" },
        presetResolver: PresetResolverHook = PresetResolverHook { NoPresets },
    ) {
        val build = SchemaRegistry.build(scenario.schemas)
        val schemaSourceMaps = build.schemaSourceMaps

        when (build) {
            is RegistryBuildResult.Built -> {
                when (val expectation = scenario.expected) {
                    is EvalScenario.BuildErrors ->
                        error(
                            "scenario '${scenario.name}': expected registry build to fail (buildErrors), " +
                                "but it succeeded"
                        )
                    is EvalScenario.Definition,
                    is EvalScenario.EvalErrors,
                    is EvalScenario.DefaultsErrors -> {
                        verifyWarnings(scenario, build.registry.warnings(), schemaSourceMaps)
                        runEvaluation(
                            scenario, build.registry, schemaSourceMaps, expectation,
                            collectDefaults, buildDefaults, ruleResolver, resolveContributors, renderResolution,
                            presetResolver,
                        )
                    }
                    null -> {
                        verifyWarnings(scenario, build.registry.warnings(), schemaSourceMaps)
                        runResolutionOnly(
                            scenario, build.registry, schemaSourceMaps,
                            collectDefaults, buildDefaults, resolveContributors, renderResolution,
                        )
                    }
                }
            }
            is RegistryBuildResult.Errors -> when (val expectation = scenario.expected) {
                is EvalScenario.Definition ->
                    error("scenario '${scenario.name}': registry build failed unexpectedly: ${build.errors}")
                is EvalScenario.EvalErrors ->
                    error(
                        "scenario '${scenario.name}': expected evalErrors but registry build failed " +
                            "first: ${build.errors}"
                    )
                is EvalScenario.DefaultsErrors ->
                    error(
                        "scenario '${scenario.name}': expected defaultsErrors but registry build failed " +
                            "first: ${build.errors}"
                    )
                null ->
                    error("scenario '${scenario.name}': registry build failed unexpectedly: ${build.errors}")
                is EvalScenario.BuildErrors -> {
                    // A registry build reads no configuration. For a schema named `config`, see the `TODO` on document
                    // names in the doc comment of `run`.
                    val emptyConfigSourceMap = DataSourceMap.build("")
                    EvalErrorFormatter.format(build.errors, emptyConfigSourceMap, schemaSourceMaps) shouldBe expectation.text
                }
            }
        }
    }

    private fun verifyWarnings(
        scenario: EvalScenario,
        warnings: List<RegistryWarning>,
        schemaSourceMaps: Map<String, xdl.text.SourceMap>,
    ) {
        val expected = scenario.expectedWarnings ?: ""
        val actual = EvalErrorFormatter.formatWarnings(warnings, schemaSourceMaps)
        actual shouldBe expected
    }

    private fun verifyDefaultsWarnings(
        scenario: EvalScenario,
        warnings: List<RegistryWarning>,
        sourceMaps: Map<String, xdl.text.SourceMap>,
    ) {
        val expected = scenario.expectedDefaultsWarnings ?: ""
        val actual = if (warnings.isEmpty()) "" else EvalErrorFormatter.formatWarnings(warnings, sourceMaps)
        actual shouldBe expected
    }

    /**
     * The [BuiltDefaults] of [scenario], from its `defaults:` or its `contributors:`. [EvalScenarioLoader.loadFile]
     * allows at most one of the two.
     */
    private fun buildDefaultsEnvironment(
        scenario: EvalScenario,
        registry: SchemaRegistry,
        collectDefaults: CollectDefaults,
        buildDefaults: BuildDefaults,
        resolveContributors: ResolveContributors,
    ): BuiltDefaults = when {
        scenario.contributors != null -> {
            val sourceMaps = HashMap<String, DataSourceMap>()
            val specs = scenario.contributors.map { c ->
                val parsed = DataParser.parse(c.documentName, c.source)
                check(parsed is DataParseResult.Valid) {
                    "scenario '${scenario.name}': contributor '${c.documentName}' failed to parse: $parsed"
                }
                sourceMaps[c.documentName] = parsed.sourceMap
                ContributorSpec(c.documentName, parsed.file, c.layer, c.dependsOn)
            }
            BuiltDefaults(resolveContributors.resolve(registry, specs), sourceMaps)
        }
        scenario.defaults != null -> {
            val parsedDefaults = DataParser.parse(DEFAULTS_DOCUMENT_NAME, scenario.defaults)
            check(parsedDefaults is DataParseResult.Valid) {
                "scenario '${scenario.name}': defaults failed to parse: $parsedDefaults"
            }
            val inputs = collectDefaults.collect(DEFAULTS_DOCUMENT_NAME, parsedDefaults.file, registry)
            BuiltDefaults(
                buildDefaults.build(registry, inputs),
                mapOf(DEFAULTS_DOCUMENT_NAME to parsedDefaults.sourceMap),
            )
        }
        else -> BuiltDefaults(DefaultsEnvironment.EMPTY, emptyMap())
    }

    /** Checks [scenario], whose [EvalScenario.expected] is null. */
    private fun runResolutionOnly(
        scenario: EvalScenario,
        registry: SchemaRegistry,
        schemaSourceMaps: Map<String, xdl.text.SourceMap>,
        collectDefaults: CollectDefaults,
        buildDefaults: BuildDefaults,
        resolveContributors: ResolveContributors,
        renderResolution: RenderResolution,
    ) {
        val built = buildDefaultsEnvironment(scenario, registry, collectDefaults, buildDefaults, resolveContributors)
        val maps = schemaSourceMaps + built.sourceMaps

        verifyDefaultsWarnings(scenario, built.environment.warnings, maps)

        check(built.environment.errors.isEmpty()) {
            "scenario '${scenario.name}': unexpected DefaultsEnvironment errors: ${built.environment.errors}"
        }

        check(scenario.resolution != null) {
            "scenario '${scenario.name}': a resolution-only scenario (no 'definition'/'evalErrors') must specify 'resolution'"
        }
        renderResolution.render(built.environment) shouldBe scenario.resolution
    }

    private fun runEvaluation(
        scenario: EvalScenario,
        registry: SchemaRegistry,
        schemaSourceMaps: Map<String, xdl.text.SourceMap>,
        expectation: EvalScenario.Expectation,
        collectDefaults: CollectDefaults,
        buildDefaults: BuildDefaults,
        ruleResolver: DefaultsRuleResolver?,
        resolveContributors: ResolveContributors,
        renderResolution: RenderResolution,
        presetResolver: PresetResolverHook,
    ) {
        val built = buildDefaultsEnvironment(scenario, registry, collectDefaults, buildDefaults, resolveContributors)
        val environment = built.environment
        val maps = schemaSourceMaps + built.sourceMaps

        verifyDefaultsWarnings(scenario, environment.warnings, maps)

        if (expectation is EvalScenario.DefaultsErrors) {
            check(scenario.defaults != null || scenario.contributors != null) {
                "scenario '${scenario.name}': defaultsErrors requires a 'defaults' or 'contributors' source"
            }
            check(environment.errors.isNotEmpty()) {
                "scenario '${scenario.name}': expected DefaultsEnvironment build to fail, but it succeeded"
            }
            EvalErrorFormatter.format(environment.errors, DataSourceMap.build(""), maps) shouldBe expectation.text
            return
        }

        check(environment.errors.isEmpty()) {
            "scenario '${scenario.name}': unexpected DefaultsEnvironment errors: ${environment.errors}"
        }

        if (scenario.resolution != null) {
            renderResolution.render(environment) shouldBe scenario.resolution
        }

        val config = checkNotNull(scenario.config) {
            "scenario '${scenario.name}': '${expectation::class.simpleName}' expectation requires 'config'"
        }
        val parsed = DataParser.parse("config", config)
        check(parsed is DataParseResult.Valid) {
            "scenario '${scenario.name}': config failed to parse: $parsed"
        }

        val result = Evaluator.evaluate(
            registry, parsed.file, parsed.sourceMap, environment,
            defaultsRuleResolver = ruleResolver,
            presetResolver = presetResolver.get(),
        )

        // The runner compares the warnings beside `evalErrors:` too, since an evaluation that has errors can have
        // warnings.
        val expectedConfigWarnings = scenario.expectedConfigWarnings ?: ""
        val actualConfigWarnings =
            if (result.warnings.isEmpty()) "" else EvalErrorFormatter.formatConfigWarnings(result.warnings, parsed.sourceMap, maps)
        actualConfigWarnings shouldBe expectedConfigWarnings

        when (expectation) {
            is EvalScenario.Definition -> {
                val definition = result.definition
                check(result.errors.isEmpty() && definition != null) {
                    "scenario '${scenario.name}': expected a valid evaluation, got: $result"
                }
                EffectiveDefinitionDumper.dump(definition) shouldBe expectation.dump
            }
            is EvalScenario.EvalErrors -> {
                check(result.errors.isNotEmpty()) {
                    "scenario '${scenario.name}': expected an invalid evaluation, got: $result"
                }
                EvalErrorFormatter.format(result.errors, parsed.sourceMap, schemaSourceMaps) shouldBe expectation.text
                if (expectation.partialDefinition != null) {
                    val definition = result.definition
                    check(definition != null) {
                        "scenario '${scenario.name}': expected a partial EffectiveDefinition, got null"
                    }
                    EffectiveDefinitionDumper.dump(definition) shouldBe expectation.partialDefinition
                }
            }
            is EvalScenario.BuildErrors ->
                error("scenario '${scenario.name}': BuildErrors expectation reached evaluation path")
            is EvalScenario.DefaultsErrors ->
                error("scenario '${scenario.name}': DefaultsErrors expectation reached evaluation path")
        }
    }
}
