package org.xdl.ide

import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.openapi.components.Service
import com.intellij.openapi.options.advanced.AdvancedSettings
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.SystemInfo
import java.nio.file.Files
import java.nio.file.Path

/**
 * The `tools` directory of a Gradle home, which holds the XDL programs of a Gradle distribution
 * (`docs/specs/intellij-agent-integration.md` §1).
 */
data class XdlToolsDir(val gradleHome: Path) {

    val dir: Path get() = gradleHome.resolve("tools")

    val bin: Path get() = dir.resolve("bin")

    /** The start script of the program [name] for this system, or null when the directory holds none that can run. */
    fun program(name: String, windows: Boolean = SystemInfo.isWindows): Path? {
        val file = bin.resolve(if (windows) "$name.bat" else name)
        return file.takeIf { Files.isRegularFile(it) && (windows || Files.isExecutable(it)) }
    }
}

/**
 * The tools directory of a project (`docs/specs/intellij-agent-integration.md` §1.1 and §1.3). The sync and
 * the terminal read it, and run no discovery of their own.
 */
@Service(Service.Level.PROJECT)
class XdlTools(private val project: Project) {

    /**
     * The server of a start: the step that gave it, as the name of an [XdlServerDiscovery.Source], its program, and
     * the Gradle home of that program. A null program is the bundled server.
     */
    data class Started(val source: String, val program: Path?, val gradleHome: Path?)

    @Volatile
    private var started: Started? = null

    /**
     * The Gradle home of a discovery, or null when its server is not of a Gradle. The holder separates such a
     * discovery from no discovery.
     */
    private class Discovered(val gradleHome: Path?)

    @Volatile
    private var discovered: Discovered? = null

    /** The server of the last start, or null before the first start. */
    fun started(): Started? = started

    /** Records a start of the server, and its Gradle home as that of the last discovery. */
    fun serverStarted(source: String, program: Path?, gradleHome: Path?) {
        started = Started(source, program, gradleHome)
        discovered = Discovered(gradleHome)
    }

    /**
     * Records the Gradle home of a discovery that started no server, which [XdlAfterGradleSync] runs after a Gradle
     * sync. It is null when the server of that discovery is not of a Gradle.
     */
    fun discovered(gradleHome: Path?) {
        discovered = Discovered(gradleHome)
    }

    /**
     * The tools directory of the project, or null when it has none: the `tools` of the Gradle home of the last
     * discovery, at a start of the server or after a Gradle sync.
     *
     * Deliberate: before the first discovery, it does not run the discovery, which can run a wrapper and block. For a
     * trusted project with no server setting, it is then the tools directory of the first linked build's Gradle home
     * that holds a server. A terminal that opens before an XDL file then gets its environment.
     */
    fun toolsDir(): XdlToolsDir? {
        val known = discovered
        if (known != null) {
            return known.gradleHome?.let(::XdlToolsDir)
        }
        if (!TrustedProjects.isProjectTrusted(project)) return null
        if (!AdvancedSettings.getString(XdlServerConnectionProvider.SERVER_PATH_SETTING).isNullOrBlank()) return null
        return LinkedGradleBuilds.all(project).firstNotNullOfOrNull { build ->
            build.home()?.takeIf {
                GradleToolsQuery.serverIn(it.resolve(XdlServerDiscovery.TOOLS_DIR), SystemInfo.isWindows) != null
            }
        }?.let(::XdlToolsDir)
    }

    /**
     * The tools directory for the linked build at [root], or null when it has none: the `tools` of the Gradle home of
     * that build. It is null when the project has no tools directory ([toolsDir]). When the IDE gives no Gradle home
     * for [root], it is the tools directory of the project for a project with at most one linked build, and null
     * otherwise.
     *
     * Deliberate: it is not the tools directory of the project for each build, since each linked build can have a
     * Gradle of its own. A run for one build with the Gradle home of another build as its `--gradle-installation`
     * would run that build with the wrong Gradle.
     */
    fun toolsDirOf(root: Path): XdlToolsDir? {
        val ofProject = toolsDir() ?: return null
        val builds = LinkedGradleBuilds.all(project)
        val home = builds.firstOrNull { it.root() == root }?.home()
        return when {
            home != null -> XdlToolsDir(home)
            builds.size <= 1 -> ofProject
            else -> null
        }
    }

    companion object {
        @JvmStatic
        fun of(project: Project): XdlTools = project.getService(XdlTools::class.java)
    }
}
