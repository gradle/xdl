package xdl.lsp.manifest

import xdl.annotations.StableContract
import java.security.MessageDigest

/**
 * The SHA-256 of [bytes], in lowercase hex. A universe's content address is a prefix of it ([UniverseFiles]).
 * Other modules name the files they write with it, or with a prefix of it.
 */
@StableContract
fun sha256Hex(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).toHexString()
