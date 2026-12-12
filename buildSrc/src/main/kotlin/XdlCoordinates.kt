// The coordinates of a module that this build publishes, by which another build resolves the module, and the JVM
// version that its variants advertise.
import org.gradle.api.Project
import org.gradle.api.attributes.java.TargetJvmVersion

/** The group of every module that this build publishes. */
const val XDL_GROUP = "org.gradle.xdl"

/**
 * The Gradle property, in `gradle.properties`, that holds the version of every module that this build publishes. Its
 * comment there says why it is one version for all, and how the version changes.
 */
const val XDL_VERSION_PROPERTY = "xdlVersion"

/**
 * The JVM version that the JVM variants of a module advertise when this build is included in another build.
 *
 * Deliberate: the variants advertise this version, and the bytecode stays at [JVM_TOOLCHAIN_VERSION]. An including
 * build can build a client-runtime module for JVM 8, and resolve its runtime classpath with a JVM-8 target attribute.
 * Without this version, variant matching rejects the modules, since an included build exposes its variants as they
 * are. The Gradle daemon runs on 17 or later.
 */
private const val INCLUDING_BUILD_JVM_VERSION = 8

/**
 * Gives this project the group [XDL_GROUP] and the version of [XDL_VERSION_PROPERTY], and sets the JVM version that
 * its JVM variants advertise. That version is [INCLUDING_BUILD_JVM_VERSION] when this build is included in another
 * build ([isInIncludedBuild]), and [JVM_TOOLCHAIN_VERSION] when it is the root build. As the root build, a plain-JVM
 * module keeps the version that the Java plugin derives from the toolchain. This function sets the version on the
 * variants of a `jvm()` target in both builds, since the Kotlin multiplatform plugin advertises none on them.
 *
 * Deliberate: the version that the variants advertise depends on the build, and is not [INCLUDING_BUILD_JVM_VERSION]
 * in every build. The root build is the build that publishes, and the metadata that it publishes states the version
 * of the bytecode. A build that resolves the published modules with a JVM-8 attribute adjusts their metadata with a
 * component metadata rule. A rule cannot adjust a module of an included build.
 */
fun Project.applyXdlCoordinates() {
    group = XDL_GROUP
    version = providers.gradleProperty(XDL_VERSION_PROPERTY).get()
    val included = isInIncludedBuild
    listOf("org.jetbrains.kotlin.jvm", "java-library").forEach { pluginId ->
        plugins.withId(pluginId) {
            if (included) {
                advertiseJvmVersion(INCLUDING_BUILD_JVM_VERSION, "apiElements", "runtimeElements")
            }
        }
    }
    plugins.withId("org.jetbrains.kotlin.multiplatform") {
        val version = if (included) INCLUDING_BUILD_JVM_VERSION else JVM_TOOLCHAIN_VERSION
        advertiseJvmVersion(version, "jvmApiElements", "jvmRuntimeElements")
    }
}

/**
 * Whether the build of this project is included in another build.
 *
 * Deliberate: the test is `gradle.parent`, and not a Gradle property that an including build sets. Every build that
 * includes this one would have to set the property. Under isolated projects, reading the parent of `gradle` reads no
 * state of another project. An entry of the configuration cache for this build as the root build never serves a build
 * that includes it, since the cache keys an entry by the build that Gradle runs.
 */
internal val Project.isInIncludedBuild: Boolean
    get() = gradle.parent != null

private fun Project.advertiseJvmVersion(version: Int, vararg elements: String) {
    elements.forEach { name ->
        configurations.named(name) {
            attributes.attribute(TargetJvmVersion.TARGET_JVM_VERSION_ATTRIBUTE, version)
        }
    }
}
