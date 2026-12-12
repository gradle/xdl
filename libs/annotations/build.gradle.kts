// Deliberate: the module is multiplatform, and not plain-JVM. The common code of a multiplatform module that this
// build publishes takes it, and that code compiles for JS too.
plugins {
    id("xdl.kotlin-multiplatform-module")
}
