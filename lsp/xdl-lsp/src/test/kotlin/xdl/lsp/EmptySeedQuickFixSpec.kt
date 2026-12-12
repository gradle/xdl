package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import org.eclipse.lsp4j.CodeActionKind
import org.eclipse.lsp4j.Diagnostic
import org.eclipse.lsp4j.DiagnosticSeverity
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.TextEdit
import xdl.data.ParseResult
import xdl.data.Parser
import xdl.eval.ContainerOrigin
import xdl.eval.DefaultsEnvironment
import xdl.eval.DiagnosticCodes
import xdl.eval.EffectivePrimitive
import xdl.eval.Evaluator
import xdl.eval.ListComposedCell
import xdl.eval.ListDescriptor
import xdl.eval.NamedSchema
import xdl.eval.PrimitiveKind
import xdl.eval.PrimitiveValue
import xdl.eval.RegistryBuildResult
import xdl.eval.ResolvedPrimitive
import xdl.eval.SchemaRegistry
import xdl.eval.ScopeKey
import xdl.eval.foldList
import xdl.text.SourceMap

/**
 * The fix of the `W-COMPOSE-NONEMPTY-EMPTY-SEED` warning by [EmptySeedQuickFix], which replaces a bare `[]` or `[:]`
 * seed with `{ reset [] }` or `{ reset [:] }`. Most tests build the [Diagnostic], the text and the [SourceMap] by
 * hand, since the range of the diagnostic is the literal to replace.
 */
class EmptySeedQuickFixSpec : FunSpec({

    val uri = "file:///app.gradle.xdl"

    /** A diagnostic whose range is the first [needle] in [text], as the evaluator's warning has it. */
    fun diagnosticFor(
        text: String,
        needle: String,
        message: String = "'$needle' sets an empty seed but 1 contributed element(s) remain — write " +
            "'{ reset $needle }' to empty the value (${DiagnosticCodes.W_COMPOSE_NONEMPTY_EMPTY_SEED})",
        severity: DiagnosticSeverity = DiagnosticSeverity.Warning,
        source: String = Diagnostics.SOURCE_XDL_EVAL,
        code: String? = DiagnosticCodes.W_COMPOSE_NONEMPTY_EMPTY_SEED,
    ): Triple<Diagnostic, String, SourceMap> {
        val sourceMap = SourceMap.build(text)
        val loc = text.indexOf(needle)
        check(loc >= 0) { "'$needle' not found in fixture text" }
        val range = Positions.rangeFor(loc, loc + needle.length, sourceMap)
        val diagnostic = Diagnostic(range, message, severity, source).apply { code?.let { setCode(it) } }
        return Triple(diagnostic, text, sourceMap)
    }

    test("a bare '[]' literal offers 'Convert to \\'{ reset [] }\\'' replacing exactly the literal") {
        val text = "javaLib {\n  name \"app\"\n  tags []\n}\n"
        val (diagnostic, _, sourceMap) = diagnosticFor(text, "[]")

        val actions = EmptySeedQuickFix.actionsFor(uri, diagnostic, text, sourceMap)

        actions.map { it.title } shouldBe listOf("Convert to '{ reset [] }'")
        val action = actions.single()
        action.kind shouldBe CodeActionKind.QuickFix
        action.diagnostics shouldBe listOf(diagnostic)
        action.edit.changes[uri]!!.single() shouldBe TextEdit(diagnostic.range, "{ reset [] }")
    }

    test("a bare '[:]' literal offers 'Convert to \\'{ reset [:] }\\'' replacing exactly the literal") {
        val text = "javaLib {\n  name \"app\"\n  tags [:]\n}\n"
        val (diagnostic, _, sourceMap) = diagnosticFor(text, "[:]")

        val actions = EmptySeedQuickFix.actionsFor(uri, diagnostic, text, sourceMap)

        actions.map { it.title } shouldBe listOf("Convert to '{ reset [:] }'")
        val action = actions.single()
        action.kind shouldBe CodeActionKind.QuickFix
        action.diagnostics shouldBe listOf(diagnostic)
        action.edit.changes[uri]!!.single() shouldBe TextEdit(diagnostic.range, "{ reset [:] }")
    }

    test("no action when the text at the diagnostic's range no longer reads '[]'/'[:]' (stale diagnostic)") {
        // The text at the diagnostic's range changed after the diagnostic was computed.
        val text = "ab\n"
        val diagnostic = Diagnostic(
            Range(Position(0, 0), Position(0, 2)),
            "'[]' sets an empty seed but 1 contributed element(s) remain — write '{ reset [] }' to empty " +
                "the value (${DiagnosticCodes.W_COMPOSE_NONEMPTY_EMPTY_SEED})",
            DiagnosticSeverity.Warning,
            Diagnostics.SOURCE_XDL_EVAL,
        ).apply { setCode(DiagnosticCodes.W_COMPOSE_NONEMPTY_EMPTY_SEED) }

        EmptySeedQuickFix.actionsFor(uri, diagnostic, text, SourceMap.build(text)) shouldBe emptyList()
    }

    test("no action when the diagnostic carries no code (postdates S2, or a foreign diagnostic)") {
        val text = "javaLib {\n  name \"app\"\n  tags []\n}\n"
        val (diagnostic, _, sourceMap) = diagnosticFor(text, "[]", code = null)

        EmptySeedQuickFix.actionsFor(uri, diagnostic, text, sourceMap) shouldBe emptyList()
    }

    test("no action for a non-eval-source diagnostic, even with the right code and range") {
        val text = "javaLib {\n  name \"app\"\n  tags []\n}\n"
        val (diagnostic, _, sourceMap) = diagnosticFor(text, "[]", source = Diagnostics.SOURCE_XDL_PARSE)

        EmptySeedQuickFix.actionsFor(uri, diagnostic, text, sourceMap) shouldBe emptyList()
    }

    test("no action for an Error-severity diagnostic, even with the right code and range") {
        val text = "javaLib {\n  name \"app\"\n  tags []\n}\n"
        val (diagnostic, _, sourceMap) = diagnosticFor(text, "[]", severity = DiagnosticSeverity.Error)

        EmptySeedQuickFix.actionsFor(uri, diagnostic, text, sourceMap) shouldBe emptyList()
    }

    test("no action for a foreign code sharing everything else") {
        val text = "javaLib {\n  name \"app\"\n  tags []\n}\n"
        val (diagnostic, _, sourceMap) = diagnosticFor(text, "[]", code = DiagnosticCodes.C_DEFAULT_CONFLICT)

        EmptySeedQuickFix.actionsFor(uri, diagnostic, text, sourceMap) shouldBe emptyList()
    }

    context("end to end") {
        // A warning of `Evaluator.evaluate`, as `Diagnostics.fromEvalWarning` gives it, with its range, its source and
        // its code.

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

        fun contributingListEnvironment(): DefaultsEnvironment {
            val descriptor = ListDescriptor(
                append = listOf(EffectivePrimitive(PrimitiveValue.Str("from-plugin"), ResolvedPrimitive(PrimitiveKind.String), -1, -1)),
            )
            val origin = ContainerOrigin(
                documentName = "plugin.xdl", loc = 0, endLoc = 0, layer = "plugin", label = "plugin",
                scope = ScopeKey.Root("host"), contributor = "plugin",
            )
            val cell = ListComposedCell(
                origins = listOf(origin),
                descriptors = listOf(descriptor),
                fold = foldList(listOf(descriptor)),
                cellPoison = null,
            )
            return DefaultsEnvironment.of(mapOf(host to mapOf("items" to cell)), errors = emptyList())
        }

        test("end-to-end: fixes a real empty-seed warning off Evaluator.evaluate + Diagnostics.fromEvalWarning") {
            val text = "host {\n  items []\n}\n"
            val parsed = Parser.parse("config", text)
            check(parsed is ParseResult.Valid) { "config failed to parse: $parsed" }
            val result = Evaluator.evaluate(registry, parsed.file, parsed.sourceMap, contributingListEnvironment())
            check(result.warnings.size == 1) { "expected exactly one warning; got ${result.warnings}" }

            val diagnostic = Diagnostics.fromEvalWarning(result.warnings[0], parsed.sourceMap)
            diagnostic.code?.left shouldBe DiagnosticCodes.W_COMPOSE_NONEMPTY_EMPTY_SEED

            val actions = EmptySeedQuickFix.actionsFor(uri, diagnostic, text, parsed.sourceMap)

            actions.map { it.title } shouldBe listOf("Convert to '{ reset [] }'")
            actions.single().edit.changes[uri]!!.single() shouldBe TextEdit(diagnostic.range, "{ reset [] }")
        }
    }
})
