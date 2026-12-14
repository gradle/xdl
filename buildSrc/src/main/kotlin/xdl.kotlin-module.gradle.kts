// The conventions of a plain-JVM Kotlin module. A multiplatform module applies `xdl.kotlin-multiplatform-module`
// instead. The sources of a module are in `src/main` and its tests in `src/test`. Its test fixtures are in
// `src/testFixtures` and its JMH benchmarks in `src/jmh`, where it has them.
plugins {
    id("org.jetbrains.kotlin.jvm")
}

kotlin {
    jvmToolchain(JVM_TOOLCHAIN_VERSION)
    compilerOptions {
        allWarningsAsErrors = true
    }
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
    declareOperatingSystemInput()
}
