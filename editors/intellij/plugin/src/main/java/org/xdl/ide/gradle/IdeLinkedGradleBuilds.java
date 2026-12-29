package org.xdl.ide.gradle;

import com.intellij.openapi.externalSystem.autoimport.ExternalSystemProjectId;
import com.intellij.openapi.externalSystem.autoimport.ExternalSystemProjectTracker;
import com.intellij.openapi.externalSystem.service.execution.ExternalSystemJdkUtil;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.projectRoots.Sdk;
import com.intellij.openapi.util.io.FileUtil;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.plugins.gradle.service.GradleInstallationManager;
import org.jetbrains.plugins.gradle.settings.GradleProjectSettings;
import org.jetbrains.plugins.gradle.settings.GradleSettings;
import org.jetbrains.plugins.gradle.util.GradleConstants;
import org.xdl.ide.LinkedGradleBuilds;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * The linked Gradle builds of a project, as the Gradle plugin of the IDE gives them. {@code xdl-gradle.xml} registers
 * it. Its offer to load the changes of a build is the offer of {@link XdlSchemasReload}.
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

    @Override
    public @Nullable Path javaHome(@NotNull Project project, @NotNull Path root) {
        GradleProjectSettings settings = GradleSettings.getInstance(project).getLinkedProjectSettings(externalPath(root));
        if (settings == null) {
            return null;
        }
        try {
            Sdk jdk = ExternalSystemJdkUtil.getJdk(project, settings.getGradleJvm());
            String home = jdk == null ? null : jdk.getHomePath();
            return home == null ? null : Path.of(home);
        } catch (RuntimeException e) {
            // `ExternalSystemJdkUtil.getJdk` declares `ExternalSystemJdkException`, for a Gradle JVM setting that
            // names no usable JDK.
            return null;
        }
    }

    @Override
    public boolean suggestReload(@NotNull Project project, @NotNull Path root) {
        if (GradleSettings.getInstance(project).getLinkedProjectSettings(externalPath(root)) == null) {
            return false;
        }
        XdlSchemasReload.of(project).offer(externalPath(root));
        return true;
    }

    @Override
    public void markChanged(@NotNull Project project, @NotNull Path root) {
        if (GradleSettings.getInstance(project).getLinkedProjectSettings(externalPath(root)) == null) {
            return;
        }
        ExternalSystemProjectTracker tracker = ExternalSystemProjectTracker.getInstance(project);
        // Deliberate: the entry of Gradle, and not the entry of the plugin that `suggestReload` marks
        // (`XdlSchemasReload`). The IDE never starts a Gradle sync for the entry of the plugin. For the entry of
        // Gradle, the IDE follows its own setting, and the plugin starts only the runs of `xdl-gradle-sync`.
        tracker.markDirty(new ExternalSystemProjectId(GradleConstants.SYSTEM_ID, externalPath(root)));
        tracker.scheduleChangeProcessing();
    }

    /**
     * The path of {@code root} as the IDE writes the path of an external project, with {@code /} on each system.
     *
     * <p>Deliberate: not {@code root.toString()}. The IDE keys the settings of a linked project by this form, which
     * {@code Path.toString()} does not give on Windows.
     */
    static @NotNull String externalPath(@NotNull Path root) {
        return FileUtil.toSystemIndependentName(root.toString());
    }
}
