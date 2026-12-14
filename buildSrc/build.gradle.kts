// The convention plugins of the build, one for each kind of module, and the task classes of the checks of the build,
// with their tests.
//
// Deliberate: every build-wide convention is one of them, applied by each module of its kind, and not a
// `subprojects {}` block. A build that includes this one runs it with isolated projects.
plugins {
    `kotlin-dsl`
}

dependencies {
    implementation(libs.kotlin.gradle.plugin)

    testImplementation(libs.kotest.runner.junit5)
    testImplementation(libs.kotest.assertions.core)
}

// The same setting as in `xdl.kotlin-module`.
kotlin {
    compilerOptions {
        allWarningsAsErrors = true
    }
}

tasks.test {
    useJUnitPlatform()
    // The same input as in `declareOperatingSystemInput`.
    inputs.property(
        "operatingSystem",
        providers.systemProperty("os.name").zip(providers.systemProperty("os.arch")) { name, arch -> "$name $arch" },
    )
}
