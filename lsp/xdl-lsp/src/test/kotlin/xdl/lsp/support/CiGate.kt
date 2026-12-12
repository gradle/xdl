package xdl.lsp.support

/**
 * Whether a test of a tool runs, where [available] says whether the tool is on this machine. On CI, where the `CI`
 * variable is set, the test always runs.
 *
 * Deliberate: on CI, a runner without the tool fails the test, and does not skip it. The production path runs some of
 * these tools, git among them, and a skip would drop that coverage with no report.
 */
internal fun availableOrOnCi(available: Boolean): Boolean = available || System.getenv("CI") != null
