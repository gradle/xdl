package org.xdl.ide.visual

import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiManager
import com.intellij.util.concurrency.AppExecutorUtil
import com.redhat.devtools.lsp4ij.LanguageServerItem
import com.redhat.devtools.lsp4ij.LanguageServiceAccessor
import org.xdl.ide.XdlLanguageServerFactory
import java.util.concurrent.CompletableFuture

/**
 * The XDL server for one file, started when it is not running and connected to the file, so that the server has
 * the document open. LSP4IJ opens a document in the server only when a caller asks for the servers of the file.
 * The text editor asks for them. A Visual tab restored on startup is shown without its text editor, and
 * the server then has no such document open.
 */
internal object XdlServerAccess {

    /**
     * The server of [file], or null when no XDL server serves it. It can be called on any thread, the EDT
     * included. The PSI lookup is a non-blocking read action submitted to the pool, as the platform requires.
     * The server lookup follows it on the pool, as LSP4IJ requires.
     *
     * Deliberate: the PSI lookup is not a blocking read in a pooled supplier. The executor can run such a
     * supplier on the calling thread, where the platform asserts "Access from EDT is not allowed".
     */
    fun forFile(project: Project, file: VirtualFile): CompletableFuture<LanguageServerItem?> {
        val psi = CompletableFuture<PsiFile?>()
        ReadAction.nonBlocking<PsiFile?> { if (project.isDisposed || !file.isValid) null else PsiManager.getInstance(project).findFile(file) }
            .expireWith(project)
            .submit(AppExecutorUtil.getAppExecutorService())
            .onSuccess { psi.complete(it) }
            .onError { psi.completeExceptionally(it) }
        // Deliberate: `thenComposeAsync` on the pool, not `thenCompose`. A continuation attached to a stage
        // that is already complete runs on the attaching thread, which can be the EDT. The server lookup
        // reads PSI in a blocking way.
        return psi.thenComposeAsync({ file ->
            if (file == null) CompletableFuture.completedFuture(null)
            else LanguageServiceAccessor.getInstance(project).getLanguageServers(file, { true }, { true })
                .thenApply { items -> items.firstOrNull { it.serverDefinition.id == XdlLanguageServerFactory.SERVER_ID } }
        }, AppExecutorUtil.getAppExecutorService())
    }
}
