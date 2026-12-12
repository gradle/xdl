package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import org.eclipse.lsp4j.Diagnostic
import xdl.data.ParseResult
import xdl.data.Parser
import xdl.eval.ContainerOrigin
import xdl.eval.ContainerPoison
import xdl.eval.EffectiveDefinition
import xdl.eval.EffectivePrimitive
import xdl.eval.Evaluator
import xdl.eval.ListComposedCell
import xdl.eval.ListFoldResult
import xdl.eval.LeafPoison
import xdl.eval.MapComposedCell
import xdl.eval.MapDescriptor
import xdl.eval.MapValueContribution
import xdl.eval.NamedSchema
import xdl.eval.PoisonContributor
import xdl.eval.PoisonPathStep
import xdl.eval.PoisonedCell
import xdl.eval.PrimitiveKind
import xdl.eval.PrimitiveValue
import xdl.eval.RegistryBuildResult
import xdl.eval.ResolvedPrimitive
import xdl.eval.SchemaRegistry
import xdl.eval.ScopeKey
import xdl.eval.foldMap
import xdl.eval.DefaultsEnvironment
import xdl.text.SourceMap

/**
 * The quick fix of [OwnValueQuickFix] on the use-site error of a conflict in a container, one action that writes
 * `prop { reset [ … ] }`. The `reset` holds the survivors of the fold when the tree holds the property's composed
 * value, as for a poison of one key of a map, and is empty when the whole cell is poisoned. The tests map an error of
 * [Evaluator.evaluate] over a hand-built [DefaultsEnvironment] through [Diagnostics.fromEvalError], as the server does.
 */
class OwnValueQuickFixSpec : FunSpec({

    class Rig(
        val uri: String,
        val text: String,
        val file: xdl.data.ast.ConfigFile,
        val sourceMap: SourceMap,
        val definition: EffectiveDefinition,
        val diagnostic: Diagnostic,
    )

    context("a whole-cell list poison") {
        // The whole cell is poisoned, and the tree leaves the property out, so the `reset` is empty.

        val listRegistry = run {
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
        val hostList = listRegistry.resolveRoot("host")!!

        fun poisonedListCell(): ListComposedCell {
            val poison = ContainerPoison(
                contributors = listOf(
                    PoisonContributor("plugin-a", documentName = "a.xdl", loc = 0, endLoc = 5, valueLiteral = "[\"x\"]"),
                    PoisonContributor("plugin-b", documentName = "b.xdl", loc = 10, endLoc = 15, valueLiteral = "[\"y\"]"),
                ),
                detail = "incomparable — neither depends on the other",
                anchorDocumentName = "b.xdl",
                anchorLoc = 10,
                anchorEndLoc = 15,
            )
            return ListComposedCell(emptyList(), emptyList(), ListFoldResult.POISONED, poison)
        }

        fun buildListRig(configText: String): Rig {
            val parsed = Parser.parse("config", configText)
            check(parsed is ParseResult.Valid) { "config failed to parse: $parsed" }
            val env = DefaultsEnvironment.of(mapOf(hostList to mapOf("items" to poisonedListCell())), errors = emptyList())
            val result = Evaluator.evaluate(listRegistry, parsed.file, parsed.sourceMap, env)
            check(result.errors.size == 1) { "expected exactly one conflict error; got ${result.errors}" }
            val diagnostic = Diagnostics.fromEvalError(result.errors[0], parsed.sourceMap)
            return Rig("file:///reaches.gradle.xdl", configText, parsed.file, parsed.sourceMap, result.definition!!, diagnostic)
        }

        test("whole-cell list poison, property absent: inserts 'items { reset [] }'") {
            val rig = buildListRig("host {\n}\n")

            val actions = OwnValueQuickFix.actionsFor(rig.uri, rig.diagnostic, rig.text, rig.file, rig.sourceMap, rig.definition)

            actions.map { it.title } shouldBe listOf("Own 'items': reset here")
            actions.single().edit.changes.getValue(rig.uri).single().newText shouldBe "{\n  items { reset [] }\n}"
        }

        test("whole-cell list poison, property already written as a non-reset op-record: REPLACES its value range") {
            val configText = "host {\n  items { append [\"z\"] }\n}\n"
            val rig = buildListRig(configText)

            val actions = OwnValueQuickFix.actionsFor(rig.uri, rig.diagnostic, rig.text, rig.file, rig.sourceMap, rig.definition)

            actions.map { it.title } shouldBe listOf("Own 'items': reset here")
            val edit = actions.single().edit.changes.getValue(rig.uri).single()
            edit.newText shouldBe "{ reset [] }"
            val start = rig.sourceMap.offsetOfLspPosition(edit.range.start)
            val end = rig.sourceMap.offsetOfLspPosition(edit.range.end)
            // The edit replaces the range of the written value, the op record, and not the whole line of the property.
            configText.substring(start, end) shouldBe "{ append [\"z\"] }"
        }

        test("no Diagnostic.data: no action (S12 is data-first only, no message-regex fallback)") {
            val rig = buildListRig("host {\n}\n")
            rig.diagnostic.data = null

            OwnValueQuickFix.actionsFor(rig.uri, rig.diagnostic, rig.text, rig.file, rig.sourceMap, rig.definition) shouldBe emptyList()
        }
    }

    context("a scalar poisoned cell") {
        // A poisoned scalar cell carries `C-DEFAULT-CONFLICT` too, and `reset [ … ]` applies only to a container, so
        // the fix reads the declared type of the property.

        val scalarRegistry = run {
            val build = SchemaRegistry.build(
                listOf(
                    NamedSchema(
                        "s4.xdls",
                        """
                        root Host4 {
                          host4 {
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
        val hostScalar = scalarRegistry.resolveRoot("host4")!!

        test("a SCALAR poisoned cell (also C-DEFAULT-CONFLICT) yields NO action — reset only applies to containers") {
            val configText = "host4 {\n}\n"
            val parsed = Parser.parse("config", configText)
            check(parsed is ParseResult.Valid) { "config failed to parse: $parsed" }
            val env = DefaultsEnvironment.of(
                mapOf(
                    hostScalar to mapOf(
                        "flag" to PoisonedCell(
                            property = "flag",
                            contributors = listOf(
                                PoisonContributor("trait A", documentName = "a.xdl", loc = 10, endLoc = 20, valueLiteral = "\"a\""),
                                PoisonContributor("trait B", documentName = "b.xdl", loc = 30, endLoc = 40, valueLiteral = "\"b\""),
                            ),
                            detail = "(incomparable — neither depends on the other)",
                        )
                    )
                ),
                errors = emptyList(),
            )
            val result = Evaluator.evaluate(scalarRegistry, parsed.file, parsed.sourceMap, env)
            check(result.errors.size == 1) { "expected exactly one conflict error; got ${result.errors}" }
            val diagnostic = Diagnostics.fromEvalError(result.errors[0], parsed.sourceMap)

            OwnValueQuickFix.actionsFor(
                "file:///reaches.gradle.xdl", diagnostic, configText, parsed.file, parsed.sourceMap, result.definition!!,
            ) shouldBe emptyList()
        }
    }

    context("a map poison") {
        val mapRegistry = run {
            val build = SchemaRegistry.build(
                listOf(
                    NamedSchema(
                        "s2.xdls",
                        """
                        root Host2 {
                          host2 {
                            deps: [String: String]
                          }
                        }
                        """.trimIndent(),
                    )
                )
            )
            check(build is RegistryBuildResult.Built) { "registry build failed: $build" }
            build.registry
        }
        val hostMap = mapRegistry.resolveRoot("host2")!!

        context("a whole-cell map poison") {
            // The tree leaves the property out, and the empty map literal `[:]` comes from the type that the schema
            // declares.

            fun poisonedMapCell(): MapComposedCell {
                val poison = ContainerPoison(
                    contributors = listOf(
                        PoisonContributor("plugin-a", documentName = "a.xdl", loc = 0, endLoc = 5, valueLiteral = "[\"k\": \"x\"]"),
                        PoisonContributor("plugin-b", documentName = "b.xdl", loc = 10, endLoc = 15, valueLiteral = "[\"k\": \"y\"]"),
                    ),
                    detail = "incomparable — neither depends on the other",
                    anchorDocumentName = "b.xdl",
                    anchorLoc = 10,
                    anchorEndLoc = 15,
                )
                return MapComposedCell(emptyList(), emptyList(), xdl.eval.MapFoldResult.POISONED, poison)
            }

            test("whole-cell map poison, property absent: inserts 'deps { reset [:] }'") {
                val configText = "host2 {\n}\n"
                val parsed = Parser.parse("config", configText)
                check(parsed is ParseResult.Valid) { "config failed to parse: $parsed" }
                val env = DefaultsEnvironment.of(mapOf(hostMap to mapOf("deps" to poisonedMapCell())), errors = emptyList())
                val result = Evaluator.evaluate(mapRegistry, parsed.file, parsed.sourceMap, env)
                check(result.errors.size == 1) { "expected exactly one conflict error; got ${result.errors}" }
                val diagnostic = Diagnostics.fromEvalError(result.errors[0], parsed.sourceMap)

                val actions = OwnValueQuickFix.actionsFor(
                    "file:///reaches.gradle.xdl", diagnostic, configText, parsed.file, parsed.sourceMap, result.definition!!,
                )

                actions.map { it.title } shouldBe listOf("Own 'deps': reset here")
                actions.single().edit.changes.getValue("file:///reaches.gradle.xdl").single().newText shouldBe
                    "{\n  deps { reset [:] }\n}"
            }
        }

        context("a per-(key,leaf) map poison") {
            // A poison of one key keeps the fold, and the tree holds the property's `EffectiveComposedMap`. The fix
            // writes its entries, and leaves out the poisoned one.

            fun strLit(s: String) = EffectivePrimitive(PrimitiveValue.Str(s), ResolvedPrimitive(PrimitiveKind.String), -1, -1)

            fun leafPoisonedMapCellWithSurvivor(): MapComposedCell {
                val cleanKey = strLit("clean")
                val groovyKey = strLit("groovy")
                val descriptors = listOf(
                    MapDescriptor(put = listOf(cleanKey to MapValueContribution.Scalar(strLit("v1")), groovyKey to MapValueContribution.Scalar(strLit("from-a")))),
                    MapDescriptor(put = listOf(groovyKey to MapValueContribution.Scalar(strLit("from-b")))),
                )
                val poison = ContainerPoison(
                    contributors = listOf(
                        PoisonContributor("plugin-a = \"from-a\"", documentName = "a.xdl", loc = 0, endLoc = 5),
                        PoisonContributor("plugin-b = \"from-b\"", documentName = "b.xdl", loc = 10, endLoc = 15),
                    ),
                    detail = "incomparable — neither depends on the other",
                    anchorDocumentName = "b.xdl",
                    anchorLoc = 10,
                    anchorEndLoc = 15,
                )
                return MapComposedCell(
                    origins = listOf(
                        ContainerOrigin(
                            documentName = "a.xdl", loc = 0, endLoc = 5, layer = "plugin", label = "plugin-a",
                            scope = ScopeKey.Root("host2"), contributor = "plugin-a",
                        ),
                        ContainerOrigin(
                            documentName = "b.xdl", loc = 10, endLoc = 15, layer = "plugin", label = "plugin-b",
                            scope = ScopeKey.Root("host2"), contributor = "plugin-b",
                        ),
                    ),
                    descriptors = descriptors,
                    fold = foldMap(descriptors),
                    cellPoison = null,
                    leafPoisons = listOf(LeafPoison(listOf(PoisonPathStep.Key(groovyKey)), poison)),
                )
            }

            test("per-(key,leaf) map poison, property absent: inserts survivors, skipping the poisoned key") {
                val configText = "host2 {\n}\n"
                val parsed = Parser.parse("config", configText)
                check(parsed is ParseResult.Valid) { "config failed to parse: $parsed" }
                val env = DefaultsEnvironment.of(mapOf(hostMap to mapOf("deps" to leafPoisonedMapCellWithSurvivor())), errors = emptyList())
                val result = Evaluator.evaluate(mapRegistry, parsed.file, parsed.sourceMap, env)
                check(result.errors.size == 1) { "expected exactly one conflict error; got ${result.errors}" }
                val diagnostic = Diagnostics.fromEvalError(result.errors[0], parsed.sourceMap)

                val actions = OwnValueQuickFix.actionsFor(
                    "file:///reaches.gradle.xdl", diagnostic, configText, parsed.file, parsed.sourceMap, result.definition!!,
                )

                actions.map { it.title } shouldBe listOf("Own 'deps': reset here")
                actions.single().edit.changes.getValue("file:///reaches.gradle.xdl").single().newText shouldBe
                    "{\n  deps { reset [\"clean\": \"v1\"] }\n}"
            }
        }
    }
})
