// Deliberate: the corpus generators and `BatchEvaluator` are in `src/main/`, and not in `src/jmh/` with the
// benchmarks. The specs of `src/test/` check them, and `src/jmh/` is not on the classpath of the test source set.
plugins {
    id("xdl.kotlin-module")
    alias(libs.plugins.jmh)
}

dependencies {
    // The parsers of the two languages and the evaluator, which the benchmarks measure.
    implementation(project(":xdl-schema"))
    implementation(project(":xdl-data"))
    implementation(project(":xdl-eval"))
    // The composition of defaults and the resolver of presets, which `CompositionBenchmark` and `PresetBenchmark`
    // measure with the evaluator.
    implementation(project(":xdl-defaults"))

    testImplementation(libs.kotest.runner.junit5)
    testImplementation(libs.kotest.assertions.core)
}

// Deliberate: the version of JMH is the version catalog's, and not the default of the plugin, so that the build
// declares it in one place.
jmh {
    jmhVersion = libs.versions.jmh.get()
}
