package xdl.lsp

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.util.concurrent.ConcurrentHashMap

/**
 * What a request on an effective view reads (`docs/specs/effective-view.md` §5): the [document], its [sourceMap] and
 * its [sidecar].
 */
internal class EffectiveViewSession(
    /** The open buffer of the view, or else its file. */
    val document: Document,
    val sourceMap: xdl.text.SourceMap,
    /**
     * Null when the sidecar is absent or [EffectiveViewSidecarCodec.read] refuses it. The surfaces of the view then
     * degrade as `docs/specs/effective-view.md` §2 states.
     */
    val sidecar: EffectiveViewSidecarDocument?,
)

/**
 * The session of each effective view, kept while neither file of the view changes. Without it, each request on a view
 * reads the sidecar, decodes it and hashes the text of the view again. A [CacheEntry] holds the time and the size of
 * the sidecar file. It also holds the version of the open buffer, or the time and the size of the text file when the
 * view is closed. A request on an unchanged view then costs one or two `Files.readAttributes` calls. The session of a
 * closed view keeps its [Document], whose parse runs once for each text of the file ([Document.xdlParse]).
 *
 * Request threads read it, with no task on the writer, as other cache-first reads of `Coordinator` do. A request gets
 * the cached session of a file rewritten with the same time and size. An entry leaves the cache at the close of its
 * view (`CoordinatorCaches.onConfigClosed`), or when neither its buffer nor its file gives a document. A later session
 * replaces it otherwise. Nothing sweeps the cache, since it holds one small entry for each view that was opened.
 */
internal class EffectiveViewCache {
    private data class FileStamp(val mtime: Long, val size: Long)

    private sealed interface DocStamp {
        data class Open(val version: Int) : DocStamp
        data class Disk(val stamp: FileStamp) : DocStamp
    }

    private class CacheEntry(val docStamp: DocStamp, val sidecarStamp: FileStamp?, val session: EffectiveViewSession)

    private val byUri = ConcurrentHashMap<String, CacheEntry>()

    fun evict(uri: String) {
        byUri.remove(uri)
    }

    /**
     * The session of the view [uri], or null when [openDoc] is null and [readDisk] gives no document. It is the cached
     * session while its stamps match [openDoc], the text file [textPath] and the sidecar [sidecarPath]. [openDoc] is
     * the open buffer of the view, which takes precedence over the file. [readDisk] builds the [Document] of a closed
     * view.
     */
    fun sessionFor(
        uri: String,
        openDoc: Document?,
        textPath: Path,
        sidecarPath: Path,
        readDisk: () -> Document?,
    ): EffectiveViewSession? {
        val docStamp: DocStamp = if (openDoc != null) {
            DocStamp.Open(openDoc.version)
        } else {
            val stamp = stat(textPath) ?: run { evict(uri); return null }
            DocStamp.Disk(stamp)
        }
        val sidecarStamp = stat(sidecarPath)

        byUri[uri]?.let { cached ->
            if (cached.docStamp == docStamp && cached.sidecarStamp == sidecarStamp) return cached.session
        }

        val doc = openDoc ?: readDisk() ?: run { evict(uri); return null }
        val sourceMap = doc.xdlParse.sourceMap
        val sidecar = sidecarStamp?.let {
            runCatching { Files.readString(sidecarPath) }.getOrNull()?.let { text ->
                EffectiveViewSidecarCodec.read(text, doc.text)
            }
        }
        val session = EffectiveViewSession(doc, sourceMap, sidecar)
        byUri[uri] = CacheEntry(docStamp, sidecarStamp, session)
        return session
    }

    private fun stat(path: Path): FileStamp? = runCatching {
        val attrs = Files.readAttributes(path, BasicFileAttributes::class.java)
        FileStamp(attrs.lastModifiedTime().toMillis(), attrs.size())
    }.getOrNull()
}
