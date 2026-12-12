import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.attributes.AttributeContainer
import org.gradle.api.attributes.Category
import org.gradle.api.attributes.LibraryElements
import org.gradle.api.attributes.Usage
import org.gradle.api.attributes.java.TargetJvmEnvironment
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.FileCollection
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.model.ObjectFactory
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Classpath
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.api.tasks.TaskProvider
import org.gradle.api.tasks.UntrackedTask
import org.jetbrains.kotlin.gradle.plugin.KotlinPlatformType
import java.lang.reflect.InvocationTargetException
import java.net.URLClassLoader
import java.util.AbstractMap

/**
 * The base of the two tasks of the dump of a module (`docs/specs/stable-contract.md` §3.1), which render it from the
 * same classes. [StableContractTasks.register] registers them.
 */
abstract class StableContractDumpTask : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val mainClasses: ConfigurableFileCollection

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val testFixturesClasses: ConfigurableFileCollection

    /**
     * The checked-in dump, `api/stable-contract.api` of the module. It is not an input of the check, which reads it
     * through [StableContractDumpCheck.committedDump], and not an output of the update task, which is untracked.
     */
    @get:Internal
    abstract val dumpFile: RegularFileProperty

    @get:Input
    abstract val projectPath: Property<String>

    @get:Classpath
    abstract val toolClasspath: ConfigurableFileCollection

    /**
     * The dump of [mainClasses] and [testFixturesClasses], which the tool on [toolClasspath] renders
     * (`docs/specs/stable-contract.md` §3.1).
     *
     * @throws IllegalStateException when a class of [mainClasses] or [testFixturesClasses] has Kotlin metadata that
     *   cannot be read.
     */
    protected fun render(): String {
        val urls = toolClasspath.files.map { it.toURI().toURL() }.toTypedArray()
        // Deliberate: the parent of the class loader of the tool is the platform class loader, and the tool does not
        // run in a worker with classloader isolation. See `docs/specs/stable-contract.md` §3.1.
        return URLClassLoader(urls, ClassLoader.getPlatformClassLoader()).use { loader ->
            val renderDump = Class.forName(ENTRY_POINT_CLASS, true, loader).getMethod(ENTRY_POINT_METHOD, List::class.java)
            val sections = listOf(
                AbstractMap.SimpleImmutableEntry("main", mainClasses.files.toList()),
                AbstractMap.SimpleImmutableEntry("testFixtures", testFixturesClasses.files.toList()),
            )
            try {
                renderDump.invoke(null, sections) as String
            } catch (e: InvocationTargetException) {
                throw e.targetException
            }
        }
    }

    protected fun updateCommand(): String = "./gradlew ${projectPath.get().removeSuffix(":")}:${StableContractTasks.UPDATE}"

    private companion object {
        const val ENTRY_POINT_CLASS = "xdl.stablecontract.StableContractFiles"
        const val ENTRY_POINT_METHOD = "renderDump"
    }
}

/**
 * The task `checkStableContract`, which fails when the dump of the compiled classes differs from the checked-in dump
 * (`docs/specs/stable-contract.md` §3.1).
 */
abstract class StableContractDumpCheck : StableContractDumpTask() {
    /**
     * [dumpFile] as an input of the task.
     *
     * Deliberate: it is a file collection, and not an `@InputFile`. Gradle fails a task whose `@InputFile` does not
     * exist, and a module with no annotated declaration has no dump.
     */
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val committedDump: ConfigurableFileCollection

    @get:OutputFile
    abstract val renderedDump: RegularFileProperty

    /**
     * Checks [dumpFile] against the dump of the compiled classes, and writes that dump to [renderedDump].
     *
     * @throws GradleException when the dumps differ, when the module has an annotated declaration and no dump file, or
     *   when it has a dump file and no annotated declaration.
     * @throws IllegalStateException when a class of [mainClasses] or [testFixturesClasses] has Kotlin metadata that
     *   cannot be read.
     */
    @TaskAction
    fun check() {
        val rendered = render()
        renderedDump.get().asFile.writeText(rendered)
        val file = dumpFile.get().asFile
        val committed = if (file.isFile) file.readText() else null
        val module = projectPath.get()
        val problem = when {
            committed == null && rendered.isEmpty() -> null
            committed == null -> "$module has @StableContract declarations and no dump of them at $file."
            rendered.isEmpty() -> "$module has no @StableContract declaration, and a dump of them at $file."
            committed == rendered -> null
            else -> "The @StableContract declarations of $module differ from their dump at $file:\n" + difference(committed, rendered)
        } ?: return
        throw GradleException("$problem\nWrite the dump again with ${updateCommand()}, and review its diff.")
    }

    internal companion object {
        private const val MAX_DIFF_LINES = 40

        /**
         * The lines of [committed] that [rendered] lacks, then those that it adds, each member line after the header of
         * its block, at most [MAX_DIFF_LINES] of them. It compares the dumps as sets of lines. When the sets are equal,
         * it names the first line at which the two texts differ.
         */
        fun difference(committed: String, rendered: String): String {
            fun contextual(text: String): List<String> {
                var header = ""
                return text.lines().filter { it.isNotEmpty() }.map { line ->
                    if (!line.startsWith(" ")) {
                        header = line
                        line
                    } else "$header  ::  ${line.trim()}"
                }
            }
            val before = contextual(committed)
            val after = contextual(rendered)
            val removed = before - after.toSet()
            val added = after - before.toSet()
            val lines = removed.map { "  - $it" } + added.map { "  + $it" }
            if (lines.isEmpty()) return firstDifference(committed, rendered)
            return (lines.take(MAX_DIFF_LINES) + if (lines.size > MAX_DIFF_LINES) listOf("  … ${lines.size - MAX_DIFF_LINES} more") else emptyList())
                .joinToString("\n")
        }

        /**
         * The first line at which [committed] and [rendered] differ, with its number, for two dumps that hold the same
         * set of lines: lines in another order, a repeated line, or other line separators.
         */
        private fun firstDifference(committed: String, rendered: String): String {
            val before = committed.lines()
            val after = rendered.lines()
            val i = (0 until maxOf(before.size, after.size)).firstOrNull { before.getOrNull(it) != after.getOrNull(it) }
                ?: return "  The two dumps hold the same lines, and differ only in their line separators."
            fun shown(line: String?) = when {
                line == null -> "(the end of the file)"
                line.isEmpty() -> "(an empty line)"
                else -> line
            }
            return "  The two dumps hold the same lines, in another order or another number of times. They first differ at " +
                "line ${i + 1}:\n  - ${shown(before.getOrNull(i))}\n  + ${shown(after.getOrNull(i))}"
        }
    }
}

/** The task `updateStableContract`, which writes the dump of the compiled classes to [dumpFile]. */
@UntrackedTask(because = "It writes a file of the source tree, the dump that is checked in.")
abstract class StableContractDumpUpdate : StableContractDumpTask() {
    /**
     * Writes [dumpFile], or deletes it when the classes hold no annotated declaration.
     *
     * @throws GradleException when [dumpFile] cannot be deleted.
     * @throws IllegalStateException when a class of [mainClasses] or [testFixturesClasses] has Kotlin metadata that
     *   cannot be read.
     */
    @TaskAction
    fun update() {
        val rendered = render()
        val file = dumpFile.get().asFile
        if (rendered.isEmpty()) {
            if (file.exists() && !file.delete()) throw GradleException("Cannot delete $file")
            file.parentFile?.takeIf { it.isDirectory && it.list().isNullOrEmpty() }?.delete()
        } else {
            file.parentFile.mkdirs()
            file.writeText(rendered)
        }
    }
}

/** The names and the registration of the two dump tasks of a published module with code. */
object StableContractTasks {
    const val CHECK = "checkStableContract"
    const val UPDATE = "updateStableContract"
    /** The path of the dump under the module directory (`docs/specs/stable-contract.md` §3.1). */
    const val DUMP_PATH = "api/stable-contract.api"

    /** The two dump tasks of a module, to which [main] and [testFixtures] add the classes of a section. */
    class Registration(private val check: TaskProvider<StableContractDumpCheck>, private val update: TaskProvider<StableContractDumpUpdate>) {
        /** Adds [classes], in any form that `ConfigurableFileCollection.from` takes, to the section `main`. */
        fun main(classes: Any) {
            check.configure { mainClasses.from(classes) }
            update.configure { mainClasses.from(classes) }
        }

        /** Adds [classes] to the section `testFixtures`, as [main] does to `main`. */
        fun testFixtures(classes: Any) {
            check.configure { testFixturesClasses.from(classes) }
            update.configure { testFixturesClasses.from(classes) }
        }
    }

    /**
     * The two dump tasks of [project]. Registers them, creates the configurations of [toolClasspath], and makes `check`
     * depend on `checkStableContract`.
     *
     * @throws org.gradle.api.UnknownTaskException when [project] has no `check` task.
     */
    fun register(project: Project): Registration {
        val dump = project.layout.projectDirectory.file(DUMP_PATH)
        val path = project.path
        val tool = toolClasspath(project)
        val check = project.tasks.register(CHECK, StableContractDumpCheck::class.java) {
            group = "verification"
            description = "Checks that $DUMP_PATH holds the @StableContract declarations of the compiled classes."
            dumpFile.set(dump)
            committedDump.from(dump)
            projectPath.set(path)
            toolClasspath.from(tool)
            renderedDump.set(project.layout.buildDirectory.file("stable-contract/stable-contract.api"))
        }
        val update = project.tasks.register(UPDATE, StableContractDumpUpdate::class.java) {
            group = "verification"
            description = "Writes $DUMP_PATH from the @StableContract declarations of the compiled classes."
            dumpFile.set(dump)
            projectPath.set(path)
            toolClasspath.from(tool)
        }
        project.tasks.named("check") { dependsOn(check) }
        return Registration(check, update)
    }

    private const val TOOL_PROJECT = ":xdl-stable-contract"

    /**
     * The jars of [TOOL_PROJECT] and of its runtime dependencies. Creates the configurations `stableContractTool` and
     * `stableContractToolClasspath` in [project].
     */
    private fun toolClasspath(project: Project): FileCollection {
        val scope = project.configurations.dependencyScope("stableContractTool") {
            dependencies.add(project.dependencies.project(mapOf("path" to TOOL_PROJECT)))
        }
        return project.configurations.resolvable("stableContractToolClasspath") {
            extendsFrom(scope.get())
            jvmRuntimeJarAttributes(attributes, project.objects)
        }.get().incoming.files
    }

    /**
     * The attributes of a JVM runtime jar. The Kotlin platform `jvm` among them selects the `jvm` target of a
     * multiplatform module.
     */
    private fun jvmRuntimeJarAttributes(attributes: AttributeContainer, objects: ObjectFactory) {
        attributes.attribute(Category.CATEGORY_ATTRIBUTE, objects.named(Category::class.java, Category.LIBRARY))
        attributes.attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage::class.java, Usage.JAVA_RUNTIME))
        attributes.attribute(LibraryElements.LIBRARY_ELEMENTS_ATTRIBUTE, objects.named(LibraryElements::class.java, LibraryElements.JAR))
        attributes.attribute(
            TargetJvmEnvironment.TARGET_JVM_ENVIRONMENT_ATTRIBUTE,
            objects.named(TargetJvmEnvironment::class.java, TargetJvmEnvironment.STANDARD_JVM),
        )
        attributes.attribute(KotlinPlatformType.attribute, KotlinPlatformType.jvm)
    }
}
