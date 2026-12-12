package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import org.eclipse.lsp4j.Diagnostic
import org.eclipse.lsp4j.DiagnosticSeverity
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.Range
import xdl.data.ParseResult
import xdl.data.Parser
import xdl.defaults.DefaultsComposer
import xdl.eval.DiagnosticCodes
import xdl.eval.NamedSchema
import xdl.eval.RegistryBuildResult
import xdl.eval.SchemaRegistry
import xdl.text.SourceMap

/**
 * The quick fix that deletes the property assignment that a `W-DEFAULT-REDUNDANT` warning reports
 * ([RedundantDefaultQuickFix]), over the span that [widenRedundantDeletion] widens.
 */
class RedundantDefaultQuickFixSpec : FunSpec({

    val uri = "file:///settings.gradle.xdl"

    fun diagnosticFor(
        text: String,
        needle: String,
        message: String = "redundant default for property 'p' on root 'T': trait C = true repeats an " +
            "identical contribution at the same specificity (${DiagnosticCodes.W_DEFAULT_REDUNDANT})",
        severity: DiagnosticSeverity = DiagnosticSeverity.Warning,
        source: String = Diagnostics.SOURCE_XDL_EVAL,
        code: String? = DiagnosticCodes.W_DEFAULT_REDUNDANT,
    ): Triple<Diagnostic, String, SourceMap> {
        val sourceMap = SourceMap.build(text)
        val loc = text.indexOf(needle)
        check(loc >= 0) { "'$needle' not found in fixture text" }
        val range = Positions.rangeFor(loc, loc + needle.length, sourceMap)
        val diagnostic = Diagnostic(range, message, severity, source).apply { code?.let { setCode(it) } }
        return Triple(diagnostic, text, sourceMap)
    }

    context("widenRedundantDeletion's three shapes, pinned directly") {
        test("padded-by-a-single-space shape: 'Component { p true }' -> 'Component { }'") {
            val text = "host {\n  defaults [\n    Component { publishJavadoc true }\n    Component { publishJavadoc true }\n  ]\n}\n"
            val sourceMap = SourceMap.build(text)
            // The later of the two identical rules is the one that the warning reports.
            val loc = text.lastIndexOf("publishJavadoc true")
            val range = Positions.rangeFor(loc, loc + "publishJavadoc true".length, sourceMap)
            val diag = Diagnostic(
                range,
                "redundant default for property 'p' on root 'T': trait C = true repeats an identical " +
                    "contribution at the same specificity (${DiagnosticCodes.W_DEFAULT_REDUNDANT})",
                DiagnosticSeverity.Warning,
                Diagnostics.SOURCE_XDL_EVAL,
            ).apply { setCode(DiagnosticCodes.W_DEFAULT_REDUNDANT) }

            val actions = RedundantDefaultQuickFix.actionsFor(uri, diag, text, sourceMap)

            actions.map { it.title } shouldBe listOf("Remove redundant default")
            val edit = actions.single().edit.changes[uri]!!.single()
            edit.newText shouldBe ""
            val applied = text.substring(0, sourceMap.offsetOfLspPosition(edit.range.start)) +
                text.substring(sourceMap.offsetOfLspPosition(edit.range.end))
            applied shouldBe "host {\n  defaults [\n    Component { publishJavadoc true }\n    Component { }\n  ]\n}\n"
        }

        test("comma-sibling shape: '{ a 1, b 2 }' deleting 'a 1' leaves '{ b 2 }'") {
            val text = "host {\n  defaults [\n    C { a 1, b 2 }\n  ]\n}\n"
            val (diagnostic, _, sourceMap) = diagnosticFor(text, "a 1")

            val actions = RedundantDefaultQuickFix.actionsFor(uri, diagnostic, text, sourceMap)

            val edit = actions.single().edit.changes[uri]!!.single()
            val applied = text.substring(0, sourceMap.offsetOfLspPosition(edit.range.start)) +
                text.substring(sourceMap.offsetOfLspPosition(edit.range.end))
            applied shouldBe "host {\n  defaults [\n    C { b 2 }\n  ]\n}\n"
        }

        test("alone-on-its-own-line shape: a multi-line rule body's sole assignment leaves no blank line") {
            val text = "host {\n  defaults [\n    Component {\n      publishJavadoc true\n    }\n  ]\n}\n"
            val (diagnostic, _, sourceMap) = diagnosticFor(text, "publishJavadoc true")

            val actions = RedundantDefaultQuickFix.actionsFor(uri, diagnostic, text, sourceMap)

            val edit = actions.single().edit.changes[uri]!!.single()
            val applied = text.substring(0, sourceMap.offsetOfLspPosition(edit.range.start)) +
                text.substring(sourceMap.offsetOfLspPosition(edit.range.end))
            applied shouldBe "host {\n  defaults [\n    Component {\n    }\n  ]\n}\n"
        }
    }

    context("negative gates") {
        // Diagnostics that differ from the warning in one field each.
        test("no action for a foreign code sharing everything else") {
            val text = "host {\n  defaults [\n    Component { publishJavadoc true }\n  ]\n}\n"
            val (diagnostic, _, sourceMap) = diagnosticFor(text, "publishJavadoc true", code = DiagnosticCodes.C_DEFAULT_CONFLICT)

            RedundantDefaultQuickFix.actionsFor(uri, diagnostic, text, sourceMap) shouldBe emptyList()
        }

        test("no action when the diagnostic carries no code") {
            val text = "host {\n  defaults [\n    Component { publishJavadoc true }\n  ]\n}\n"
            val (diagnostic, _, sourceMap) = diagnosticFor(text, "publishJavadoc true", code = null)

            RedundantDefaultQuickFix.actionsFor(uri, diagnostic, text, sourceMap) shouldBe emptyList()
        }

        test("no action for a non-eval-source diagnostic, even with the right code and range") {
            val text = "host {\n  defaults [\n    Component { publishJavadoc true }\n  ]\n}\n"
            val (diagnostic, _, sourceMap) = diagnosticFor(text, "publishJavadoc true", source = Diagnostics.SOURCE_XDL_PARSE)

            RedundantDefaultQuickFix.actionsFor(uri, diagnostic, text, sourceMap) shouldBe emptyList()
        }

        test("no action for an Error-severity diagnostic, even with the right code and range") {
            val text = "host {\n  defaults [\n    Component { publishJavadoc true }\n  ]\n}\n"
            val (diagnostic, _, sourceMap) = diagnosticFor(text, "publishJavadoc true", severity = DiagnosticSeverity.Error)

            RedundantDefaultQuickFix.actionsFor(uri, diagnostic, text, sourceMap) shouldBe emptyList()
        }

        test("no action for a reversed (end-before-start) range") {
            // `SourceMap.offsetOf` clamps a position past the end of the text, so a reversed range is the only invalid
            // range that reaches the fix.
            val text = "ab\ncd\n"
            val diagnostic = Diagnostic(
                Range(Position(1, 0), Position(0, 0)),
                "redundant default (${DiagnosticCodes.W_DEFAULT_REDUNDANT})",
                DiagnosticSeverity.Warning,
                Diagnostics.SOURCE_XDL_EVAL,
            ).apply { setCode(DiagnosticCodes.W_DEFAULT_REDUNDANT) }

            RedundantDefaultQuickFix.actionsFor(uri, diagnostic, text, SourceMap.build(text)) shouldBe emptyList()
        }
    }

    context("end-to-end") {
        // The warning that `DefaultsComposer.resolve` reports, at the document in which the two rules are written.
        val registry = run {
            val build = SchemaRegistry.build(
                listOf(
                    NamedSchema(
                        "s.xdls",
                        """
                        package demo
                        trait Component { publishJavadoc: Bool? }
                        root JavaLibrary with Component {
                          javaLibrary {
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

        test("end-to-end: fixes a real W-DEFAULT-REDUNDANT warning at the definition-site document") {
            val text = "host {\n  defaults [\n    Component { publishJavadoc true }\n    Component { publishJavadoc true }\n  ]\n}\n"
            val documentName = "file:///settings.gradle.xdl"
            val parsed = Parser.parse(documentName, text)
            check(parsed is ParseResult.Valid) { "source failed to parse: $parsed" }
            val inputs = DefaultsComposer.extract(documentName, parsed.file, registry)
            val environment = DefaultsComposer.resolve(registry, inputs, "settings").environment
            val warning = environment.warnings.single { it.message.contains(DiagnosticCodes.W_DEFAULT_REDUNDANT) }
            warning.documentName shouldBe documentName

            // The server publishes the warning on the document in which the rules are written, as on any other
            // configuration (`computeXdlEval` in `Coordinator.kt`).
            val diagnostic = Diagnostics.fromRegistryWarning(warning, parsed.sourceMap)
            diagnostic.code?.left shouldBe DiagnosticCodes.W_DEFAULT_REDUNDANT

            val actions = RedundantDefaultQuickFix.actionsFor(documentName, diagnostic, text, parsed.sourceMap)

            actions.map { it.title } shouldBe listOf("Remove redundant default")
            val edit = actions.single().edit.changes[documentName]!!.single()
            edit.newText shouldBe ""
            val applied = text.substring(0, parsed.sourceMap.offsetOfLspPosition(edit.range.start)) +
                text.substring(parsed.sourceMap.offsetOfLspPosition(edit.range.end))
            applied shouldBe "host {\n  defaults [\n    Component { publishJavadoc true }\n    Component { }\n  ]\n}\n"
        }
    }
})
