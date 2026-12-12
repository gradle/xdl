package xdl.defaults

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import xdl.data.ParseResult
import xdl.data.Parser
import xdl.eval.ActivationPath
import xdl.eval.DefaultsCell
import xdl.eval.DefaultsEnvironment
import xdl.eval.EffectiveDefinition
import xdl.eval.EffectiveList
import xdl.eval.EffectiveRecord
import xdl.eval.EffectiveValue
import xdl.eval.Evaluator
import xdl.eval.ExtensibleScope
import xdl.eval.NamedSchema
import xdl.eval.Provenance
import xdl.eval.RecordPresenceCell
import xdl.eval.RegistryBuildResult
import xdl.eval.ResolvedDefault
import xdl.eval.SchemaRegistry
import xdl.eval.Step
import xdl.eval.UnionCell

/**
 * The agreement of [DefaultsEnvironment.cellsReaching] with the projection, which reads the cells by the cursors of
 * its descent (`docs/specs/composable-defaults-spec.md` §7.2). Where the projection gave a property a user default,
 * `cellsReaching` gives the cell that the projection placed, at the position of the property. At a property that kept
 * its schema default, no scalar cell reaches the position.
 *
 * The inputs include shapes that a read of `forScope` of the property's owner gets wrong, such as a nested record
 * under a root-headed rule.
 */
class CellsReachingAgreementSpec : FunSpec({

    val registry = run {
        val build = SchemaRegistry.build(
            listOf(
                NamedSchema(
                    "s.xdls",
                    """
                    package demo
                    record Sub {
                      flag: Bool = false
                    }
                    record RB {
                      p: Int = 0
                    }
                    type Uni = RB | Int
                    record Dep {
                      version: String = "0"
                      note: String = "n"
                      sub: Sub?
                    }
                    root T {
                      t {
                        name: String
                        dep: Dep?
                        deps: [Dep]?
                        uni: Uni?
                      }
                    }
                    root U {
                      u {
                        name: String
                        dep: Dep?
                      }
                    }
                    extension E for T {
                      e {
                        x: Int = 0
                      }
                    }
                    root Host {
                      host {
                        defaults: [default]?
                      }
                    }
                    """.trimIndent(),
                ),
            ),
        )
        check(build is RegistryBuildResult.Built) { "registry build failed: $build" }
        build.registry
    }

    /** The definition of [config] against the environment of `defaults [ <rules> ]`, and that environment. */
    fun evaluate(rules: String, config: String): Pair<EffectiveDefinition, DefaultsEnvironment> {
        val host = "host {\n  defaults [\n$rules\n  ]\n}\n"
        val parsedHost = Parser.parse("settings.gradle.xdl", host)
        check(parsedHost is ParseResult.Valid) { "contributor failed to parse: $parsedHost" }
        val contribution = Contribution(
            LayerId("settings"),
            ContributorId("settings.gradle.xdl"),
            "settings.gradle.xdl",
            DefaultsComposer.extract("settings.gradle.xdl", parsedHost.file, registry).flatMap { it.rules },
        )
        val resolution = DefaultsComposer.resolve(
            listOf(contribution), Layers.single(LayerId("settings")), AuthorityOrder.NONE, registry,
        )
        resolution.environment.errors shouldBe emptyList()

        val parsed = Parser.parse("config", config)
        check(parsed is ParseResult.Valid) { "config failed to parse: $parsed" }
        val result = Evaluator.evaluate(
            registry, parsed.file, parsed.sourceMap, resolution.environment,
            defaultsRuleResolver = resolution.ruleResolver,
        )
        result.errors shouldBe emptyList()
        return result.definition!! to resolution.environment
    }

    /** [checkAgreement] over the definition of [pair], from the path of its root. */
    fun checkDefinition(pair: Pair<EffectiveDefinition, DefaultsEnvironment>): Int =
        checkAgreement(pair.first.record, ActivationPath.of(pair.first.root), pair.second)

    test("a root-headed rule's nested leaves agree at their (T, [dep:Dep]…) positions") {
        // The four leaves are the presence of `dep` and of `sub`, `version` at `(T, [dep:Dep])` and `flag` at
        // `(T, [dep:Dep, sub:Sub])`. `note` keeps its schema default.
        checkDefinition(
            evaluate("""    t { dep { version "1" sub { flag true } } }""", "t {\n  name \"a\"\n}\n"),
        ) shouldBe 4
    }

    test("a record-headed rule's leaf agrees at the same position, reached from the nearer head") {
        checkDefinition(evaluate("""    Dep { version "2" }""", "t {\n  name \"a\"\n  dep {\n  }\n}\n")) shouldBe 1
    }

    test("both heads reaching one leaf agree on the winner the projection chose") {
        val rules = """    t { dep { version "1" } }
    Dep { version "2" note "from-Dep" }"""
        // Under `t`, the two leaves are `version` from the root-headed rule, whose path is longer
        // (`docs/specs/composable-defaults-spec.md` §7.2), and `note` from the record-headed rule. Under `u`, only
        // the record-headed rule reaches `dep`.
        checkDefinition(evaluate(rules, "t {\n  name \"a\"\n  dep {\n  }\n}\n")) shouldBe 2
        checkDefinition(evaluate(rules, "u {\n  name \"a\"\n  dep {\n  }\n}\n")) shouldBe 2
    }

    test("a union-typed property's branch body agrees at its (T, [uni:RB]) position") {
        // The two leaves are the union cell of `uni`, and `p` at `(T, [uni:RB])`, a step that holds the branch
        // (`docs/specs/composable-defaults-spec.md` §7.2).
        checkDefinition(evaluate("""    t { uni RB { p 7 } }""", "t {\n  name \"a\"\n}\n")) shouldBe 2
    }

    test("an extension body under a root-headed rule agrees at its (T, [e:E]) position") {
        checkDefinition(evaluate("""    t { e { x 5 } }""", "t {\n  name \"a\"\n}\n")) shouldBe 1
    }

    test("a list element restarts the path, so only a record-headed rule reaches it") {
        val rules = """    t { dep { version "1" } }
    Dep { note "from-Dep" }"""
        // The four leaves are the presence of `dep`, its `version` and `note`, and the `note` of the element. The
        // element's `version` keeps its schema default.
        checkDefinition(evaluate(rules, "t {\n  name \"a\"\n  deps [\n    {\n    }\n  ]\n}\n")) shouldBe 4
    }
})

/**
 * The number of leaves of [record] with a user default, each checked against the cells of [env] that reach its
 * position. It walks [record] by the chain of `docs/specs/composable-defaults-spec.md` §7.2, from [position]. A test
 * asserts the number, so that it cannot pass with no leaf checked.
 */
private fun checkAgreement(record: EffectiveRecord, position: ActivationPath, env: DefaultsEnvironment): Int {
    var verified = 0
    val cells: Map<String, DefaultsCell> = env.cellsReaching(position)
    for (property in record.properties) {
        when (val provenance = property.provenance) {
            is Provenance.UserDefault -> {
                when (val cell = cells[property.name]) {
                    // The projection places the value of the cell as it is (`ResolvedDefault`).
                    is ResolvedDefault -> {
                        cell.documentName shouldBe provenance.documentName
                        cell.loc shouldBe provenance.loc
                        cell.endLoc shouldBe provenance.endLoc
                        cell.layer shouldBe provenance.layer
                        cell.source shouldBe provenance.source
                        cell.value shouldBe property.value
                    }
                    is UnionCell -> {
                        cell.documentName shouldBe provenance.documentName
                        cell.loc shouldBe provenance.loc
                        cell.layer shouldBe provenance.layer
                        cell.source shouldBe provenance.source
                    }
                    // A record property with a body written in a rule. `checkValue` checks its leaves one step deeper.
                    is RecordPresenceCell -> {
                        cell.documentName shouldBe provenance.documentName
                        cell.loc shouldBe provenance.loc
                        cell.endLoc shouldBe provenance.endLoc
                        cell.layer shouldBe provenance.layer
                        cell.source shouldBe provenance.source
                    }
                    else -> throw AssertionError(
                        "no reaching cell at $position for '${property.name}', but the projection " +
                            "placed a user default from ${provenance.documentName}",
                    )
                }
                verified++
            }
            // No scalar cell reaches the leaf, by the order of the layers
            // (`docs/specs/composable-defaults-spec.md` §2).
            is Provenance.SchemaDefault -> {
                val cell = cells[property.name]
                if (cell is ResolvedDefault) {
                    throw AssertionError(
                        "a cell reaches $position for '${property.name}' (${cell.value}), but the " +
                            "projection used the schema default",
                    )
                }
            }
            // A value written in the configuration, and a composed container, are not checked here.
            else -> {}
        }
        verified += checkValue(property.name, property.value, position, env)
    }
    for (extension in record.activeExtensions) {
        val scope = extension.record.type as? ExtensibleScope ?: continue
        verified += checkAgreement(extension.record, position + Step(extension.blockName, scope), env)
    }
    return verified
}

/**
 * [checkAgreement] over the value [value] of the property [name]. A record continues the chain with a step named
 * [name], and a record element of a list starts a path at its type (`docs/specs/composable-defaults-spec.md` §7.2).
 */
private fun checkValue(
    name: String,
    value: EffectiveValue,
    position: ActivationPath,
    env: DefaultsEnvironment,
): Int = when (value) {
    is EffectiveRecord -> {
        val scope = value.type as? ExtensibleScope
        if (scope == null) 0 else checkAgreement(value, position + Step(name, scope), env)
    }
    is EffectiveList -> value.elements.sumOf { element ->
        val scope = (element as? EffectiveRecord)?.type as? ExtensibleScope
        if (scope == null) 0 else checkAgreement(element, ActivationPath.of(scope), env)
    }
    else -> 0
}
