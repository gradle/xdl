plugins {
    id("xdl.kotlin-module")
    id("xdl.published-library")
}

description = "The two checks of @StableContract over class files: the dump of the annotated declarations of a " +
    "module, and the coverage of the references of a set of consumers."

dependencies {
    // The two checks of `@StableContract` read class files with ASM, and the Kotlin metadata in them with
    // `kotlin-metadata-jvm` (`docs/specs/stable-contract.md` §3).
    implementation(libs.asm)
    implementation(libs.kotlin.metadata.jvm)

    testImplementation(libs.kotest.runner.junit5)
    testImplementation(libs.kotest.assertions.core)
}

// The fixtures of the tests of the two checks, each a source set compiled on its own
// (`docs/specs/stable-contract.md` §3.3).
val contractFixtures = listOf(
    "contractProvider",
    "contractProviderChanged",
    "contractUnpublished",
    "contractConsumer",
    "contractConsumerTest",
)
contractFixtures.forEach { name ->
    sourceSets.create(name)
    dependencies { "${name}Implementation"(kotlin("stdlib")) }
}
fun fixtureClasses(name: String) = sourceSets[name].output.classesDirs
// A provider takes the annotation `compileOnly`, as a published module of the build does.
dependencies {
    "contractProviderCompileOnly"(project(":xdl-annotations"))
    "contractProviderChangedCompileOnly"(project(":xdl-annotations"))
    "contractConsumerImplementation"(fixtureClasses("contractProvider"))
    "contractConsumerImplementation"(fixtureClasses("contractUnpublished"))
    "contractConsumerTestImplementation"(fixtureClasses("contractProvider"))
    "contractConsumerTestImplementation"(fixtureClasses("contractConsumer"))
}

tasks.test {
    // The tests read the classes of each fixture, and the sources of the consumers, at the paths of these system
    // properties. The task takes them as inputs, so that it depends on the compilation of the fixtures and runs again
    // when one changes.
    contractFixtures.forEach { name ->
        val classes = fixtureClasses(name)
        inputs.files(classes).withPropertyName("${name}Classes").withPathSensitivity(PathSensitivity.RELATIVE)
        systemProperty("contract.$name.classes", classes.files.joinToString(File.pathSeparator) { it.absolutePath })
        systemProperty("contract.$name.sources", file("src/$name/kotlin").absolutePath)
    }
    inputs.dir("src/contractConsumer/kotlin").withPropertyName("contractConsumerSources")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.dir("src/contractConsumerTest/kotlin").withPropertyName("contractConsumerTestSources")
        .withPathSensitivity(PathSensitivity.RELATIVE)
}
