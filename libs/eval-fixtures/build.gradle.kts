// Deliberate: the golden harness of the evaluator and the generators of its property tests are a module, not
// `java-test-fixtures` of `:xdl-eval`. The Kotlin plugin supports test fixtures on the `jvm()` target of a
// multiplatform module. This module is a plain project dependency of each consumer, also inside
// `kotlin { sourceSets }`, where the dependency handler has no `testFixtures()`.
plugins {
    id("xdl.kotlin-module")
}

dependencies {
    // The runner evaluates the scenarios with `:xdl-eval`, and the types of `:xdl-eval` are in the public signatures of
    // the runner and of the generators.
    api(project(":xdl-eval"))
    // The runner parses the sources of a scenario with the parser of `:xdl-data`. Their source maps are types of
    // `:xdl-text`, which the `api` edge of `:xdl-data` puts on the classpath. `:xdl-eval` declares `:xdl-data` as
    // `implementation`, an edge that does not reach this module. `CollectDefaults` and `ContributorSpec` expose its
    // `ConfigFile`, and this edge does not put `:xdl-data` on the compile classpath of a module that depends on this
    // one.
    implementation(project(":xdl-data"))
    api(libs.snakeyaml)
    // The runner asserts with the matchers of kotest. They are `api`, so that a module that depends on this one
    // compiles against them too.
    api(libs.kotest.assertions.core)
    // The generators of `CompositionArbs` return the `Arb`s of kotest's property testing.
    api(libs.kotest.property)
}
