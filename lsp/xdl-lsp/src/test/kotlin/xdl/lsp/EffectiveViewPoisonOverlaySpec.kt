package xdl.lsp

import com.google.gson.Gson
import com.google.gson.JsonParser
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.eclipse.lsp4j.Diagnostic
import xdl.data.ParseResult
import xdl.data.Parser
import xdl.eval.DefaultsEnvironment
import xdl.eval.EffectiveViewRenderer
import xdl.eval.Evaluator
import xdl.eval.PoisonContributor
import xdl.eval.PoisonedCell
import xdl.eval.ProvenanceSpan
import xdl.eval.RenderedEffectiveView
import xdl.eval.ResolvedRecord
import xdl.lsp.support.LspDoc
import xdl.lsp.support.buildRegistry

/**
 * The poison spans that [EffectiveViewPoisonOverlay] builds for a property whose whole cell is poisoned, from the
 * `C-DEFAULT-CONFLICT` diagnostic of the source (`docs/specs/effective-view.md` §3.6). The tests build the inputs as
 * the server does: an evaluation with a poisoned cell, the data of [Diagnostics.fromEvalError], and the spans that the
 * sidecar codec reads back.
 */
class EffectiveViewPoisonOverlaySpec : FunSpec({

    val registry = buildRegistry(
        listOf(
            LspDoc(
                "file:///s.xdls",
                """
                root Host {
                  host {
                    name: String
                    toolchain: Toolchain
                  }
                }
                record Toolchain {
                  version: Int?
                  vendor: String = "adoptium"
                }
                """.trimIndent(),
            )
        )
    )
    val host = registry.resolveRoot("host")!!
    val toolchainRecord = host.rootProperties.first { it.name == "toolchain" }.type as ResolvedRecord

    fun poisonedEnvironment(scopeProperty: String = "version"): DefaultsEnvironment = DefaultsEnvironment.of(
        mapOf(
            toolchainRecord to mapOf(
                scopeProperty to PoisonedCell(
                    property = scopeProperty,
                    contributors = listOf(
                        PoisonContributor("plugin-a = 17", documentName = "a.xdl", loc = 0, endLoc = 5, valueLiteral = "17"),
                        PoisonContributor("plugin-b = 21", documentName = "b.xdl", loc = 10, endLoc = 15, valueLiteral = "21"),
                    ),
                    detail = "(incomparable — neither depends on the other)",
                )
            )
        ),
        errors = emptyList(),
    )

    /** The rendered view of a configuration whose `toolchain.version` is poisoned, its spans and its diagnostic. */
    fun rig(): Triple<RenderedEffectiveView, List<ProvenanceSpan>, Diagnostic> {
        val config = "host {\n  name \"app\"\n  toolchain {\n  }\n}\n"
        val parsed = Parser.parse("config", config)
        check(parsed is ParseResult.Valid)
        val result = Evaluator.evaluate(registry, parsed.file, parsed.sourceMap, poisonedEnvironment())
        check(result.errors.size == 1) { "expected exactly one conflict error; got ${result.errors}" }
        val rendered = EffectiveViewRenderer.render(result.definition!!)
        // The spans pass through the codec, a write and a read, as the server's spans do.
        val header = EffectiveViewSidecarHeader("file:///app.gradle.xdl", 1, EffectiveViewSidecarCodec.sha256(rendered.text), "ctx")
        val sidecar = EffectiveViewSidecarCodec.read(EffectiveViewSidecarCodec.write(header, rendered.spans), rendered.text)!!
        return Triple(rendered, sidecar.spans, Diagnostics.fromEvalError(result.errors[0], parsed.sourceMap))
    }

    test("a nested scalar poison re-anchors at the parent record's opening brace with the real contributors") {
        val (rendered, spans, diagnostic) = rig()
        // `version` is the poisoned property.
        (rendered.text.contains("version")) shouldBe false

        val overlay = EffectiveViewPoisonOverlay.synthesize(rendered.text, spans, listOf(diagnostic))

        val span = overlay.single()
        val expectedBrace = rendered.text.indexOf('{', rendered.text.indexOf("toolchain"))
        span.start shouldBe expectedBrace
        span.end shouldBe expectedBrace + 1
        span.omitted shouldBe "version"
        span.contributors.map { it.label } shouldBe listOf("plugin-a = 17", "plugin-b = 21")
        span.escapes shouldBe emptyList()

        // The hover of the spans renders the built span as it renders a poison span of the renderer.
        EffectiveViewSpans.render(listOf(span)) shouldBe
            "⚠ conflicting defaults: plugin-a = 17 vs plugin-b = 21 (incomparable — neither depends on the other)"
    }

    test("the wire (gson round-tripped) data shape resolves identically") {
        val (rendered, spans, diagnostic) = rig()
        diagnostic.data = JsonParser.parseString(Gson().toJson(diagnostic.data))

        val overlay = EffectiveViewPoisonOverlay.synthesize(rendered.text, spans, listOf(diagnostic))

        overlay.single().omitted shouldBe "version"
        overlay.single().contributors.map { it.label } shouldBe listOf("plugin-a = 17", "plugin-b = 21")
    }

    test("a path that doesn't resolve against the render silently drops (stale path pin)") {
        val (rendered, spans, diagnostic) = rig()
        // A path whose second segment the rendered text does not hold. The data of the diagnostic is a map.
        @Suppress("UNCHECKED_CAST")
        val data = (diagnostic.data as Map<String, Any>).toMutableMap()
        data["path"] = listOf("host", "nope", "version")
        diagnostic.data = data

        EffectiveViewPoisonOverlay.synthesize(rendered.text, spans, listOf(diagnostic)).shouldBeEmpty()
    }

    test("a path whose parent value is not a record (a list bracket) silently drops") {
        val (rendered, spans, diagnostic) = rig()
        // `name` is a `String` property, whose value opens with a quote and not a brace. The data of the diagnostic
        // is a map.
        @Suppress("UNCHECKED_CAST")
        val data = (diagnostic.data as Map<String, Any>).toMutableMap()
        data["path"] = listOf("host", "name", "version")
        diagnostic.data = data

        EffectiveViewPoisonOverlay.synthesize(rendered.text, spans, listOf(diagnostic)).shouldBeEmpty()
    }

    test("an empty path (an element-scope poison, or an older producer) never overlays") {
        val (rendered, spans, diagnostic) = rig()
        @Suppress("UNCHECKED_CAST")
        val data = (diagnostic.data as Map<String, Any>).toMutableMap()
        data["path"] = emptyList<String>()
        diagnostic.data = data

        EffectiveViewPoisonOverlay.synthesize(rendered.text, spans, listOf(diagnostic)).shouldBeEmpty()
    }

    test("a wrong-root path never anchors at the root by accident") {
        val (rendered, spans, diagnostic) = rig()
        @Suppress("UNCHECKED_CAST")
        val data = (diagnostic.data as Map<String, Any>).toMutableMap()
        data["path"] = listOf("otherRoot", "version")
        diagnostic.data = data

        EffectiveViewPoisonOverlay.synthesize(rendered.text, spans, listOf(diagnostic)).shouldBeEmpty()
    }

    test("a non-conflict diagnostic (different code) contributes nothing") {
        val (rendered, spans, diagnostic) = rig()
        diagnostic.setCode("C-SOMETHING-ELSE")

        EffectiveViewPoisonOverlay.synthesize(rendered.text, spans, listOf(diagnostic)).shouldBeEmpty()
    }

    test("a ROOT-level poison anchors at the root record's own opening brace") {
        // A poison of a property of the root, at the path `host`, `flag`.
        val rootRegistry = buildRegistry(
            listOf(LspDoc("file:///r.xdls", "root Host {\n  host {\n    name: String\n    flag: Bool?\n  }\n}\n"))
        )
        val rootHost = rootRegistry.resolveRoot("host")!!
        val env = DefaultsEnvironment.of(
            mapOf(
                rootHost to mapOf(
                    "flag" to PoisonedCell(
                        property = "flag",
                        contributors = listOf(
                            PoisonContributor("plugin-a = true", valueLiteral = "true"),
                            PoisonContributor("plugin-b = false", valueLiteral = "false"),
                        ),
                        detail = "(defined at the same specificity)",
                    )
                )
            ),
            errors = emptyList(),
        )
        val parsed = Parser.parse("config", "host {\n  name \"app\"\n}\n")
        check(parsed is ParseResult.Valid)
        val result = Evaluator.evaluate(rootRegistry, parsed.file, parsed.sourceMap, env)
        check(result.errors.size == 1)
        val rendered = EffectiveViewRenderer.render(result.definition!!)
        val header = EffectiveViewSidecarHeader("file:///app.gradle.xdl", 1, EffectiveViewSidecarCodec.sha256(rendered.text), "ctx")
        val sidecar = EffectiveViewSidecarCodec.read(EffectiveViewSidecarCodec.write(header, rendered.spans), rendered.text)
        sidecar.shouldNotBeNull()

        val overlay = EffectiveViewPoisonOverlay.synthesize(
            rendered.text, sidecar.spans, listOf(Diagnostics.fromEvalError(result.errors[0], parsed.sourceMap)),
        )

        val span = overlay.single()
        span.start shouldBe rendered.text.indexOf('{')
        span.omitted shouldBe "flag"
        EffectiveViewSpans.render(listOf(span)) shouldBe
            "⚠ conflicting defaults: plugin-a = true vs plugin-b = false (defined at the same specificity)"
    }

    test("a view headed by a qualified block name anchors against the head's last segment") {
        // Two packages declare the block name `host`, so the view is headed `a.host`
        // (`docs/specs/root-block-names.md` §1.2 and §1.3). The path of the diagnostic starts at the bare block
        // name (`docs/specs/effective-view.md` §3.6).
        val sharedRegistry = buildRegistry(
            listOf(
                LspDoc("file:///a.xdls", "package a\nroot Host {\n  host {\n    name: String\n    flag: Bool?\n  }\n}\n"),
                LspDoc("file:///b.xdls", "package b\nroot Host {\n  host {\n    other: Int?\n  }\n}\n"),
            )
        )
        val aHost = sharedRegistry.rootsAtTopLevel(listOf("a", "host")).single()
        val env = DefaultsEnvironment.of(
            mapOf(
                aHost to mapOf(
                    "flag" to PoisonedCell(
                        property = "flag",
                        contributors = listOf(
                            PoisonContributor("plugin-a = true", valueLiteral = "true"),
                            PoisonContributor("plugin-b = false", valueLiteral = "false"),
                        ),
                        detail = "(defined at the same specificity)",
                    )
                )
            ),
            errors = emptyList(),
        )
        val parsed = Parser.parse("config", "a.host {\n  name \"app\"\n}\n")
        check(parsed is ParseResult.Valid)
        val result = Evaluator.evaluate(sharedRegistry, parsed.file, parsed.sourceMap, env)
        check(result.errors.size == 1) { "expected exactly one conflict error; got ${result.errors}" }
        val rendered = EffectiveViewRenderer.render(result.definition!!, head = "a.host")
        rendered.text.lines().first() shouldBe "a.host {"
        val header = EffectiveViewSidecarHeader("file:///app.gradle.xdl", 1, EffectiveViewSidecarCodec.sha256(rendered.text), "ctx")
        val sidecar = EffectiveViewSidecarCodec.read(EffectiveViewSidecarCodec.write(header, rendered.spans), rendered.text)
        sidecar.shouldNotBeNull()

        val overlay = EffectiveViewPoisonOverlay.synthesize(
            rendered.text, sidecar.spans, listOf(Diagnostics.fromEvalError(result.errors[0], parsed.sourceMap)),
        )

        val span = overlay.single()
        span.start shouldBe rendered.text.indexOf('{')
        span.omitted shouldBe "flag"
    }

    context("a poison inside an activated extension") {
        // The path names the activated extension by its block name, which the rendered text spans with a
        // `ProvenanceSpan.Extension` (`docs/specs/effective-view.md` §3.6).

        val extRegistry = buildRegistry(
            listOf(
                LspDoc(
                    "file:///ext.xdls",
                    """
                    root Host2 with Buildable2 {
                      host2 {
                        name: String
                      }
                    }
                    trait Buildable2
                    extension Toolchain2 for Buildable2 {
                      toolchain2 {
                        version: Int?
                        vendor: String = "adoptium"
                      }
                    }
                    """.trimIndent(),
                )
            )
        )
        val toolchain2Ext = extRegistry.findExtensionsByBlockName("toolchain2").single()

        fun extPoisonedEnvironment(): DefaultsEnvironment = DefaultsEnvironment.of(
            mapOf(
                toolchain2Ext to mapOf(
                    "version" to PoisonedCell(
                        property = "version",
                        contributors = listOf(
                            PoisonContributor("plugin-a = 17", documentName = "a.xdl", loc = 0, endLoc = 5, valueLiteral = "17"),
                            PoisonContributor("plugin-b = 21", documentName = "b.xdl", loc = 10, endLoc = 15, valueLiteral = "21"),
                        ),
                        detail = "(incomparable — neither depends on the other)",
                    )
                )
            ),
            errors = emptyList(),
        )

        test("a scalar conflict on a property INSIDE an activated extension overlays ⚠ at the extension's rendered block") {
            val config = "host2 {\n  name \"app\"\n  toolchain2 {\n  }\n}\n"
            val parsed = Parser.parse("config", config)
            check(parsed is ParseResult.Valid)
            val result = Evaluator.evaluate(extRegistry, parsed.file, parsed.sourceMap, extPoisonedEnvironment())
            check(result.errors.size == 1) { "expected exactly one conflict error; got ${result.errors}" }

            val rendered = EffectiveViewRenderer.render(result.definition!!)
            // The extension's body renders its schema default `vendor`, and leaves out the poisoned `version`.
            rendered.text.contains("version") shouldBe false
            rendered.text.contains("toolchain2") shouldBe true

            val header = EffectiveViewSidecarHeader("file:///app.gradle.xdl", 1, EffectiveViewSidecarCodec.sha256(rendered.text), "ctx")
            val sidecar = EffectiveViewSidecarCodec.read(EffectiveViewSidecarCodec.write(header, rendered.spans), rendered.text)
            sidecar.shouldNotBeNull()
            // The block name of the extension has its span.
            sidecar.spans.filterIsInstance<ProvenanceSpan.Extension>().size shouldBe 1

            val diagnostic = Diagnostics.fromEvalError(result.errors[0], parsed.sourceMap)
            val overlay = EffectiveViewPoisonOverlay.synthesize(rendered.text, sidecar.spans, listOf(diagnostic))

            val span = overlay.single()
            val expectedBrace = rendered.text.indexOf('{', rendered.text.indexOf("toolchain2"))
            span.start shouldBe expectedBrace
            span.end shouldBe expectedBrace + 1
            span.omitted shouldBe "version"
            span.contributors.map { it.label } shouldBe listOf("plugin-a = 17", "plugin-b = 21")

            EffectiveViewSpans.render(listOf(span)) shouldBe
                "⚠ conflicting defaults: plugin-a = 17 vs plugin-b = 21 (incomparable — neither depends on the other)"
        }
    }
})
