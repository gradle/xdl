package org.xdl.ide.visual

import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.CommonShortcuts
import com.intellij.openapi.actionSystem.CustomShortcutSet
import com.intellij.openapi.actionSystem.KeyboardShortcut
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.ui.popup.JBPopup
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.ui.popup.JBPopupListener
import com.intellij.openapi.ui.popup.LightweightWindowEvent
import com.intellij.ui.InplaceButton
import com.intellij.ui.awt.RelativePoint
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextArea
import com.intellij.util.ui.JBUI
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.Rectangle
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.KeyStroke

/**
 * The multi-line editor that a string field expands into, as the platform's expandable text fields do. It is a
 * text area laid over the field, at least as wide as the field, with a collapse button in its corner. Enter
 * starts a new line. The collapse button, Shift+Enter, Ctrl+Enter, Cmd+Enter and a click outside close it with
 * the text applied. Escape closes it with the text dropped.
 */
internal object ExpandedTextPopup {
    private const val MIN_WIDTH = 360
    private const val ROWS = 6

    /**
     * The editor, which this function shows over [field] (in the coordinates of [owner]) with [text]. The editor calls
     * [onClosed] when it closes, and then [onApply] with the text when it closes with the text applied.
     */
    fun show(owner: JComponent, field: Rectangle, text: String, onApply: (String) -> Unit, onClosed: () -> Unit): JBPopup {
        val area = JBTextArea(text, ROWS, 0).apply {
            font = owner.font
            border = JBUI.Borders.empty(3, 6)
            caretPosition = text.length
        }
        var dropped = false
        val content = JPanel(BorderLayout())
        val popup = JBPopupFactory.getInstance().createComponentPopupBuilder(content, area)
            .setRequestFocus(true)
            .setFocusable(true)
            .setResizable(true)
            .setMovable(false)
            .setCancelOnClickOutside(true)
            // The popup stays open when its window loses the focus, such as to another app or a screenshot.
            .setCancelOnWindowDeactivation(false)
            .setCancelKeyEnabled(false)
            .addListener(object : JBPopupListener {
                override fun onClosed(event: LightweightWindowEvent) {
                    onClosed()
                    if (!dropped) onApply(area.text)
                }
            })
            .createPopup()
        val collapse = InplaceButton("Collapse (Shift+Enter)", AllIcons.General.CollapseComponent) { popup.closeOk(null) }
        content.add(JBScrollPane(area).apply { border = JBUI.Borders.empty() }, BorderLayout.CENTER)
        content.add(JPanel(BorderLayout()).apply {
            border = JBUI.Borders.empty(3, 2, 0, 4)
            isOpaque = false
            add(collapse, BorderLayout.NORTH)
        }, BorderLayout.EAST)
        DumbAwareAction.create { popup.closeOk(null) }.registerCustomShortcutSet(
            CustomShortcutSet(*listOf("shift ENTER", "control ENTER", "meta ENTER").map { KeyboardShortcut(KeyStroke.getKeyStroke(it), null) }.toTypedArray()),
            area, popup,
        )
        DumbAwareAction.create { dropped = true; popup.cancel() }.registerCustomShortcutSet(CommonShortcuts.ESCAPE, area, popup)
        val height = maxOf(field.height, content.preferredSize.height)
        popup.size = Dimension(maxOf(field.width, JBUI.scale(MIN_WIDTH)), height)
        popup.show(RelativePoint(owner, field.location))
        return popup
    }
}
