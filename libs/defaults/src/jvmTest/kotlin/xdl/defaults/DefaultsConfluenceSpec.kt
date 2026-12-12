package xdl.defaults

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import xdl.data.ParseResult
import xdl.data.Parser
import xdl.eval.EffectiveDefaultsEntry
import xdl.eval.EffectiveList
import xdl.eval.EffectiveProperty
import xdl.eval.EvalScenarioLoader
import xdl.eval.Evaluator
import xdl.eval.RegistryBuildResult
import xdl.eval.ResolvedDefaultRule
import xdl.eval.ResolvedList
import xdl.eval.SchemaRegistry

private val CONFLUENCE_LAYER = LayerId("confluence")
private val CONFLUENCE_CONTRIBUTOR = ContributorId("confluence")
private val CONFLUENCE_LAYERS = Layers.single(CONFLUENCE_LAYER)

/**
 * The confluence of extraction and evaluation (`docs/specs/defaults-as-typed-data.md` §4.3), over every source of every
 * scenario of this module. [DefaultsComposer.extract] gives the rules of a document, and
 * [DefaultsComposer.buildEnvironment] resolves them. They equal the rules of the effective tree that an evaluation of
 * the document with [DefaultsComposer.ruleResolver] and no environment gives.
 *
 * The tree's rules are the elements of the direct properties of its root, since a `[default]`-typed property is a
 * direct property of a root (§3.3). Both sides sort the rules by offset, since they walk different structures. A
 * rule resolves to an equal [EffectiveDefaultsEntry] at each resolution, since the entry takes its head and its range
 * from the rule's AST node.
 */
class DefaultsConfluenceSpec : FunSpec({
    EvalScenarioLoader.loadAll().forEach { scenario ->
        test("${scenario.file}: ${scenario.name} — extract ≡ evaluate-then-read") {
            val build = SchemaRegistry.build(scenario.schemas)
            // A scenario whose registry does not build has no rule to compare.
            if (build !is RegistryBuildResult.Built) return@test
            val registry = build.registry

            val documents = listOfNotNull(
                scenario.config?.let { "config" to it },
                scenario.defaults?.let { "defaults" to it },
            ) + scenario.contributors.orEmpty().map { it.documentName to it.source }
            for ((documentName, source) in documents) {
                val parsed = Parser.parse(documentName, source)
                if (parsed !is ParseResult.Valid) continue // a document that does not parse has no rule
                val file = parsed.file

                val inputs = DefaultsComposer.extract(documentName, file, registry)
                val contributions = inputs.map {
                    Contribution(CONFLUENCE_LAYER, CONFLUENCE_CONTRIBUTOR, it.documentName, it.rules)
                }
                val extracted = DefaultsComposer
                    .buildEnvironment(contributions, CONFLUENCE_LAYERS, AuthorityOrder.NONE, registry)
                    .effectiveByRule.values
                    .sortedBy { it.loc }

                // The rules of the effective tree of the document, which can be partial.
                val result = Evaluator.evaluate(
                    registry, file, parsed.sourceMap,
                    defaultsRuleResolver = DefaultsComposer.ruleResolver,
                )
                val evaluated = result.definition?.record?.properties.orEmpty()
                    .flatMap(::defaultsRulesOf)
                    .sortedBy { it.loc }

                extracted shouldBe evaluated
            }
        }
    }
})

/** The rules of [property] when it is `[default]`-typed, or none. */
private fun defaultsRulesOf(property: EffectiveProperty): List<EffectiveDefaultsEntry> {
    val value = property.value
    if (value !is EffectiveList || (value.type as? ResolvedList)?.element != ResolvedDefaultRule) return emptyList()
    return value.elements.filterIsInstance<EffectiveDefaultsEntry>()
}
