package org.xdl.ide.screenshots

import com.intellij.ide.projectView.ProjectView
import com.intellij.notification.Notification
import com.intellij.notification.NotificationsManager
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.TextEditorWithPreview
import com.intellij.openapi.options.advanced.AdvancedSettings
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.openapi.startup.ProjectActivity
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.openapi.wm.WindowManager
import com.intellij.openapi.wm.ex.StatusBarEx
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.awt.Component
import java.awt.Desktop
import java.awt.Frame
import java.awt.KeyboardFocusManager
import java.awt.Toolkit
import java.awt.event.KeyEvent
import java.nio.file.Files
import java.nio.file.Path
import javax.swing.JFrame
import javax.swing.SwingUtilities
import org.xdl.ide.visual.VisualEditorState
import org.xdl.ide.visual.XdlVisualEditor
import xdl.editor.model.Node
import xdl.editor.model.NodeState
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * The run of the `captureScreenshots` task inside its sandbox IDE (`editors/intellij/plugin/build.gradle.kts`). It
 * opens a file of the project in the XDL editor, and [WindowCapture] writes a picture of the window in each of two
 * layouts of the editor. It then exits the IDE, and reports a failure in the file [FAILURE_FILE] of the directory of
 * the pictures.
 *
 * The task passes its input as system properties. Without the property [DIRECTORY], this activity does nothing.
 */
internal class ScreenshotRun : ProjectActivity {

    override suspend fun execute(project: Project) {
        val directory = System.getProperty(DIRECTORY)?.let(Path::of) ?: return
        val exitCode = try {
            Files.createDirectories(directory)
            capture(project, directory)
            0
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Files.writeString(directory.resolve(FAILURE_FILE), e.stackTraceToString())
            1
        }
        val application = ApplicationManager.getApplication()
        // Deliberate: `invokeLater` runs the exit, and not the coroutine of this activity. An exit inside the coroutine
        // cancels the scope of the activity, and the IDE then logs an exception.
        application.invokeLater { application.exit(true, true, false, exitCode) }
    }

    private suspend fun capture(project: Project, directory: Path) {
        val root = project.basePath?.let(Path::of) ?: error("The project has no directory.")
        val path = root.resolve(required(FILE))
        val file = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path) ?: error("No file at $path.")
        System.getProperty(SERVER)?.let { AdvancedSettings.setString(SERVER_SETTING, it) }
        while (DumbService.getInstance(project).isDumb) delay(500.milliseconds)

        // The button of this action is not a part of the XDL plugin, and would be in the pictures. When a later
        // version of the IDE renames the action, `unregisterAction` does nothing, and the button is in the pictures.
        //
        // Deliberate: this activity unregisters the action, and does not hide the button with a setting. The IDE has
        // no setting that hides it.
        withContext(Dispatchers.EDT) { ActionManager.getInstance().unregisterAction(TRIAL_WIDGET_ACTION) }
        val frame = WindowManager.getInstance().getFrame(project) ?: error("The project has no window.")
        val width = required(WIDTH).toInt()
        val height = required(HEIGHT).toInt()
        resize(frame, width, height)
        delay(2.seconds)
        check(frame.width == width && frame.height == height) {
            "The window is ${frame.width}x${frame.height}, and not ${width}x$height. The screen may be too small."
        }

        val editor = withContext(Dispatchers.EDT) { open(project, file) }
        // The language server answers the requests of the editor some time after the file opens.
        //
        // TODO: Wait for the answers of the language server, and not for a fixed time. Today the wait is
        // `SETTLE_SECONDS`, so a picture can show an editor that the server has not answered yet.
        delay(required(SETTLE_SECONDS).toInt().seconds)
        awaitBackgroundProcesses(project)

        show(project, editor, TextEditorWithPreview.Layout.SHOW_EDITOR)
        WindowCapture.capture(frame, directory, "text-editor")
        // The second picture shows the text and the Visual side, side by side. The Project tool window would leave them
        // less width.
        withContext(Dispatchers.EDT) { ToolWindowManager.getInstance(project).getToolWindow(PROJECT_TOOL_WINDOW)?.hide() }
        show(project, editor, TextEditorWithPreview.Layout.SHOW_EDITOR_AND_PREVIEW)
        collapseEmptyRows(editor)
        WindowCapture.capture(frame, directory, "visual-editor")
    }

    private suspend fun resize(frame: JFrame, width: Int, height: Int) = withContext(Dispatchers.EDT) {
        val configuration = frame.graphicsConfiguration
        val screen = configuration.bounds
        val insets = Toolkit.getDefaultToolkit().getScreenInsets(configuration)
        frame.extendedState = Frame.NORMAL
        frame.setBounds(screen.x + maxOf(insets.left, (screen.width - width) / 2), screen.y + insets.top, width, height)
        frame.toFront()
    }

    /**
     * The XDL editor of [file]. Opens the file, closes the other open files, and hides every tool window but Project.
     * It runs on the event dispatch thread.
     */
    private fun open(project: Project, file: VirtualFile): TextEditorWithPreview {
        val toolWindows = ToolWindowManager.getInstance(project)
        for (id in toolWindows.toolWindowIds) {
            val toolWindow = toolWindows.getToolWindow(id) ?: continue
            if (id == PROJECT_TOOL_WINDOW) toolWindow.show() else toolWindow.hide()
        }
        val manager = FileEditorManager.getInstance(project)
        val editors = manager.openFile(file, true)
        // The IDE opens other files with the project, such as `README.md`. The tab of each would be in the pictures.
        manager.openFiles.filter { it != file }.forEach(manager::closeFile)
        ProjectView.getInstance(project).select(null, file, false)
        return editors.filterIsInstance<TextEditorWithPreview>().firstOrNull()
            ?: error("${file.name} has no editor with a Visual layout. Its editors are ${editors.map { it.name }}.")
    }

    private suspend fun show(project: Project, editor: TextEditorWithPreview, layout: TextEditorWithPreview.Layout) {
        withContext(Dispatchers.EDT) {
            editor.setLayout(layout)
            // The balloon of a notification would be in the picture.
            val notifications = NotificationsManager.getNotificationsManager()
            for (owner in listOf(project, null)) {
                notifications.getNotificationsOfType(Notification::class.java, owner).forEach { it.expire() }
            }
        }
        // TODO: Wait until the IDE has rendered the layout, and not for a fixed time. Today the wait is
        // `LAYOUT_SECONDS`, so a picture can show a layout that the IDE has not rendered completely.
        delay(required(LAYOUT_SECONDS).toInt().seconds)
    }

    /**
     * Closes each outermost row of the Visual side of [editor] that has children, when no row under it, at any depth,
     * is set. A row is not set when its state is [NodeState.NOT_SET], or [NodeState.AVAILABLE] for an extension that
     * the file does not use. Every row is open at first, and the rows under such a row would fill the picture with
     * rows that say "not set". It then scrolls the tree to its top.
     *
     * Deliberate: it closes such a row also when the file sets the row, and does not leave it open. Under a map entry
     * that the file sets to `{}`, every row says "not set".
     */
    private suspend fun collapseEmptyRows(editor: TextEditorWithPreview) {
        val visual = editor.previewEditor as? XdlVisualEditor ?: error("The editor has no Visual side.")
        val root = withTimeoutOrNull(MODEL_TIMEOUT) {
            var root: Node? = null
            while (root == null) {
                root = withContext(Dispatchers.EDT) { visual.model?.root }
                if (root == null) delay(500.milliseconds)
            }
            root
        } ?: error("The Visual side has no model after $MODEL_TIMEOUT.")
        val blocks = buildList {
            fun unset(node: Node): Boolean =
                (node.state == NodeState.NOT_SET || node.state == NodeState.AVAILABLE) && node.children.all(::unset)
            fun walk(node: Node) {
                val empty = node.children.isNotEmpty() && node.children.all(::unset)
                if (empty) add(node.id) else node.children.forEach(::walk)
            }
            walk(root)
        }
        // Deliberate: this loop closes a row with the Left key, as a user does (`docs/specs/visual-editor-ux.md` §3a),
        // and not with a call to the Visual side. The Visual side keeps which rows are open in its Compose tree, and
        // no declaration of it changes them.
        for (id in blocks) pressOnRow(visual, id, KeyEvent.VK_LEFT)
        // Home moves to the first row, which scrolls the tree to its top for the picture.
        pressOnRow(visual, root.id, KeyEvent.VK_HOME)
    }

    /** Presses and releases the key [keyCode] on the row [id] of [visual]. It selects that row first. */
    private suspend fun pressOnRow(visual: XdlVisualEditor, id: String, keyCode: Int) {
        // The selected row is the row that gets the keyboard focus; see `XdlVisualEditor.focusTree`.
        withContext(Dispatchers.EDT) {
            visual.setState(VisualEditorState(id))
            visual.focusTree()
        }
        val owner = withTimeoutOrNull(FOCUS_TIMEOUT) {
            var owner: Component? = null
            while (owner == null) {
                // TODO: Wait until Compose has given the row the focus, and not for a fixed time. Today the loop checks
                // only the focus owner of `KeyboardFocusManager`, so the key can go to the tree before the row has the
                // focus.
                delay(400.milliseconds)
                owner = withContext(Dispatchers.EDT) {
                    val current = KeyboardFocusManager.getCurrentKeyboardFocusManager().focusOwner
                    if (current != null && SwingUtilities.isDescendingFrom(current, visual.component)) {
                        current
                    } else {
                        // On a macOS runner that GitHub hosts, the IDE is not always the foreground application.
                        // `KeyboardFocusManager` then reports no focus owner.
                        val desktop = Desktop.getDesktop()
                        if (desktop.isSupported(Desktop.Action.APP_REQUEST_FOREGROUND)) desktop.requestForeground(true)
                        visual.focusTree()
                        null
                    }
                }
            }
            owner
        } ?: error("The Visual side did not get the keyboard focus within $FOCUS_TIMEOUT.")
        withContext(Dispatchers.EDT) {
            // Deliberate: this loop dispatches the key events to the focus owner inside the IDE process, and not with
            // `java.awt.Robot`. On macOS, `Robot` sends a key only with the Accessibility permission. A workflow cannot
            // grant that permission on a runner that GitHub hosts.
            for (type in listOf(KeyEvent.KEY_PRESSED, KeyEvent.KEY_RELEASED)) {
                owner.dispatchEvent(KeyEvent(owner, type, System.currentTimeMillis(), 0, keyCode, KeyEvent.CHAR_UNDEFINED))
            }
        }
        // TODO: Wait until Compose has drawn the result of the key, and not for a fixed time. Today the next key or the
        // picture can come before the tree has changed.
        delay(300.milliseconds)
    }

    /**
     * Waits until the status bar of [project] shows no background process. The progress bar of a process, such as
     * "Analyzing project...", would be in the pictures.
     */
    private suspend fun awaitBackgroundProcesses(project: Project) {
        val statusBar = WindowManager.getInstance().getStatusBar(project) as? StatusBarEx
            ?: error("The project has no status bar that lists the background processes.")
        val idle = withTimeoutOrNull(BACKGROUND_PROCESSES_TIMEOUT) {
            // Deliberate: the loop ends after three quiet checks in a row, and not at the first quiet check. A process
            // can start right after another process ends.
            var quietChecks = 0
            while (quietChecks < 3) {
                val busy = withContext(Dispatchers.EDT) { statusBar.backgroundProcessModels.isNotEmpty() }
                quietChecks = if (busy) 0 else quietChecks + 1
                delay(2.seconds)
            }
        }
        if (idle == null) {
            val titles = withContext(Dispatchers.EDT) { statusBar.backgroundProcessModels.map { it.first.title } }
            error("The IDE still runs background processes after $BACKGROUND_PROCESSES_TIMEOUT: $titles.")
        }
    }

    private fun required(property: String): String = System.getProperty(property) ?: error("The property $property is not set.")

    private companion object {
        const val DIRECTORY = "xdl.screenshots.dir"
        const val FILE = "xdl.screenshots.file"
        const val SERVER = "xdl.screenshots.server"
        const val WIDTH = "xdl.screenshots.width"
        const val HEIGHT = "xdl.screenshots.height"
        const val SETTLE_SECONDS = "xdl.screenshots.settleSeconds"
        const val LAYOUT_SECONDS = "xdl.screenshots.layoutSeconds"
        const val FAILURE_FILE = "failure.txt"
        /**
         * The id of the action of the "Start Free Trial" button, which IntelliJ IDEA without a license shows in its
         * main toolbar. The module `intellij.platform.trialPromotion.idesWithFreeTier` of IntelliJ registers it.
         */
        const val TRIAL_WIDGET_ACTION = "TrialStateWidget"
        val BACKGROUND_PROCESSES_TIMEOUT = 10.minutes
        val MODEL_TIMEOUT = 2.minutes
        val FOCUS_TIMEOUT = 30.seconds
        /**
         * The id of the advanced setting of the server path, a copy of `SERVER_PATH_SETTING` in
         * `XdlServerConnectionProvider`.
         */
        const val SERVER_SETTING = "xdl.server.path"
        const val PROJECT_TOOL_WINDOW = "Project"
    }
}
