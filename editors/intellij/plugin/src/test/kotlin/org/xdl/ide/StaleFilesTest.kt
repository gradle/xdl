package org.xdl.ide

import java.nio.file.Path
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The flag of a file in [StaleFiles], from the report that names the file to the run that read its last save
 * (`docs/specs/intellij-agent-integration.md` §5.5).
 */
class StaleFilesTest {

    private val build = Path.of("/the build")

    private val file = Path.of("/the build/settings.gradle.xdl")

    @Test
    fun aSaveOfAFlaggedFileGivesItsBuild() {
        val stale = StaleFiles()
        assertNull("a file that is not flagged gives no build", stale.saved(file))
        stale.flagged(file, build)
        assertEquals(build, stale.saved(file))
        assertNull(stale.saved(Path.of("/the build/other.gradle.xdl")))
    }

    @Test
    fun aSyncOfTheLastSaveClearsTheFlag() {
        val stale = StaleFiles()
        stale.flagged(file, build)
        stale.saved(file)
        stale.synced(file, stale.saves(file), unsaved = false)
        assertNull(stale.saved(file))
    }

    @Test
    fun aSaveDuringTheSyncKeepsTheFlag() {
        // The run starts where the test reads `saves`, after the first save and before the second.
        val stale = StaleFiles()
        stale.flagged(file, build)
        stale.saved(file)
        val saves = stale.saves(file)
        assertEquals(build, stale.saved(file))
        stale.synced(file, saves, unsaved = false)
        assertEquals("the sync read the first save only", build, stale.saved(file))
    }

    @Test
    fun anUnsavedEditAtTheEndOfTheSyncKeepsTheFlag() {
        val stale = StaleFiles()
        stale.flagged(file, build)
        stale.saved(file)
        stale.synced(file, stale.saves(file), unsaved = true)
        assertEquals(build, stale.saved(file))
    }

    @Test
    fun theFilesOfABuildComeWithTheirSaves() {
        val stale = StaleFiles()
        val other = Path.of("/the build/gradle.xdl")
        stale.flagged(file, build)
        stale.flagged(other, build)
        stale.flagged(Path.of("/other/settings.gradle.xdl"), Path.of("/other"))
        stale.saved(file)
        assertEquals(mapOf(file to 1L, other to 0L), stale.filesOf(build))
    }

    @Test
    fun clearDropsEveryFlag() {
        val stale = StaleFiles()
        stale.flagged(file, build)
        stale.clear()
        assertNull(stale.saved(file))
    }
}
