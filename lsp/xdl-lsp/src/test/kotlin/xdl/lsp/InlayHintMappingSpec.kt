package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import xdl.data.ParseResult as DataParseResult
import xdl.data.Parser as DataParser
import xdl.defaults.DefaultsComposer
import xdl.eval.CleanMapEntry
import xdl.eval.CompositionElement
import xdl.eval.CompositionOp
import xdl.eval.CompositionOrigin
import xdl.eval.DefaultsEnvironment
import xdl.eval.EffectiveComposedList
import xdl.eval.EffectiveComposedMap
import xdl.eval.EffectivePrimitive
import xdl.eval.EffectiveProperty
import xdl.eval.ElementProvenance
import xdl.eval.Evaluator
import xdl.eval.PoisonContributor
import xdl.eval.PoisonedMapEntry
import xdl.eval.PrimitiveValue
import xdl.eval.Provenance
import xdl.eval.ResolvedList
import xdl.eval.ResolvedMap
import xdl.lsp.support.ExpectedInlayHint
import xdl.lsp.support.LspDoc
import xdl.lsp.support.LspScenarioLoader
import xdl.lsp.support.buildIndex
import xdl.lsp.support.buildRegistry

/**
 * The inlay hints of [InlayHintProvider] over the golden scenarios of the language server (`lsp-scenarios/`) that
 * have expected hints, and over trees with a hand-built property.
 */
class InlayHintMappingSpec : FunSpec({
    LspScenarioLoader.loadAll()
        .filter { it.inlayHints != null }
        .forEach { scenario ->
            test("${scenario.file}: ${scenario.name}") {
                val xdlsDocs = scenario.docs.filter { it.uri.endsWith(".xdls") }
                val xdlDoc = scenario.docs.first { it.uri.endsWith(".xdl") }
                val registry = buildRegistry(xdlsDocs)
                val index = buildIndex(xdlsDocs)
                // The scenario's `defaults:` source, when it has one, gives the defaults environment of the evaluation,
                // so that the hints show a `UserDefault` provenance.
                val defaults = scenario.defaults?.let { src ->
                    val pd = DataParser.parse("defaults", src)
                    check(pd is DataParseResult.Valid) {
                        "scenario '${scenario.name}': defaults source must parse cleanly"
                    }
                    DefaultsComposer.resolve(registry, DefaultsComposer.extract("defaults", pd.file, registry), "settings").environment
                } ?: DefaultsEnvironment.EMPTY
                val parsed = DataParser.parse(xdlDoc.uri, xdlDoc.text)
                check(parsed is DataParseResult.Valid) {
                    "scenario '${scenario.name}': xdl doc must parse cleanly"
                }
                val definition = Evaluator.evaluate(
                    registry, parsed.file, parsed.sourceMap, defaults,
                    defaultsRuleResolver = DefaultsComposer.ruleResolver,
                ).definition
                checkNotNull(definition) {
                    "scenario '${scenario.name}': evaluator must return a non-null definition"
                }

                val cfg = scenario.inlayHints!!
                val hints = InlayHintProvider.compute(
                    definition, parsed.sourceMap, registry, index, registry, cfg.classes,
                )
                val actual = hints.map { h ->
                    ExpectedInlayHint(
                        uri = xdlDoc.uri,
                        line = h.position.line,
                        character = h.position.character,
                        label = labelText(h),
                        kind = h.kind,
                    )
                }
                actual shouldBe cfg.expected
            }
        }

    context("hand-built trees") {
        // A poisoned map entry, and origins in several documents, take two contributors that do not depend on each
        // other. The `defaults:` source of a scenario gives one contributor, so each test builds its property by hand
        // into the tree of an evaluation.

        fun trivialDefinition(): Pair<xdl.eval.EffectiveDefinition, xdl.text.SourceMap> {
            val registry = buildRegistry(listOf(LspDoc("file:///s.xdls", "root T {\n  t {\n    name: String\n  }\n}\n")))
            val config = "t {\n  name \"x\"\n}\n"
            val parsed = DataParser.parse("file:///app.xdl", config)
            check(parsed is DataParseResult.Valid)
            val def = Evaluator.evaluate(registry, parsed.file, parsed.sourceMap).definition!!
            return def to parsed.sourceMap
        }

        test("composed-property chip shows ⚠ when a surviving poison remains below a written property") {
            val (def, sm) = trivialDefinition()
            val strType = def.record.properties.first { it.name == "name" }.type
            val mapType = ResolvedMap(strType, strType)
            val cleanEntry = CleanMapEntry(
                EffectivePrimitive(PrimitiveValue.Str("kotlin"), strType, -1, -1),
                EffectivePrimitive(PrimitiveValue.Str("1.9"), strType, -1, -1),
                ElementProvenance(CompositionOrigin.Config, CompositionOp.PUT),
            )
            val poisonedEntry = PoisonedMapEntry(
                EffectivePrimitive(PrimitiveValue.Str("groovy"), strType, -1, -1),
                listOf(PoisonContributor("plugin-a = \"4.0\""), PoisonContributor("plugin-b = \"5.0\"")),
                "incomparable — neither depends on the other",
            )
            val composed = EffectiveComposedMap(entries = listOf(poisonedEntry, cleanEntry), removed = emptyList(), type = mapType, loc = -1, endLoc = -1)
            val prop = EffectiveProperty("versions", mapType, composed, Provenance.Composed, nameLoc = 6, nameEndLoc = 10)
            val doctored = def.copy(record = def.record.copy(properties = listOf(prop)))

            val hints = InlayHintProvider.compute(
                doctored, sm, buildRegistry(emptyList()), SchemaIndex.build(emptyList()), buildRegistry(emptyList()),
                setOf(InlayHintProvider.Class.Composition),
            )
            hints shouldHaveSize 1
            labelText(hints.first()) shouldBe "⊕1 ⚠"
        }

        test("defaults class renders an absent composed property compactly, with the composed-property chip's own origin count") {
            val (def, sm) = trivialDefinition()
            val strType = def.record.properties.first { it.name == "name" }.type
            val listType = ResolvedList(strType)
            val composed = EffectiveComposedList(
                elements = listOf(
                    CompositionElement(
                        EffectivePrimitive(PrimitiveValue.Str("a"), strType, -1, -1),
                        ElementProvenance(CompositionOrigin.Contribution("plugin-a", "plugin", 0), CompositionOp.APPEND),
                    ),
                    CompositionElement(
                        EffectivePrimitive(PrimitiveValue.Str("b"), strType, -1, -1),
                        ElementProvenance(CompositionOrigin.Contribution("plugin-b", "plugin", 0), CompositionOp.APPEND),
                    ),
                ),
                removed = emptyList(),
                type = listType,
                loc = -1,
                endLoc = -1,
            )
            val prop = EffectiveProperty("args", listType, composed, Provenance.Composed, nameLoc = -1, nameEndLoc = -1)
            val doctored = def.copy(record = def.record.copy(properties = listOf(prop)))

            val hints = InlayHintProvider.compute(
                doctored, sm, buildRegistry(emptyList()), SchemaIndex.build(emptyList()), buildRegistry(emptyList()),
                setOf(InlayHintProvider.Class.Defaults),
            )
            hints shouldHaveSize 1
            labelText(hints.first()) shouldBe "args ⊕2 defaults"
        }
    }
})

private fun labelText(h: org.eclipse.lsp4j.InlayHint): String =
    if (h.label.isLeft) h.label.left else h.label.right.joinToString("") { it.value }
