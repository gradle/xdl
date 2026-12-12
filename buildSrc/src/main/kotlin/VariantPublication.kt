import org.gradle.api.NamedDomainObjectProvider
import org.gradle.api.Project
import org.gradle.api.artifacts.ConsumableConfiguration
import org.gradle.api.component.SoftwareComponentFactory
import org.gradle.api.publish.PublishingExtension
import org.gradle.api.publish.maven.MavenPublication
import javax.inject.Inject

/**
 * Adds to this project an ad-hoc component whose only variant is [elements], and registers the `maven` publication
 * from it. It publishes a module with no code, for which `xdl.published-library` registers no publication. The
 * convention configures this publication as it configures the other publications of a published module.
 *
 * @throws org.gradle.api.UnknownDomainObjectException when this project has no `publishing` extension.
 * @throws org.gradle.api.InvalidUserDataException when this project has a publication named `maven`, such as the
 *   publication that `xdl.published-library` registers for a plain-JVM module.
 */
fun Project.publishVariant(elements: NamedDomainObjectProvider<ConsumableConfiguration>) {
    val component = objects.newInstance(SoftwareComponents::class.java).factory.adhoc(elements.name)
    component.addVariantsFromConfiguration(elements.get()) {}
    components.add(component)
    extensions.getByType(PublishingExtension::class.java).publications
        .register("maven", MavenPublication::class.java) { from(component) }
}

/**
 * The holder of the `SoftwareComponentFactory` that Gradle injects, for [publishVariant]. The public API of Gradle
 * gives the factory only by injection, and `objects.newInstance` injects it into the constructor of this class.
 */
internal abstract class SoftwareComponents @Inject constructor(val factory: SoftwareComponentFactory)
