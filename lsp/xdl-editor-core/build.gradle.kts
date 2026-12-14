plugins {
    id("xdl.kotlin-multiplatform-module")
    id("xdl.published-library")
}

description = "The builder of the XDL visual editor's model of a configuration, and the planner of its edits."

kotlin {
    sourceSets {
        // Deliberate: the public functions of this module take types of `:xdl-text`, `:xdl-data`, `:xdl-eval`,
        // `:xdl-defaults` and `:xdl-lsp-core`, which it declares as `implementation`, and not as `api`. The reason is
        // not recorded.
        commonMain.dependencies {
            // The model, the edit operations and the plans, as data. It is `api`, since `EditorModelBuilder.build`
            // returns an `EditorModel`, and `EditPlanner.plan` takes an `EditOp` and returns an `EditPlan`.
            api(project(":xdl-editor-model"))
            // `UnionBranchLabels`, the labels of a union's list and map branches.
            implementation(project(":xdl-conventions"))
            // `SourceMap`, which this module names itself. `:xdl-text` also reaches the compile classpath through the
            // `api` edges of `:xdl-schema` and `:xdl-data`.
            implementation(project(":xdl-text"))
            // The doc comments and the literals of the schema AST, for the docs of a declaration and the schema
            // default of a property.
            implementation(project(":xdl-schema"))
            // The AST of a configuration, and the `Parser` that the planner runs on each text that it checks.
            implementation(project(":xdl-data"))
            // The registry, the evaluator and the effective tree that the model shows.
            implementation(project(":xdl-eval"))
            // The preset table of a document, with the layer of each preset.
            implementation(project(":xdl-defaults"))
            // `SchemaIndex`, `SchemaDecls` and `joinDocs` for the docs of the declarations, `PresetItems` for the
            // presets at a position, and `RuleHeads` for rule heads.
            implementation(project(":xdl-lsp-core"))
        }
        jvmTest.dependencies {
            implementation(libs.kotest.runner.junit5)
            implementation(libs.kotest.assertions.core)
            // The tests read the golden scenarios, which are YAML files.
            implementation(libs.snakeyaml)
        }
    }
}

// Passes `-Dxdl.regen=true` of the Gradle invocation to the test JVM, where it turns on the rewrite of the expected
// dumps of the model goldens.
tasks.withType<Test>().configureEach {
    val regen = providers.systemProperty("xdl.regen").getOrElse("false")
    systemProperty("xdl.regen", regen)
    if (regen == "true") {
        outputs.doNotCacheIf("it writes the expected dumps of the model goldens") { true }
        outputs.upToDateWhen { false }
    }
}
