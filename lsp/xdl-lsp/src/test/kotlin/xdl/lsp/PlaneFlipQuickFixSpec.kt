package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import org.eclipse.lsp4j.Diagnostic
import xdl.data.ParseResult
import xdl.data.Parser
import xdl.eval.ContainerPoison
import xdl.eval.DefaultsEnvironment
import xdl.eval.DiagnosticEscapes
import xdl.eval.EffectiveDefinition
import xdl.eval.Evaluator
import xdl.eval.ListComposedCell
import xdl.eval.ListFoldResult
import xdl.eval.NamedSchema
import xdl.eval.PoisonContributor
import xdl.eval.RegistryBuildResult
import xdl.eval.SchemaRegistry
import xdl.text.SourceMap

/**
 * [PlaneFlipQuickFix], which flips the `append` or `prepend` written in the configuration. It acts on the error of a
 * poisoned container cell whose escapes name the opposite plane (`docs/specs/composable-defaults-spec.md` §5.4 and
 * §14). Each test evaluates a configuration against a hand-built [DefaultsEnvironment], whose [ContainerPoison]
 * stands for the poison that two rules of two contributors make.
 */
class PlaneFlipQuickFixSpec : FunSpec({

    class Rig(
        val uri: String,
        val text: String,
        val file: xdl.data.ast.ConfigFile,
        val sourceMap: SourceMap,
        val definition: EffectiveDefinition,
        val diagnostic: Diagnostic,
    )

    val registry = run {
        val build = SchemaRegistry.build(
            listOf(
                NamedSchema(
                    "s.xdls",
                    """
                    root Host {
                      host {
                        items: [String]
                      }
                    }
                    """.trimIndent(),
                )
            )
        )
        check(build is RegistryBuildResult.Built) { "registry build failed: $build" }
        build.registry
    }
    val host = registry.resolveRoot("host")!!

    /**
     * A whole-cell poison of two rules that both prepend or both append, whose escapes name the opposite plane. An
     * `append` or a `prepend` of the configuration keeps the error; see `docs/specs/composable-defaults-spec.md` §5.4.
     */
    fun stickyPoisonedListCell(): ListComposedCell {
        val poison = ContainerPoison(
            contributors = listOf(
                PoisonContributor("plugin-a", documentName = "a.xdl", loc = 0, endLoc = 5),
                PoisonContributor("plugin-b", documentName = "b.xdl", loc = 10, endLoc = 15),
            ),
            detail = "incomparable — neither depends on the other; escapes: a reset at a strictly higher " +
                "point, an authority edge between them, or switching one side to the opposite plane " +
                "(prepend/append)",
            anchorDocumentName = "b.xdl",
            anchorLoc = 10,
            anchorEndLoc = 15,
            escapes = listOf(DiagnosticEscapes.RESET_ABOVE, DiagnosticEscapes.AUTHORITY_EDGE, DiagnosticEscapes.OPPOSITE_PLANE),
        )
        return ListComposedCell(emptyList(), emptyList(), ListFoldResult.POISONED, poison)
    }

    /** The same whole-cell poison from a conflict of seeds, whose escapes do not name the opposite plane. */
    fun seedPoisonedListCell(): ListComposedCell {
        val poison = ContainerPoison(
            contributors = listOf(
                PoisonContributor("plugin-a", documentName = "a.xdl", loc = 0, endLoc = 5, valueLiteral = "[\"x\"]"),
                PoisonContributor("plugin-b", documentName = "b.xdl", loc = 10, endLoc = 15, valueLiteral = "[\"y\"]"),
            ),
            detail = "incomparable — neither depends on the other",
            anchorDocumentName = "b.xdl",
            anchorLoc = 10,
            anchorEndLoc = 15,
            escapes = listOf(DiagnosticEscapes.RESET_ABOVE, DiagnosticEscapes.AUTHORITY_EDGE),
        )
        return ListComposedCell(emptyList(), emptyList(), ListFoldResult.POISONED, poison)
    }

    fun buildRig(configText: String, cell: ListComposedCell): Rig {
        val parsed = Parser.parse("config", configText)
        check(parsed is ParseResult.Valid) { "config failed to parse: $parsed" }
        val env = DefaultsEnvironment.of(mapOf(host to mapOf("items" to cell)), errors = emptyList())
        val result = Evaluator.evaluate(registry, parsed.file, parsed.sourceMap, env)
        check(result.errors.size == 1) { "expected exactly one conflict error; got ${result.errors}" }
        val diagnostic = Diagnostics.fromEvalError(result.errors[0], parsed.sourceMap)
        return Rig("file:///reaches.gradle.xdl", configText, parsed.file, parsed.sourceMap, result.definition!!, diagnostic)
    }

    test("config-written 'append', opposite-plane escape: flips to 'prepend' at exactly the keyword's range") {
        val configText = "host {\n  items { append [\"z\"] }\n}\n"
        val rig = buildRig(configText, stickyPoisonedListCell())

        val actions = PlaneFlipQuickFix.actionsFor(rig.uri, rig.diagnostic, rig.file, rig.sourceMap, rig.definition)

        actions.map { it.title } shouldBe listOf("Flip 'append' to 'prepend'")
        val edit = actions.single().edit.changes.getValue(rig.uri).single()
        edit.newText shouldBe "prepend"
        val start = rig.sourceMap.offsetOfLspPosition(edit.range.start)
        val end = rig.sourceMap.offsetOfLspPosition(edit.range.end)
        configText.substring(start, end) shouldBe "append"
    }

    test("config-written 'prepend', opposite-plane escape: flips to 'append'") {
        val configText = "host {\n  items { prepend [\"z\"] }\n}\n"
        val rig = buildRig(configText, stickyPoisonedListCell())

        val actions = PlaneFlipQuickFix.actionsFor(rig.uri, rig.diagnostic, rig.file, rig.sourceMap, rig.definition)

        actions.map { it.title } shouldBe listOf("Flip 'prepend' to 'append'")
        actions.single().edit.changes.getValue(rig.uri).single().newText shouldBe "append"
    }

    test("no config op-record at all (config wrote nothing): no action — the conflict is rule-vs-rule") {
        val configText = "host {\n}\n"
        val rig = buildRig(configText, stickyPoisonedListCell())

        PlaneFlipQuickFix.actionsFor(rig.uri, rig.diagnostic, rig.file, rig.sourceMap, rig.definition) shouldBe emptyList()
    }

    test("config wrote a bare literal (no op-record): no action") {
        val configText = "host {\n  items [\"z\"]\n}\n"
        val rig = buildRig(configText, stickyPoisonedListCell())

        PlaneFlipQuickFix.actionsFor(rig.uri, rig.diagnostic, rig.file, rig.sourceMap, rig.definition) shouldBe emptyList()
    }

    test("two 'append' occurrences in the op-record: no action (conservative)") {
        val configText = "host {\n  items { append [\"z\"]\n    append [\"w\"] }\n}\n"
        val rig = buildRig(configText, stickyPoisonedListCell())

        PlaneFlipQuickFix.actionsFor(rig.uri, rig.diagnostic, rig.file, rig.sourceMap, rig.definition) shouldBe emptyList()
    }

    test("escapes present but WITHOUT opposite-plane (a seed conflict): no action even though config wrote 'append'") {
        val configText = "host {\n  items { append [\"z\"] }\n}\n"
        val rig = buildRig(configText, seedPoisonedListCell())

        PlaneFlipQuickFix.actionsFor(rig.uri, rig.diagnostic, rig.file, rig.sourceMap, rig.definition) shouldBe emptyList()
    }

    test("no Diagnostic.data: no action") {
        val configText = "host {\n  items { append [\"z\"] }\n}\n"
        val rig = buildRig(configText, stickyPoisonedListCell())
        rig.diagnostic.data = null

        PlaneFlipQuickFix.actionsFor(rig.uri, rig.diagnostic, rig.file, rig.sourceMap, rig.definition) shouldBe emptyList()
    }
})
