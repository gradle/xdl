package xdl.defaults

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import xdl.data.ParseResult
import xdl.data.Parser
import xdl.data.ast.NamedBlock
import xdl.eval.DefaultsCell
import xdl.eval.DiagnosticCodes
import xdl.eval.EffectivePrimitive
import xdl.eval.ExtensibleScope
import xdl.eval.NamedSchema
import xdl.eval.PoisonedCell
import xdl.eval.PrimitiveValue
import xdl.eval.RegistryBuildResult
import xdl.eval.ResolvedDefault
import xdl.eval.SchemaRegistry

/**
 * The resolution of a scalar cell by [DefaultsComposer.buildEnvironment], over layers and authority orders that the
 * tests define (`docs/specs/defaults-as-typed-data.md` §0), and the labels of its poisons. In each contribution,
 * `level` is written on `Lib`, as `Component { level N }` or `lib { level N }`, so that every test reads one cell.
 */
class DefaultsEngineSpec : FunSpec({

    val registry = run {
        val build = SchemaRegistry.build(
            listOf(
                NamedSchema(
                    "s.xdls",
                    """
                    package demo
                    trait Component { level: Int? }
                    root Lib with Component {
                      lib {
                        name: String
                      }
                    }
                    root Host {
                      host {
                        defaults: [default]?
                      }
                    }
                    """.trimIndent(),
                )
            )
        )
        check(build is RegistryBuildResult.Built) { "registry build failed: $build" }
        build.registry
    }
    val lib: ExtensibleScope = registry.resolveRoot("lib")!!

    /** The rules of the `[default]` list of the `host { defaults [ … ] }` source [src]. */
    fun extractRules(documentName: String, src: String): List<NamedBlock> {
        val parsed = Parser.parse(documentName, src)
        check(parsed is ParseResult.Valid) { "config failed to parse: $parsed" }
        return DefaultsComposer.extract(documentName, parsed.file, registry).single().rules
    }

    /**
     * The `Component { level N }` contribution of [contributor] at [layer]. [pad] shifts the offsets of the source, so
     * that two contributors of one value write it at two positions.
     */
    fun forComponent(layer: String, contributor: String, level: Int, pad: String = ""): Contribution {
        val doc = "doc-$contributor"
        val rules = extractRules(
            doc,
            pad + """
                host {
                  defaults [
                    Component { level $level }
                  ]
                }
            """.trimIndent(),
        )
        return Contribution(LayerId(layer), ContributorId(contributor), doc, rules)
    }

    /** The `lib { level N }` contribution of [contributor] at [layer], whose rule is headed by the root `Lib`. */
    fun libRoot(layer: String, contributor: String, level: Int): Contribution {
        val doc = "doc-$contributor"
        val rules = extractRules(
            doc,
            """
                host {
                  defaults [
                    lib { level $level }
                  ]
                }
            """.trimIndent(),
        )
        return Contribution(LayerId(layer), ContributorId(contributor), doc, rules)
    }

    fun cell(contributions: List<Contribution>, layers: Layers, authority: AuthorityOrder): Pair<DefaultsCell?, Int> {
        val result = DefaultsComposer.buildEnvironment(contributions, layers, authority, registry)
        return result.environment.forScope(lib)["level"] to result.environment.warnings.size
    }

    fun levelOf(c: DefaultsCell?): Int =
        ((c as ResolvedDefault).value as EffectivePrimitive).value.let { (it as PrimitiveValue.Int).v.toInt() }

    test("layer-dominates: a higher layer's BROADER default beats a lower layer's more SPECIFIC one (D2 over D7)") {
        // The most specific rule, headed by the root, is written in the lower layer. The least specific,
        // headed by the trait, is written in the higher layer.
        val (c, warnings) = cell(
            listOf(
                libRoot("settings", "s", 2),
                forComponent("init", "i", 1),
            ),
            Layers.of(listOf(LayerId("settings"), LayerId("init"))), // init higher
            AuthorityOrder.NONE,
        )
        levelOf(c) shouldBe 1
        (c as ResolvedDefault).layer shouldBe "init"
        warnings shouldBe 0
    }

    test("agreement is free: incomparable contributors that agree resolve cleanly even at different offsets (D5)") {
        val (c, warnings) = cell(
            listOf(forComponent("p", "a", 5), forComponent("p", "b", 5, pad = "\n\n")),
            Layers.single(LayerId("p")),
            AuthorityOrder.NONE,
        )
        levelOf(c) shouldBe 5
        warnings shouldBe 0
    }

    test("incomparable contributors that disagree poison the cell") {
        val (c, warnings) = cell(
            listOf(forComponent("p", "a", 5), forComponent("p", "b", 7)),
            Layers.single(LayerId("p")),
            AuthorityOrder.NONE,
        )
        (c is PoisonedCell) shouldBe true
        warnings shouldBe 1
    }

    test("antichain reduction: a dominated contributor is dropped; a unique top wins") {
        val base = ContributorId("base")
        val a = ContributorId("a")
        val b = ContributorId("b")
        val d = ContributorId("d")
        // `a` and `b` each dominate `base`, and neither dominates the other. `d` dominates `a` and `b`.
        val authority = AuthorityOrder.reachability(
            mapOf(a to setOf(base), b to setOf(base), d to setOf(a, b)),
        )
        val (poisoned, w1) = cell(
            listOf(
                forComponent("p", "base", 1),
                forComponent("p", "a", 5),
                forComponent("p", "b", 7),
            ),
            Layers.single(LayerId("p")),
            authority,
        )
        (poisoned is PoisonedCell) shouldBe true
        w1 shouldBe 1

        val (clean, w2) = cell(
            listOf(
                forComponent("p", "base", 1),
                forComponent("p", "a", 5),
                forComponent("p", "b", 7),
                forComponent("p", "d", 9),
            ),
            Layers.single(LayerId("p")),
            authority,
        )
        levelOf(clean) shouldBe 9
        w2 shouldBe 0
    }

    test("partial diamond: a convention that depends on only one of two peers still poisons") {
        val base = ContributorId("base")
        val a = ContributorId("a")
        val b = ContributorId("b")
        val d = ContributorId("d")
        // `d` dominates `a` and `base`, and not `b`.
        val authority = AuthorityOrder.reachability(
            mapOf(a to setOf(base), b to setOf(base), d to setOf(a)),
        )
        val (c, warnings) = cell(
            listOf(
                forComponent("p", "base", 1),
                forComponent("p", "a", 5),
                forComponent("p", "b", 7),
                forComponent("p", "d", 9),
            ),
            Layers.single(LayerId("p")),
            authority,
        )
        (c is PoisonedCell) shouldBe true
        warnings shouldBe 1
    }

    test("a cross-contributor poison names the conflicting authors + their values and the dependency exit") {
        val result = DefaultsComposer.buildEnvironment(
            listOf(forComponent("p", "com.example:plugin-a:1.0", 5), forComponent("p", "com.example:plugin-b:1.0", 7)),
            Layers.single(LayerId("p")),
            AuthorityOrder.NONE, // incomparable peers
            registry,
        )
        val cell = result.environment.forScope(lib)["level"] as PoisonedCell
        cell.contributors.map { it.label } shouldBe listOf(
            "com.example:plugin-a:1.0 = 5",
            "com.example:plugin-b:1.0 = 7",
        )
        cell.detail shouldBe "(incomparable — neither depends on the other)"
        result.environment.warnings.single().message shouldBe
            "conflicting defaults for property 'level' on root 'Lib': " +
            "com.example:plugin-a:1.0 = 5 and com.example:plugin-b:1.0 = 7 (incomparable — neither depends on the other)"
        result.environment.warnings.single().code shouldBe DiagnosticCodes.W_DEFAULT_CONFLICT

        // See `docs/specs/composable-defaults-spec.md` §14 for the data of the diagnostic.
        cell.contributors.map { it.documentName } shouldBe listOf("doc-com.example:plugin-a:1.0", "doc-com.example:plugin-b:1.0")
        cell.contributors.forEach { (it.loc >= 0) shouldBe true }
        cell.contributors.forEach { (it.endLoc > it.loc) shouldBe true }

        cell.contributors.map { it.valueLiteral } shouldBe listOf("5", "7")
        val related = result.environment.warnings.single().related
        related.map { it.documentName } shouldBe listOf("doc-com.example:plugin-a:1.0", "doc-com.example:plugin-b:1.0")
        related.map { it.message } shouldBe listOf(
            "conflicting default 'com.example:plugin-a:1.0 = 5'",
            "conflicting default 'com.example:plugin-b:1.0 = 7'",
        )
        related.forEach { (it.loc >= 0) shouldBe true }
    }

    test("a same-source tie names the conflicting ENTRIES (the author is identical) + values") {
        val doc = "doc-settings"
        val rules = extractRules(
            doc,
            """
                host {
                  defaults [
                    Component { level 5 }
                    Component { level 7 }
                  ]
                }
            """.trimIndent(),
        )
        rules.size shouldBe 2
        val contribution = Contribution(LayerId("settings"), ContributorId("settings"), doc, rules)
        val result = DefaultsComposer.buildEnvironment(
            listOf(contribution), Layers.single(LayerId("settings")), AuthorityOrder.NONE, registry,
        )
        val cell = result.environment.forScope(lib)["level"] as PoisonedCell
        cell.contributors.map { it.label } shouldBe listOf("trait Component = 5", "trait Component = 7")
        cell.detail shouldBe "(defined at the same specificity)"
    }
})
