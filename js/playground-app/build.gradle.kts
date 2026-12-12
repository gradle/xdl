plugins {
    id("xdl.kotlin-multiplatform-module")
}

// The name of the bundle file and of its browser global (`umdJsBundle`). The page
// `js/playground-app/src/jsMain/resources/index.html` and the playground page of the XDL website load the global
// by this name.
val bundleName = "xdl-playground-app"

umdJsBundle(bundleName)

kotlin {
    sourceSets {
        commonMain.dependencies {
            // The facade of the engine: validation, completion, semantic tokens, formatting, and the model and the
            // edits of the visual editor. Its `api` dependencies give this module the effective view of `:xdl-eval`,
            // `CompletionItem` of `:xdl-lsp-core` and the types of `:xdl-editor-model`.
            implementation(project(":playground"))
            // The presentation rules of the visual editor, which the Visual pane draws.
            implementation(project(":xdl-editor-presentation"))
        }
        jvmTest.dependencies {
            implementation(libs.kotest.runner.junit5)
            implementation(libs.kotest.assertions.core)
        }
    }
}

val appDir = layout.buildDirectory.dir("app")
val productionExecutableDir = layout.buildDirectory.dir("compileSync/js/main/productionExecutable/kotlin")
val bundleFileNames = listOf("$bundleName.js", "$bundleName.js.map")

// The directory that `serve` serves, with `index.html` beside the linked bundle.
val appDist = tasks.register<Sync>("appDist") {
    dependsOn("compileProductionExecutableKotlinJs")
    from("src/jsMain/resources")
    from(productionExecutableDir) {
        include(bundleFileNames)
    }
    into(appDir)
}

configurations.consumable("playgroundAppBundleFilesElements") {
    ToolingDistribution.playgroundAppBundleFilesAttributes(attributes, objects)
    bundleFileNames.forEach { fileName ->
        outgoing.artifact(productionExecutableDir.map { it.file(fileName) }) {
            builtBy("compileProductionExecutableKotlinJs")
        }
    }
}

// Deliberate: the zip is tested here, and not in `:xdl-playground-app-bundle`. With a Kotlin plugin there, a second
// `maven` publication would be registered by `xdl.published-library` beside the one of `publishVariant`.
val bundleArchive =
    ToolingDistribution.playgroundAppBundleArchive(project, "playgroundAppBundleArchive", ":xdl-playground-app-bundle")

tasks.named<Test>("jvmTest") {
    jvmArgumentProviders.add(
        objects.newInstance(SystemPropertyPathArgumentProvider::class.java).apply {
            systemPropertyName.set("bundleArchive")
            location.from(bundleArchive)
        },
    )
    jvmArgumentProviders.add(
        objects.newInstance(SystemPropertyPathArgumentProvider::class.java).apply {
            systemPropertyName.set("bundleDir")
            location.from(productionExecutableDir)
            location.builtBy("compileProductionExecutableKotlinJs")
        },
    )
}

val jvmMainCompilation = kotlin.jvm().compilations.getByName("main")
// See `main` in `Serve.kt` for how a change to the app reaches the page.
tasks.register<JavaExec>("serve") {
    dependsOn(appDist)
    dependsOn(jvmMainCompilation.compileTaskProvider)
    classpath = files(jvmMainCompilation.output.allOutputs, jvmMainCompilation.runtimeDependencyFiles)
    mainClass.set("xdl.playground.app.ServeKt")
    args(
        appDir.get().asFile.absolutePath,
        providers.gradleProperty("port").getOrElse("8080"),
    )
}
