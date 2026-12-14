plugins {
    id("xdl.kotlin-module")
    application
    // The install image as a variant, for the modules that run the server; see `xdl.tooling-distribution`.
    id("xdl.tooling-distribution")
    // The fixtures that drive the server in process, for the tests of this module and of other modules.
    `java-test-fixtures`
    id("xdl.published-library")
}

description = "The XDL language server, for the schema and configuration languages, and the extension point of its " +
    "server extensions."

application {
    mainClass = "xdl.lsp.MainKt"
    applicationName = "xdl-lsp"
}

dependencies {
    // The portable core: the completion, the semantic tokens and the index of the schemas. On the JVM, the server
    // sends the results of the core as they are, since the protocol types of the core are LSP4J's.
    api(project(":xdl-lsp-core"))
    // `JavaNames`, the escape of an XDL name to a Java identifier and the sentence of a `ClassRef` diagnostic
    // (`docs/specs/conventions-charter.md` §3.1 and §3.2). The "Add Reaction" action names a generated facade class
    // with the escape. The module depends on no module of the Gradle integration.
    implementation(project(":xdl-conventions"))
    // The parsers and the syntax trees of the two languages.
    implementation(project(":xdl-schema"))
    implementation(project(":xdl-data"))
    // The registry and the evaluator.
    implementation(project(":xdl-eval"))
    // The composition of the defaults and the presets of a configuration.
    implementation(project(":xdl-defaults"))
    // `Formatter`, for formatting.
    implementation(project(":xdl-format"))
    // The reader of the universe files and the manifests that a sync writes (`docs/specs/multiverse-manifest.md`).
    implementation(project(":xdl-lsp-manifest"))
    // The JSON codec, which reads and writes the sidecar of an effective view and writes the JSON exports.
    implementation(project(":xdl-json"))
    // The protocol types and the JSON-RPC framing of LSP, which the module does not write. It is the only
    // third-party dependency of the main code that this script declares, and brings Gson.
    implementation(libs.lsp4j)

    // The test fixtures drive `XdlLanguageServer` through LSP4J. LSP4J is declared again for them, since the
    // `implementation` dependencies of the main code do not reach the compilation of the fixtures.
    testFixturesImplementation(libs.lsp4j)

    testImplementation(libs.snakeyaml)
    testImplementation(libs.kotest.runner.junit5)
    testImplementation(libs.kotest.assertions.core)
    testImplementation(libs.kotest.property)
    // The golden scenarios of the two parsers and their loaders, which the tests read as documents of each language.
    testImplementation(project(":schema-fixtures"))
    testImplementation(project(":data-fixtures"))
}

// The edit planner (`:xdl-lsp-planner`), a server extension that the image carries
// (`docs/specs/visual-editor-model.md` §2). The image gets the jars of the planner that the runtime classpath does not
// hold, and the start script lists them.
//
// Deliberate: the planner is a dependency of a configuration that only the image reads, and not of the runtime
// classpath. The tests of the server then run without it (`EditorFreePackageSpec`).
val imagePlanner = configurations.dependencyScope("imagePlanner") {
    dependencies.add(project.dependencies.project(mapOf("path" to ":xdl-lsp-planner")))
}
val imagePlannerClasspath = configurations.resolvable("imagePlannerClasspath") {
    extendsFrom(imagePlanner.get())
    attributes {
        attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage::class.java, Usage.JAVA_RUNTIME))
        attribute(Category.CATEGORY_ATTRIBUTE, objects.named(Category::class.java, Category.LIBRARY))
        attribute(LibraryElements.LIBRARY_ELEMENTS_ATTRIBUTE, objects.named(LibraryElements::class.java, LibraryElements.JAR))
        attribute(Bundling.BUNDLING_ATTRIBUTE, objects.named(Bundling::class.java, Bundling.EXTERNAL))
        attribute(
            TargetJvmEnvironment.TARGET_JVM_ENVIRONMENT_ATTRIBUTE,
            objects.named(TargetJvmEnvironment::class.java, TargetJvmEnvironment.STANDARD_JVM),
        )
        attribute(
            org.jetbrains.kotlin.gradle.plugin.KotlinPlatformType.attribute,
            org.jetbrains.kotlin.gradle.plugin.KotlinPlatformType.jvm,
        )
    }
}
val plannerJars: FileCollection =
    imagePlannerClasspath.get().incoming.files - configurations.runtimeClasspath.get() - files(tasks.jar)
distributions.main {
    contents {
        into("lib") { from(plannerJars) }
    }
}
tasks.startScripts {
    classpath = classpath!! + plannerJars
}

// The resource of the server's version, in the package of `XdlLanguageServer`; see `SERVER_VERSION` in
// `XdlLanguageServer.kt`.
val serverVersionProperties = tasks.register<WriteProperties>("serverVersionProperties") {
    destinationFile = layout.buildDirectory.file("generated/server-version/xdl-lsp.properties")
    property("version", version.toString())
}
tasks.processResources {
    from(serverVersionProperties) {
        into("xdl/lsp")
    }
}

fun gitAtLeast(version: String, major: Int, minor: Int): Boolean {
    val (actualMajor, actualMinor) = Regex("""(\d+)\.(\d+)""").find(version)?.destructured ?: return false
    return actualMajor.toInt() > major || (actualMajor.toInt() == major && actualMinor.toInt() >= minor)
}

// The test task depends on `installDist`, since `LauncherSmokeSpec` runs the installed launcher and
// `EditorFreePackageSpec` reads the image. The other specs run in process. The dependency costs about 1 s (measurement
// not recorded), and saves building the image by hand.
tasks.test {
    dependsOn("installDist")
    systemProperty("xdlVersion", version.toString())

    // Deliberate: the gates are Booleans, and not the version of `git` or the `CI` variable. A build on CI and a
    // local build then share the keys of the build cache when their gates agree, whatever their versions of `git`.
    val gitVersion = toolVersion("git").get()
    val onCi = providers.environmentVariable("CI").isPresent
    // Deliberate: on CI, a test that runs `git` fails on a runner without `git`, and is not skipped. The production
    // path runs `git`, and a skip would drop that coverage with no report.
    systemProperty("xdl.test.git", (gitVersion.isNotEmpty() || onCi).toString())
    // Deliberate: `xdl.test.gitRefusesBareRepositories` has no exception for CI, and is false with a `git` older than
    // 2.38, the first version with `safe.bareRepository` (`SchemaSources.gitCommand`). A CI runner with an older `git`
    // would otherwise run a test whose assertions hold only with the flag.
    systemProperty("xdl.test.gitRefusesBareRepositories", gitAtLeast(gitVersion, 2, 38).toString())

    if (providers.environmentVariable("XDL_STARTUP_BENCH").orNull == "true") {
        outputs.doNotCacheIf("StartupScalingSpec measures the start of the server") { true }
        outputs.upToDateWhen { false }
    }
}
