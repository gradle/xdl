package xdl.lsp

import com.google.gson.JsonObject
import org.eclipse.lsp4j.CodeActionKind
import org.eclipse.lsp4j.CodeActionOptions
import org.eclipse.lsp4j.CodeLensOptions
import org.eclipse.lsp4j.CompletionOptions
import org.eclipse.lsp4j.DiagnosticRegistrationOptions
import org.eclipse.lsp4j.DocumentOnTypeFormattingOptions
import org.eclipse.lsp4j.ExecuteCommandOptions
import org.eclipse.lsp4j.PositionEncodingKind
import org.eclipse.lsp4j.RenameOptions
import org.eclipse.lsp4j.SaveOptions
import org.eclipse.lsp4j.SemanticTokensLegend
import org.eclipse.lsp4j.SemanticTokensServerFull
import org.eclipse.lsp4j.SemanticTokensWithRegistrationOptions
import org.eclipse.lsp4j.ServerCapabilities
import org.eclipse.lsp4j.TextDocumentSyncKind
import org.eclipse.lsp4j.TextDocumentSyncOptions
import org.eclipse.lsp4j.WorkspaceFoldersOptions
import org.eclipse.lsp4j.WorkspaceServerCapabilities
import org.eclipse.lsp4j.jsonrpc.messages.Either

/** The capabilities that the server answers `initialize` with, and the commands of the server. */
internal object Capabilities {
    /**
     * The capabilities of the server. They hold semantic tokens when [semanticTokensEnabled], inlay hints when
     * [inlayHintClasses] is not empty, and pull diagnostics when [pullDiagnostics]. Their commands are those of the
     * server and [extensionCommands], the commands of the extensions present ([ServerExtensions.commands]). Their
     * `experimental` field announces [extensionFeatures], the features of the extensions present
     * ([ServerExtensions.features]).
     */
    fun build(
        semanticTokensEnabled: Boolean = false,
        inlayHintClasses: Set<InlayHintProvider.Class> = emptySet(),
        pullDiagnostics: Boolean = false,
        extensionCommands: List<String> = emptyList(),
        extensionFeatures: Map<String, Int> = emptyMap(),
    ): ServerCapabilities = ServerCapabilities().apply {
        positionEncoding = PositionEncodingKind.UTF16
        textDocumentSync = Either.forRight(
            TextDocumentSyncOptions().apply {
                openClose = true
                change = TextDocumentSyncKind.Full
                save = Either.forRight(SaveOptions().apply { includeText = false })
            }
        )
        workspace = WorkspaceServerCapabilities().apply {
            workspaceFolders = WorkspaceFoldersOptions().apply {
                setSupported(true)
                setChangeNotifications(Either.forRight(true))
            }
        }
        // `{` opens completion in the empty body that it starts, where the properties and the extensions of the
        // body are offered. The completion of a type name in a `.xdls` has no trigger character. A user asks for it
        // at a position that `SchemaCompletionContext` reads, such as after `: Ver`.
        //
        // Deliberate: `.` is not a trigger character, so that typing the dot of a qualified head opens no
        // completion. A request at a dotted head, from the user or from a client as letters follow the dot, gets the
        // qualified continuation (`CompletionContext.QualifiedPartial`). The completion reads no
        // `CompletionParams.context.triggerKind` to set a typed dot apart from such a request, since VS Code's quick
        // suggestions send `Invoked` too. Leaving `.` out of the trigger characters is then the only way to keep the
        // dot from opening completion.
        //
        // Deliberate: each item carries its documentation and its detail, and the server resolves no item. LSP4IJ's
        // `LSPCompletionProposal.needToResolveCompletionDetail` resolves a listed item only when its `detail` is
        // null. An item with a detail and no documentation would then never show its documentation there.
        completionProvider = CompletionOptions().apply {
            resolveProvider = false
            triggerCharacters = listOf("{")
        }
        hoverProvider = Either.forLeft(true)
        definitionProvider = Either.forLeft(true)
        // Type hierarchy takes no option, as goto-definition does, since its requests read the universes as the other
        // requests do. A document that is not a schema gets no item.
        typeHierarchyProvider = Either.forLeft(true)
        // Which deployment advertises pull diagnostics is `ServerEnvironment.advertisesPullDiagnostics`.
        // `interFileDependencies` is true, since the diagnostics of a configuration change with its schemas.
        if (pullDiagnostics) {
            diagnosticProvider = DiagnosticRegistrationOptions(
                /* interFileDependencies = */ true,
                /* workspaceDiagnostics = */ false,
            )
        }
        documentSymbolProvider = Either.forLeft(true)
        workspaceSymbolProvider = Either.forLeft(true)
        foldingRangeProvider = Either.forLeft(true)
        referencesProvider = Either.forLeft(true)
        renameProvider = Either.forRight(
            RenameOptions().apply { prepareProvider = true }
        )
        documentFormattingProvider = Either.forLeft(true)
        // On-type formatting indents a new line at Enter, and a closer typed on a line of its own (`OnTypeIndent`).
        documentOnTypeFormattingProvider = DocumentOnTypeFormattingOptions(
            OnTypeIndent.TRIGGERS.first(), OnTypeIndent.TRIGGERS.drop(1),
        )
        codeActionProvider = Either.forRight(
            CodeActionOptions().apply {
                // The kinds of the actions:
                // - `QuickFix`, the fixes of a diagnostic and the missing-property fix at the cursor;
                // - `Refactor`, the "Add Reaction" action on a reaction target in a `.xdls`, and, as its sub-kind
                //   `refactor.rewrite`, the "Compose as" rewrite of a container value in a `.xdl`.
                codeActionKinds = listOf(CodeActionKind.QuickFix, CodeActionKind.Refactor)
                resolveProvider = false
            }
        )
        // Code lenses take no option, since a generated copy and an effective view get their lens whatever the
        // options. The options gate the lenses of a configuration (`Coordinator.computeCodeLenses`). Each lens
        // carries its command, and the server resolves no lens.
        codeLensProvider = CodeLensOptions().apply { resolveProvider = false }
        if (semanticTokensEnabled) {
            semanticTokensProvider = SemanticTokensWithRegistrationOptions().apply {
                legend = SemanticTokensLegend(
                    xdl.lsp.SemanticTokensLegend.tokenTypes,
                    xdl.lsp.SemanticTokensLegend.tokenModifiers,
                )
                full = Either.forRight(SemanticTokensServerFull().apply { delta = false })
            }
        }
        if (inlayHintClasses.isNotEmpty()) {
            inlayHintProvider = Either.forLeft(true)
        }
        executeCommandProvider = ExecuteCommandOptions(BUILT_IN_COMMANDS + extensionCommands)
        // Deliberate: with no feature to announce, the server sends the announcement, and does not leave it out like a
        // provider that is off. Every server then answers with the shape of `docs/specs/language-server.md` §7.1,
        // whatever extensions it carries.
        experimental = announcement(extensionFeatures)
    }

    const val ANNOUNCEMENT_KEY = "xdl"

    const val FEATURES_KEY = "features"

    /**
     * The value of `capabilities.experimental` that announces [features] (`docs/specs/language-server.md` §7.1). Under
     * [ANNOUNCEMENT_KEY], it holds an object whose [FEATURES_KEY] maps each feature to its version. These two constants
     * are the authority for the keys, and `ANNOUNCEMENT_KEY` and `FEATURES_KEY` in `Main.kt` of `:xdl-lsp-client` and
     * in `org.xdl.ide.XdlServerFeatures` mirror them as values.
     *
     * Deliberate: the announcement holds only the features of the extensions, and not the server's own commands and
     * exports; see §7.1.
     */
    fun announcement(features: Map<String, Int>): JsonObject {
        val versions = JsonObject()
        features.toSortedMap().forEach { (feature, version) -> versions.addProperty(feature, version) }
        return JsonObject().apply { add(ANNOUNCEMENT_KEY, JsonObject().apply { add(FEATURES_KEY, versions) }) }
    }

    /**
     * The `workspace/executeCommand` commands of the server, and not of an extension, advertised whatever the
     * initialization options. The JSON exports are [ExplainCommands.JSON_EXPORTS], so that the list that declares an
     * export also advertises it.
     */
    val BUILT_IN_COMMANDS: List<String> = listOf(
        Coordinator.REFRESH_SCHEMAS_COMMAND, InlayHintCommands.GOTO, ReactionCommands.BIND,
        ExplainCommands.EXPLAIN_VALUE, ExplainCommands.SHOW_EFFECTIVE_DEFINITION,
    ) + ExplainCommands.JSON_EXPORTS
}
