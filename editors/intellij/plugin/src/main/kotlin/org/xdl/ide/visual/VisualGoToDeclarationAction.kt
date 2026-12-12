package org.xdl.ide.visual

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DataKey
import com.intellij.openapi.project.DumbAwareAction

/**
 * Go to Declaration in the Navigate menu, while a row of a Visual tab has the focus
 * (`docs/specs/visual-editor-ux.md` §3a). The platform's Go to Declaration is disabled in a Visual tab, since it
 * requires a text editor in the data context. This action reads the tab's [KEY] instead. The tab provides [KEY] only
 * while the selected row has a declaration to go to, and the action shows only then.
 *
 * The action has the shortcut of the platform's action (`use-shortcut-of` in `plugin.xml`). The tab also binds the
 * shortcut on its component, so that the key reaches the tab before any action of the keymap.
 */
class VisualGoToDeclarationAction : DumbAwareAction() {

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        e.presentation.isEnabledAndVisible = e.getData(KEY) != null
    }

    override fun actionPerformed(e: AnActionEvent) {
        e.getData(KEY)?.run()
    }

    companion object {
        /** The data key under which a Visual tab's component provides Go to Declaration for its selected row. */
        val KEY: DataKey<Runnable> = DataKey.create("xdl.visual.goToDeclaration")
    }
}
