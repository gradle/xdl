package org.xdl.ide.actions

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.DumbAware
import org.xdl.ide.XdlGradleSync
import org.xdl.ide.XdlTools

/**
 * The action Sync Schemas, which requests a run of `xdl-gradle-sync` for each linked Gradle build of the project
 * (`docs/specs/intellij-agent-integration.md` §5.2). It is enabled when the project has a tools directory.
 */
class SyncSchemasAction : AnAction(), DumbAware {

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        val project = e.project
        e.presentation.isVisible = project != null
        e.presentation.isEnabled = project != null && XdlTools.of(project).toolsDir() != null
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        // A run of `xdl-gradle-sync` reads the files on disk, and not the unsaved text of a document.
        FileDocumentManager.getInstance().saveAllDocuments()
        XdlGradleSync.of(project).requestAll(quiet = false)
    }
}
