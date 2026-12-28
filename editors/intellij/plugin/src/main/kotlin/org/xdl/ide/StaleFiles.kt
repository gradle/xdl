package org.xdl.ide

import java.nio.file.Path

/**
 * The flagged files of the automatic sync, with their builds (`docs/specs/intellij-agent-integration.md` §5.5). A
 * file is flagged from the report of a stale sync that names it until a run of `xdl-gradle-sync` that read its last
 * save succeeds. [XdlAutoSync] calls it from the threads of a notification, of a file event, and of the start and
 * the end of a run.
 */
class StaleFiles {

    /** The build of each flagged file, by the file. */
    private val builds = HashMap<Path, Path>()

    /** The number of saves of each flagged file, counted while it is flagged. */
    private val saves = HashMap<Path, Long>()

    /** Flags [file] for [build]. A file that is already flagged keeps its number of saves. */
    @Synchronized
    fun flagged(file: Path, build: Path) {
        builds[file] = build
    }

    /** The build of [file] when it is flagged, else null. Counts a save of a flagged file. */
    @Synchronized
    fun saved(file: Path): Path? {
        val build = builds[file] ?: return null
        saves.merge(file, 1, Long::plus)
        return build
    }

    /**
     * The number of saves of [file] while it is flagged. A run takes it at its start ([filesOf]), and gives it to
     * [synced].
     */
    @Synchronized
    fun saves(file: Path): Long = saves[file] ?: 0

    /**
     * Drops the flag of [file] after a run that succeeded, when the run read the last save of [file]. [saves] is the
     * number of saves at the start of the run. [unsaved] is whether [file] has an unsaved change at the end of the
     * run. Otherwise [file] stays flagged, and [saved] gives its build at its next save.
     */
    @Synchronized
    fun synced(file: Path, saves: Long, unsaved: Boolean) {
        if (unsaved || saves(file) != saves) return
        builds.remove(file)
        this.saves.remove(file)
    }

    /** The flagged files of [build], each with its number of saves, as [saves] gives it. */
    @Synchronized
    fun filesOf(build: Path): Map<Path, Long> =
        builds.filterValues { it == build }.keys.associateWith { saves(it) }

    @Synchronized
    fun clear() {
        builds.clear()
        saves.clear()
    }
}
