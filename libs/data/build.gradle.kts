plugins {
    id("xdl.kotlin-multiplatform-module")
    id("xdl.published-library")
}

description = "The model and the parser of the XDL configuration language (.xdl)."

kotlin {
    sourceSets {
        commonMain.dependencies {
            // Deliberate: `:xdl-text` is `api` and not `implementation`, because types of `xdl.text` are part of this
            // module's public surface. They are `Loc` and `Located` in the AST, `SourceMap` and `ParseError` in
            // `ParseResult`, and `TextToken` in the result of `lexTokens`.
            api(project(":xdl-text"))
        }
        jvmTest.dependencies {
            // The golden scenarios, their loader and `Dumper`. They are a module of their own, not test fixtures, for
            // the reason that `libs/data-fixtures/build.gradle.kts` gives.
            implementation(project(":data-fixtures"))
            implementation(libs.kotest.runner.junit5)
            implementation(libs.kotest.assertions.core)
        }
    }
}
