package xdl.defaults

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import xdl.data.ParseResult
import xdl.data.Parser
import xdl.data.ast.NamedBlock
import xdl.eval.DiagnosticCodes
import xdl.eval.DiagnosticData
import xdl.eval.NamedSchema
import xdl.eval.RegistryBuildResult
import xdl.eval.SchemaRegistry

/**
 * The errors of a rule head that resolves to no scope, at the two head positions of [DefaultsEntryResolver], with
 * their codes and payloads (`docs/specs/defaults-as-typed-data.md` §3.1). The golden scenarios compare only the text
 * of an error. The scenario "a type-name head resolves to the same scope as its block name" of `defaults-dump.yaml`
 * has two spellings of one scope.
 */
class DefaultsHeadNamespaceSpec : FunSpec({

    val registry = run {
        val build = SchemaRegistry.build(
            listOf(
                NamedSchema(
                    "a.xdls",
                    """
                    package a
                    root Host {
                      host {
                        defaults: [default]?
                        presets: [String: default]?
                      }
                    }
                    root Foo {
                      foo {
                        x: Int?
                      }
                    }
                    record Thing {
                      tv: Int?
                    }
                    """.trimIndent(),
                ),
                NamedSchema(
                    "b.xdls",
                    """
                    package b
                    trait Foo {
                      y: Bool?
                    }
                    trait Thing {
                      tw: Bool?
                    }
                    """.trimIndent(),
                ),
            )
        )
        check(build is RegistryBuildResult.Built) { "registry build failed: $build" }
        build.registry
    }

    /**
     * A schema for the tests at a component of a compound head, whose did-you-mean reads
     * [SchemaRegistry.knownTraitNames].
     */
    val intersectionRegistry = run {
        val build = SchemaRegistry.build(
            listOf(
                NamedSchema(
                    "a.xdls",
                    """
                    package a
                    trait Dup {
                      da: Bool?
                    }
                    trait Named {
                      dn: Bool?
                    }
                    record Rec {
                      rv: Int?
                    }
                    root Host {
                      host {
                        defaults: [default]?
                      }
                    }
                    """.trimIndent(),
                ),
            )
        )
        check(build is RegistryBuildResult.Built) { "registry build failed: $build" }
        build.registry
    }

    /** The only error of a rule headed by [head], against [intersectionRegistry]. */
    fun headError(head: String): xdl.eval.EvalError {
        val src = "host {\n  defaults [\n    $head { da true }\n  ]\n}\n"
        val parsed = Parser.parse("doc", src)
        check(parsed is ParseResult.Valid) { "config failed to parse: $parsed" }
        val rule = DefaultsComposer.extract("doc", parsed.file, intersectionRegistry).single().rules.single()
        val result = DefaultsEntryResolver(intersectionRegistry).resolveRuleList("doc", listOf(rule))
        result.entries shouldBe emptyList()
        return result.errors.single()
    }

    test("a compound component's did-you-mean offers traits, never records") {
        // `Rev` is one edit from the record `Rec` and far from every trait.
        headError("Dup & Rev").message shouldBe "unknown target 'Rev' in a defaults rule"
        // `Namd` is one edit from the trait `Named`.
        headError("Dup & Namd").message shouldBe
            "unknown target 'Namd' in a defaults rule; did you mean 'Named'?"
    }

    test("a qualified component's did-you-mean offers that package's traits, never its records") {
        headError("Dup & a.Rev").message shouldBe "unknown target 'a.Rev' in a defaults rule"
        headError("Dup & a.Namd").message shouldBe
            "unknown target 'a.Namd' in a defaults rule; did you mean 'a.Named'?"
    }

    fun extractRule(src: String): NamedBlock {
        val parsed = Parser.parse("doc", src)
        check(parsed is ParseResult.Valid) { "config failed to parse: $parsed" }
        return DefaultsComposer.extract("doc", parsed.file, registry).single().rules.single()
    }

    test("a preset head's ambiguity payload drops the trait the message names") {
        // See `DefaultsEntryResolver.ambiguous`.
        val src = """
            host {
              presets [
                p: Thing { }
              ]
            }
        """.trimIndent()
        val parsed = Parser.parse("doc", src)
        check(parsed is ParseResult.Valid) { "config failed to parse: $parsed" }
        val named = DefaultsComposer.extractPresets("doc", parsed.file, registry).single().entries.single()

        val errors = mutableListOf<xdl.eval.EvalError>()
        DefaultsEntryResolver(registry).resolvePresetHead("doc", named.rule.head, errors) shouldBe null

        val error = errors.single()
        error.message shouldBe
            "ambiguous target 'Thing' in a defaults rule; it matches a.Thing, b.Thing " +
            "— qualify the name to disambiguate"
        error.code shouldBe DiagnosticCodes.C_AMBIGUOUS_TARGET
        // `b.Thing` is the trait.
        error.data shouldBe DiagnosticData.Suggestions(listOf("a.Thing"))
    }

    test("a name matching a root TYPE name AND an unrelated trait's simple name is ambiguous") {
        val rule = extractRule(
            """
                host {
                  defaults [
                    Foo { x 1 }
                  ]
                }
            """.trimIndent(),
        )
        val result = DefaultsEntryResolver(registry).resolveRuleList("doc", listOf(rule))

        result.entries shouldBe emptyList()
        val error = result.errors.single()
        error.message shouldBe
            "ambiguous target 'Foo' in a defaults rule; it matches a.Foo, b.Foo — qualify the name to disambiguate"
        error.code shouldBe DiagnosticCodes.C_AMBIGUOUS_TARGET
        error.data shouldBe DiagnosticData.Suggestions(listOf("a.Foo", "b.Foo"))
    }

    test("an unresolvable head is a located 'unknown target' error") {
        val rule = extractRule(
            """
                host {
                  defaults [
                    Nope { x 1 }
                  ]
                }
            """.trimIndent(),
        )
        val result = DefaultsEntryResolver(registry).resolveRuleList("doc", listOf(rule))

        result.entries shouldBe emptyList()
        result.errors.size shouldBe 1
        result.errors.single().message shouldBe "unknown target 'Nope' in a defaults rule"
    }

    test("a qualified record component is rejected like a bare one") {
        // `defaults-resolution.yaml` has the bare component.
        headError("Dup & a.Rec").message shouldBe "record 'a.Rec' cannot be combined in a trait intersection"
    }

    test("a qualified block name's declared-name hint is the did-you-mean payload") {
        // The hint of `DefaultsEntryResolver.unknownAbsolute`, at the two head positions that give it, and at a
        // component of a compound head, which does not.
        val build = SchemaRegistry.build(
            listOf(
                NamedSchema(
                    "a.xdls",
                    """
                    package a
                    root JavaLibrary {
                      javaLib {
                        version: String?
                      }
                    }
                    root Tool {
                      tool {
                        name: String?
                      }
                    }
                    extension Tests for JavaLibrary {
                      testing {
                        junit: Bool?
                      }
                    }
                    extension Probes for Tool {
                      testing {
                        deep: Bool?
                      }
                    }
                    record javaLibs {
                      n: Int?
                    }
                    trait Marker {
                      m: Bool?
                    }
                    root Host {
                      host {
                        defaults: [default]?
                        presets: [String: default]?
                      }
                    }
                    """.trimIndent(),
                ),
            )
        )
        check(build is RegistryBuildResult.Built) { "registry build failed: $build" }
        val resolver = DefaultsEntryResolver(build.registry)

        fun ruleError(head: String): xdl.eval.EvalError {
            val parsed = Parser.parse("doc", "host {\n  defaults [\n    $head { }\n  ]\n}\n")
            check(parsed is ParseResult.Valid) { "config failed to parse: $parsed" }
            val rule = DefaultsComposer.extract("doc", parsed.file, build.registry).single().rules.single()
            return resolver.resolveRuleList("doc", listOf(rule)).errors.single()
        }

        fun presetError(head: String): xdl.eval.EvalError {
            val parsed = Parser.parse("doc", "host {\n  presets [\n    p: $head { }\n  ]\n}\n")
            check(parsed is ParseResult.Valid) { "config failed to parse: $parsed" }
            val named = DefaultsComposer.extractPresets("doc", parsed.file, build.registry).single().entries.single()
            val errors = mutableListOf<xdl.eval.EvalError>()
            resolver.resolvePresetHead("doc", named.rule.head, errors) shouldBe null
            return errors.single()
        }

        val hints = mapOf(
            "solo" to ruleError("a.javaLib"),
            "several declarers" to ruleError("a.testing"),
            "preset" to presetError("a.javaLib"),
        )
        hints.mapValues { (_, e) -> e.code to e.data } shouldBe mapOf(
            "solo" to (DiagnosticCodes.C_DID_YOU_MEAN to DiagnosticData.Suggestions(listOf("a.JavaLibrary"))),
            "several declarers" to
                (DiagnosticCodes.C_DID_YOU_MEAN to DiagnosticData.Suggestions(listOf("a.Probes", "a.Tests"))),
            "preset" to (DiagnosticCodes.C_DID_YOU_MEAN to DiagnosticData.Suggestions(listOf("a.JavaLibrary"))),
        )

        // `a` declares no trait near `javaLib`.
        val compound = ruleError("a.Marker & a.javaLib")
        compound.message shouldBe "unknown target 'a.javaLib' in a defaults rule"
        (compound.code to compound.data) shouldBe (null to null)
    }

    test("an ambiguous compound component offers only the trait qnames as quick fixes") {
        // The collision of the test of a preset head. The payload leaves out the record here, and the trait there
        // (`DefaultsEntryResolver.ambiguous`).
        val rule = extractRule(
            """
                host {
                  defaults [
                    Foo & Thing { y true }
                  ]
                }
            """.trimIndent(),
        )
        val error = DefaultsEntryResolver(registry).resolveRuleList("doc", listOf(rule)).errors.single()

        error.message shouldBe
            "ambiguous target 'Thing' in a defaults rule; it matches a.Thing, b.Thing — qualify the name to disambiguate"
        error.code shouldBe DiagnosticCodes.C_AMBIGUOUS_TARGET
        error.data shouldBe DiagnosticData.Suggestions(listOf("b.Thing"))
    }

    /** A schema that declares the trait `Dup` in two packages, so that a bare `Dup` is ambiguous. */
    val repeatRegistry = run {
        val build = SchemaRegistry.build(
            listOf(
                NamedSchema(
                    "a.xdls",
                    """
                    package a
                    trait Dup {
                      da: Bool?
                    }
                    trait Named {
                      dn: Bool?
                    }
                    root Host {
                      host {
                        defaults: [default]?
                      }
                    }
                    """.trimIndent(),
                ),
                NamedSchema("b.xdls", "package b\ntrait Dup {\n  db: Bool?\n}\n"),
            )
        )
        check(build is RegistryBuildResult.Built) { "registry build failed: $build" }
        build.registry
    }

    test("an ambiguous compound component never offers the trait another component already names") {
        // See `DefaultsEntryResolver.resolveCompoundHead`. The other component is on either side of the ambiguous
        // component, and spells the trait qualified.
        fun ambiguityAt(head: String): xdl.eval.EvalError {
            val parsed = Parser.parse("doc", "host {\n  defaults [\n    $head { da true }\n  ]\n}\n")
            check(parsed is ParseResult.Valid) { "config failed to parse: $parsed" }
            val rule = DefaultsComposer.extract("doc", parsed.file, repeatRegistry).single().rules.single()
            return DefaultsEntryResolver(repeatRegistry).resolveRuleList("doc", listOf(rule)).errors.single().also {
                it.message shouldBe
                    "ambiguous target 'Dup' in a defaults rule; it matches a.Dup, b.Dup — qualify the name to disambiguate"
            }
        }

        mapOf(
            "a.Dup & Dup" to ambiguityAt("a.Dup & Dup"),
            "Dup & a.Dup" to ambiguityAt("Dup & a.Dup"),
            "Dup & Named & b.Dup" to ambiguityAt("Dup & Named & b.Dup"),
            "a.Dup & b.Dup & Dup" to ambiguityAt("a.Dup & b.Dup & Dup"),
        ).mapValues { (_, e) -> e.code to e.data } shouldBe mapOf(
            "a.Dup & Dup" to (DiagnosticCodes.C_AMBIGUOUS_TARGET to DiagnosticData.Suggestions(listOf("b.Dup"))),
            "Dup & a.Dup" to (DiagnosticCodes.C_AMBIGUOUS_TARGET to DiagnosticData.Suggestions(listOf("b.Dup"))),
            "Dup & Named & b.Dup" to
                (DiagnosticCodes.C_AMBIGUOUS_TARGET to DiagnosticData.Suggestions(listOf("a.Dup"))),
            // The head names both traits, which leaves no candidate.
            "a.Dup & b.Dup & Dup" to (null to null),
        )
    }

    test("a compound component's did-you-mean never suggests a trait the head already names") {
        // The control is `Dup & Namd` above, where the same near miss is suggested.
        mapOf(
            "Named & Namd" to headError("Named & Namd").message,
            "Namd & Named" to headError("Namd & Named").message,
            "Named & a.Namd" to headError("Named & a.Namd").message,
            "a.Namd & a.Named" to headError("a.Namd & a.Named").message,
        ) shouldBe mapOf(
            "Named & Namd" to "unknown target 'Namd' in a defaults rule",
            "Namd & Named" to "unknown target 'Namd' in a defaults rule",
            "Named & a.Namd" to "unknown target 'a.Namd' in a defaults rule",
            "a.Namd & a.Named" to "unknown target 'a.Namd' in a defaults rule",
        )
    }
})
