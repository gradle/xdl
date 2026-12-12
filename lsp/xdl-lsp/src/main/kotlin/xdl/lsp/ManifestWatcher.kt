package xdl.lsp

import xdl.lsp.manifest.ManifestLayout
import java.nio.file.ClosedWatchServiceException
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardWatchEventKinds.ENTRY_CREATE
import java.nio.file.StandardWatchEventKinds.ENTRY_MODIFY
import java.nio.file.WatchKey
import java.nio.file.WatchService
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The server's watch of the manifest directory of each workspace folder, `.gradle/xdl/lsp` ([ManifestLayout.lspDir]).
 * It calls [onChange] when a sync writes a new generation (`docs/specs/multiverse-manifest.md` §2).
 *
 * The server watches because the client's watch of the same files (`XdlLanguageServer.registerFileWatchers`) does not
 * always report a sync. IntelliJ reports no event for a file that another process writes under `.gradle` until its file
 * system is refreshed. The server then serves an old generation, whose plugin defaults show as conflicts that do not
 * exist. The server started with `--socket` has no editor client, and so no client watch. The client's watch stays
 * registered, since where it works it reports sooner than a [WatchService], which polls on macOS. A reload is
 * idempotent, so a reload from both watches costs one read that changes nothing.
 *
 * The watch reloads when `ManifestLayout.latestVersion` differs from the last version it accounted for. It tests that
 * at each event and at each timeout of [Intervals.pollMillis], and an event of the [WatchService] only wakes it early.
 *
 * Deliberate: the watch reloads by the number of the latest generation, and not by the events. A [WatchService]
 * registers only a directory that exists, and there is none before the first sync. A watch of only events would miss a
 * sync that creates the directory and writes in it at once. The first sync of each session does that. The number also
 * covers a lost event, a `gc` that deletes the older generations, and a deleted `.gradle` synced again from version 1.
 *
 * One daemon thread runs the watch, started by the first [watch] with a folder, and [close] stops it.
 *
 * Deliberate: the loop logs each failure as a warning and goes on watching, and does not stop. A watch that stopped in
 * silence would look like a sync that never ran.
 */
internal class ManifestWatcher(
    private val logger: LogPublisher,
    private val intervals: Intervals = Intervals.PRODUCTION,
    private val onChange: () -> Unit,
) {

    /** The timings of the watch. Only a test passes values other than [PRODUCTION]. */
    data class Intervals(val pollMillis: Long, val debounceMillis: Long) {
        companion object {
            /**
             * A test every 5 s, one listing of a directory per workspace folder, which bounds the delay of a sync whose
             * events never arrive. A wait of 200 ms after an event, which makes one reload of the events of one sync, a
             * temporary file and its atomic rename.
             */
            val PRODUCTION = Intervals(pollMillis = 5_000, debounceMillis = 200)
        }
    }

    private val lock = Any()
    private val closed = AtomicBoolean(false)

    /** The manifest directories to watch, written under [lock] and read by the watch thread. */
    @Volatile
    private var desired: Set<Path> = emptySet()

    /**
     * The latest generation of each directory that the watch has accounted for. [watch] seeds it on the caller's thread
     * with the generation on disk. `Coordinator` loads the manifests right after it sets its folders, and serves that
     * generation. The seed then spares a reload that would change nothing.
     */
    private val seen = ConcurrentHashMap<Path, Int>()

    private var thread: Thread? = null
    private var service: WatchService? = null

    /** The registered directories, confined to the watch thread. */
    private val registered = LinkedHashMap<Path, WatchKey>()

    /**
     * The directories whose registration failed, confined to the watch thread, so that a failure that lasts is logged
     * once and not at each poll.
     */
    private val warned = HashSet<Path>()

    /**
     * Sets the watched directories to those of the workspace folders [roots], and starts the watch thread at the first
     * call with a folder. A second call with the same roots changes nothing.
     */
    fun watch(roots: Collection<Path>) {
        val dirs = roots.map { ManifestLayout.lspDir(it.toFile()).toPath() }.toSet()
        synchronized(lock) {
            if (closed.get()) return
            seen.keys.retainAll(dirs)
            for (dir in dirs) seen.computeIfAbsent(dir) { ManifestLayout.latestVersion(it.toFile()) }
            desired = dirs
            // A coordinator with no workspace folder starts no thread.
            if (dirs.isEmpty() || thread != null) return
            val ws = runCatching { FileSystems.getDefault().newWatchService() }.getOrElse {
                logger.warn(
                    "manifest-watch: cannot start a filesystem watch (${describe(it)}) — after a " +
                        "re-sync, reload with the xdl.refreshSchemas command",
                )
                return
            }
            service = ws
            thread = Thread({ loop(ws) }, THREAD_NAME).apply { isDaemon = true }.also { it.start() }
        }
    }

    /** Stops the thread and closes the watch service, at the first call. Any thread may call it. */
    fun close() {
        if (!closed.compareAndSet(false, true)) return
        val (t, ws) = synchronized(lock) {
            val pair = thread to service
            thread = null
            service = null
            desired = emptySet()
            pair
        }
        // Closing the service ends a poll, and the interrupt ends the wait after an event.
        runCatching { ws?.close() }
        t?.interrupt()
        runCatching { t?.join(CLOSE_JOIN_MS) }
    }

    private fun loop(ws: WatchService) {
        while (!closed.get()) {
            try {
                syncRegistrations(ws)
                // An event ends the poll early. The timeout covers what no event reports: a directory created after
                // the registration, an event lost to the registration, an overflow.
                val woken = ws.poll(intervals.pollMillis, TimeUnit.MILLISECONDS)
                if (woken != null) {
                    drain(woken)
                    // The events of one sync come in a burst, which ends before the generation is read.
                    Thread.sleep(intervals.debounceMillis)
                    while (true) drain(ws.poll() ?: break)
                }
                if (closed.get()) return
                val advanced = advancedDirs()
                if (advanced.isEmpty()) continue
                logger.info(
                    "manifest-watch: manifest change under ${advanced.joinToString()} — reloading universes",
                )
                onChange()
            } catch (_: ClosedWatchServiceException) {
                return
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return
            } catch (e: Throwable) {
                // The watch goes on after any failure (see the class doc comment). The wait of one poll interval
                // keeps a failure that lasts from spinning the loop.
                logger.warn("manifest-watch: ${describe(e)} — still watching")
                runCatching { Thread.sleep(intervals.pollMillis) }
            }
        }
    }

    /**
     * The watched directories whose latest generation differs from the generation accounted for. Marks each as
     * accounted for. A lower generation counts too, for a deleted `.gradle` synced again from version 1.
     */
    private fun advancedDirs(): List<Path> = desired.filter { dir ->
        // `watch` seeds each desired directory, so a missing key is a directory that a concurrent `watch` dropped.
        // The compare-and-set below keeps the result of that call, and adds no entry back with a reload.
        val previous = seen[dir] ?: return@filter false
        val latest = ManifestLayout.latestVersion(dir.toFile())
        latest != previous && seen.replace(dir, previous, latest)
    }

    /** Registers each desired directory that exists and is not registered, and cancels each one no longer desired. */
    private fun syncRegistrations(ws: WatchService) {
        val want = desired
        for (dir in registered.keys.filterNot { it in want }) {
            runCatching { registered.remove(dir)?.cancel() }
            warned.remove(dir)
        }
        for (dir in want) {
            if (dir in registered || !Files.isDirectory(dir)) continue
            val key = runCatching { dir.register(ws, ENTRY_CREATE, ENTRY_MODIFY) }.getOrElse { e ->
                if (warned.add(dir)) logger.warn("manifest-watch: cannot watch $dir (${describe(e)}) — retrying")
                continue
            }
            registered[dir] = key
            warned.remove(dir)
            logger.info("manifest-watch: watching $dir")
        }
    }

    /**
     * Takes the events of [key] and resets it. The events only wake the watch, and [advancedDirs] selects the
     * directories to reload. A `reset` that fails means the directory or the watch is gone. This function then drops
     * the key, and [syncRegistrations] registers the directory again if it comes back.
     */
    private fun drain(key: WatchKey) {
        key.pollEvents()
        if (!key.reset()) registered.values.remove(key)
    }

    private fun describe(t: Throwable): String =
        t.message?.takeIf { it.isNotBlank() }?.let { "${t.javaClass.simpleName}: $it" } ?: t.javaClass.simpleName

    private companion object {
        const val THREAD_NAME = "xdl-lsp-manifest-watch"
        const val CLOSE_JOIN_MS = 2_000L
    }
}
