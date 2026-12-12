package org.xdl.ide.gradle;

import com.intellij.openapi.project.Project;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.plugins.gradle.service.GradleInstallationManager;
import org.jetbrains.plugins.gradle.settings.GradleProjectSettings;
import org.jetbrains.plugins.gradle.settings.GradleSettings;
import org.xdl.ide.LinkedGradleBuilds;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * The linked Gradle builds of a project, as the Gradle plugin of the IDE gives them. {@code xdl-gradle.xml} registers
 * it.
 */
public final class IdeLinkedGradleBuilds implements LinkedGradleBuilds {

    @Override
    public @NotNull List<Build> of(@NotNull Project project) {
        GradleInstallationManager installations = GradleInstallationManager.getInstance();
        List<Build> builds = new ArrayList<>();
        for (GradleProjectSettings settings : GradleSettings.getInstance(project).getLinkedProjectsSettings()) {
            String root = settings.getExternalProjectPath();
            if (root == null || root.isBlank()) {
                continue;
            }
            builds.add(new Build(Path.of(root), installations.getGradleHomePath(project, root)));
        }
        return builds;
    }
}
