package org.xdl.ide.visual

import com.intellij.diff.DiffContentFactory
import com.intellij.diff.DiffManager
import com.intellij.diff.requests.SimpleDiffRequest
import com.intellij.diff.tools.fragmented.UnifiedDiffTool
import com.intellij.diff.tools.util.base.TextDiffSettingsHolder
import com.intellij.diff.util.DiffUserDataKeys
import com.intellij.diff.util.DiffUserDataKeysEx
import com.intellij.openapi.actionSystem.CommonShortcuts
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.popup.JBPopup
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.ui.popup.JBPopupListener
import com.intellij.openapi.ui.popup.LightweightWindowEvent
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.awt.RelativePoint
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBList
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.panels.VerticalLayout
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.GridLayout
import java.awt.MouseInfo
import java.awt.Point
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.ListSelectionModel
import javax.swing.SwingUtilities

/**
 * The preview of an edit before it is applied (`docs/specs/visual-editor-ux.md` §7). Examples are a switch of the
 * root or of a union branch, a new head of a rule, and an applied preset. The tab previews an edit other than a root
 * switch when [EditPreview.needed] is true. It is a non-modal popup with a compact unified diff of the change, the
 * lists of what is removed and added, and Apply and Cancel. Enter applies, and Esc cancels. The popup stays open
 * until the user picks one of them, a new preview replaces it, or the editor closes.
 *
 * Deliberate: the intention preview of the platform is not used. It shows a preview only beside the intention list,
 * with no Apply of its own, and its renderer is in an implementation package.
 */
internal class EditPreviewPopup(
    private val project: Project,
    private val file: VirtualFile,
    private val before: String,
    private val after: String,
    /** The display names of what the edit removes. */
    private val removed: List<String>,
    /** The names of the required properties that the edit leaves for the user to fill in. */
    private val added: List<String>,
    /** The name of the edit, which is the title of the popup ("Switch to Java library"). */
    private val title: String,
    private val applyText: String = "Apply",
) {

    /**
     * The popup, shown near the pointer when it is over [owner] (the tree of the tab), else in the middle of [owner].
     * [onClosed] runs when the popup closes, applied or not. [onApply] runs after it, when the user applied the edit.
     */
    fun show(owner: JComponent, onApply: () -> Unit, onClosed: () -> Unit): JBPopup {
        val apply = JButton(applyText)
        val cancel = JButton("Cancel")
        // Only Apply and Enter apply. Any other close of the popup cancels, such as Esc or the tab closing.
        //
        // Deliberate: the ok flag of the popup is not used for this (`docs/specs/visual-editor-ux.md` §7). Its reason
        // is not recorded.
        var applied = false
        val content = JPanel(BorderLayout(0, JBUI.scale(8))).apply {
            border = JBUI.Borders.empty(8)
            lists()?.let { add(it, BorderLayout.NORTH) }
            add(JPanel(FlowLayout(FlowLayout.RIGHT, JBUI.scale(8), 0)).apply {
                add(cancel)
                add(apply)
            }, BorderLayout.SOUTH)
        }
        val popup = JBPopupFactory.getInstance().createComponentPopupBuilder(content, apply)
            .setTitle(title)
            .setProject(project)
            .setMovable(true)
            .setResizable(true)
            .setRequestFocus(true)
            .setFocusable(true)
            // The popup stays until the user answers. A click elsewhere, or the window losing the focus (to a
            // screenshot or another app), does not close it. Cancel, Esc and Apply close it.
            .setCancelOnClickOutside(false)
            .setCancelOnWindowDeactivation(false)
            .setCancelOnOtherWindowOpen(false)
            .setCancelKeyEnabled(true)
            .addListener(object : JBPopupListener {
                override fun onClosed(event: LightweightWindowEvent) {
                    onClosed()
                    if (applied) onApply()
                }
            })
            .createPopup()
        content.add(diff(popup), BorderLayout.CENTER)
        apply.addActionListener { applied = true; popup.closeOk(null) }
        cancel.addActionListener { popup.cancel() }
        // The shortcuts are on the content, so that they come before the Enter and Esc of the diff editor.
        DumbAwareAction.create { applied = true; popup.closeOk(null) }.registerCustomShortcutSet(CommonShortcuts.ENTER, content, popup)
        DumbAwareAction.create { popup.cancel() }.registerCustomShortcutSet(CommonShortcuts.ESCAPE, content, popup)
        val pointer = pointerIn(owner)
        if (pointer != null) popup.show(RelativePoint(owner, pointer)) else popup.showInCenterOf(owner)
        // Apply takes the look of the default button only after `show`, which gives the popup a root pane.
        SwingUtilities.getRootPane(apply)?.defaultButton = apply
        return popup
    }

    /**
     * The point just below the pointer, in the coordinates of [owner], or null when the pointer is not over its visible
     * part.
     */
    private fun pointerIn(owner: JComponent): Point? {
        if (!owner.isShowing) return null
        val p = MouseInfo.getPointerInfo()?.location ?: return null
        SwingUtilities.convertPointFromScreen(p, owner)
        return if (owner.visibleRect.contains(p)) Point(p.x, p.y + JBUI.scale(POINTER_GAP)) else null
    }

    /** The change as one unified, read-only diff, with the unchanged lines collapsed to [CONTEXT_LINES] of context. */
    private fun diff(popup: JBPopup): JComponent {
        TextDiffSettingsHolder.TextDiffSettings.getSettings(PLACE).apply {
            isExpandByDefault = false
            contextRange = CONTEXT_LINES
        }
        val panel = DiffManager.getInstance().createRequestPanel(project, popup, null)
        panel.putContextHints(DiffUserDataKeys.PLACE, PLACE)
        panel.putContextHints(DiffUserDataKeysEx.FORCE_DIFF_TOOL, UnifiedDiffTool.INSTANCE)
        val contents = DiffContentFactory.getInstance()
        val request = SimpleDiffRequest(
            null, contents.create(project, before, file.fileType), contents.create(project, after, file.fileType), "Now", "After",
        )
        request.putUserData(DiffUserDataKeysEx.FORCE_DIFF_TOOL, UnifiedDiffTool.INSTANCE)
        request.putUserData(DiffUserDataKeys.FORCE_READ_ONLY, true)
        request.putUserData(DiffUserDataKeys.GO_TO_SOURCE_DISABLE, true)
        request.putUserData(DiffUserDataKeysEx.EDITORS_HIDE_TITLE, true)
        panel.setRequest(request)
        Disposer.register(popup, panel)
        return panel.component.apply { preferredSize = Dimension(JBUI.scale(DIFF_WIDTH), JBUI.scale(DIFF_HEIGHT)) }
    }

    /**
     * The lists of what is removed and what is added, side by side, or null when the edit has neither. Each list is a
     * header sentence over plain bulleted lines.
     *
     * Deliberate: the lists are labels, and not list boxes, since the user picks nothing in them.
     */
    private fun lists(): JComponent? {
        val sections = EditPreview.sections(removed, added)
        if (sections.isEmpty()) return null
        return JPanel(GridLayout(1, sections.size, JBUI.scale(24), 0)).apply {
            sections.forEach { section ->
                add(JPanel(VerticalLayout(JBUI.scale(2))).apply {
                    add(JBLabel(section.header))
                    EditPreview.lines(section.items, MAX_VISIBLE_ROWS).forEach { line ->
                        add(JBLabel(line).apply { border = JBUI.Borders.emptyLeft(8) })
                    }
                })
            }
        }
    }

    private companion object {
        /**
         * The place of the diff settings of the popup, so that its collapsed view does not change the other diffs of
         * the IDE.
         */
        const val PLACE = "xdl.visual.editPreview"
        const val CONTEXT_LINES = 2
        const val MAX_VISIBLE_ROWS = 8
        const val DIFF_WIDTH = 560
        const val DIFF_HEIGHT = 200
        const val POINTER_GAP = 12
    }
}

/** What the preview of an edit shows beside its diff, apart from the Swing code that shows it. */
internal object EditPreview {

    /** A list the preview shows, under [header]. */
    data class Section(val header: String, val items: List<String>)

    /**
     * The section of what is removed and the section of what is left to fill in, each under a sentence that counts its
     * items. A section with no items is left out.
     */
    fun sections(removed: List<String>, added: List<String>): List<Section> = listOfNotNull(
        Section(if (removed.size == 1) "This will be removed:" else "These ${removed.size} will be removed:", removed).takeIf { removed.isNotEmpty() },
        Section(if (added.size == 1) "This will need a value:" else "These ${added.size} will need values:", added).takeIf { added.isNotEmpty() },
    )

    /**
     * The names of the list of what is removed. [names] are the display names of [dropped], in its order. A name in
     * [retyped], whose new type does not take the value written, is marked as an incompatible type.
     */
    fun removed(dropped: List<String>, names: List<String>, retyped: List<String>): List<String> =
        dropped.zip(names) { name, shown -> if (name in retyped) "$shown (incompatible type)" else shown }

    /**
     * The bulleted lines of a list, at most [max] of them. With more items, the last line gives how many more there
     * are.
     */
    fun lines(items: List<String>, max: Int): List<String> =
        if (items.size <= max) items.map { "• $it" }
        else items.take(max - 1).map { "• $it" } + "and ${items.size - max + 1} more"

    /**
     * Whether an edit is previewed before it is applied (`docs/specs/visual-editor-ux.md` §7). It is when the edit
     * removes what the file writes, an incompatible type included. An edit that only adds properties to fill in is
     * applied at once, and the properties show as missing in the tree. A root switch is always previewed, at its own
     * call site.
     */
    fun needed(plan: EditPlanClient.Plan): Boolean = plan.dropped.isNotEmpty()
}
