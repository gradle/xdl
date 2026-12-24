package org.xdl.ide;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * The question to the wrapper of a Gradle build for its XDL tools, the step of the wrapper in
 * {@code docs/specs/intellij-lsp4ij-plugin.md} §4.2. It runs {@code gradlew --quiet --print-tools-path}, reads the
 * answer, and keeps the answers for the {@code distributionUrl} of each build, by the rules of
 * {@code docs/specs/server-discovery.md}.
 *
 * <p>It stops a run that does not exit within {@code timeout}, with its descendants, and the answer of that run is a
 * failure ({@code docs/specs/intellij-lsp4ij-plugin.md} §4.2). Each run adds the variables that {@code environment}
 * gives at that run to the environment of the IDE's process. With {@code windows}, a run starts {@code gradlew.bat}
 * through {@code cmd.exe}, and the program of the server is {@code xdl-lsp.bat}.
 */
final class GradleToolsQuery {

    static final String PRINT_TOOLS_PATH = "--print-tools-path";

    static final String QUIET = "--quiet";

    static final String WRAPPER_PROPERTIES = "gradle/wrapper/gradle-wrapper.properties";

    static final String DISTRIBUTION_URL = "distributionUrl";

    /** The text in the standard error of a Gradle older than {@link #PRINT_TOOLS_PATH}. */
    static final String UNKNOWN_OPTION = "Unknown command-line option '" + PRINT_TOOLS_PATH + "'";

    /** The text in the standard error of a Gradle whose installation has no tools directory. */
    static final String NO_TOOLS_DIRECTORY = "has no 'tools' directory";

    /** The scheme at the start of a URL (RFC 3986 §3.1). */
    private static final Pattern URL_SCHEME = Pattern.compile("^[A-Za-z][A-Za-z0-9+.-]*:");

    /**
     * The answer of a wrapper, by the table of {@code docs/specs/server-discovery.md}: the program of the server in
     * its Gradle's tools directory ({@link Program}), a Gradle with no XDL tools ({@link NoTools}), or a failure
     * ({@link Failed}). The detail of the last two is a sentence that the plugin writes in {@code idea.log}.
     */
    sealed interface Answer permits Program, NoTools, Failed {}

    record Program(@NotNull Path program) implements Answer {}

    record NoTools(@NotNull String detail) implements Answer {}

    record Failed(@NotNull String detail) implements Answer {}

    private final Supplier<Map<String, String>> environment;

    private final Duration timeout;

    private final boolean windows;

    private final ConcurrentHashMap<String, CompletableFuture<Answer>> answers = new ConcurrentHashMap<>();

    GradleToolsQuery(@NotNull Supplier<Map<String, String>> environment, @NotNull Duration timeout, boolean windows) {
        this.environment = environment;
        this.timeout = timeout;
        this.windows = windows;
    }

    static @Nullable Path serverIn(@NotNull Path toolsDir, boolean windows) {
        Path program = toolsDir.resolve("bin").resolve(windows ? "xdl-lsp.bat" : "xdl-lsp");
        return isProgram(program, windows) ? program : null;
    }

    /**
     * Whether {@code toolsDir} holds the start script of the server without the permission to execute it, as in a
     * distribution that a wrapper installed ({@code docs/specs/intellij-agent-integration.md} §1.2).
     */
    static boolean hasServerWithoutPermission(@NotNull Path toolsDir, boolean windows) {
        Path program = toolsDir.resolve("bin").resolve(windows ? "xdl-lsp.bat" : "xdl-lsp");
        return Files.isRegularFile(program) && !isProgram(program, windows);
    }

    private static boolean isProgram(@NotNull Path file, boolean windows) {
        return Files.isRegularFile(file) && (windows || Files.isExecutable(file));
    }

    /**
     * The answer of the wrapper of the build at {@code root}, or null when no directory at or above {@code root} holds
     * a wrapper. It takes the answer that it keeps for the build's {@code distributionUrl}, or runs the wrapper and
     * blocks until the run ends. A call waits for a run that another call started for the same distribution.
     */
    @Nullable Answer toolsOf(@NotNull Path root) {
        Path wrapperDir = wrapperDir(root);
        if (wrapperDir == null) {
            return null;
        }
        String key = cacheKey(wrapperDir);
        while (true) {
            CompletableFuture<Answer> mine = new CompletableFuture<>();
            CompletableFuture<Answer> cached = answers.putIfAbsent(key, mine);
            if (cached == null) {
                Answer answer = run(wrapperDir);
                if (answer instanceof Failed) {
                    answers.remove(key, mine);
                }
                mine.complete(answer);
                return answer;
            }
            Answer answer = await(cached);
            if (answer instanceof Program program && !isProgram(program.program(), windows)) {
                answers.remove(key, cached);
                continue;
            }
            return answer;
        }
    }

    private @Nullable Path wrapperDir(@NotNull Path root) {
        String wrapper = windows ? "gradlew.bat" : "gradlew";
        for (Path dir = root.toAbsolutePath(); dir != null; dir = dir.getParent()) {
            if (Files.isRegularFile(dir.resolve(wrapper))) {
                return dir;
            }
        }
        return null;
    }

    /**
     * The key of the answer of the wrapper in {@code wrapperDir}, by the rules of
     * {@code docs/specs/server-discovery.md}. A properties file that cannot be read, or that has no
     * {@code distributionUrl}, counts as no file.
     */
    private static @NotNull String cacheKey(@NotNull Path wrapperDir) {
        Path file = wrapperDir.resolve(WRAPPER_PROPERTIES);
        if (!Files.isRegularFile(file)) {
            return wrapperDir.toString();
        }
        Properties properties = new Properties();
        try (InputStream in = Files.newInputStream(file)) {
            properties.load(in);
        } catch (IOException e) {
            return wrapperDir.toString();
        }
        String url = properties.getProperty(DISTRIBUTION_URL);
        if (url == null || url.isBlank()) {
            return wrapperDir.toString();
        }
        url = url.strip();
        return URL_SCHEME.matcher(url).find() ? url : wrapperDir + " " + url;
    }

    private static @NotNull Answer await(@NotNull CompletableFuture<Answer> answer) {
        try {
            return answer.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Failed("interrupted while another start ran the Gradle wrapper");
        } catch (ExecutionException e) {
            return new Failed(String.valueOf(e.getCause()));
        }
    }

    private @NotNull List<String> command(@NotNull Path wrapperDir) {
        return windows
            ? List.of("cmd.exe", "/c", "gradlew.bat", QUIET, PRINT_TOOLS_PATH)
            : List.of(wrapperDir.resolve("gradlew").toString(), QUIET, PRINT_TOOLS_PATH);
    }

    private @NotNull Answer run(@NotNull Path wrapperDir) {
        String what = "the Gradle wrapper of " + wrapperDir;
        Path out = null;
        Path err = null;
        try {
            // Deliberate: the run writes its standard output and its standard error to files, and not to pipes. With
            // pipes, threads of the plugin would read them while the wrapper runs, since a full pipe can block it (the
            // doc comment of `Process`).
            out = Files.createTempFile("xdl-tools-path", ".out");
            err = Files.createTempFile("xdl-tools-path", ".err");
            ProcessBuilder builder = new ProcessBuilder(command(wrapperDir))
                .directory(wrapperDir.toFile())
                .redirectOutput(out.toFile())
                .redirectError(err.toFile());
            builder.environment().putAll(environment.get());
            Process process = builder.start();
            process.getOutputStream().close();
            if (!process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
                process.descendants().forEach(ProcessHandle::destroyForcibly);
                process.destroyForcibly();
                return new Failed(what + " did not exit within " + timeout.toMinutes() + " min");
            }
            String stderr = Files.readString(err, StandardCharsets.UTF_8);
            if (process.exitValue() != 0) {
                if (stderr.contains(UNKNOWN_OPTION)) {
                    return new NoTools(what + " runs a Gradle older than " + PRINT_TOOLS_PATH);
                }
                if (stderr.contains(NO_TOOLS_DIRECTORY)) {
                    return new NoTools(lastLine(stderr));
                }
                return new Failed(what + " exited with " + process.exitValue() + ": " + lastLine(stderr));
            }
            String printed = lastLine(Files.readString(out, StandardCharsets.UTF_8));
            Path tools = printed.isEmpty() ? null : Path.of(printed);
            Path program = tools != null && tools.isAbsolute() && Files.isDirectory(tools) ? serverIn(tools, windows) : null;
            if (program == null) {
                return new NoTools(what + " printed '" + printed + "', which holds no XDL language server");
            }
            return new Program(program);
        } catch (InvalidPathException e) {
            return new NoTools(what + " printed no path: " + e.getMessage());
        } catch (IOException e) {
            return new Failed("cannot run " + what + ": " + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Failed("interrupted while " + what + " ran");
        } finally {
            deleteQuietly(out);
            deleteQuietly(err);
        }
    }

    private static @NotNull String lastLine(@NotNull String text) {
        List<String> lines = text.lines().map(String::strip).filter(line -> !line.isEmpty()).toList();
        return lines.isEmpty() ? "" : lines.get(lines.size() - 1);
    }

    private static void deleteQuietly(@Nullable Path file) {
        if (file == null) {
            return;
        }
        try {
            Files.deleteIfExists(file);
        } catch (IOException ignored) {
            // The run has its answer already, and a file left in the temporary directory does not change it.
        }
    }
}
