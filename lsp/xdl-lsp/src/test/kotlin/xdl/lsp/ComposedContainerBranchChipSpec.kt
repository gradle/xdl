package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import org.eclipse.lsp4j.InlayHint
import org.eclipse.lsp4j.InlayHintKind
import xdl.data.ParseResult as DataParseResult
import xdl.data.Parser as DataParser
import xdl.defaults.DefaultsComposer
import xdl.eval.CleanMapEntry
import xdl.eval.DefaultsEnvironment
import xdl.eval.EffectiveComposedList
import xdl.eval.EffectiveComposedMap
import xdl.eval.EffectiveDefinition
import xdl.eval.EffectiveList
import xdl.eval.EffectiveRecord
import xdl.eval.Evaluator
import xdl.lsp.support.LspDoc
import xdl.lsp.support.buildIndex
import xdl.lsp.support.buildRegistry

/**
 * The branch chip of [InlayHintProvider.Class.Branches] on the elements written in the configuration in a list or a map
 * that defaults compose. The walk reads only the elements and entries of the configuration
 * (`docs/specs/effective-view.md` §8.2).
 */
class ComposedContainerBranchChipSpec : FunSpec({

    /** The schema, with [depsType] as the declared type of `deps`. */
    fun schemaWith(depsType: String) = """
        root Settings {
          settings {
            defaults: [default]?
          }
        }
        type Small = Int where it < 100
        record A {
          a: Small
        }
        record B {
          b: Int
        }
        type U = A | B
        root T {
          t {
            deps: $depsType
          }
        }
    """.trimIndent() + "\n"

    val listSchema = schemaWith("[U]")
    val mapSchema = schemaWith("[String: U]")
    val nestedMapSchema = schemaWith("[String: [U]]")

    /**
     * The definition of [config], evaluated against [schema] with [defaults] when given, and the hints of [classes]
     * on it.
     */
    fun run(
        schema: String,
        config: String,
        defaults: String? = null,
        classes: Set<InlayHintProvider.Class> = setOf(InlayHintProvider.Class.Branches),
    ): Pair<EffectiveDefinition, List<InlayHint>> {
        val docs = listOf(LspDoc("file:///s.xdls", schema))
        val registry = buildRegistry(docs)
        val index = buildIndex(docs)
        val env = defaults?.let { src ->
            val pd = DataParser.parse("settings.gradle.xdl", src)
            check(pd is DataParseResult.Valid) { "defaults source must parse cleanly: $pd" }
            DefaultsComposer.resolve(
                registry,
                DefaultsComposer.extract("settings.gradle.xdl", pd.file, registry),
                "settings",
            ).environment
        } ?: DefaultsEnvironment.EMPTY
        val parsed = DataParser.parse("file:///app.xdl", config)
        check(parsed is DataParseResult.Valid) { "config must parse cleanly: $parsed" }
        val result = Evaluator.evaluate(
            registry, parsed.file, parsed.sourceMap, env,
            defaultsRuleResolver = DefaultsComposer.ruleResolver,
        )
        result.errors shouldBe emptyList()
        val definition = result.definition
        definition.shouldNotBeNull()
        return definition to
            InlayHintProvider.compute(definition, parsed.sourceMap, registry, index, registry, classes)
    }

    /** Each chip as `line:character label kind`. */
    fun digest(hints: List<InlayHint>): List<String> = hints.map { h ->
        val label = if (h.label.isLeft) h.label.left else h.label.right.joinToString("") { it.value }
        "${h.position.line}:${h.position.character} $label ${h.kind}"
    }

    val listConfig = "t {\n  deps [{ a 1 }, { b 2 }]\n}\n"
    val listDefaults = "settings {\n  defaults [\n    t { deps { append [{ a 9 }] } }\n  ]\n}\n"

    test("a composed list still names the branch of every config-written element") {
        val (definition, hints) = run(listSchema, listConfig, listDefaults)

        // The defaults make the list a fold.
        definition.record.properties.single { it.name == "deps" }.value
            .shouldBeInstanceOf<EffectiveComposedList>()

        // The chip of `{ a 1 }` is `A`, and the chip of `{ b 2 }` is `B`, each after its opening brace.
        digest(hints) shouldBe listOf(
            "1:9 A ${InlayHintKind.Type}",
            "1:18 B ${InlayHintKind.Type}",
        )
    }

    test("the defaults-sourced element contributes no chip in the config document") {
        val (_, hints) = run(listSchema, listConfig, listDefaults)

        // Three elements compose. The element that the defaults append has its ranges in `settings.gradle.xdl`.
        hints shouldHaveSize 2
    }

    test("composing changes nothing about the chips the same config already had") {
        val (plain, without) = run(listSchema, listConfig)
        val (_, with) = run(listSchema, listConfig, listDefaults)

        plain.record.properties.single { it.name == "deps" }.value.shouldBeInstanceOf<EffectiveList>()
        digest(with) shouldBe digest(without)
    }

    test("a composed map reaches a config-written element of a key's own nested fold") {
        // The key `y` is written in both documents, so its value is a fold of its own. The entry has no single origin,
        // and the walk reads the origins of the elements of the nested fold.
        val config = "t {\n  deps [\"y\": [{ b 2 }]]\n}\n"
        val defaults = "settings {\n  defaults [\n    t { deps { put [\"y\": { append [{ a 9 }] }] } }\n  ]\n}\n"
        val (definition, hints) = run(nestedMapSchema, config, defaults)

        val entry = definition.record.properties.single { it.name == "deps" }.value
            .shouldBeInstanceOf<EffectiveComposedMap>()
            .entries.single().shouldBeInstanceOf<CleanMapEntry>()
        entry.provenance shouldBe null
        entry.value.shouldBeInstanceOf<EffectiveComposedList>()

        digest(hints) shouldBe listOf("1:15 B ${InlayHintKind.Type}")
    }

    test("a composed map's merged record value is descended into, never itself annotated") {
        // A record value that the fold of a map merges has no `{` for a chip (`EffectiveRecord.nameLoc`). The walk
        // reaches its leaves, which keep their ranges.
        val config = "t {\n  deps [\"y\": { a 1 }]\n}\n"
        val defaults = "settings {\n  defaults [\n    t { deps { put [\"x\": { a 9 }] } }\n  ]\n}\n"

        run(mapSchema, config, defaults).second shouldHaveSize 0

        val (definition, refinements) = run(
            mapSchema, config, defaults, classes = setOf(InlayHintProvider.Class.Refinements),
        )
        definition.record.properties.single { it.name == "deps" }.value
            .shouldBeInstanceOf<EffectiveComposedMap>()
            .entries.first { (it as CleanMapEntry).value.let { v -> v is EffectiveRecord } }
        digest(refinements) shouldBe listOf("1:18 < 100 null")
    }
})
