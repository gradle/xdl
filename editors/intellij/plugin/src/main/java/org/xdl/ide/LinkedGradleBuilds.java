package org.xdl.ide;

import com.intellij.openapi.extensions.ExtensionPointName;
import com.intellij.openapi.project.Project;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.nio.file.Path;
import java.util.List;

/**
 * The Gradle builds that a project links, with the Gradle homes in which the plugin looks for the server of a
 * Gradle distribution ({@code docs/specs/intellij-lsp4ij-plugin.md} §4.2). Only the Gradle plugin of the IDE gives
 * them. It is an extension point, so that the platform registers the part that uses the Gradle plugin only where that
 * plugin is installed ({@code xdl-gradle.xml}). In an IDE without the Gradle plugin, there is no implementation, and
 * the plugin asks the wrapper of the project's base path.
 */
public interface LinkedGradleBuilds {

    ExtensionPointName<LinkedGradleBuilds> EP = ExtensionPointName.create("org.xdl.ide.linkedGradleBuilds");

    /**
     * A Gradle build that the project links, whose directory is {@code root}. {@code home} is the Gradle home of its
     * distribution, or null when the IDE gives none, as for a wrapper whose distribution is not downloaded yet.
     */
    record Build(@NotNull Path root, @Nullable Path home) {}

    @NotNull List<Build> of(@NotNull Project project);

    /**
     * The home of the Java runtime on which the IDE runs the Gradle build at {@code root}, or null when the IDE gives
     * none.
     */
    default @Nullable Path javaHome(@NotNull Project project, @NotNull Path root) {
        return null;
    }

    /**
     * Whether the IDE offers to load the changes of the linked build at {@code root} after this call. Asks the IDE to
     * make the offer.
     */
    default boolean suggestReload(@NotNull Project project, @NotNull Path root) {
        return false;
    }

    /**
     * Marks the linked build at {@code root} as changed, in the entry of Gradle in the reload tracker of the IDE
     * ({@code docs/specs/intellij-agent-integration.md} §5.5). The IDE then offers to load the changes of the build, or
     * starts the Gradle sync, by its setting. Does nothing when the project links no build at {@code root}.
     */
    default void markChanged(@NotNull Project project, @NotNull Path root) {
    }

    static @Nullable Path javaHomeOf(@NotNull Project project, @NotNull Path root) {
        return EP.getExtensionList().stream().map(lookup -> lookup.javaHome(project, root))
            .filter(java.util.Objects::nonNull).findFirst().orElse(null);
    }

    static @NotNull List<Build> all(@NotNull Project project) {
        return EP.getExtensionList().stream().flatMap(lookup -> lookup.of(project).stream()).toList();
    }
}
