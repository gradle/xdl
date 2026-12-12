package org.xdl.ide.visual

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import java.net.URI
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The open Visual editors of a project, by the URI of their document. [editorModelChanged] passes the server's
 * `xdl/editorModelChanged` notification (`docs/specs/visual-editor-model.md` §12) to the editors of the document it
 * names. An editor stays registered for as long as it lives.
 */
@Service(Service.Level.PROJECT)
internal class VisualEditors {

    private class Entry(val uri: () -> String, val refresh: () -> Unit)

    private val entries = CopyOnWriteArrayList<Entry>()

    /**
     * Adds [refresh] for the document [uri] until [parent] is disposed. [modelChanged] reads [uri] at each
     * notification, since a file can be renamed.
     */
    fun register(uri: () -> String, parent: Disposable, refresh: () -> Unit) {
        val entry = Entry(uri, refresh)
        entries += entry
        Disposer.register(parent) { entries -= entry }
    }

    /** Refreshes, on the EDT, every registered editor of the document [uri]. It can be called on any thread. */
    fun modelChanged(project: Project, uri: String) {
        ApplicationManager.getApplication().invokeLater({
            entries.filter { sameDocument(it.uri(), uri) }.forEach { it.refresh() }
        }, { project.isDisposed })
    }

    companion object {
        /**
         * Refreshes the editors of the document [uri] on the server's `xdl/editorModelChanged`. It is `@JvmStatic` for
         * `XdlLanguageClient`, a Java class, which receives the notification.
         */
        @JvmStatic
        fun editorModelChanged(project: Project, uri: String) {
            if (!project.isDisposed) project.service<VisualEditors>().modelChanged(project, uri)
        }

        /**
         * Whether the document URIs [a] and [b] name one document. The server sends back the URI with which the
         * client opened the document. This function compares two spellings of one file URI by their path, such as
         * `file:/a` and `file:///a`, or a character and its percent-encoded form.
         */
        fun sameDocument(a: String, b: String): Boolean {
            if (a == b) return true
            val pathA = filePath(a) ?: return false
            val pathB = filePath(b) ?: return false
            return pathA == pathB
        }

        private fun filePath(uri: String): Path? =
            try {
                URI(uri).takeIf { it.scheme.equals("file", ignoreCase = true) }?.let { Path.of(it).normalize() }
            } catch (_: Exception) {
                null
            }
    }
}
