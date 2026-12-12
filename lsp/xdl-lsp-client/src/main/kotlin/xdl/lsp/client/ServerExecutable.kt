package xdl.lsp.client

import java.io.File

/**
 * The `xdl-lsp` that the client starts when no server listens on the socket of the workspace. It is the launcher
 * beside the client when there is one ([besideClient]), and else the bare name ([bareName]), for the `xdl-lsp` on
 * `PATH`.
 *
 * Deliberate: the launcher beside the client comes before the `xdl-lsp` on `PATH`. The `tools` directory of a Gradle
 * distribution holds the two programs of one build, and their export formats match ([Json.EXPORT_FORMAT]). The
 * `xdl-lsp` on `PATH` can be of another build. A user finds the `tools` directory with `gradle --print-tools-path`,
 * and it is not always on `PATH`.
 *
 * Deliberate: when the launcher beside the client exists and cannot be executed, the client does not start the
 * `xdl-lsp` on `PATH` in its place. The start of the server fails, and its failure names the broken installation. A
 * server of another build would answer in its place, and `validate` has no format gate that would tell.
 */
internal object ServerExecutable {

    /** The name of the server's launcher, a mirror of the `applicationName` in `lsp/xdl-lsp/build.gradle.kts`. */
    const val NAME = "xdl-lsp"

    /**
     * The server's launcher in the `bin` directory beside the `lib` directory that holds [codeSource], or null when
     * there is none. [codeSource] is the location of the client's classes, a jar or a classes directory.
     *
     * It takes the location and the platform that [path] reads, so that the tests of this module can give their own.
     */
    fun besideClient(codeSource: File, windows: Boolean): File? {
        val lib = codeSource.parentFile ?: return null
        val home = lib.parentFile ?: return null
        if (!codeSource.isFile || lib.name != "lib") return null
        return File(home, if (windows) "bin/$NAME.bat" else "bin/$NAME").takeIf { it.isFile }
    }

    /**
     * The name by which the client starts the `xdl-lsp` on `PATH`. On Windows it is the batch file, since
     * `ProcessBuilder` finds a name with no extension on `PATH` only as an `.exe`.
     */
    fun bareName(windows: Boolean = isWindows): String = if (windows) "$NAME.bat" else NAME

    fun path(): String {
        val location = ServerExecutable::class.java.protectionDomain?.codeSource?.location ?: return bareName()
        val codeSource = runCatching { File(location.toURI()) }.getOrNull() ?: return bareName()
        return besideClient(codeSource, isWindows)?.path ?: bareName()
    }
}
