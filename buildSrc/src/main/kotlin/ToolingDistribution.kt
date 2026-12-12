import org.gradle.api.Project
import org.gradle.api.attributes.AttributeContainer
import org.gradle.api.attributes.Category
import org.gradle.api.attributes.Usage
import org.gradle.api.file.FileCollection
import org.gradle.api.model.ObjectFactory
import java.io.File

/**
 * The variant contracts of an install image, the output of `installDist`, of the archive of a skill
 * plugin, and of the playground app bundle. A skill plugin is a Claude Code plugin of agent skills. The producer half
 * of an image is the attributes the `xdl.tooling-distribution` convention plugin puts on an image. The
 * consumer half is [installImage]. A project that runs another project's launcher calls it. Why the plugin
 * shares an image as a variant is in that script. The producer half of an archive is
 * [skillPluginAttributes], and its consumer half is [skillPluginArchive]. The playground app bundle is the JS
 * bundle of the editor app of the browser playground, with its source map. The halves of its files are
 * [playgroundAppBundleFilesAttributes] and [playgroundAppBundleFiles]. The producer half of their published zip
 * is [playgroundAppBundleAttributes], and its consumer half is [playgroundAppBundleArchive]. With the attributes in one
 * place, a typo cannot cause a silent no-match.
 *
 * Deliberate: [USAGE] is a value of the standard `org.gradle.usage` attribute, not a dedicated
 * attribute. The variants of the `java` plugin, `apiElements` and `runtimeElements`, carry `Usage` too,
 * so a different value excludes them from the selection. An attribute they lack would make the
 * selection ambiguous.
 *
 * A build outside this one cannot use this object, and consumes an image by repeating [USAGE] and the
 * consumer configuration by value. A change to the contract is then a change for such a build too.
 */
object ToolingDistribution {
    const val USAGE = "xdl-install-image"

    /** The artifact type of an install image. Why `xdl.tooling-distribution` sets it explicitly is in that script. */
    const val ARTIFACT_TYPE = "install-directory"

    /**
     * The `org.gradle.usage` value of the jars of a server extension. Its variant is one directory of jars that
     * a host adds to the classpath of the server beside an install image. It holds none of the jars of the image.
     * A build outside this one repeats the value, as it does [USAGE].
     */
    const val SERVER_EXTENSION_USAGE = "xdl-server-extension"

    /** The `org.gradle.usage` value of the archive of a skill plugin, a variant of one zip file. */
    const val SKILL_PLUGIN_USAGE = "xdl-skill-plugin"

    /**
     * The `org.gradle.usage` value of the published zip of the playground app bundle. It is repeated outside this
     * build, as [USAGE] is.
     */
    const val PLAYGROUND_APP_BUNDLE_USAGE = "xdl-playground-app-bundle"

    /**
     * The `org.gradle.usage` value of the two files of the playground app bundle, an unpublished variant.
     *
     * Deliberate: a value apart from [PLAYGROUND_APP_BUNDLE_USAGE], so that the two files are never selected where
     * their zip is requested.
     */
    const val PLAYGROUND_APP_BUNDLE_FILES_USAGE = "xdl-playground-app-bundle-files"

    /**
     * Puts the attributes of an install image on [attributes], the producer's consumable configuration
     * and the consumer's resolvable one alike. [USAGE] does the selection. `Category.LIBRARY` is the
     * value `apiElements` and `runtimeElements` carry too, so it excludes nothing.
     */
    fun installImageAttributes(attributes: AttributeContainer, objects: ObjectFactory) {
        attributes.attribute(Category.CATEGORY_ATTRIBUTE, objects.named(Category::class.java, Category.LIBRARY))
        attributes.attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage::class.java, USAGE))
    }

    /**
     * Puts the attributes of the archive of a skill plugin on [attributes], the producer's consumable
     * configuration and the consumer's resolvable configuration alike.
     */
    fun skillPluginAttributes(attributes: AttributeContainer, objects: ObjectFactory) {
        attributes.attribute(Category.CATEGORY_ATTRIBUTE, objects.named(Category::class.java, Category.LIBRARY))
        attributes.attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage::class.java, SKILL_PLUGIN_USAGE))
    }

    fun playgroundAppBundleAttributes(attributes: AttributeContainer, objects: ObjectFactory) {
        attributes.attribute(Category.CATEGORY_ATTRIBUTE, objects.named(Category::class.java, Category.LIBRARY))
        attributes.attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage::class.java, PLAYGROUND_APP_BUNDLE_USAGE))
    }

    fun playgroundAppBundleFilesAttributes(attributes: AttributeContainer, objects: ObjectFactory) {
        attributes.attribute(Category.CATEGORY_ATTRIBUTE, objects.named(Category::class.java, Category.LIBRARY))
        attributes.attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage::class.java, PLAYGROUND_APP_BUNDLE_FILES_USAGE))
    }

    /**
     * The files of [producer]'s install image, one directory (see [imageDir]). Gradle runs the producer's
     * `installDist` through the dependency on the variant.
     *
     * Creates two configurations, `<name>Dependencies` and [name].
     *
     * A consumer registers the collection as an input of the task that runs the launcher. A system
     * property is a string only; with the input, the task is out of date after a rebuilt binary.
     */
    fun installImage(project: Project, name: String, producer: String): FileCollection =
        variantFiles(project, name, producer) { installImageAttributes(it, project.objects) }

    /**
     * The archive of [producer]'s skill plugin, a collection of one zip file. Gradle builds the archive
     * through the dependency on the variant. Creates two configurations, `<name>Dependencies` and [name].
     */
    fun skillPluginArchive(project: Project, name: String, producer: String): FileCollection =
        variantFiles(project, name, producer) { skillPluginAttributes(it, project.objects) }

    /**
     * The two files of [producer]'s playground app bundle, built through the dependency on the variant. Two
     * configurations are created, `<name>Dependencies` and [name].
     */
    fun playgroundAppBundleFiles(project: Project, name: String, producer: String): FileCollection =
        variantFiles(project, name, producer) { playgroundAppBundleFilesAttributes(it, project.objects) }

    /**
     * [producer]'s published zip of the playground app bundle, a collection of one file, built through the dependency
     * on the variant. Two configurations are created, `<name>Dependencies` and [name].
     */
    fun playgroundAppBundleArchive(project: Project, name: String, producer: String): FileCollection =
        variantFiles(project, name, producer) { playgroundAppBundleAttributes(it, project.objects) }

    private fun variantFiles(
        project: Project,
        name: String,
        producer: String,
        attributes: (AttributeContainer) -> Unit,
    ): FileCollection {
        // The configuration roles of Gradle 9 forbid a dependency declared on a resolvable configuration, so the
        // dependency goes on a `dependencyScope`.
        val deps = project.configurations.dependencyScope("${name}Dependencies") {
            dependencies.add(project.dependencies.project(mapOf("path" to producer)))
        }
        return project.configurations.resolvable(name) {
            extendsFrom(deps.get())
            isTransitive = false
            attributes(this.attributes)
        }.get().incoming.files
    }

    /**
     * The single directory of an [installImage] collection. The image is one directory artifact.
     *
     * Safe in a `CommandLineArgumentProvider`. It is a static call, so a lambda that uses it captures
     * only the [FileCollection] and is serializable by the configuration cache.
     *
     * @throws IllegalArgumentException when [files] holds several files.
     * @throws NoSuchElementException when [files] is empty.
     */
    fun imageDir(files: FileCollection): File = files.files.single()
}
