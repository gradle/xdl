// Deliberate: the golden scenarios of the schema parser and their loader are a module, not `java-test-fixtures` of
// `:xdl-schema`. The Kotlin plugin supports test fixtures on the `jvm()` target of a multiplatform module. This module
// is a plain project dependency of each consumer, also inside `kotlin { sourceSets }`, where the dependency handler has
// no `testFixtures()`.
plugins {
    id("xdl.kotlin-module")
}

dependencies {
    api(project(":xdl-schema"))
    api(libs.snakeyaml)
}
