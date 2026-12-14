import org.gradle.api.tasks.testing.Test

/**
 * Declares the name and the architecture of the operating system as an input of this task. Without the input, the
 * build cache could give a build the result of a run on another operating system or architecture.
 */
fun Test.declareOperatingSystemInput() {
    val providers = project.providers
    inputs.property(
        "operatingSystem",
        providers.systemProperty("os.name").zip(providers.systemProperty("os.arch")) { name, arch -> "$name $arch" },
    )
}
