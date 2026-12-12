package org.xdl.ide.actions;

import com.intellij.notification.NotificationGroupManager;
import com.intellij.notification.NotificationType;
import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.project.DumbAware;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.redhat.devtools.lsp4ij.LSPIJUtils;
import com.redhat.devtools.lsp4ij.commands.CommandExecutor;
import com.redhat.devtools.lsp4ij.commands.LSPCommandContext;
import org.eclipse.lsp4j.Command;
import org.jetbrains.annotations.NotNull;
import org.xdl.ide.XdlLanguageServerFactory;

import java.util.List;

/**
 * An action that runs one of the server's {@code workspace/executeCommand} commands for the {@code .xdl} file of the
 * active editor ({@code docs/specs/intellij-lsp4ij-plugin.md} §4.4). With it, a user runs the command from Find
 * Action or a shortcut, which a server that the user declares in LSP4IJ does not offer.
 *
 * <p>{@link CommandExecutor} sends the command, as it does for a click on a lens. When no running server accepts the
 * command, or the command fails, the action shows a balloon.
 */
abstract class XdlServerCommandAction extends AnAction implements DumbAware {

    private static final String XDL_EXTENSION = ".xdl";

    protected abstract @NotNull String commandId();

    /** The arguments of the command, for the file whose LSP URI is {@code uri}. */
    protected abstract @NotNull List<Object> arguments(@NotNull String uri, @NotNull Editor editor);

    @Override
    public @NotNull ActionUpdateThread getActionUpdateThread() {
        return ActionUpdateThread.BGT;
    }

    @Override
    public void update(@NotNull AnActionEvent e) {
        VirtualFile file = e.getData(CommonDataKeys.VIRTUAL_FILE);
        boolean applicable = e.getProject() != null
            && e.getData(CommonDataKeys.EDITOR) != null
            && file != null
            && file.getName().endsWith(XDL_EXTENSION);
        e.getPresentation().setEnabledAndVisible(applicable);
    }

    @Override
    public void actionPerformed(@NotNull AnActionEvent e) {
        Project project = e.getProject();
        Editor editor = e.getData(CommonDataKeys.EDITOR);
        VirtualFile file = e.getData(CommonDataKeys.VIRTUAL_FILE);
        if (project == null || editor == null || file == null) {
            return;
        }
        String title = e.getPresentation().getText();
        String uri = LSPIJUtils.toUri(file).toASCIIString();
        Command command = new Command(title, commandId(), arguments(uri, editor));
        LSPCommandContext context = new LSPCommandContext(command, project)
            .setPreferredLanguageServerId(XdlLanguageServerFactory.SERVER_ID)
            .setFile(file)
            .setEditor(editor);
        CommandExecutor.LSPCommandResponse response = CommandExecutor.executeCommand(context);
        if (!response.exists()) {
            notify(project, NotificationType.WARNING, title + ": the XDL language server is not running for "
                + file.getName() + ". Open the file in the editor and wait for the server to start, or check "
                + "the LSP Consoles tool window.");
            return;
        }
        if (response.response() != null) {
            response.response().whenComplete((result, error) -> {
                if (error != null) {
                    notify(project, NotificationType.ERROR, title + " failed: " + error.getMessage());
                }
            });
        }
    }

    private static void notify(@NotNull Project project, @NotNull NotificationType type, @NotNull String content) {
        NotificationGroupManager.getInstance()
            .getNotificationGroup(XdlLanguageServerFactory.NOTIFICATION_GROUP)
            .createNotification(content, type)
            .notify(project);
    }
}
