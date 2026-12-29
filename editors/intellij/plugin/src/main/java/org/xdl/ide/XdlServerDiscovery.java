package org.xdl.ide;

import com.intellij.openapi.diagnostic.Logger;
import com.redhat.devtools.lsp4ij.server.CannotStartProcessException;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The order in which the plugin looks for the server of a project, the rule that the editors share
 * ({@code docs/specs/server-discovery.md}) with the bundled server as its fallback
 * ({@code docs/specs/intellij-lsp4ij-plugin.md} §4.2). It reads nothing of the IDE, and
 * {@link XdlServerConnectionProvider} reads its {@link Inputs} at each start of the server and after a Gradle sync
 * ({@code docs/specs/intellij-agent-integration.md} §3).
 */
final class XdlServerDiscovery {

    private static final Logger LOG = Logger.getInstance(XdlServerDiscovery.class);

    /** The directory of the XDL tools in a Gradle home. */
    static final String TOOLS_DIR = "tools";

    /**
     * The inputs of {@link #choose}, as the IDE gives them at the time of the call. {@code serverPath} is the value of
     * the setting {@code xdl.server.path}, which is unset when it is null or blank. {@code projectRoot} is the base
     * path of the project. The discovery asks its wrapper when the project links no Gradle build.
     */
    record Inputs(@Nullable String serverPath,
                  @NotNull List<LinkedGradleBuilds.Build> linkedBuilds,
                  @Nullable Path projectRoot,
                  boolean trusted) {}

    /** The step of the order that gives the server. */
    enum Source { SETTING, GRADLE_HOME, GRADLE_WRAPPER, BUNDLED }

    /**
     * The server of a start: {@code program}, or the bundled server when it is null. {@code gradleWithoutTools} is
     * whether a Gradle home or a wrapper that the discovery asked has no XDL tools. It is false for every
     * {@link Source} but {@link Source#BUNDLED}. {@code gradleHome} is the Gradle home whose tools directory holds
     * {@code program}, and it is null for {@link Source#SETTING} and {@link Source#BUNDLED}.
     */
    record Choice(@NotNull Source source, @Nullable Path program, boolean gradleWithoutTools, @Nullable Path gradleHome) {}

    private final GradleToolsQuery wrapper;

    private final boolean windows;

    XdlServerDiscovery(@NotNull GradleToolsQuery wrapper, boolean windows) {
        this.wrapper = wrapper;
        this.windows = windows;
    }

    /**
     * The server for {@code inputs}, by the order of {@code docs/specs/intellij-lsp4ij-plugin.md} §4.2. When the
     * answer of a wrapper is not kept, it runs the wrapper, and blocks until the run ends.
     *
     * @throws CannotStartProcessException when the setting is not blank and names no regular file.
     */
    @NotNull Choice choose(@NotNull Inputs inputs) throws CannotStartProcessException {
        String setting = inputs.serverPath() == null ? "" : inputs.serverPath().strip();
        if (!setting.isEmpty()) {
            // Deliberate: a setting that names no file fails the start, and the discovery takes no later step; see
            // `docs/specs/server-discovery.md`.
            return new Choice(Source.SETTING, settingProgram(setting), false, null);
        }
        // Deliberate: trust gates the Gradle homes of the linked builds too, and not only the runs of the wrappers;
        // see `docs/specs/intellij-lsp4ij-plugin.md` §4.2.
        if (!inputs.trusted()) {
            LOG.info("The project is not trusted: the XDL plugin asks no Gradle of it for XDL tools.");
            return new Choice(Source.BUNDLED, null, false, null);
        }
        boolean withoutTools = false;
        List<Path> wrapperRoots = new ArrayList<>();
        Map<Path, Path> homeWithoutPermission = new HashMap<>();
        for (LinkedGradleBuilds.Build build : inputs.linkedBuilds()) {
            if (build.home() == null) {
                wrapperRoots.add(build.root());
                continue;
            }
            Path program = GradleToolsQuery.serverIn(build.home().resolve(TOOLS_DIR), windows);
            if (program != null) {
                return new Choice(Source.GRADLE_HOME, program, false, build.home());
            }
            if (GradleToolsQuery.hasServerWithoutPermission(build.home().resolve(TOOLS_DIR), windows)) {
                LOG.info("The start scripts of the XDL tools in " + build.home() + " are not executable: asking the "
                    + "wrapper of " + build.root() + ", whose Gradle sets the permission.");
                wrapperRoots.add(build.root());
                homeWithoutPermission.put(build.root(), build.home());
                continue;
            }
            LOG.info("The Gradle home " + build.home() + " of " + build.root() + " has no XDL tools.");
            withoutTools = true;
        }
        if (inputs.linkedBuilds().isEmpty() && inputs.projectRoot() != null) {
            wrapperRoots.add(inputs.projectRoot());
        }
        Set<Path> asked = new LinkedHashSet<>(wrapperRoots);
        for (Path root : asked) {
            GradleToolsQuery.Answer answer = wrapper.toolsOf(root);
            if (answer == null) {
                continue;
            }
            switch (answer) {
                case GradleToolsQuery.Program program -> {
                    // Deliberate: for a Gradle home whose start scripts are not executable, the discovery takes the
                    // answer only when it names that Gradle home, and not each answer of the build's wrapper; see
                    // `docs/specs/intellij-agent-integration.md` §1.2.
                    Path expected = homeWithoutPermission.get(root);
                    if (expected != null && !expected.equals(homeOfServer(program.program()))) {
                        LOG.info("The wrapper of " + root + " has another Gradle than the build's Gradle home "
                            + expected + ", whose start scripts stay not executable.");
                        withoutTools = true;
                        continue;
                    }
                    return new Choice(Source.GRADLE_WRAPPER, program.program(), false, homeOfServer(program.program()));
                }
                case GradleToolsQuery.NoTools noTools -> {
                    LOG.info("The Gradle of " + root + " has no XDL tools: " + noTools.detail());
                    withoutTools = true;
                }
                case GradleToolsQuery.Failed failed ->
                    LOG.warn("Cannot ask the Gradle of " + root + " for XDL tools: " + failed.detail());
            }
        }
        return new Choice(Source.BUNDLED, null, withoutTools, null);
    }

    /**
     * The Gradle home whose tools directory holds {@code program} in its {@code bin/}
     * ({@link GradleToolsQuery#serverIn}), or null for a path too short to have one.
     */
    private static @Nullable Path homeOfServer(@NotNull Path program) {
        Path tools = program.getParent() == null ? null : program.getParent().getParent();
        return tools == null ? null : tools.getParent();
    }

    /**
     * The environment of a start script that runs on the Java runtime at {@code javaHome}, with the JVM option
     * {@code jvmOption} of the server when it is not null.
     */
    static @NotNull Map<String, String> scriptEnvironment(@NotNull String javaHome, @Nullable String jvmOption) {
        Map<String, String> environment = new LinkedHashMap<>();
        environment.put("JAVA_HOME", javaHome);
        if (jvmOption != null) {
            // The start script of the server splits the variable at the blanks outside quotes, and a path in the
            // option can hold a blank.
            environment.put("XDL_LSP_OPTS", "\"" + jvmOption + "\"");
        }
        return environment;
    }

    private static @NotNull Path settingProgram(@NotNull String setting) throws CannotStartProcessException {
        Path program;
        try {
            program = Path.of(setting);
        } catch (InvalidPathException e) {
            throw new CannotStartProcessException(settingProblem(setting, "is not a path"));
        }
        if (!Files.isRegularFile(program)) {
            throw new CannotStartProcessException(settingProblem(setting, "does not exist"));
        }
        return program;
    }

    private static @NotNull String settingProblem(@NotNull String setting, @NotNull String problem) {
        return "The XDL language server program " + setting + " " + problem + ". Fix it, or clear it to use the server "
            + "of the project's Gradle, under Settings | Advanced Settings | XDL | Language server program.";
    }
}
