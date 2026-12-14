import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.testing.Test
import org.gradle.process.CommandLineArgumentProvider
import java.io.File

/**
 * A `-D<name>=<path>` JVM argument whose path is a file or a directory that the task tracks as an input, or several
 * of them joined with the path separator.
 *
 * The `@Input` name and the `@InputFiles` [location] are what the configuration cache serializes and up-to-date
 * checking reads.
 *
 * Deliberate: the path is not a `systemProperty` of the task. The value of a system property is an input of the task.
 * An absolute path in it makes the key of the build cache depend on where the checkout is. Here the JVM gets the
 * absolute path, and the key holds the content of the files and their relative paths.
 *
 * Deliberate: [location] is a [ConfigurableFileCollection] with `@InputFiles`, so one class serves an argument that
 * names a file and one that names a directory alike. A directory is tracked by its contents.
 */
abstract class SystemPropertyPathArgumentProvider : CommandLineArgumentProvider {
    /** The system property name, the `<name>` of `-D<name>=<path>`. */
    @get:Input
    abstract val systemPropertyName: Property<String>

    /** The files or directories the argument names. */
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val location: ConfigurableFileCollection

    override fun asArguments(): Iterable<String> =
        listOf("-D${systemPropertyName.get()}=${location.files.joinToString(File.pathSeparator)}")
}

fun Test.systemPropertyPath(name: String, location: Any) {
    jvmArgumentProviders.add(
        project.objects.newInstance(SystemPropertyPathArgumentProvider::class.java).apply {
            systemPropertyName.set(name)
            this.location.from(location)
        },
    )
}
