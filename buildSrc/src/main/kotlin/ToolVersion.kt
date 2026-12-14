import org.gradle.api.Project
import org.gradle.api.provider.Property
import org.gradle.api.provider.Provider
import org.gradle.api.provider.ValueSource
import org.gradle.api.provider.ValueSourceParameters
import java.util.concurrent.TimeUnit

/**
 * The version of a tool of the machine: the first line that `<executable> --version` prints, or the empty string when
 * the tool does not run. A build script derives from it whether a test of the tool runs, and passes that to the test
 * task as a system property ([toolVersion]). As a value source, it runs the tool again at each build that reuses a
 * configuration from the configuration cache.
 *
 * Deliberate: the build computes whether the test runs, and the test JVM does not probe the machine. A system property
 * of a `Test` task is an input of the task. The task then runs again after the tool is installed or removed. The build
 * cache does not give the result of a skipped test to a build where the test runs.
 *
 * Deliberate: it runs the tool, and does not search the `PATH`. One run gives whether the tool runs and its version.
 */
abstract class ToolVersion : ValueSource<String, ToolVersion.Parameters> {
    interface Parameters : ValueSourceParameters {
        val executable: Property<String>
    }

    override fun obtain(): String = of(parameters.executable.get())

    companion object {
        /** The value for [executable], apart from [obtain] so that the tests of this module can call it. */
        fun of(executable: String): String = runCatching {
            val process = ProcessBuilder(executable, "--version").redirectErrorStream(true).start()
            // `--version` prints a few short lines, well under the pipe buffer, so the tool exits before the read.
            if (!process.waitFor(30, TimeUnit.SECONDS)) {
                process.destroyForcibly()
                return@runCatching ""
            }
            val output = process.inputStream.bufferedReader().readText()
            if (process.exitValue() == 0) output.lineSequence().first().trim() else ""
        }.getOrDefault("")
    }
}

fun Project.toolVersion(executable: String): Provider<String> =
    providers.of(ToolVersion::class.java) { parameters.executable.set(executable) }
