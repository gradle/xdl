package org.xdl.ide.gradle;

import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskId;
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskNotificationListener;
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskType;
import com.intellij.openapi.project.Project;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.plugins.gradle.util.GradleConstants;
import org.xdl.ide.XdlAfterGradleSync;

import java.nio.file.Path;

/**
 * The listener that starts the steps of the plugin when a Gradle sync of a linked build ends with success
 * ({@code docs/specs/intellij-agent-integration.md} §3). {@code xdl-gradle.xml} registers it.
 */
public final class XdlGradleSyncListener implements ExternalSystemTaskNotificationListener {

    @Override
    public void onSuccess(@NotNull String projectPath, @NotNull ExternalSystemTaskId id) {
        if (id.getType() != ExternalSystemTaskType.RESOLVE_PROJECT
            || !GradleConstants.SYSTEM_ID.equals(id.getProjectSystemId())) {
            return;
        }
        Project project = id.findProject();
        if (project == null || project.isDisposed()) {
            return;
        }
        // TODO: Keep the offer when the run of `xdl-gradle-sync` that follows fails. Today the listener withdraws the
        // offer before that run, and a failed run leaves the manifest stale with no offer.
        XdlSchemasReload.of(project).synced(IdeLinkedGradleBuilds.externalPath(Path.of(projectPath)));
        XdlAfterGradleSync.run(project, Path.of(projectPath));
    }
}
