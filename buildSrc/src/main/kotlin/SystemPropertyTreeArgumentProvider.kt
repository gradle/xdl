import org.gradle.api.file.ConfigurableFileTree
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.testing.Test
import org.gradle.api.tasks.util.PatternFilterable
import org.gradle.process.CommandLineArgumentProvider
import java.io.File

/**
 * A `-D<name>=<dir>` JVM argument whose directory is the root of [tree], and whose input is the files of [tree] that
 * its filter keeps. It serves a root whose input leaves out some of its files, such as the output of another task. For
 * why the path is not a `systemProperty` of the task, see [SystemPropertyPathArgumentProvider].
 *
 * Deliberate: it is a class apart from [SystemPropertyPathArgumentProvider]. With a filtered tree as its location,
 * that class names each file of the tree in the argument, and not the root.
 */
abstract class SystemPropertyTreeArgumentProvider : CommandLineArgumentProvider {
    @get:Input
    abstract val systemPropertyName: Property<String>

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val tree: ConfigurableFileTree

    override fun asArguments(): Iterable<String> =
        listOf("-D${systemPropertyName.get()}=${tree.dir}")
}

fun Test.systemPropertyTree(name: String, dir: File, filter: PatternFilterable.() -> Unit) {
    jvmArgumentProviders.add(
        project.objects.newInstance(SystemPropertyTreeArgumentProvider::class.java).apply {
            systemPropertyName.set(name)
            tree.from(dir)
            tree.filter()
        },
    )
}
