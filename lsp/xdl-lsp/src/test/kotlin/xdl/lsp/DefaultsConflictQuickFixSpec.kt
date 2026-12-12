package xdl.lsp

import com.google.gson.Gson
import com.google.gson.JsonParser
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import org.eclipse.lsp4j.Diagnostic
import xdl.data.ParseResult
import xdl.data.Parser
import xdl.eval.DefaultsEnvironment
import xdl.eval.Evaluator
import xdl.eval.NamedSchema
import xdl.eval.PoisonContributor
import xdl.eval.PoisonedCell
import xdl.eval.RegistryBuildResult
import xdl.eval.SchemaRegistry

/**
 * The actions of [DefaultsConflictQuickFix], which reads the property and the candidates of a conflict only from
 * `Diagnostic.data`. The diagnostic of each test is the error of a real evaluation ([Evaluator.evaluate]), mapped by
 * [Diagnostics.fromEvalError] as the server publishes it.
 * [CoordinatorDefaultsSpec] checks the insertion of the property through the coordinator.
 */
class DefaultsConflictQuickFixSpec : FunSpec({

    class Rig(
        val uri: String,
        val text: String,
        val sourceMap: xdl.text.SourceMap,
        val definition: xdl.eval.EffectiveDefinition,
        val diagnostic: Diagnostic,
    )

    context("data-first recovery from a real scalar conflict") {
        val registry = run {
            val build = SchemaRegistry.build(
                listOf(
                    NamedSchema(
                        "s.xdls",
                        """
                        root Host {
                          host {
                            flag: Bool?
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

        fun poisonedEnvironment(): DefaultsEnvironment = DefaultsEnvironment.of(
            mapOf(
                host to mapOf(
                    "flag" to PoisonedCell(
                        property = "flag",
                        contributors = listOf(
                            PoisonContributor("trait Component = true", documentName = "a.xdl", loc = 10, endLoc = 20, valueLiteral = "true"),
                            PoisonContributor("trait Component = false", documentName = "b.xdl", loc = 30, endLoc = 40, valueLiteral = "false"),
                        ),
                        detail = "(defined at the same specificity)",
                    )
                )
            ),
            errors = emptyList(),
        )

        /** The rig of a configuration that reaches the poisoned `flag` cell and does not write it. */
        fun buildRig(): Rig {
            val text = "host {\n}\n"
            val parsed = Parser.parse("config", text)
            check(parsed is ParseResult.Valid) { "config failed to parse: $parsed" }
            val result = Evaluator.evaluate(registry, parsed.file, parsed.sourceMap, poisonedEnvironment())
            check(result.errors.size == 1) { "expected exactly one conflict error; got ${result.errors}" }
            val diagnostic = Diagnostics.fromEvalError(result.errors[0], parsed.sourceMap)
            return Rig("file:///reaches.gradle.xdl", text, parsed.sourceMap, result.definition!!, diagnostic)
        }

        test("data-only: structured Diagnostic.data still yields the fix even when the message is unrecognizable") {
            val rig = buildRig()
            // In process, `data` is the `Map` that `Diagnostics.fromEvalError` sets.
            (rig.diagnostic.data is Map<*, *>) shouldBe true
            // A message that names no conflict, so that only `data` can give the actions.
            rig.diagnostic.setMessage("this text has no recognizable conflict shape at all")

            val actions = DefaultsConflictQuickFix.actionsFor(rig.uri, rig.diagnostic, rig.text, rig.sourceMap, rig.definition)

            actions.map { it.title } shouldBe listOf("Set 'flag' to true", "Set 'flag' to false")
        }

        test("data-first: the same data, gson-round-tripped as it arrives over the wire, yields identical actions") {
            val rig = buildRig()
            // LSP4J reads the `data` that a client sends back, in a `textDocument/codeAction` request, as a Gson
            // `JsonElement` tree. The test converts the value to JSON text and back, as the wire does.
            val wireData = JsonParser.parseString(Gson().toJson(rig.diagnostic.data))
            rig.diagnostic.data = wireData

            val actions = DefaultsConflictQuickFix.actionsFor(rig.uri, rig.diagnostic, rig.text, rig.sourceMap, rig.definition)

            actions.map { it.title } shouldBe listOf("Set 'flag' to true", "Set 'flag' to false")
        }

        test("no data (a client that strips it, or a diagnostic predating it) yields no action — the contract, not a fallback") {
            val rig = buildRig()
            rig.diagnostic.data = null

            val actions = DefaultsConflictQuickFix.actionsFor(rig.uri, rig.diagnostic, rig.text, rig.sourceMap, rig.definition)

            actions shouldBe emptyList()
        }

        test("a code-less diagnostic (predating `code`, or a foreign family) yields no action even with valid data") {
            val rig = buildRig()
            rig.diagnostic.code = null

            val actions = DefaultsConflictQuickFix.actionsFor(rig.uri, rig.diagnostic, rig.text, rig.sourceMap, rig.definition)

            actions shouldBe emptyList()
        }
    }

    context("container whole-cell conflicts") {
        // A poisoned container cell whose contributors carry container literals (`PoisonContributor.valueLiteral`).
        // The fix checks a candidate with the parser of the configuration language (`isValidLiteral` in
        // `DefaultsConflictQuickFix.kt`).

        val containerRegistry = run {
            val build = SchemaRegistry.build(
                listOf(
                    NamedSchema(
                        "s2.xdls",
                        """
                        root Host2 {
                          host2 {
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
        val host2 = containerRegistry.resolveRoot("host2")!!

        fun poisonedContainerEnvironment(): DefaultsEnvironment {
            val poison = xdl.eval.ContainerPoison(
                contributors = listOf(
                    PoisonContributor("plugin-a", documentName = "a.xdl", loc = 0, endLoc = 5, valueLiteral = "[\"a\", \"b\"]"),
                    PoisonContributor("plugin-b", documentName = "b.xdl", loc = 10, endLoc = 15, valueLiteral = "[\"c\"]"),
                ),
                detail = "incomparable — neither depends on the other",
                anchorDocumentName = "b.xdl",
                anchorLoc = 10,
                anchorEndLoc = 15,
            )
            val cell = xdl.eval.ListComposedCell(
                origins = emptyList(),
                descriptors = emptyList(),
                fold = xdl.eval.ListFoldResult.POISONED,
                cellPoison = poison,
            )
            return DefaultsEnvironment.of(mapOf(host2 to mapOf("items" to cell)), errors = emptyList())
        }

        /** The rig of a configuration that reaches the poisoned `items` cell and does not write it. */
        fun buildContainerRig(): Rig {
            val text = "host2 {\n}\n"
            val parsed = Parser.parse("config", text)
            check(parsed is ParseResult.Valid) { "config failed to parse: $parsed" }
            val result = Evaluator.evaluate(containerRegistry, parsed.file, parsed.sourceMap, poisonedContainerEnvironment())
            check(result.errors.size == 1) { "expected exactly one conflict error; got ${result.errors}" }
            val diagnostic = Diagnostics.fromEvalError(result.errors[0], parsed.sourceMap)
            return Rig("file:///reaches.gradle.xdl", text, parsed.sourceMap, result.definition!!, diagnostic)
        }

        test("container conflict: data-first candidates yield 'Set P to <literal>' actions with correct edits") {
            val rig = buildContainerRig()

            val actions = DefaultsConflictQuickFix.actionsFor(rig.uri, rig.diagnostic, rig.text, rig.sourceMap, rig.definition)

            actions.map { it.title } shouldBe listOf("Set 'items' to [\"a\", \"b\"]", "Set 'items' to [\"c\"]")
            actions.map { it.edit.changes.getValue(rig.uri).single().newText } shouldBe listOf(
                "{\n  items [\"a\", \"b\"]\n}",
                "{\n  items [\"c\"]\n}",
            )
            // Both candidates replace the same empty `{}` span.
            val ranges = actions.map { it.edit.changes.getValue(rig.uri).single().range }
            ranges.toSet().size shouldBe 1
        }

        test("belt: a malformed container candidate ('[\"unbalanced') is filtered, leaving the clean sibling") {
            val rig = buildContainerRig()
            // In process, `data` is the `Map<String, Any>` that `Diagnostics.fromEvalError` sets.
            @Suppress("UNCHECKED_CAST")
            val data = rig.diagnostic.data as Map<String, Any>
            // A malformed candidate, which `configSourceLiteral` never writes and a client can send.
            rig.diagnostic.data = data + ("candidates" to listOf("[\"a\", \"b\"]", "[\"unbalanced"))

            val actions = DefaultsConflictQuickFix.actionsFor(rig.uri, rig.diagnostic, rig.text, rig.sourceMap, rig.definition)

            actions.map { it.title } shouldBe listOf("Set 'items' to [\"a\", \"b\"]")
        }
    }
})
