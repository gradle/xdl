package xdl.lsp.support

// The gates of the tests that run `git`, from the system properties that `tasks.test` in
// `lsp/xdl-lsp/build.gradle.kts` sets.
//
// Deliberate: the build computes each gate, and the test does not probe the machine; see `ToolVersion` in `buildSrc`.

/** Whether a test that runs `git` runs. */
internal val gitTests: Boolean = gate("xdl.test.git")

/** Whether the `git` of the machine has `safe.bareRepository` ([xdl.lsp.internal.SchemaSources.gitCommand]). */
internal val gitRefusesBareRepositories: Boolean = gate("xdl.test.gitRefusesBareRepositories")

private fun gate(name: String): Boolean =
    System.getProperty(name)?.toBooleanStrict() ?: error("$name system property not set by the build")
