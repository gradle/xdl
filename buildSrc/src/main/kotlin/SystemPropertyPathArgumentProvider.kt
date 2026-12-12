import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.process.CommandLineArgumentProvider

/**
 * A `-D<name>=<path>` JVM argument whose path is a file or a directory that the task tracks as an input.
 *
 * One instance carries one argument, so a task that passes several paths adds several providers. The `@Input`
 * name and the `@InputFiles` [location] are what the configuration cache serializes and up-to-date checking reads.
 *
 * Deliberate: [location] is a [ConfigurableFileCollection] with `@InputFiles`, so one class serves an argument that
 * names a file and one that names a directory alike. A directory is tracked by its contents.
 */
abstract class SystemPropertyPathArgumentProvider : CommandLineArgumentProvider {
    /** The system property name, the `<name>` of `-D<name>=<path>`. */
    @get:Input
    abstract val systemPropertyName: Property<String>

    /** The single file or directory the argument names. */
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val location: ConfigurableFileCollection

    override fun asArguments(): Iterable<String> =
        listOf("-D${systemPropertyName.get()}=${location.singleFile}")
}
