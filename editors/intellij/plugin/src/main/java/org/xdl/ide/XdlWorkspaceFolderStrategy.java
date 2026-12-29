package org.xdl.ide;

import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import com.redhat.devtools.lsp4ij.client.features.FileUriSupport;
import com.redhat.devtools.lsp4ij.features.workspaceFolder.WorkspaceFolderStrategy;
import org.eclipse.lsp4j.WorkspaceFolder;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The workspace folders that the plugin gives the server: the folders that LSP4IJ gives by default, and the root of
 * each linked Gradle build ({@link LinkedGradleBuilds}). See {@code docs/specs/intellij-agent-integration.md} §5.6
 * for why the root of a linked build is a folder.
 *
 * <p>TODO: Give a running server the root of a build that the user links after its start. Today the server gets that
 * root only at its next start, so the files of that build get no schemas of the build until then. LSP4IJ's
 * {@code LSPWorkspaceFolderFeature.computeWorkspaceFolderToNotify} asks for the folder of an opened file only when
 * {@link #sendAllFoldersOnInitialization} is false, and LSP4IJ's default strategy gives true.
 */
final class XdlWorkspaceFolderStrategy implements WorkspaceFolderStrategy {

    private final WorkspaceFolderStrategy base = WorkspaceFolderStrategy.getDefault();

    @Override
    public boolean sendAllFoldersOnInitialization() {
        return base.sendAllFoldersOnInitialization();
    }

    @Override
    public @NotNull List<WorkspaceFolder> getWorkspaceFolders(@NotNull Project project, @Nullable FileUriSupport uris) {
        Map<String, WorkspaceFolder> folders = new LinkedHashMap<>();
        for (WorkspaceFolder folder : base.getWorkspaceFolders(project, uris)) {
            folders.putIfAbsent(folder.getUri(), folder);
        }
        for (LinkedGradleBuilds.Build build : LinkedGradleBuilds.all(project)) {
            WorkspaceFolder folder = folderOf(build.root(), uris);
            if (folder != null) {
                folders.putIfAbsent(folder.getUri(), folder);
            }
        }
        return new ArrayList<>(folders.values());
    }

    @Override
    public @Nullable WorkspaceFolder getWorkspaceFolderForFile(
        @NotNull VirtualFile file, @NotNull Project project, @Nullable FileUriSupport uris) {
        Path path = file.getFileSystem().getNioPath(file);
        List<Path> roots =
            LinkedGradleBuilds.all(project).stream().map(LinkedGradleBuilds.Build::root).distinct().toList();
        Path build = XdlStaleSync.INSTANCE.buildOf(roots, path);
        WorkspaceFolder folder = build == null ? null : folderOf(build, uris);
        return folder != null ? folder : base.getWorkspaceFolderForFile(file, project, uris);
    }

    private static @Nullable WorkspaceFolder folderOf(@NotNull Path root, @Nullable FileUriSupport uris) {
        VirtualFile directory = LocalFileSystem.getInstance().findFileByNioFile(root);
        return directory == null
            ? null
            : new WorkspaceFolder(FileUriSupport.toString(directory, uris), directory.getName());
    }
}
