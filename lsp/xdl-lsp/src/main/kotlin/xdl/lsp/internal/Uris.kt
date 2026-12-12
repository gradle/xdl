package xdl.lsp.internal

import java.io.File
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.concurrent.ConcurrentHashMap

/** The conversions between URIs and paths, and the identity of a file that routing and the document pool compare. */
internal object Uris {
    fun toPath(uri: String): Path? = try {
        val parsed = URI(uri)
        if (parsed.scheme == "file") Paths.get(parsed) else null
    } catch (_: Exception) {
        null
    }

    /**
     * The `file:` URI of [path]; see [fileUri].
     *
     * Deliberate: the spelling of [fileUri], and not that of `Path.toUri()`, so that the URI of a file that the server
     * makes is the one that VS Code sends for it. `Path.toUri()` spells `C:\work\app.xdl` as `file:///C:/work/app.xdl`,
     * where VS Code sends `file:///c%3A/work/app.xdl`, leaves a character such as `@` unencoded, and ends the URI of an
     * existing directory with `/`.
     */
    fun toUri(path: Path): String = fileUri(path.toString(), windows = File.separatorChar == '\\')

    /**
     * The `file:` URI of [path], as `URI.file(path).toString()` of vscode-uri 3.0.8 spells it on Windows when
     * [windows] is true, else on Linux and macOS. It takes the platform as a parameter, so that the tests of this
     * module can give their own.
     */
    internal fun fileUri(path: String, windows: Boolean): String {
        var rest = if (windows) path.replace('\\', '/') else path
        var authority = ""
        if (rest.startsWith("//")) {
            val end = rest.indexOf('/', 2)
            authority = if (end == -1) rest.substring(2) else rest.substring(2, end)
            rest = if (end == -1) "/" else rest.substring(end)
        }
        if (!rest.startsWith("/")) rest = "/$rest"
        if (rest.length >= 3 && rest[2] == ':' && rest[1] in 'A'..'Z') rest = "/${rest[1].lowercaseChar()}${rest.substring(2)}"
        return "file://" + percentEncode(authority.lowercase(), keep = "-._~[]:") + percentEncode(rest, keep = "-._~/")
    }

    private fun percentEncode(text: String, keep: String): String {
        val out = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val codePoint = text.codePointAt(i)
            val c = text[i]
            if (c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c in keep) {
                out.append(c)
            } else {
                for (byte in String(Character.toChars(codePoint)).toByteArray(Charsets.UTF_8)) {
                    val b = byte.toInt() and 0xFF
                    out.append('%').append(HEX[b shr 4]).append(HEX[b and 0xF])
                }
            }
            i += Character.charCount(codePoint)
        }
        return out.toString()
    }

    private const val HEX = "0123456789ABCDEF"

    /**
     * The normalized path of the file that [uri] names, or null when [uri] is not a `file:` URI. The URI is
     * percent-decoded, and its path is the real path ([normalize]). A symbolic link, and the case on a file system that
     * ignores case, then give one path. Routing and the identity of a document compare these paths, and not the text of
     * URIs. A symlinked workspace or a drive letter in another case then neither makes two documents of one file nor
     * misses a selector.
     *
     * The path is cached per URI, since a real path costs a system call and each request routes its URI. A link given
     * another target during a session leaves its cached paths stale.
     */
    fun normalizedPath(uri: String): Path? {
        val cached = normalizedCache[uri]
        if (cached != null) return cached as? Path
        val computed: Any = toPath(uri)?.let(::normalize) ?: NONE
        // The cap bounds the cache in a long session that routes many URIs.
        //
        // Deliberate: a full cache is cleared, and not evicted entry by entry, since a miss only computes the path
        // again.
        if (normalizedCache.size >= MAX_CACHE_ENTRIES) normalizedCache.clear()
        normalizedCache[uri] = computed
        return computed as? Path
    }

    /** The canonical `file:` URI of [uri]'s normalized path, or [uri] when it is not a `file:` URI. */
    fun canonicalUri(uri: String): String = normalizedPath(uri)?.let(::toUri) ?: uri

    /**
     * The real path of [path], made absolute. A path that does not exist gets the real path of its longest prefix that
     * exists, with the rest appended. A selector root, which exists, is matched against the URI of an editor buffer,
     * which often has no file. A lexical normalization of the second would resolve a link such as macOS's `/var` to
     * `/private/var` on one side only. A file under the selector would then route to the fallback universe.
     */
    fun normalize(path: Path): Path {
        val absolute = path.toAbsolutePath()
        return try {
            absolute.toRealPath()
        } catch (_: Exception) {
            realpathExistingPrefix(absolute.normalize())
        }
    }

    private fun realpathExistingPrefix(path: Path): Path {
        var existing: Path? = path
        while (existing != null && !Files.exists(existing)) existing = existing.parent
        if (existing == null) return path
        val resolvedPrefix = try { existing.toRealPath() } catch (_: Exception) { return path }
        return resolvedPrefix.resolve(existing.relativize(path))
    }

    private val normalizedCache = ConcurrentHashMap<String, Any>()
    private val NONE = Any()

    /** The number of entries at which [normalizedCache] is cleared. */
    private const val MAX_CACHE_ENTRIES = 10_000

    /** The size of [normalizedCache], for a test of its cap. */
    internal fun cacheSize(): Int = normalizedCache.size
}
