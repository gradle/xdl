package org.xdl.ide

import com.intellij.util.EnvironmentUtil
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit

/**
 * The result of a run of a program of the tools directory. A run that [XdlProcess.run] stops has the exit code -1 and
 * `cancelled` as its standard error.
 */
data class XdlProcessResult(val exitCode: Int, val stdout: String, val stderr: String) {

    /**
     * The last line of the standard error that is not blank, or of the standard output when there is none. It is empty
     * when both are blank.
     */
    fun lastLine(): String =
        (stdout.lines() + stderr.lines()).map { it.trim() }.lastOrNull { it.isNotEmpty() } ?: ""
}

/** The runner of the programs of a tools directory, as processes apart from the IDE. */
object XdlProcess {

    /**
     * The result of a run of [command] in [workingDir], with `JAVA_HOME` at [javaHome] and an empty standard input.
     * Blocks until the process exits. It stops the process, with its descendants, when [cancelled] becomes true, and
     * when an exception ends the wait.
     *
     * @throws java.io.IOException when the system cannot start [command].
     */
    fun run(
        command: List<String>,
        workingDir: Path,
        javaHome: String,
        cancelled: () -> Boolean = { false },
    ): XdlProcessResult {
        // The run writes to files, as `GradleToolsQuery.run` does, so that no thread of the plugin reads its pipes.
        val out = Files.createTempFile("xdl-tool", ".out")
        val err = Files.createTempFile("xdl-tool", ".err")
        var process: Process? = null
        try {
            val builder = ProcessBuilder(command)
                .directory(workingDir.toFile())
                .redirectOutput(out.toFile())
                .redirectError(err.toFile())
            // Deliberate: the run takes the environment of the user's shell (`EnvironmentUtil`), as a run of
            // `GradleToolsQuery` does, and not only the environment of the IDE's process. On macOS, an IDE that the
            // user starts outside a shell does not inherit the variables of the shell, such as `GRADLE_USER_HOME` and
            // the proxy variables.
            builder.environment().putAll(EnvironmentUtil.getEnvironmentMap())
            builder.environment().putAll(XdlServerDiscovery.scriptEnvironment(javaHome, null))
            process = builder.start()
            process.outputStream.close()
            while (!process.waitFor(200, TimeUnit.MILLISECONDS)) {
                if (cancelled()) {
                    return XdlProcessResult(-1, "", "cancelled")
                }
            }
            return XdlProcessResult(process.exitValue(), text(out), text(err))
        } finally {
            if (process != null && process.isAlive) {
                process.descendants().forEach(ProcessHandle::destroyForcibly)
                process.destroyForcibly()
            }
            runCatching { Files.deleteIfExists(out) }
            runCatching { Files.deleteIfExists(err) }
        }
    }

    /**
     * The text of [file] as UTF-8, with a replacement character for each malformed byte sequence.
     *
     * Deliberate: not `Files.readString`, which throws for such a sequence. The output of a run that succeeded would
     * then make the run a failure.
     */
    private fun text(file: Path): String = String(Files.readAllBytes(file), StandardCharsets.UTF_8)
}
