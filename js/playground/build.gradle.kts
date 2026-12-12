plugins {
    id("xdl.kotlin-multiplatform-module")
}

umdJsBundle("xdl-playground")

kotlin {
    sourceSets {
        commonMain.dependencies {
            // `SourceMap`, for the line and the column of a diagnostic, and the surface tokens, `TextToken`.
            implementation(project(":xdl-text"))
            // `Json`, which reads the JSON of an edit operation and writes every JSON answer of the facade. See `Json`
            // for what makes its text the same on the JVM and in JS.
            implementation(project(":xdl-json"))
            // The parser of the schema language, and its surface tokenization `lexTokens`.
            implementation(project(":xdl-schema"))
            // The parser of the configuration language, and its surface tokenization `lexTokens`.
            implementation(project(":xdl-data"))
            // The registry, the evaluator, and the dump and the effective view of an effective definition. It is
            // `api`, since `ValidateResult` holds a `RenderedEffectiveView`.
            api(project(":xdl-eval"))
            // `DefaultsComposer`, which composes the defaults and the presets that a configuration declares.
            implementation(project(":xdl-defaults"))
            // `Formatter`, which gives the canonical form of a text.
            implementation(project(":xdl-format"))
            // The completion, the semantic tokens and `SchemaIndex`. It is `api`, since `completeSchemaItems` and
            // `completeConfigItems` return its `CompletionItem`.
            api(project(":xdl-lsp-core"))
            // The model, the edit operations and the plans of the visual editor. It is `api`, since
            // `EditorModelResult` holds an `EditorModel`, and `planEdit` takes an `EditOp` and returns an `EditPlan`.
            api(project(":xdl-editor-model"))
            // `EditorModelBuilder` and `EditPlanner`, which build the model and plan the edits.
            implementation(project(":xdl-editor-core"))
        }
    }
}

// The task `jvmGolden` runs the facade on the JVM over one golden case or a batch of them (`main` in
// `js/playground/src/jvmMain/kotlin/xdl/playground/Main.kt`). The bundle runs the same cases in JS, and the golden
// harness compares the outputs of the two platforms byte for byte.
val jvmMainCompilation = kotlin.jvm().compilations.getByName("main")
tasks.register<JavaExec>("jvmGolden") {
    dependsOn(jvmMainCompilation.compileTaskProvider)
    classpath = files(jvmMainCompilation.output.allOutputs, jvmMainCompilation.runtimeDependencyFiles)
    mainClass.set("xdl.playground.MainKt")
}
