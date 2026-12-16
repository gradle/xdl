package org.xdl.ide

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermission
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The rules of the steps after a Gradle sync, apart from the IDE (`docs/specs/intellij-agent-integration.md` §1, §3
 * and §5). The tests run over fake tools directories in a temporary directory.
 */
class GradleSyncIntegrationTest {

    @get:Rule
    val temporary = TemporaryFolder()

    private val home: Path get() = temporary.root.toPath().resolve("gradle home")

    private fun file(path: Path, text: String = "", executable: Boolean = false): Path {
        Files.createDirectories(path.parent)
        Files.writeString(path, text)
        if (executable) {
            Files.setPosixFilePermissions(path, PosixFilePermission.entries.toSet() - PosixFilePermission.OTHERS_WRITE)
        }
        return path
    }

    @Test
    fun aToolsDirectoryGivesOnlyTheProgramsThatCanRun() {
        file(home.resolve("tools/bin/xdl-lsp"), executable = true)
        file(home.resolve("tools/bin/xdl-lsp.bat"))
        file(home.resolve("tools/bin/xdl-fmt"))
        val tools = XdlToolsDir(home)
        assertEquals(home.resolve("tools"), tools.dir)
        assertEquals(home.resolve("tools/bin"), tools.bin)
        assertEquals(home.resolve("tools/bin/xdl-lsp"), tools.program("xdl-lsp", windows = false))
        assertEquals(home.resolve("tools/bin/xdl-lsp.bat"), tools.program("xdl-lsp", windows = true))
        assertNull("a script with no permission is no program", tools.program("xdl-fmt", windows = false))
        assertNull(tools.program("xdl-gradle-sync", windows = false))
    }

    @Test
    fun aSyncRunsTheProgramOfTheToolsDirectoryWithItsGradleHome() {
        val program = file(home.resolve("tools/bin/xdl-gradle-sync"), executable = true)
        val root = Path.of("/the project")
        assertEquals(
            listOf(program.toString(), "sync", "/the project", "--gradle-installation", home.toString()),
            XdlGradleSync.command(XdlToolsDir(home), root, XdlToolsDir(home).program("xdl-gradle-sync", windows = false)))
        assertNull(XdlGradleSync.command(XdlToolsDir(home), root, null))
    }

    @Test
    fun oneRunIsActiveForAKeyAndTheRequestsDuringItShareOneMoreRun() {
        val queue = RunQueue<String, Int>()
        val first = queue.request("a")
        assertTrue(first.start)
        val second = queue.request("a")
        val third = queue.request("a")
        assertFalse(second.start)
        assertFalse(third.start)
        assertSame(second.result, third.result)
        assertTrue("another key has its own run", queue.request("b").start)
        assertSame(second.result, queue.finished("a"))
        assertFalse("the run that follows is active now", queue.request("a").start)
        assertTrue(queue.finished("a") != null)
        assertNull(queue.finished("a"))
        assertTrue(queue.request("a").start)
    }

    @Test
    fun theServerRestartsAfterAGradleSyncOnlyWhenItsProgramChanges() {
        val program = Path.of("/gradle/tools/bin/xdl-lsp")
        assertFalse(XdlAfterGradleSync.mustRestart(program, program))
        assertFalse(XdlAfterGradleSync.mustRestart(null, null))
        assertFalse("a running server does not give way to the bundled one", XdlAfterGradleSync.mustRestart(program, null))
        assertTrue("the bundled server gives way to the server of the Gradle", XdlAfterGradleSync.mustRestart(null, program))
        assertTrue(XdlAfterGradleSync.mustRestart(program, Path.of("/other/tools/bin/xdl-lsp")))
    }

    @Test
    fun theLastLineOfARunIsOfItsStandardError() {
        assertEquals("xdl-gradle-sync: the build failed", XdlProcessResult(1, "out\n", "> Task :a\nxdl-gradle-sync: the build failed\n\n").lastLine())
        assertEquals("out", XdlProcessResult(0, "out\n", "").lastLine())
    }

    @Test
    fun aRunGivesTheExitCodeAndTheOutputOfItsProgram() {
        val program = file(home.resolve("tools/bin/tool"), "#!/bin/sh\nread line\necho \"got '\$line' in \$PWD with \$JAVA_HOME\"\necho problem >&2\nexit 3\n", executable = true)
        val dir = Files.createDirectories(temporary.root.toPath().resolve("build root")).toRealPath()
        val result = XdlProcess.run(listOf(program.toString()), dir, "/the java")
        assertEquals(XdlProcessResult(3, "got '' in $dir with /the java\n", "problem\n"), result)
    }

    @Test
    fun aCancelledRunStopsItsProgram() {
        val pidFile = temporary.root.toPath().resolve("pid")
        val program = file(home.resolve("tools/bin/tool"), "#!/bin/sh\necho \$\$ > '$pidFile'\nsleep 600\n", executable = true)
        val result = XdlProcess.run(listOf(program.toString()), temporary.root.toPath(), System.getProperty("java.home"), cancelled = { Files.exists(pidFile) && Files.size(pidFile) > 0 })
        assertEquals(XdlProcessResult(-1, "", "cancelled"), result)
        val pid = Files.readString(pidFile).trim().toLong()
        val handle = ProcessHandle.of(pid)
        val deadline = System.nanoTime() + 10_000_000_000
        while (handle.isPresent && handle.get().isAlive && System.nanoTime() < deadline) Thread.sleep(50)
        assertFalse("the program is stopped", handle.isPresent && handle.get().isAlive)
    }

    @Test
    fun aStaleSyncIsOfTheNearestBuildThatHoldsTheChangedFile() {
        val outer = Path.of("/the build")
        val inner = Path.of("/the build/build-logic")
        val roots = listOf(outer, inner, Path.of("/other"))
        assertEquals(inner, XdlStaleSync.buildOf(roots, Path.of("/the build/build-logic/settings.gradle.xdl")))
        assertEquals(outer, XdlStaleSync.buildOf(roots, Path.of("/the build/settings.gradle.xdl")))
        assertNull("no file names no build", XdlStaleSync.buildOf(roots, null))
        assertNull("a file outside the builds names none", XdlStaleSync.buildOf(roots, Path.of("/elsewhere/settings.gradle.xdl")))
        // The notification names the directory of the build, or the edited document.
        assertEquals(inner, XdlStaleSync.buildOf(roots, XdlStaleSync.changedOf("/the build/build-logic", null)))
        assertEquals(outer, XdlStaleSync.buildOf(roots, XdlStaleSync.changedOf(null, "file:///the%20build/settings.gradle.xdl")))
        assertNull(XdlStaleSync.changedOf(null, null))
        assertNull("a root that is not a path counts as absent", XdlStaleSync.changedOf("a\u0000b", null))
        assertNull(XdlStaleSync.changedOf(null, "not a uri"))
    }
}
