package xdl.lsp

import org.eclipse.lsp4j.CodeAction
import org.eclipse.lsp4j.CodeActionContext
import org.eclipse.lsp4j.CodeLens
import org.eclipse.lsp4j.CompletionItem
import org.eclipse.lsp4j.Diagnostic
import org.eclipse.lsp4j.DocumentSymbol
import org.eclipse.lsp4j.Hover
import org.eclipse.lsp4j.InlayHint
import org.eclipse.lsp4j.Location
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.TypeHierarchyItem
import org.eclipse.lsp4j.WorkspaceEdit
import org.eclipse.lsp4j.WorkspaceSymbol
import java.util.concurrent.CompletableFuture

/**
 * What a request is answered from: the server's state, read after the writer has run what was queued before the
 * request. The answer is then based on the notifications sent before the request.
 *
 * Only the waits hand in an [Answers]: [CoordinatorGate.afterQueuedWork] on the requesting thread, and
 * [CoordinatorGate.onWriterAfterQueuedWork] on the writer. A read of that state in a request method without the wait
 * is a compile error, since the services have no other way to read it. The requests that need nothing but a
 * document's text are answered from [SentText], which holds none of that state.
 *
 * An [Answers] is not kept beyond the lambda that it is handed to. No field stores it, and no work that runs after
 * that lambda returns captures it, on another thread or later on the same one. An answer read from a kept one would
 * be read with no wait, from state that the notifications sent since may have changed. Work that runs later gets an
 * [Answers] of its own from the task it is queued behind, as the computation of [afterCurrentEval] does.
 */
internal interface Answers {
    fun computeCompletion(uri: String, position: Position, evalDeadline: Long): List<CompletionItem>

    /**
     * Whether completion at [position] reads the tree of [uri], so that the request waits for its evaluation
     * ([afterCurrentEval]).
     */
    fun completionReadsTree(uri: String, position: Position): Boolean

    fun computeHover(uri: String, position: Position, evalDeadline: Long): Hover?

    fun computeDefinition(uri: String, position: Position): Location?

    fun computePrepareTypeHierarchy(uri: String, position: Position): List<TypeHierarchyItem>

    fun computeTypeHierarchySupertypes(item: TypeHierarchyItem): List<TypeHierarchyItem>

    fun computeTypeHierarchySubtypes(item: TypeHierarchyItem): List<TypeHierarchyItem>

    fun computeInlayHints(uri: String, evalDeadline: Long): List<InlayHint>

    fun computeCodeActions(uri: String, context: CodeActionContext, range: Range?, evalDeadline: Long): List<CodeAction>

    fun computeCodeLenses(uri: String, evalDeadline: Long): List<CodeLens>

    fun computeReferences(uri: String, position: Position, includeDeclaration: Boolean): List<Location>

    fun computePrepareRename(uri: String, position: Position): RenameInfo?

    fun computeRename(uri: String, position: Position, newName: String): CompletableFuture<WorkspaceEdit>

    fun computeWorkspaceSymbols(query: String): List<WorkspaceSymbol>

    /** The outline of [uri], which the services ask of a schema only; see [SentText]. */
    fun computeDocumentSymbols(uri: String): List<DocumentSymbol>

    /** The semantic tokens of [uri], which the services ask of a schema only; see [SentText]. */
    fun computeSemanticTokens(uri: String): IntArray

    /** The diagnostics of a pull of [uri], computed again on the writer ([CoordinatorGate.onWriterAfterQueuedWork]). */
    fun computeDiagnosticReport(uri: String): List<Diagnostic>

    /** The `xdl.effectiveJson` export of [uri], evaluated on the writer ([CoordinatorGate.onWriterAfterQueuedWork]). */
    fun computeEffectiveJson(uri: String?): String

    /**
     * The `xdl.contributionsJson` export of [uri], evaluated on the writer ([CoordinatorGate.onWriterAfterQueuedWork]).
     */
    fun computeContributionsJson(uri: String?): String

    /**
     * The result of the command [name] of a [xdl.lsp.extension.ServerExtension] ([ServerExtensions.extensionFor]),
     * computed on the writer ([CoordinatorGate.onWriterAfterQueuedWork]).
     */
    fun computeExtensionCommand(name: String, arguments: List<Any?>): Any?

    /**
     * The result of any other `workspace/executeCommand` command, after [CoordinatorGate.afterQueuedWork], or null
     * for an unknown command.
     */
    fun executeQueuedCommand(name: String?, arguments: List<Any?>): CompletableFuture<Any?>

    /**
     * The answer of [compute], for a request answered from the tree of [uri]. It is called after the writer has run
     * what was queued before the request ([CoordinatorGate.afterQueuedWork]). Such requests are code actions, inlay
     * hints, code lenses, hover, and completion where [readsTree].
     *
     * While the evaluation of the text still runs, another thread computes the answer, after that evaluation ends or
     * the request's wait for it runs out. LSP4J reads the connection's messages meanwhile, keystrokes included. The
     * answer is [empty] when the document changed in the meantime, and the client then makes the request again for
     * the new text. [compute] gets an [Answers] of its own, which it reads in place of this one, and the deadline of
     * that wait. When [readsTree] is false, the request is answered at once.
     */
    fun <T> afterCurrentEval(
        uri: String,
        empty: T,
        readsTree: Boolean = true,
        compute: Answers.(evalDeadline: Long) -> T,
    ): CompletableFuture<T>
}
