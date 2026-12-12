package xdl.editeval

import xdl.lsp.manifest.BOOTSTRAP_OWNER
import xdl.lsp.manifest.BUILD_FILE
import xdl.lsp.manifest.KIND_BUILD_SCRIPTS
import xdl.lsp.manifest.KIND_PLUGIN_SOURCES
import xdl.lsp.manifest.LAYER_PROJECT
import xdl.lsp.manifest.LAYER_SETTINGS
import xdl.lsp.manifest.ManifestLayout
import xdl.lsp.manifest.ManifestWriter
import xdl.lsp.manifest.Member
import xdl.lsp.manifest.PluginDefault
import xdl.lsp.manifest.ROLE_CONFIG
import xdl.lsp.manifest.ROLE_DEFAULTS
import xdl.lsp.manifest.ROLE_LIBRARY
import xdl.lsp.manifest.ROLE_SOURCE
import xdl.lsp.manifest.SELECTOR_CONFIG_SCRIPTS
import xdl.lsp.manifest.SELECTOR_PLUGIN_SOURCES
import xdl.lsp.manifest.SETTINGS_FILE
import xdl.lsp.manifest.Selector
import xdl.lsp.manifest.Universe
import xdl.lsp.manifest.UniverseFiles
import java.io.File

/**
 * The writer of the universe files and the manifest (`docs/specs/multiverse-manifest.md`) that `xdl-gradle-sync`
 * would write for a workspace, without Gradle. The shipped `xdl-lsp-client` and `xdl-lsp` of a tier-2 run read them as
 * they read a synced build (`docs/specs/edit-planner-eval.md` §4).
 *
 * They describe the build that [TierOneBuild] reads. The scripts of the root build form one universe with the
 * bootstrap. In it, the settings and project files are defaults hosts, and every plugin source directory is a library.
 * Each build that holds a [TierOneBuild.PLUGIN_SOURCES] directory is an included build that applies none of the
 * others, with a universe of its own. Every plugin descriptor counts as applied, with no dependency between the
 * plugins.
 */
object RealManifest {

    fun write(ws: File) {
        val root = ws.absoluteFile
        val xdlDir = ManifestLayout.xdlDir(root)
        val bootstrap = BootstrapSchemaCopy.all().map { schema ->
            val file = File(ManifestLayout.bootstrapDir(xdlDir), schema.documentName).apply { parentFile.mkdirs(); writeText(schema.source) }
            Member(schema.documentName, file, ROLE_LIBRARY, readOnly = true, owner = BOOTSTRAP_OWNER, owningBuildPath = null, owningProjectPath = null)
        }
        val pluginDirs = root.walkTopDown().onEnter { it.name != ".gradle" }
            .filter { it.isDirectory && it.path.endsWith(TierOneBuild.PLUGIN_SOURCES) }.sortedBy { it.path }.toList()
        fun buildOf(dir: File) = ":" + dir.relativeTo(root).path.substringBefore("/${TierOneBuild.PLUGIN_SOURCES}")
        val glob = listOf("*.xdls", "*.xdl")
        val scripts = root.walkTopDown().onEnter { it.name != ".gradle" && !it.path.endsWith(TierOneBuild.PLUGIN_SOURCES) }
            .filter { it.isFile && it.name.endsWith(".gradle.xdl") }
            .sortedWith(compareBy({ it.name != SETTINGS_FILE }, { it.path })).toList()
        val buildScripts = Universe(
            kind = KIND_BUILD_SCRIPTS,
            buildPath = ":",
            buildRootDir = root,
            projectPath = null,
            selectors = listOf(
                Selector(SELECTOR_CONFIG_SCRIPTS, root, listOf("**/*.gradle.xdl"), ROLE_CONFIG, paths = scripts),
                Selector(SELECTOR_CONFIG_SCRIPTS, root, listOf(BUILD_FILE), ROLE_DEFAULTS, layer = LAYER_PROJECT),
                Selector(SELECTOR_CONFIG_SCRIPTS, root, listOf(SETTINGS_FILE), ROLE_DEFAULTS, layer = LAYER_SETTINGS),
            ) + pluginDirs.map { Selector(SELECTOR_PLUGIN_SOURCES, it, glob, ROLE_LIBRARY, owningBuildPath = buildOf(it), owningProjectPath = ":") },
            members = bootstrap,
            pluginDefaults = pluginDirs.flatMap { dir ->
                dir.listFiles { f -> f.name.endsWith(".xdl") }.orEmpty().sortedBy { it.name }
                    .map { PluginDefault(it.name.removeSuffix(".xdl"), it.readText(), emptyList()) }
            },
        )
        val pluginSources = pluginDirs.map { dir ->
            Universe(
                kind = KIND_PLUGIN_SOURCES,
                buildPath = buildOf(dir),
                buildRootDir = File(root, buildOf(dir).removePrefix(":")),
                projectPath = ":",
                selectors = listOf(Selector(SELECTOR_PLUGIN_SOURCES, dir, glob, ROLE_SOURCE)),
                members = bootstrap,
            )
        }
        val addresses = UniverseFiles(root).write(listOf(buildScripts) + pluginSources)
        ManifestWriter(root).write(addresses)
    }
}
