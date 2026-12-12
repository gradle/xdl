package xdl.playground.app

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.Path

private val contentTypes = mapOf(
    "html" to "text/html; charset=utf-8",
    "js" to "text/javascript; charset=utf-8",
    "mjs" to "text/javascript; charset=utf-8",
    "css" to "text/css; charset=utf-8",
    "json" to "application/json",
    "map" to "application/json",
    "svg" to "image/svg+xml",
    "png" to "image/png",
    "xdls" to "text/plain; charset=utf-8",
    "xdl" to "text/plain; charset=utf-8",
)

/**
 * Serves the files of the directory `args[0]` on `127.0.0.1`, at the port `args[1]`, or at 8080 when that argument is
 * absent or not a number. For a directory path, it serves the `index.html` of the directory. An exception that escapes
 * `main`, such as for a missing directory, exits the JVM with 1.
 *
 * It reads a file at each request, and answers with `Cache-Control: no-store`. A page reloaded after a build of the
 * app then shows the new files.
 *
 * Deliberate: the server has no hot reload. Its reason is not recorded.
 *
 * Deliberate: it serves with `HttpServer` and a handler of its own, and not with `SimpleFileServer`, which
 * `jdk.httpserver` has since JDK 18 (JEP 408). The JVM toolchain of the build is 17 (`JVM_TOOLCHAIN_VERSION`).
 */
fun main(args: Array<String>) {
    val root = Path.of(args[0]).toRealPath()
    val port = args.getOrNull(1)?.toIntOrNull() ?: 8080
    val server = HttpServer.create(InetSocketAddress("127.0.0.1", port), 0)
    server.createContext("/") { x ->
        try {
            val raw = x.requestURI.path
            val target = root.resolve(raw.trimStart('/')).normalize()
            val isDir = Files.isDirectory(target)
            when {
                // The server redirects a directory path without its last `/` to the path with it, since the relative
                // references of the page resolve against the path.
                isDir && !raw.endsWith("/") -> {
                    x.responseHeaders.set("Location", "$raw/")
                    x.sendResponseHeaders(302, -1)
                }
                else -> {
                    val file = if (isDir) target.resolve("index.html") else target
                    if (!file.startsWith(root) || !Files.isRegularFile(file)) {
                        val msg = "404: $raw".toByteArray()
                        x.responseHeaders.set("Content-Type", "text/plain; charset=utf-8")
                        x.sendResponseHeaders(404, msg.size.toLong())
                        x.responseBody.write(msg)
                    } else {
                        val bytes = Files.readAllBytes(file)
                        val ext = file.fileName.toString().substringAfterLast('.', "")
                        x.responseHeaders.set("Content-Type", contentTypes[ext] ?: "application/octet-stream")
                        x.responseHeaders.set("Cache-Control", "no-store")
                        x.sendResponseHeaders(200, bytes.size.toLong())
                        x.responseBody.write(bytes)
                    }
                }
            }
        } finally {
            x.close()
        }
    }
    server.start()
    println("Serving the playground at http://localhost:$port/  (Ctrl-C to stop)")
    println("To iterate: rebuild from another terminal and reload the browser —")
    println("  ./gradlew :playground-app:appDist")
}
