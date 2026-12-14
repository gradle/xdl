import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.List;
import org.gradle.tooling.GradleConnector;
import org.gradle.tooling.ModelBuilder;
import org.gradle.tooling.ProjectConnection;

/**
 * The program that fetches a model of a build over the Tooling API for a series with an edit of {@code measure.py}.
 * The script runs it from this source file, with the Tooling API of the measured distribution on the class path.
 *
 * <p>It keeps one connection to the build and fetches the model once for each request, so that the script can edit the
 * build between two fetches that one daemon serves.
 */
public final class ModelFetchClient {

    /**
     * Fetches the model once for each line that it reads on standard input, and exits with 0 at the end of the input.
     * After each fetch, it prints one line on standard output, the milliseconds of the fetch or {@code FAILED}.
     * The output of Gradle and the stack trace of a failed fetch go to standard error.
     *
     * <p>The command line is the usage text in the body. A {@code --jvm-arg=} argument gives one JVM argument of the
     * daemon, a {@code --task=} argument gives one task that the build runs before it builds the model, and each other
     * argument after the model is an argument of Gradle. It exits with 2 for a usage error.
     *
     * @throws Exception when the class path holds no class of the name of the model, or the read of standard input
     *     fails
     */
    public static void main(String[] args) throws Exception {
        if (args.length < 4) {
            System.err.println("usage: ModelFetchClient <project-dir> <gradle-installation> <gradle-user-home> <model>"
                + " [--jvm-arg=<argument>]... [--task=<task>]... [<gradle-argument>]...");
            System.exit(2);
        }
        Class<?> model = Class.forName(args[3]);
        List<String> jvmArguments = new ArrayList<>();
        List<String> tasks = new ArrayList<>();
        List<String> arguments = new ArrayList<>();
        for (String argument : List.of(args).subList(4, args.length)) {
            if (argument.startsWith("--jvm-arg=")) {
                jvmArguments.add(argument.substring("--jvm-arg=".length()));
            } else if (argument.startsWith("--task=")) {
                tasks.add(argument.substring("--task=".length()));
            } else {
                arguments.add(argument);
            }
        }
        GradleConnector connector = GradleConnector.newConnector()
            .forProjectDirectory(new File(args[0]))
            .useInstallation(new File(args[1]))
            .useGradleUserHomeDir(new File(args[2]));
        BufferedReader requests = new BufferedReader(new InputStreamReader(System.in));
        try (ProjectConnection connection = connector.connect()) {
            while (requests.readLine() != null) {
                long start = System.nanoTime();
                try {
                    ModelBuilder<?> fetch = connection.model(model)
                        .withArguments(arguments)
                        .setJvmArguments(jvmArguments)
                        .setStandardOutput(System.err)
                        .setStandardError(System.err);
                    // Deliberate: no call with an empty list. The fetch of a model with no task then stays the
                    // request that it was before this program took tasks.
                    if (!tasks.isEmpty()) {
                        fetch.forTasks(tasks);
                    }
                    fetch.get();
                } catch (RuntimeException failure) {
                    failure.printStackTrace();
                    System.out.println("FAILED");
                    System.out.flush();
                    continue;
                }
                System.out.println((System.nanoTime() - start) / 1_000_000);
                System.out.flush();
            }
        }
        // Deliberate: an exit, and no return from `main`, so that no thread of the Tooling API keeps the program
        // running after the script closes its input (such a thread not observed).
        System.exit(0);
    }
}
