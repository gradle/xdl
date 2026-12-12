package xdl.defaults

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import xdl.data.ParseResult
import xdl.data.Parser
import xdl.eval.CleanMapEntry
import xdl.eval.EffectiveComposedList
import xdl.eval.EffectiveComposedMap
import xdl.eval.EffectiveContainerContribution
import xdl.eval.EffectiveDefaultsEntry
import xdl.eval.EffectiveExtension
import xdl.eval.EffectiveList
import xdl.eval.EffectiveMap
import xdl.eval.EffectivePrimitive
import xdl.eval.EffectivePoison
import xdl.eval.EffectiveRecord
import xdl.eval.EffectiveValue
import xdl.eval.EvalScenarioLoader
import xdl.eval.Evaluator
import xdl.eval.RegistryBuildResult
import xdl.eval.SchemaRegistry

/**
 * The invariant of [EffectiveContainerContribution], that a contribution is a value only in the body of a rule, over
 * every scenario of this module. The test walks the effective tree of each configuration, and stops at the body of a
 * rule ([EffectiveDefaultsEntry]).
 */
class ContainerContributionReachabilitySpec : FunSpec({
    EvalScenarioLoader.loadAll().forEach { scenario ->
        test("${scenario.file}: ${scenario.name} — no unprojected contribution in the config tree") {
            val build = SchemaRegistry.build(scenario.schemas)
            if (build !is RegistryBuildResult.Built) return@test
            val source = scenario.config ?: return@test
            val parsed = Parser.parse("config", source)
            if (parsed !is ParseResult.Valid) return@test

            val definition = Evaluator.evaluate(
                build.registry, parsed.file, parsed.sourceMap,
                defaultsRuleResolver = DefaultsComposer.ruleResolver,
            ).definition ?: return@test

            val offenders = mutableListOf<String>()
            walkRecord(definition.record, "", offenders)
            offenders.shouldBeEmpty()
        }
    }
})

private fun walkRecord(record: EffectiveRecord, path: String, out: MutableList<String>) {
    for (p in record.properties) walkValue(p.value, "$path.${p.name}", out)
    for (e in record.activeExtensions) walkExtension(e, "$path.${e.blockName}", out)
}

private fun walkExtension(ext: EffectiveExtension, path: String, out: MutableList<String>) =
    walkRecord(ext.record, path, out)

private fun walkValue(value: EffectiveValue, path: String, out: MutableList<String>) {
    when (value) {
        is EffectiveContainerContribution -> out += path
        is EffectiveRecord -> walkRecord(value, path, out)
        is EffectiveList -> value.elements.forEachIndexed { i, v -> walkValue(v, "$path[$i]", out) }
        is EffectiveMap -> value.entries.forEach { walkValue(it.value, "$path[${it.key}]", out) }
        is EffectiveComposedList -> value.elements.forEachIndexed { i, e -> walkValue(e.value, "$path[$i]", out) }
        is EffectiveComposedMap -> value.entries.forEach {
            if (it is CleanMapEntry) walkValue(it.value, "$path[${it.key}]", out)
        }
        // The invariant does not cover the body of a rule; see `ContainerContributionReachabilitySpec`.
        is EffectiveDefaultsEntry -> {}
        is EffectivePrimitive, is EffectivePoison -> {}
    }
}
