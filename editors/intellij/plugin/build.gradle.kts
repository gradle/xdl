import org.gradle.api.attributes.Category
import org.gradle.api.attributes.Usage
import org.jetbrains.intellij.platform.gradle.TestFrameworkType
import org.jetbrains.intellij.platform.gradle.tasks.PrepareSandboxTask
import org.jetbrains.intellij.platform.gradle.tasks.VerifyPluginTask

plugins {
    java
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.intellij.platform)
}

group = "org.xdl"
version = providers.gradleProperty("xdlIntellijPluginVersion").get()

// The repositories of JetBrains, from which the IDE distribution and the Marketplace plugins come. Only this build
// declares them, since the repository's root build resolves none of their artifacts.
repositories {
    mavenCentral()
    intellijPlatform {
        defaultRepositories()
    }
}

dependencies {
    intellijPlatform {
        intellijIdea(libs.versions.intellijIdea.get())
        // Compose and Jewel, which the platform bundles. The plugin uses the copies of the IDE and ships none.
        composeUI()
        // The Markdown renderer of Jewel, for the doc comments (`DocsMarkdown`), with the light and dark styles of
        // the IDE. `composeUI()` does not include these modules. `plugin.xml` declares them too, for the classloader
        // of the plugin at run time.
        bundledModule("intellij.platform.jewel.markdown.core")
        bundledModule("intellij.platform.jewel.markdown.ideLafBridgeStyling")
        plugin("com.redhat.devtools.lsp4ij:${libs.versions.lsp4ij.get()}")
        // The class index that a `ClassRef` slot completes from. Only the package `org.xdl.ide.classref.java`, whose
        // class `xdl-java.xml` registers, may use it, since it is an optional dependency in `plugin.xml`.
        bundledPlugin("com.intellij.java")
        // The Gradle homes and the Gradle JVMs of the linked Gradle builds (`IdeLinkedGradleBuilds`), and the end of a
        // Gradle sync (`XdlGradleSyncListener`). Only the package `org.xdl.ide.gradle`, whose classes `xdl-gradle.xml`
        // registers, may use it, since it is an optional dependency in `plugin.xml`.
        bundledPlugin("com.intellij.gradle")
        // The customizer of a shell session of the IDE terminal (`XdlTerminalEnvironment`). Only the package
        // `org.xdl.ide.terminal`, whose class `xdl-terminal.xml` registers, may use it, since it is an optional
        // dependency in `plugin.xml`.
        bundledPlugin("org.jetbrains.plugins.terminal")
        // A headless IDE for the tests that run in an IDE. The test sandbox holds LSP4IJ too.
        testFramework(TestFrameworkType.Platform)
        // The Java PSI fixtures of the tests of the `ClassRef` slot (`LightJavaCodeInsightFixtureTestCase`).
        testFramework(TestFrameworkType.Plugin.Java)
    }
    // The two modules of the visual editor, which the classloader of the plugin loads. Each excludes the Kotlin
    // stdlib, since the platform provides it.
    //
    // The model of the visual editor and its JSON codec.
    implementation("org.gradle.xdl:xdl-editor-model") {
        exclude(group = "org.jetbrains.kotlin")
    }
    // The presentation rules of the visual editor.
    implementation("org.gradle.xdl:xdl-editor-presentation") {
        exclude(group = "org.jetbrains.kotlin")
    }
    testImplementation(libs.junit4)
}

// The plugin targets Java 25, which IntelliJ 2026.2 is compiled for and runs on.
kotlin {
    jvmToolchain(25)
}

intellijPlatform {
    // Off, since the plugin has no settings page of its own for the searchable options to index.
    buildSearchableOptions = false
    pluginConfiguration {
        id = "org.xdl.ide"
        name = "XDL"
        version = project.version.toString()
        vendor {
            name = "Gradle"
        }
        ideaVersion {
            sinceBuild = "262"
            untilBuild = provider { null }
        }
    }
    // Deliberate: `check` does not depend on `verifyPlugin`, since the task downloads several IDE distributions.
    pluginVerification {
        ides {
            recommended()
        }
        // Deliberate: only breakage fails the verification, and not the default levels. The plugin uses internal
        // APIs of LSP4IJ that have no public counterpart.
        failureLevel = listOf(
            VerifyPluginTask.FailureLevel.COMPATIBILITY_PROBLEMS,
            VerifyPluginTask.FailureLevel.INVALID_PLUGIN,
        )
    }
}

/**
 * The files of the variant of [coordinates] whose usage is [usage], resolved in the configuration [name] and not
 * transitively. `settings.gradle.kts` substitutes [coordinates] with a project of the repository's root build.
 *
 * It repeats the consumer configuration of `ToolingDistribution.installImage`, in `buildSrc` of the root build, with
 * [usage] in place of its usage. This build cannot call that function.
 */
fun xdlVariantFiles(name: String, coordinates: String, usage: String): FileCollection {
    val dependencyScope = configurations.dependencyScope("${name}Dependencies") {
        dependencies.add(project.dependencies.create(coordinates))
    }
    return configurations.resolvable(name) {
        extendsFrom(dependencyScope.get())
        isTransitive = false
        attributes {
            attribute(Category.CATEGORY_ATTRIBUTE, objects.named(Category::class.java, Category.LIBRARY))
            attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage::class.java, usage))
        }
    }.get().incoming.files
}

// The install image of `:xdl-lsp`, from its `xdl.tooling-distribution` variant. Its usage is a copy of
// `ToolingDistribution.USAGE`, since this build cannot read `buildSrc` of the root build. A wrong copy fails the
// resolution with "no matching variant".
val xdlLspImage = xdlVariantFiles("xdlLspImage", "org.gradle.xdl:xdl-lsp", "xdl-install-image")

// The usage of the `serverExtensionElements` variant of a server extension, a copy of
// `ToolingDistribution.SERVER_EXTENSION_USAGE` in `buildSrc` of the root build.
val serverExtensionUsage = "xdl-server-extension"

// The server extension of the visual editor, `:xdl-lsp-editor`, which the regular `xdl-lsp` package does not hold.
val xdlLspEditor = xdlVariantFiles("xdlLspEditor", "org.gradle.xdl:xdl-lsp-editor", serverExtensionUsage)

// The sandbox of the tests gets the layout of the plugin that users install. The jars of each extension go beside the
// jars of the image, since the server finds an extension on its classpath with `ServiceLoader`.
//
// Deliberate: the server's jars go to `<plugin>/lib/server/`, and not to `<plugin>/lib/`. Only the jars directly
// under `lib/` join the classloader of the plugin. The server's LSP4J must not share a classpath with LSP4IJ's
// (`docs/specs/intellij-lsp4ij-plugin.md` §4.2).
//
// Deliberate: the sandbox gets the `lib` of the image, and not its launcher scripts, since the plugin starts its
// bundled server with `java` on the Java runtime of the IDE (`XdlServerConnectionProvider`).
//
// The `map` lambdas read only their parameter. A lambda that read a value of the script would capture the script
// object, which the configuration cache cannot serialize. `single()` reads the only directory of a variant, as
// `ToolingDistribution.imageDir` does, and fails on any other count.
tasks.withType<PrepareSandboxTask>().configureEach {
    val serverLib = pluginName.map { "$it/lib/server" }
    from(xdlLspImage.elements.map { it.single().asFile.resolve("lib") }) {
        into(serverLib)
    }
    // The directory of an extension holds none of the jars of the image (`ToolingDistribution.SERVER_EXTENSION_USAGE`).
    from(xdlLspEditor.elements.map { it.single().asFile }) {
        into(serverLib)
    }
}

tasks.test {
    useJUnit()
    // The same input as in `declareOperatingSystemInput`, in `buildSrc` of the root build.
    inputs.property(
        "operatingSystem",
        providers.systemProperty("os.name").zip(providers.systemProperty("os.arch")) { name, arch -> "$name $arch" },
    )
}

providers.gradleProperty("xdlRunIdeProject").orNull?.let { projectDir ->
    tasks.named<org.jetbrains.intellij.platform.gradle.tasks.RunIdeTask>("runIde") {
        args(file(projectDir).absolutePath)
    }
}
providers.gradleProperty("xdlRunIdeHeap").orNull?.let { heap ->
    tasks.named<org.jetbrains.intellij.platform.gradle.tasks.RunIdeTask>("runIde") {
        maxHeapSize = heap
    }
}
// The timing trace of the Visual editor in the sandbox IDE (`docs/specs/visual-editor-ux.md` §12). The property
// turns on the debug log category that `VisualTiming` reads.
if (providers.gradleProperty("xdlTiming").isPresent) {
    tasks.named<org.jetbrains.intellij.platform.gradle.tasks.RunIdeTask>("runIde") {
        jvmArgs("-Didea.log.debug.categories=#xdl.visual.timing")
    }
}
