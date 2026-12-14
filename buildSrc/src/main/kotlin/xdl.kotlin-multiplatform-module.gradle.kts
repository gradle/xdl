// The conventions of `xdl.kotlin-module` for the portable modules, which are multiplatform. The `jvm()`
// target is for the shipped artifacts, and the `js()` target for the browser. The sources of a module are in
// `src/commonMain/kotlin`, with `jsMain` and `jvmMain` where it has platform code. Its tests are in
// `src/jvmTest/kotlin`, with no `commonTest` or `jsTest`, because kotest's runner is for the JUnit platform only.
import org.jetbrains.kotlin.gradle.incremental.IncrementalModuleInfoBuildService

plugins {
    id("org.jetbrains.kotlin.multiplatform")
}

// Deliberate: this script registers the `IncrementalModuleInfoBuildService` of the Kotlin plugin, before
// the plugin registers it, with an empty modules-info. Kotlin/JS incremental compilation is not compatible
// with isolated projects (KT-80311). The parameter provider of that service walks the task graph and
// the root project's layout when the configuration cache stores it. JS incremental compilation is off
// build-wide (`kotlin.incremental.js.ir` and `kotlin.incremental.js.klib` in `gradle.properties`), and
// `BaseKotlin2JsCompileConfig` registers the service all the same. Its `registerIfAbsent` finds this
// registration, under the name the plugin computes, and the walk does not run. Nothing reads the maps
// while incremental compilation is off.
//
// TODO(KT-80311): Remove this registration when JetBrains fixes the issue.
val serviceClass = IncrementalModuleInfoBuildService::class.java
val kotlinPluginServiceName = "${serviceClass.canonicalName}_${serviceClass.classLoader.hashCode()}"
gradle.sharedServices.registerIfAbsent(kotlinPluginServiceName, serviceClass) {
    // Every compiler class bundled into the Kotlin plugin is deprecated for use outside it. The
    // parameter of the service has this bundled class as its type.
    @Suppress("DEPRECATION")
    val emptyModulesInfo = org.jetbrains.kotlin.incremental.IncrementalModuleInfo(
        rootDir.resolve("build"),
        emptyMap(), emptyMap(), emptyMap(), emptyMap(), emptyMap(),
    )
    parameters.info.set(emptyModulesInfo)
}

kotlin {
    jvmToolchain(JVM_TOOLCHAIN_VERSION)

    // At the extension level, so that every compilation of both targets inherits it.
    compilerOptions {
        allWarningsAsErrors = true
    }

    jvm()

    // Deliberate: no environment, neither `nodejs()` nor `browser()`. The target compiles a klib and
    // nothing else here. An environment would add the Kotlin/JS Node tasks to `check` through `jsTest`,
    // which runs no test. `umdJsBundle` declares the executable of a module with no environment either.
    js()
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
    declareOperatingSystemInput()
}

// Without this alias, `./gradlew test` would skip these modules and succeed, since the multiplatform plugin
// registers no task named `test`.
tasks.register("test") {
    group = "verification"
    description = "Alias for jvmTest, preserving the plain-JVM task name."
    dependsOn("jvmTest")
}
