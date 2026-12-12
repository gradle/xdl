package org.xdl.ide.visual

import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.redhat.devtools.lsp4ij.LSPIJUtils
import org.eclipse.lsp4j.DefinitionParams
import org.eclipse.lsp4j.Location
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.TextDocumentIdentifier
import java.util.concurrent.CompletableFuture

/**
 * The `textDocument/definition` request of the Visual tab, which asks the server what the name at a position of a
 * file declares. The Go to Declaration of the text editor sends the same request from LSP4IJ, at the caret. The
 * request takes its server from [XdlServerAccess], as the other requests of the Visual tab do.
 */
internal object DefinitionClient {

    /** The first location the server answers, or null when it answers none or there is no server. */
    fun definition(project: Project, file: VirtualFile, position: Position): CompletableFuture<Location?> {
        val uri = LSPIJUtils.toUri(file).toASCIIString()
        return XdlServerAccess.forFile(project, file)
            .thenCompose { item ->
                if (item == null) CompletableFuture.completedFuture(null)
                else item.initializedServer
                    .thenCompose { server -> server.textDocumentService.definition(DefinitionParams(TextDocumentIdentifier(uri), position)) }
                    .thenApply { answer ->
                        // The server returns a list of locations or a list of links. In both, the first is the target.
                        if (answer == null) null
                        else if (answer.isLeft) answer.left.firstOrNull()
                        else answer.right.firstOrNull()?.let { Location(it.targetUri, it.targetSelectionRange ?: it.targetRange) }
                    }
            }
    }
}
