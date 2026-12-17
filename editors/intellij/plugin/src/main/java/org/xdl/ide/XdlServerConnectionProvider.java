package org.xdl.ide;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.intellij.ide.plugins.PluginManager;
import com.intellij.ide.trustedProjects.TrustedProjects;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.extensions.PluginDescriptor;
import com.intellij.openapi.options.advanced.AdvancedSettings;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.SystemInfo;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.util.EnvironmentUtil;
import com.redhat.devtools.lsp4ij.server.CannotStartProcessException;
import com.redhat.devtools.lsp4ij.server.JavaProcessCommandBuilder;
import com.redhat.devtools.lsp4ij.server.ProcessStreamConnectionProvider;
import com.redhat.devtools.lsp4ij.settings.GlobalLanguageServerSettings;
import com.redhat.devtools.lsp4ij.settings.LanguageServerSettings;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * The connection provider of the server. It starts the server that {@link XdlServerDiscovery} chooses over stdio, on
 * the Java runtime of the IDE. A program, the start script of a Gradle distribution or the program of the setting
 * {@link #SERVER_PATH_SETTING}, runs with {@code JAVA_HOME} at that runtime. The bundled server runs with the jars of
 * {@code <plugin>/lib/server} on the classpath. {@link JavaProcessCommandBuilder} takes that runtime from
 * {@code java.home}, and adds the debug agent when the project's settings of the server hold a debug port.
 *
 * <p>The choice holds until the next start of the server, also when a later Gradle sync of the project downloads the
 * distribution of a linked build.
 *
 * <p>Deliberate: {@link #start()} builds the command line, and not the constructor. LSP4IJ creates the provider at
 * each start of the server, through {@code LanguageServerFactory.createConnectionProvider}, which declares no checked
 * exception. LSP4IJ reports a {@link CannotStartProcessException} of {@code start()} in the LSP console. A missing or
 * empty {@code lib/server}, or a setting that names no file, then shows there, with a message that names the fix.
 *
 * <p>The initialization options come from the Initialization Options field of the server's settings, which
 * {@link XdlSettingsContributor} seeds. LSP4IJ stores the edited JSON, but does not send it for a server that a
 * plugin declares. {@link #getInitializationOptions(VirtualFile)} reads it back.
 */
final class XdlServerConnectionProvider extends ProcessStreamConnectionProvider {

    private static final Logger LOG = Logger.getInstance(XdlServerConnectionProvider.class);

    /** The main class of the server, which serves over stdio when the command has no {@code --socket}. */
    private static final String SERVER_MAIN_CLASS = "xdl.lsp.MainKt";

    /** The index of the first option in the command, after the {@code java} executable. */
    private static final int FIRST_OPTION_INDEX = 1;

    /** The {@code id} of the {@code <advancedSetting>} in {@code plugin.xml} that names the program of the server. */
    static final String SERVER_PATH_SETTING = "xdl.server.path";

    /**
     * The time limit of a run of a build's wrapper.
     *
     * <p>Deliberate: a run has this limit, where the rule of {@code docs/specs/server-discovery.md} sets none; see
     * {@code docs/specs/intellij-lsp4ij-plugin.md} §4.2.
     */
    private static final Duration WRAPPER_TIMEOUT = Duration.ofMinutes(10);

    /**
     * The query of the wrappers, one for the IDE session, so that every start of the server, in every project, shares
     * its answers.
     */
    private static final GradleToolsQuery GRADLE_TOOLS =
        new GradleToolsQuery(XdlServerConnectionProvider::wrapperEnvironment, WRAPPER_TIMEOUT, SystemInfo.isWindows);

    private final Project project;

    XdlServerConnectionProvider(@NotNull Project project) {
        this.project = project;
        setWorkingDirectory(project.getBasePath());
    }

    @Override
    public void start() throws CannotStartProcessException {
        if (getCommands() == null || getCommands().isEmpty()) {
            XdlServerDiscovery.Choice choice = discover(project);
            String timingTrace = timingTraceOption();
            List<String> commands;
            if (choice.program() != null) {
                // Deliberate: the command is the program, and not `java` with the jars of the `lib` directory beside
                // its `bin`. The start script of a distribution holds the classpath and the main class of its
                // server, which the plugin would otherwise copy, for each version of XDL that a Gradle ships.
                commands = new ArrayList<>(List.of(choice.program().toString()));
                setUserEnvironmentVariables(XdlServerDiscovery.scriptEnvironment(ideJavaHome(), timingTrace));
            } else {
                commands = new JavaProcessCommandBuilder(project, XdlLanguageServerFactory.SERVER_ID)
                    .setCp(serverClasspath())
                    .create();
                commands.add(SERVER_MAIN_CLASS);
                if (timingTrace != null) {
                    commands.add(FIRST_OPTION_INDEX, timingTrace);
                }
            }
            XdlServerState.of(project).started(XdlServerFeatures.Origin.of(choice));
            XdlTools.of(project).serverStarted(choice.source().name(), choice.program(), choice.gradleHome());
            setCommands(commands);
            String environment = getUserEnvironmentVariables() == null ? "" : getUserEnvironmentVariables().entrySet()
                .stream().map(entry -> entry.getKey() + "=" + entry.getValue() + " ").collect(Collectors.joining());
            LOG.info("xdl-lsp command: " + environment + String.join(" ", commands));
            LOG.info("xdl-lsp source: " + choice.source());
        }
        super.start();
    }

    /**
     * The server that a start in {@code project} takes now. It can run a wrapper, and then blocks until the run ends.
     *
     * @throws CannotStartProcessException when the setting {@link #SERVER_PATH_SETTING} is not blank and names no
     *     regular file.
     */
    static @NotNull XdlServerDiscovery.Choice discover(@NotNull Project project) throws CannotStartProcessException {
        return new XdlServerDiscovery(GRADLE_TOOLS, SystemInfo.isWindows).choose(discoveryInputs(project));
    }

    private static @NotNull XdlServerDiscovery.Inputs discoveryInputs(@NotNull Project project) {
        String basePath = project.getBasePath();
        boolean trusted = TrustedProjects.isProjectTrusted(project);
        return new XdlServerDiscovery.Inputs(
            AdvancedSettings.getString(SERVER_PATH_SETTING),
            trusted ? LinkedGradleBuilds.all(project) : List.of(),
            basePath == null ? null : Path.of(basePath),
            trusted);
    }

    /**
     * The Java runtime of the IDE, the {@code JAVA_HOME} of a program of the server and of a run of a wrapper. It is
     * also the {@code JAVA_HOME} of a run of {@code xdl-gradle-sync} for a build whose Gradle JVM the IDE does not
     * give.
     *
     * <p>Deliberate: the IDE's runtime, and not the Java that a start script finds from the {@code JAVA_HOME} or the
     * {@code PATH} that the IDE inherited; see {@code docs/specs/intellij-lsp4ij-plugin.md} §4.2.
     *
     * <p>Deliberate: a run of a wrapper takes the IDE's runtime too, and not the Gradle JVM of the project's Gradle
     * settings. The wrapper runs where the IDE gives no Gradle home, as for a project with no linked build, which has
     * no such settings either.
     */
    static @NotNull String ideJavaHome() {
        return System.getProperty("java.home");
    }

    private static @NotNull Map<String, String> wrapperEnvironment() {
        Map<String, String> environment = new HashMap<>(EnvironmentUtil.getEnvironmentMap());
        environment.putAll(XdlServerDiscovery.scriptEnvironment(ideJavaHome(), null));
        return environment;
    }

    @Override
    public Object getInitializationOptions(VirtualFile rootUri) {
        LanguageServerSettings.LanguageServerDefinitionSettings settings =
            GlobalLanguageServerSettings.getInstance().getLanguageServerSettings(XdlLanguageServerFactory.SERVER_ID);
        if (settings != null) {
            Object edited = settings.getLanguageServerInitializationOptions(project);
            if (edited instanceof JsonElement json) {
                return withDefaults(json);
            }
            if (edited != null) {
                return edited;
            }
            String content = settings.getInitializationOptionsContent();
            if (content != null && !content.isBlank()) {
                // LSP4IJ reports no parse error, and this warning says why the edit of the user has no effect.
                LOG.warn("Initialization Options for the XDL language server are not valid JSON; "
                    + "starting with the plugin defaults instead. Fix them under Settings | Languages & Frameworks "
                    + "| Language Servers | XDL Language Server | Initialization Options.");
            }
        }
        return JsonParser.parseString(XdlSettingsContributor.DEFAULT_INITIALIZATION_OPTIONS);
    }

    /**
     * The saved options {@code saved}, with each top-level default key that they do not have added and the values of
     * the user kept.
     *
     * <p>{@link XdlSettingsContributor} seeds the saved options once, as a copy of the defaults. Without this merge,
     * a default key added in a later version of the plugin, such as {@code classRefCompletion} or
     * {@code editorModelChanged}, would not reach a server whose options the user saved before.
     */
    static @NotNull JsonElement withDefaults(@NotNull JsonElement saved) {
        if (!saved.isJsonObject()) {
            return saved;
        }
        JsonObject merged = saved.getAsJsonObject().deepCopy();
        JsonObject defaults = JsonParser.parseString(XdlSettingsContributor.DEFAULT_INITIALIZATION_OPTIONS).getAsJsonObject();
        for (String key : defaults.keySet()) {
            if (!merged.has(key)) {
                merged.add(key, defaults.get(key));
            }
        }
        return merged;
    }

    /**
     * The JVM option that turns on the timing trace of the server, or null when the trace of the plugin
     * ({@code VisualTiming}) is off. See {@code docs/specs/visual-editor-ux.md} §12.
     */
    private static @Nullable String timingTraceOption() {
        if (!Logger.getInstance("#xdl.visual.timing").isDebugEnabled()) {
            return null;
        }
        Path trace = Path.of(PathManager.getLogPath(), "xdl-timing.log");
        return "-Dxdl.timing.file=" + trace;
    }

    private static @NotNull String serverClasspath() throws CannotStartProcessException {
        Path serverLib = serverLibDir();
        if (!Files.isDirectory(serverLib)) {
            throw new CannotStartProcessException(
                "The XDL plugin's bundled language server is missing: " + serverLib
                    + " does not exist. Reinstall the plugin from a complete distribution zip.");
        }
        try (Stream<Path> entries = Files.list(serverLib)) {
            String classpath = entries
                .filter(path -> path.getFileName().toString().endsWith(".jar"))
                .map(Path::toString)
                .sorted()
                .collect(Collectors.joining(File.pathSeparator));
            if (classpath.isEmpty()) {
                throw new CannotStartProcessException(
                    "The XDL plugin's bundled language server is empty: no jars under " + serverLib
                        + ". Reinstall the plugin from a complete distribution zip.");
            }
            return classpath;
        } catch (IOException e) {
            throw new CannotStartProcessException(
                new IOException("Cannot list the XDL plugin's bundled language server jars under " + serverLib, e));
        }
    }

    private static @NotNull Path serverLibDir() throws CannotStartProcessException {
        // Deliberate: this method finds the plugin by this class, and not by a constant of its id, so that this class
        // does not repeat the id.
        PluginDescriptor descriptor = PluginManager.getPluginByClass(XdlServerConnectionProvider.class);
        if (descriptor == null) {
            throw new CannotStartProcessException(
                "No plugin descriptor found for " + XdlServerConnectionProvider.class.getName());
        }
        return descriptor.getPluginPath().resolve("lib").resolve("server");
    }
}
