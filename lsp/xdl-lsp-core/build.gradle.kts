plugins {
    id("xdl.kotlin-multiplatform-module")
    id("xdl.published-library")
}

description = "The portable core of the XDL language server: completion, semantic tokens, the hovers of declarations " +
    "and doc references, and the index of the schemas."

kotlin {
    // The protocol types are expect and actual classes, a Beta feature of Kotlin. Without this flag the compiler warns
    // at each of them, and `allWarningsAsErrors` in `xdl.kotlin-multiplatform-module` makes each warning an error. The
    // file comment of `lsp/xdl-lsp-core/src/commonMain/kotlin/xdl/lsp/protocol/Protocol.kt` says why they are classes.
    compilerOptions {
        freeCompilerArgs.add("-Xexpect-actual-classes")
    }

    sourceSets {
        commonMain.dependencies {
            // Among others, `SourceMap` and `Located` for the positions of both parsers, the surface tokens
            // (`TextToken`, `TextTokenKind`), and `skipStringLiteral`. It is `api`, since public functions of this
            // module take a `SourceMap`.
            api(project(":xdl-text"))
            // The AST of a schema, its parse result and its surface tokenization. It is `api`, since public functions
            // take a `SchemaFile` or a `TypeExpr`.
            api(project(":xdl-schema"))
            // The AST of a configuration, its parse result and its surface tokenization. It is `api`, since public
            // functions take a `ConfigFile`.
            api(project(":xdl-data"))
            // Among others, the schema registry with its resolved types, the effective tree of an evaluation and
            // `XdlsDocResolver`. It is `api`, since public functions take a `SchemaRegistry` or an
            // `EffectiveDefinition`.
            api(project(":xdl-eval"))
            // The preset table of the defaults of a document, whose presets completion offers. It is `api`, since
            // `PresetItems` takes a `PresetTable`.
            api(project(":xdl-defaults"))
        }
        jvmMain.dependencies {
            // The LSP4J types, which are the actuals of the protocol types on the JVM. It is `api`, since they are
            // public types of this module there.
            api(libs.lsp4j)
        }
        jvmTest.dependencies {
            implementation(libs.kotest.runner.junit5)
            implementation(libs.kotest.assertions.core)
        }
    }
}
