package xdl.lsp

import org.eclipse.lsp4j.CompletionItem
import org.eclipse.lsp4j.CompletionList
import org.eclipse.lsp4j.CompletionParams
import org.eclipse.lsp4j.DidChangeTextDocumentParams
import org.eclipse.lsp4j.DidCloseTextDocumentParams
import org.eclipse.lsp4j.DidOpenTextDocumentParams
import org.eclipse.lsp4j.DidSaveTextDocumentParams
import org.eclipse.lsp4j.DocumentDiagnosticParams
import org.eclipse.lsp4j.DocumentDiagnosticReport
import org.eclipse.lsp4j.RelatedFullDocumentDiagnosticReport
import org.eclipse.lsp4j.CodeAction
import org.eclipse.lsp4j.CodeActionParams
import org.eclipse.lsp4j.CodeLens
import org.eclipse.lsp4j.CodeLensParams
import org.eclipse.lsp4j.Command
import org.eclipse.lsp4j.DefinitionParams
import org.eclipse.lsp4j.DocumentSymbol
import org.eclipse.lsp4j.DocumentFormattingParams
import org.eclipse.lsp4j.DocumentOnTypeFormattingParams
import org.eclipse.lsp4j.DocumentSymbolParams
import org.eclipse.lsp4j.FoldingRange
import org.eclipse.lsp4j.FoldingRangeRequestParams
import org.eclipse.lsp4j.TextEdit
import org.eclipse.lsp4j.TypeHierarchyItem
import org.eclipse.lsp4j.TypeHierarchyPrepareParams
import org.eclipse.lsp4j.TypeHierarchySubtypesParams
import org.eclipse.lsp4j.TypeHierarchySupertypesParams
import org.eclipse.lsp4j.Hover
import org.eclipse.lsp4j.HoverParams
import org.eclipse.lsp4j.InlayHint
import org.eclipse.lsp4j.InlayHintParams
import org.eclipse.lsp4j.Location
import org.eclipse.lsp4j.LocationLink
import org.eclipse.lsp4j.PrepareRenameDefaultBehavior
import org.eclipse.lsp4j.PrepareRenameParams
import org.eclipse.lsp4j.PrepareRenameResult
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.ReferenceParams
import org.eclipse.lsp4j.RenameParams
import org.eclipse.lsp4j.SemanticTokens
import org.eclipse.lsp4j.WorkspaceEdit
import org.eclipse.lsp4j.jsonrpc.messages.Either3
import org.eclipse.lsp4j.SemanticTokensParams
import org.eclipse.lsp4j.SymbolInformation
import org.eclipse.lsp4j.jsonrpc.messages.Either
import org.eclipse.lsp4j.services.TextDocumentService
import java.util.concurrent.CompletableFuture

/**
 * The text document half of the protocol. It hands each notification to the coordinator, which queues it on its
 * writer. It answers each request through the [CoordinatorGate], in the way that `docs/specs/language-server.md` §3.2
 * gives for that request.
 */
internal class XdlTextDocumentService(
    private val coordinator: CoordinatorGate,
    /**
     * The documents of the connection that this service serves, when the socket server shares the server
     * ([XdlLanguageServer.Connection]). Null for the stdio server, whose only connection ends with the process.
     */
    private val scope: ConnectionScope? = null,
) : TextDocumentService {

    override fun didOpen(params: DidOpenTextDocumentParams) {
        // The scope records the open before the coordinator queues it, so that a connection that ends between the
        // two leaves no document open.
        scope?.opened(params.textDocument.uri)
        coordinator.onDidOpen(params.textDocument)
    }

    override fun didChange(params: DidChangeTextDocumentParams) {
        // The last change holds the whole text, since the server asks for full sync (`Capabilities.build`).
        val newText = params.contentChanges.lastOrNull()?.text ?: return
        coordinator.onDidChange(params.textDocument.uri, params.textDocument.version, newText)
    }

    override fun didClose(params: DidCloseTextDocumentParams) {
        scope?.closed(params.textDocument.uri)
        coordinator.onDidClose(params.textDocument.uri)
    }

    override fun didSave(params: DidSaveTextDocumentParams) {
        // Nothing to do, since the last `didChange` holds the saved text.
    }

    override fun completion(
        params: CompletionParams,
    ): CompletableFuture<Either<List<CompletionItem>, CompletionList>> = coordinator.afterQueuedWork {
        val uri = params.textDocument.uri
        val readsTree = completionReadsTree(uri, params.position)
        afterCurrentEval(uri, Either.forLeft(emptyList()), readsTree) { evalDeadline ->
            Either.forLeft<List<CompletionItem>, CompletionList>(computeCompletion(uri, params.position, evalDeadline))
        }
    }

    override fun hover(params: HoverParams): CompletableFuture<Hover?> = coordinator.afterQueuedWork {
        afterCurrentEval<Hover?>(params.textDocument.uri, null) { evalDeadline ->
            computeHover(params.textDocument.uri, params.position, evalDeadline)
        }
    }

    /**
     * A full report, never an unchanged one, of the diagnostics computed again on the writer
     * ([Answers.computeDiagnosticReport]). A pull right after an open then reads the text of the open, with no race
     * with the evaluation pool.
     */
    override fun diagnostic(
        params: DocumentDiagnosticParams,
    ): CompletableFuture<DocumentDiagnosticReport> = coordinator.onWriterAfterQueuedWork {
        val diagnostics = computeDiagnosticReport(params.textDocument.uri)
        DocumentDiagnosticReport(RelatedFullDocumentDiagnosticReport(diagnostics))
    }

    override fun definition(
        params: DefinitionParams,
    ): CompletableFuture<Either<MutableList<out Location>, MutableList<out LocationLink>>> =
        coordinator.afterQueuedWork {
            val location = computeDefinition(params.textDocument.uri, params.position)
            CompletableFuture.completedFuture(Either.forLeft(listOfNotNull(location).toMutableList()))
        }

    override fun prepareTypeHierarchy(
        params: TypeHierarchyPrepareParams,
    ): CompletableFuture<MutableList<TypeHierarchyItem>> = coordinator.afterQueuedWork {
        val items = computePrepareTypeHierarchy(params.textDocument.uri, params.position)
        CompletableFuture.completedFuture(items.toMutableList())
    }

    override fun typeHierarchySupertypes(
        params: TypeHierarchySupertypesParams,
    ): CompletableFuture<MutableList<TypeHierarchyItem>> = coordinator.afterQueuedWork {
        val items = computeTypeHierarchySupertypes(params.item)
        CompletableFuture.completedFuture(items.toMutableList())
    }

    override fun typeHierarchySubtypes(
        params: TypeHierarchySubtypesParams,
    ): CompletableFuture<MutableList<TypeHierarchyItem>> = coordinator.afterQueuedWork {
        val items = computeTypeHierarchySubtypes(params.item)
        CompletableFuture.completedFuture(items.toMutableList())
    }

    override fun semanticTokensFull(params: SemanticTokensParams): CompletableFuture<SemanticTokens> {
        val uri = params.textDocument.uri
        // See `SentText` for why only a configuration's tokens are answered with no wait.
        if (uri.endsWith(".xdl")) {
            return CompletableFuture.completedFuture(SemanticTokens(coordinator.sentText.computeSemanticTokens(uri).toList()))
        }
        return coordinator.afterQueuedWork { CompletableFuture.completedFuture(SemanticTokens(computeSemanticTokens(uri).toList())) }
    }

    override fun inlayHint(
        params: InlayHintParams,
    ): CompletableFuture<MutableList<InlayHint>> = coordinator.afterQueuedWork {
        afterCurrentEval(params.textDocument.uri, mutableListOf()) { evalDeadline ->
            computeInlayHints(params.textDocument.uri, evalDeadline).toMutableList()
        }
    }

    override fun codeLens(
        params: CodeLensParams,
    ): CompletableFuture<MutableList<out CodeLens>> = coordinator.afterQueuedWork {
        afterCurrentEval(params.textDocument.uri, mutableListOf()) { evalDeadline ->
            computeCodeLenses(params.textDocument.uri, evalDeadline).toMutableList()
        }
    }

    override fun documentSymbol(
        params: DocumentSymbolParams,
    ): CompletableFuture<MutableList<Either<SymbolInformation, DocumentSymbol>>> {
        val uri = params.textDocument.uri
        // See `SentText` for why only a configuration's outline is answered with no wait.
        if (uri.endsWith(".xdl")) return CompletableFuture.completedFuture(symbols(coordinator.sentText.computeDocumentSymbols(uri)))
        return coordinator.afterQueuedWork { CompletableFuture.completedFuture(symbols(computeDocumentSymbols(uri))) }
    }

    private fun symbols(outline: List<DocumentSymbol>): MutableList<Either<SymbolInformation, DocumentSymbol>> =
        outline.mapTo(mutableListOf()) { Either.forRight(it) }

    override fun formatting(
        params: DocumentFormattingParams,
    ): CompletableFuture<MutableList<out TextEdit>> {
        val lineWidth = params.options?.getNumber(LINE_WIDTH_OPTION)?.toInt()?.takeIf { it > 0 } ?: xdl.format.Formatter.DEFAULT_WIDTH
        return CompletableFuture.completedFuture(coordinator.sentText.computeFormatting(params.textDocument.uri, lineWidth).toMutableList())
    }

    override fun onTypeFormatting(
        params: DocumentOnTypeFormattingParams,
    ): CompletableFuture<MutableList<out TextEdit>> =
        // The service answers with no wait (see `SentText`), also since LSP4IJ's
        // `LSPServerSideOnTypeFormattingHelper` waits for the answer in a write action, for 500 ms at most.
        CompletableFuture.completedFuture(
            coordinator.sentText.computeOnTypeFormatting(params.textDocument.uri, params.position, params.ch).toMutableList()
        )

    override fun foldingRange(
        params: FoldingRangeRequestParams,
    ): CompletableFuture<MutableList<FoldingRange>> =
        CompletableFuture.completedFuture(coordinator.sentText.computeFoldingRanges(params.textDocument.uri).toMutableList())

    override fun codeAction(
        params: CodeActionParams,
    ): CompletableFuture<MutableList<Either<Command, CodeAction>>> = coordinator.afterQueuedWork {
        afterCurrentEval(params.textDocument.uri, mutableListOf()) { evalDeadline ->
            computeCodeActions(params.textDocument.uri, params.context, params.range, evalDeadline)
                .mapTo(mutableListOf<Either<Command, CodeAction>>()) { Either.forRight(it) }
        }
    }

    override fun references(
        params: ReferenceParams,
    ): CompletableFuture<MutableList<out Location>> = coordinator.afterQueuedWork {
        val locations = computeReferences(
            params.textDocument.uri,
            params.position,
            params.context?.isIncludeDeclaration ?: false,
        )
        val result: MutableList<out Location> = locations.toMutableList()
        CompletableFuture.completedFuture(result)
    }

    override fun prepareRename(
        params: PrepareRenameParams,
    ): CompletableFuture<Either3<Range, PrepareRenameResult, PrepareRenameDefaultBehavior>> =
        coordinator.afterQueuedWork {
            val info = computePrepareRename(params.textDocument.uri, params.position)
            val result: Either3<Range, PrepareRenameResult, PrepareRenameDefaultBehavior> = if (info != null) {
                Either3.forSecond(PrepareRenameResult(info.cursorRange, info.currentName))
            } else {
                Either3.forFirst(null)
            }
            CompletableFuture.completedFuture(result)
        }

    override fun rename(params: RenameParams): CompletableFuture<WorkspaceEdit> = coordinator.afterQueuedWork {
        computeRename(params.textDocument.uri, params.position, params.newName)
    }

    companion object {
        /**
         * The property of `FormattingOptions` that holds the client's line width in columns, such as the right
         * margin of an IDE. LSP 3.17 admits such an extra property in the options. It is optional. Without it, or
         * with a width that is not positive, the formatter uses [xdl.format.Formatter.DEFAULT_WIDTH].
         */
        const val LINE_WIDTH_OPTION = "xdl.lineWidth"
    }
}
