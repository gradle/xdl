package xdl.lsp

import java.io.File

/**
 * This directory with its symbolic links resolved, for the root of a test workspace. On macOS, `tempdir()` gives a
 * path under `/var/folders` or `/tmp`, each a link into `/private`. The server resolves the links of some paths,
 * such as a selector root or a closed configuration read from disk. It keeps a document URI that the client sends as
 * it is. With the root resolved once, the two kinds of URI agree, and a spec can compare sets of them.
 */
internal fun File.realpathed(): File = toPath().toRealPath().toFile()
