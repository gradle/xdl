package xdl.lsp

import org.eclipse.lsp4j.FileEvent
import org.eclipse.lsp4j.TextDocumentItem
import org.eclipse.lsp4j.WorkspaceFolder
import java.util.concurrent.CompletableFuture

/**
 * The part of the [Coordinator] that the services are given ([XdlTextDocumentService], [XdlWorkspaceService]). The
 * services hand the client's notifications in through it. They answer each request through one of its waits, from
 * the [Answers] that the wait hands in, or from [sentText]. Nothing else of the server's state is read through it
 * (see [Answers]).
 */
internal interface CoordinatorGate {
    fun onDidOpen(item: TextDocumentItem)

    fun onDidChange(uri: String, version: Int, newText: String)

    fun onDidSave(uri: String)

    fun onDidClose(uri: String)

    fun onDidChangeWatchedFiles(events: List<FileEvent>)

    fun onDidChangeWorkspaceFolders(added: List<WorkspaceFolder>, removed: List<WorkspaceFolder>)

    /**
     * [answer], computed on the calling thread after the writer has run every task queued before this call. [answer]
     * reads the [Answers] handed in, which it does not keep (see [Answers]).
     */
    fun <T> afterQueuedWork(answer: Answers.() -> CompletableFuture<T>): CompletableFuture<T>

    /**
     * The result of [compute], run on the writer after it has run every task queued before this call. [compute]
     * reads the [Answers] handed in, which it does not keep (see [Answers]).
     */
    fun <T> onWriterAfterQueuedWork(compute: Answers.() -> T): CompletableFuture<T>

    /** The server extensions present, fixed at construction, to which a command of theirs is routed. */
    val extensions: ServerExtensions

    /** The requests answered with no wait, from only the text last sent by the client ([SentText]). */
    val sentText: SentText
}
