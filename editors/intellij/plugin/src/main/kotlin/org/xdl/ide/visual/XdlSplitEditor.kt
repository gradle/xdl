package org.xdl.ide.visual

import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.ToggleAction
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.fileEditor.TextEditor
import com.intellij.openapi.fileEditor.TextEditorWithPreview
import com.intellij.openapi.util.Key
import com.intellij.openapi.wm.IdeFocusManager
import com.intellij.pom.Navigatable

/**
 * The editor of an `.xdl` file: the platform's text editor and the Visual editor as one composite. It has the
 * platform's three layouts, as the Markdown editor has: Text, Text and Visual, and Visual. A new file opens as
 * Text. The split is side by side, or stacked when [verticalSplit] is on, for narrow windows.
 */
internal class XdlSplitEditor(text: TextEditor, private val visual: XdlVisualEditor) :
    TextEditorWithPreview(text, visual, "Visual", Layout.SHOW_EDITOR) {

    // Deliberate: the layout buttons are in the editor's toolbar, as the Markdown editor's are, and not in tabs at
    // the bottom.
    override val isShowActionsInTabs: Boolean get() = false
    override val isShowFloatingToolbar: Boolean get() = false

    // The layout buttons of the platform are labeled Editor, Editor and Preview, and Preview. These buttons name
    // the two sides of this editor, with the icons and the behavior of the platform.
    override val showEditorAction: ToggleAction by lazy { LayoutAction(Layout.SHOW_EDITOR, "Text") }
    override val showEditorAndPreviewAction: ToggleAction by lazy { LayoutAction(Layout.SHOW_EDITOR_AND_PREVIEW, "Text and Visual Editor") }
    override val showPreviewAction: ToggleAction by lazy { LayoutAction(Layout.SHOW_PREVIEW, "Visual Editor") }

    private inner class LayoutAction(private val target: Layout, text: String) :
        ToggleAction(text, null, target.getIcon(this@XdlSplitEditor)), DumbAware {
        override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT
        override fun isSelected(e: AnActionEvent): Boolean = getLayout() == target
        override fun setSelected(e: AnActionEvent, state: Boolean) {
            if (state) setLayout(target)
        }
    }

    // The block is after the layout buttons, since `setVerticalSplit` builds the toolbar, which reads them.
    init {
        // The corner button and the open action read this mark. A text editor of the file without it is a plain
        // one, outside the composite.
        text.editor.putUserData(SPLIT_OF, this)
        setVerticalSplit(verticalSplit)
        visual.attach(this)
    }

    override fun onLayoutChange(oldValue: Layout?, newValue: Layout?) {
        super.onLayoutChange(oldValue, newValue)
        if (newValue != null && newValue != Layout.SHOW_EDITOR) lastVisualLayout = newValue
        visual.layoutChanged(oldValue, newValue)
    }

    /**
     * Turns the Visual editor on or off. Off is the Text layout. On is the layout that it last showed in, beside the
     * text or without it ([lastVisualLayout]).
     */
    fun toggleVisual() {
        if (getLayout() != Layout.SHOW_EDITOR) {
            setLayout(Layout.SHOW_EDITOR)
            focusWhenSettled { IdeFocusManager.getGlobalInstance().requestFocus(textEditor.editor.contentComponent, true) }
        } else {
            setLayout(lastVisualLayout)
            // The Visual editor that the action shows takes the keyboard at once.
            focusWhenSettled { visual.focusTree() }
        }
    }

    /**
     * Runs [request] later on the event queue, after the layout change.
     *
     * Deliberate: the focus is not requested at once. The side that is hidden can have the focus, such as the Visual
     * tree after its shortcut. When it hides, Swing moves the focus from it to the next focusable component, after a
     * request made at once. For example, Option+Shift+V on a focused row would then leave the keyboard on neither
     * editor.
     */
    private fun focusWhenSettled(request: () -> Unit) {
        ApplicationManager.getApplication().invokeLater(request, { textEditor.editor.isDisposed })
    }

    /**
     * Goes to a place in the file in the text, and focuses the text, with the tree kept in view. The split stays as it
     * is, and the Visual layout opens into the split. Back returns to the layout that this function left, since the
     * navigation history keeps the layout in the state of this editor.
     */
    override fun navigateTo(navigatable: Navigatable) {
        if (getLayout() == Layout.SHOW_PREVIEW) setLayout(Layout.SHOW_EDITOR_AND_PREVIEW)
        super.navigateTo(navigatable)
        IdeFocusManager.getGlobalInstance().requestFocus(textEditor.editor.contentComponent, true)
    }

    companion object {
        /** The key, on the text half of a composite, of the composite that it is a part of. */
        val SPLIT_OF: Key<XdlSplitEditor> = Key.create("xdl.visual.splitOf")

        private const val VERTICAL_KEY = "xdl.visual.verticalSplit"
        private const val LAST_LAYOUT_KEY = "xdl.visual.lastLayout"

        /**
         * The layout that the Visual editor last showed in, which [toggleVisual] returns to, across files and sessions.
         * It is the Visual layout at first.
         */
        var lastVisualLayout: Layout
            get() = PropertiesComponent.getInstance().getValue(LAST_LAYOUT_KEY)
                ?.let { name -> Layout.entries.firstOrNull { it.name == name } }
                ?.takeIf { it != Layout.SHOW_EDITOR } ?: Layout.SHOW_PREVIEW
            set(value) = PropertiesComponent.getInstance().setValue(LAST_LAYOUT_KEY, value.name)

        /** Whether the text is stacked above the Visual editor, not side by side. It is kept across sessions. */
        var verticalSplit: Boolean
            get() = PropertiesComponent.getInstance().getBoolean(VERTICAL_KEY, false)
            set(value) = PropertiesComponent.getInstance().setValue(VERTICAL_KEY, value, false)
    }
}
