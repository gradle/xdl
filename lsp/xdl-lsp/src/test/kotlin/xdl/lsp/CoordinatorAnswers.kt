package xdl.lsp

// The requests of the language server, for a spec to call on a `Coordinator`.

import org.eclipse.lsp4j.CodeActionContext
import org.eclipse.lsp4j.ExecuteCommandParams
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.TypeHierarchyItem
import java.util.concurrent.CompletableFuture

/**
 * The result of [block], computed on the calling thread after the writer of [this] coordinator has run what was
 * queued before the call ([Coordinator.afterQueuedWork]), as the answer to a request is. [block] must not keep its
 * [Answers] (see [Answers]).
 */
internal fun <T> Coordinator.answer(block: Answers.() -> T): T =
    afterQueuedWork { CompletableFuture.completedFuture(block()) }.get()

// region Answers on the coordinator
// The members of `Answers`, each answered by `answer`, and formatting, answered from `SentText` as its request is.
// By default, a wait for an evaluation has the deadline of the coordinator (`currentEvalTimeoutMillis`).

private fun Coordinator.defaultEvalDeadline(): Long = Coordinator.monotonicMillis() + currentEvalTimeoutMillis

internal fun Coordinator.computeCompletion(uri: String, position: Position, evalDeadline: Long = defaultEvalDeadline()) =
    answer { computeCompletion(uri, position, evalDeadline) }

internal fun Coordinator.computeHover(uri: String, position: Position, evalDeadline: Long = defaultEvalDeadline()) =
    answer { computeHover(uri, position, evalDeadline) }

internal fun Coordinator.computeDefinition(uri: String, position: Position) = answer { computeDefinition(uri, position) }

internal fun Coordinator.computePrepareTypeHierarchy(uri: String, position: Position) =
    answer { computePrepareTypeHierarchy(uri, position) }

internal fun Coordinator.computeTypeHierarchySupertypes(item: TypeHierarchyItem) = answer { computeTypeHierarchySupertypes(item) }

internal fun Coordinator.computeTypeHierarchySubtypes(item: TypeHierarchyItem) = answer { computeTypeHierarchySubtypes(item) }

internal fun Coordinator.computeInlayHints(uri: String, evalDeadline: Long = defaultEvalDeadline()) =
    answer { computeInlayHints(uri, evalDeadline) }

internal fun Coordinator.computeCodeActions(
    uri: String,
    context: CodeActionContext,
    range: Range? = null,
    evalDeadline: Long = defaultEvalDeadline(),
) = answer { computeCodeActions(uri, context, range, evalDeadline) }

internal fun Coordinator.computeCodeLenses(uri: String, evalDeadline: Long = defaultEvalDeadline()) =
    answer { computeCodeLenses(uri, evalDeadline) }

internal fun Coordinator.computeReferences(uri: String, position: Position, includeDeclaration: Boolean) =
    answer { computeReferences(uri, position, includeDeclaration) }

internal fun Coordinator.computePrepareRename(uri: String, position: Position) = answer { computePrepareRename(uri, position) }

internal fun Coordinator.computeRename(uri: String, position: Position, newName: String) =
    answer { computeRename(uri, position, newName) }

internal fun Coordinator.computeWorkspaceSymbols(query: String) = answer { computeWorkspaceSymbols(query) }

internal fun Coordinator.computeDocumentSymbols(uri: String) = answer { computeDocumentSymbols(uri) }

internal fun Coordinator.computeSemanticTokens(uri: String) = answer { computeSemanticTokens(uri) }

internal fun Coordinator.computeFormatting(uri: String) = sentText.computeFormatting(uri)

// endregion

/** A `workspace/executeCommand` request for [name], sent as a client would ([XdlWorkspaceService.executeCommand]). */
internal fun Coordinator.executeCommand(name: String, arguments: List<Any?>): CompletableFuture<Any?> =
    XdlWorkspaceService(this).executeCommand(ExecuteCommandParams(name, arguments))
