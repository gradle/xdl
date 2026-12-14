plugins {
    id("xdl.kotlin-multiplatform-module")
    id("xdl.published-library")
}

description = "The model and the parser of the XDL schema language (.xdls)."

kotlin {
    sourceSets {
        commonMain.dependencies {
            // Deliberate: `:xdl-text` is `api` and not `implementation`, because types of `xdl.text` are part of this
            // module's public surface. They are `Loc` and `Located` in the AST, `SourceMap` and `ParseError` in
            // `ParseResult`, and `TextToken` in the result of `lexTokens`.
            api(project(":xdl-text"))
        }
        jvmTest.dependencies {
            // The golden scenarios and their loader. They are a module of their own, not test fixtures, for the
            // reason that `libs/schema-fixtures/build.gradle.kts` gives.
            implementation(project(":schema-fixtures"))
            implementation(libs.kotest.runner.junit5)
            implementation(libs.kotest.assertions.core)
        }
    }
}

tasks.named<Test>("jvmTest") {
    // `SnapshotRefinements` reads `xdl.snapshot`, and prints its dumps to the standard output.
    System.getProperty("xdl.snapshot")?.let { snapshot ->
        systemProperty("xdl.snapshot", snapshot)
        if (snapshot == "true") {
            outputs.doNotCacheIf("SnapshotRefinements prints its dumps to the standard output") { true }
            outputs.upToDateWhen { false }
        }
    }
    testLogging.showStandardStreams = true
}
