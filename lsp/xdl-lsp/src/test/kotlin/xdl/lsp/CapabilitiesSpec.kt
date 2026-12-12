package xdl.lsp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import org.eclipse.lsp4j.CodeActionKind

/**
 * The capabilities that the server advertises at `initialize` ([Capabilities.build]), under each value of its
 * options. A client sends `workspace/executeCommand` only for a command that `executeCommandProvider` lists.
 */
class CapabilitiesSpec : FunSpec({

    /** The built-in commands, which the server advertises with every value of the options. */
    val allCommands = listOf(
        Coordinator.REFRESH_SCHEMAS_COMMAND, InlayHintCommands.GOTO, ReactionCommands.BIND,
        ExplainCommands.EXPLAIN_VALUE, ExplainCommands.SHOW_EFFECTIVE_DEFINITION,
        ExplainCommands.EFFECTIVE_JSON, ExplainCommands.CONTRIBUTIONS_JSON,
        ExplainCommands.CATALOG_JSON, ExplainCommands.LIST_SCRIPTS_JSON,
    )

    test("refreshSchemas and the GOTO command are advertised even with inlay hints off (GOTO backs the code lens)") {
        val caps = Capabilities.build(semanticTokensEnabled = false, inlayHintClasses = emptySet())
        caps.executeCommandProvider.commands shouldContainExactlyInAnyOrder allCommands
    }

    test("with inlay hints on, both refreshSchemas and the GOTO command are advertised") {
        val caps = Capabilities.build(
            inlayHintClasses = setOf(InlayHintProvider.Class.Defaults),
        )
        caps.executeCommandProvider.commands shouldContainExactlyInAnyOrder allCommands
    }

    test("code actions advertise both QuickFix (diagnostic fixes) and Refactor (Add Reaction)") {
        val caps = Capabilities.build()
        caps.codeActionProvider.right.codeActionKinds shouldContainExactlyInAnyOrder
            listOf(CodeActionKind.QuickFix, CodeActionKind.Refactor)
    }

    test("the Goto-Source code lens provider is advertised (always on)") {
        val caps = Capabilities.build(inlayHintClasses = emptySet())
        caps.executeCommandProvider.commands shouldContain Coordinator.REFRESH_SCHEMAS_COMMAND
        check(caps.codeLensProvider != null) { "codeLensProvider must be advertised for Goto-Source" }
    }

    test("type hierarchy is advertised in every configuration (like goto-definition)") {
        Capabilities.build().typeHierarchyProvider?.left shouldBe true
        Capabilities.build(semanticTokensEnabled = true, pullDiagnostics = true)
            .typeHierarchyProvider?.left shouldBe true
    }

    test("socket mode advertises pull diagnostics (diagnosticProvider) so xdl-lsp-client can request them") {
        val caps = Capabilities.build(pullDiagnostics = true)
        val provider = caps.diagnosticProvider
        check(provider != null) { "diagnosticProvider must be advertised for pull diagnostics" }
        check(provider.isInterFileDependencies) { "interFileDependencies must be true" }
    }

    test("stdio mode does NOT advertise pull diagnostics (an editor would starve the writer)") {
        // See `ServerEnvironment.advertisesPullDiagnostics`.
        val caps = Capabilities.build()
        check(caps.diagnosticProvider == null) {
            "diagnosticProvider must be absent in stdio mode (got ${caps.diagnosticProvider})"
        }
    }
})
