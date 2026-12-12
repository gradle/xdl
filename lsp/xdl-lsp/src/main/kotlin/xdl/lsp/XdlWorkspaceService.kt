package xdl.lsp

import org.eclipse.lsp4j.DidChangeConfigurationParams
import org.eclipse.lsp4j.DidChangeWatchedFilesParams
import org.eclipse.lsp4j.DidChangeWorkspaceFoldersParams
import org.eclipse.lsp4j.ExecuteCommandParams
import org.eclipse.lsp4j.SymbolInformation
import org.eclipse.lsp4j.WorkspaceSymbol
import org.eclipse.lsp4j.WorkspaceSymbolParams
import org.eclipse.lsp4j.jsonrpc.messages.Either
import org.eclipse.lsp4j.services.WorkspaceService
import java.util.concurrent.CompletableFuture

/**
 * The workspace half of the protocol. It answers each request as [XdlTextDocumentService] does, after the wait for
 * the writer, from the [Answers] that the wait hands in.
 */
internal class XdlWorkspaceService(
    private val coordinator: CoordinatorGate,
) : WorkspaceService {

    override fun didChangeConfiguration(params: DidChangeConfigurationParams) {
        // The server reads no setting from this notification; its options are the initialization options.
    }

    override fun didChangeWatchedFiles(params: DidChangeWatchedFilesParams) {
        coordinator.onDidChangeWatchedFiles(params.changes)
    }

    override fun didChangeWorkspaceFolders(params: DidChangeWorkspaceFoldersParams) {
        coordinator.onDidChangeWorkspaceFolders(
            params.event.added.orEmpty(),
            params.event.removed.orEmpty(),
        )
    }

    override fun executeCommand(params: ExecuteCommandParams): CompletableFuture<Any?> {
        val arguments = params.arguments.orEmpty()
        // Each command waits for the writer to run what was queued before it. The two exports that evaluate a
        // document are computed on the writer, as that wait.
        return when (val name = params.command) {
            ExplainCommands.EFFECTIVE_JSON ->
                coordinator.onWriterAfterQueuedWork<Any?> { computeEffectiveJson(ExplainCommands.parseSingleString(arguments)) }
            ExplainCommands.CONTRIBUTIONS_JSON ->
                coordinator.onWriterAfterQueuedWork<Any?> { computeContributionsJson(ExplainCommands.parseSingleString(arguments)) }
            // An extension's command is computed on the writer, since its `WriterView` reads the writer's state.
            else -> if (coordinator.extensions.extensionFor(name) != null) {
                // The trace times only the wait for the writer here, and not the command.
                val queued = System.nanoTime()
                coordinator.onWriterAfterQueuedWork<Any?> {
                    if (Timing.enabled) Timing.log("writer.wait", "command" to name, "ms" to (System.nanoTime() - queued) / 1_000_000)
                    computeExtensionCommand(name, arguments)
                }
            } else {
                coordinator.afterQueuedWork { executeQueuedCommand(name, arguments) }
            }
        }
    }

    override fun symbol(
        params: WorkspaceSymbolParams,
    ): CompletableFuture<Either<MutableList<out SymbolInformation>, MutableList<out WorkspaceSymbol>>> =
        coordinator.afterQueuedWork {
            val symbols = computeWorkspaceSymbols(params.query.orEmpty())
            val result: Either<MutableList<out SymbolInformation>, MutableList<out WorkspaceSymbol>> =
                Either.forRight(symbols.toMutableList())
            CompletableFuture.completedFuture(result)
        }
}
