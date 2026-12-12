package xdl.defaults

import io.kotest.core.spec.style.FunSpec
import xdl.eval.EvalScenarioLoader
import xdl.eval.EvalScenarioRunner
import xdl.eval.SchemaRegistry

/**
 * The layers of the contributors of a scenario, lowest first: the ladder of `docs/specs/composable-defaults-spec.md`
 * §2, without `schema` and `config`, which carry no rules.
 */
private val HARNESS_LAYERS = Layers.of(listOf("plugin", "settings", "project", "init").map { LayerId(it) })

/**
 * The layer at which the configuration of a scenario invokes presets (`docs/specs/presets-spec.md` §6.3). The
 * configuration stands for the build script of a project.
 */
private const val CONFIG_LAYER = "project"

/**
 * The golden scenarios of this module, run by [EvalScenarioRunner] with the composition of this module as its hooks.
 * [DefaultsComposer.extract] and [DefaultsComposer.resolve] build the environment of a scenario's `defaults:`, and
 * [resolveContributors] the environment of its `contributors:`. [DefaultsComposer.ruleResolver] resolves the rules that
 * a configuration holds, for its dump, and [GoldenResolutionDumper] writes the `resolution:`.
 *
 * [EvalScenarioLoader] reads the scenarios of the classpath directory `eval-scenarios/`, which only the test resources
 * of this module hold.
 */
class DefaultsGoldenSpec : FunSpec({
    EvalScenarioLoader.loadAll().forEach { scenario ->
        test("${scenario.file}: ${scenario.name}") {
            // The hook `resolveContributors` gives the runner only the environment, and keeps the resolution here for
            // `renderResolution` and `presetResolver`. The capture depends on the order and the thread of the calls of
            // the hooks; see `EvalScenarioRunner.run`.
            var resolution: DefaultsResolution? = null
            // The configuration is the project script, and its invocations take the contributor of the project layer.
            // It is the only contributor of that layer that the scenario declares, since a project layer has one
            // author in Gradle, or else the name of the layer, the default of `presetResolver`.
            val projectAuthor = scenario.contributors?.singleOrNull { it.layer == CONFIG_LAYER }?.documentName ?: CONFIG_LAYER
            EvalScenarioRunner.run(
                scenario,
                collectDefaults = { documentName, file, registry -> DefaultsComposer.extract(documentName, file, registry) },
                // The runner takes only the environment of a `defaults:` source, and no preset table: only the
                // `contributors:` of a scenario give it presets.
                buildDefaults = { registry, inputs -> DefaultsComposer.resolve(registry, inputs, "settings").environment },
                ruleResolver = DefaultsComposer.ruleResolver,
                resolveContributors = { registry, contributors ->
                    val r = resolveContributors(registry, contributors)
                    resolution = r
                    r.environment
                },
                renderResolution = { env -> GoldenResolutionDumper.render(env, resolution?.presets ?: PresetTable.EMPTY) },
                presetResolver = { resolution?.presetResolver(CONFIG_LAYER, ContributorId(projectAuthor)) ?: xdl.eval.NoPresets },
            )
        }
    }
})

/**
 * The resolution of [contributors], each at its layer, with its document name as its identity. Their `dependsOn`
 * lists are the edges of the authority order ([AuthorityOrder.reachability]). Each contributor gives its ambient rules
 * and its presets ([DefaultsComposer.contributionsFor]).
 */
private fun resolveContributors(
    registry: SchemaRegistry,
    contributors: List<EvalScenarioRunner.ContributorSpec>,
): DefaultsResolution {
    val dependsOn: Map<ContributorId, Set<ContributorId>> = contributors.associate { c ->
        ContributorId(c.documentName) to c.dependsOn.mapTo(LinkedHashSet()) { ContributorId(it) }
    }
    val authority = AuthorityOrder.reachability(dependsOn)
    val contributions = contributors.flatMap { c ->
        DefaultsComposer.contributionsFor(c.documentName, c.parsedFile, registry, LayerId(c.layer), ContributorId(c.documentName))
    }
    return DefaultsComposer.resolve(contributions, HARNESS_LAYERS, authority, registry)
}
