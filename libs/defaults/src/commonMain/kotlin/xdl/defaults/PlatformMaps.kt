package xdl.defaults

// The two maps that this module builds differently on the JVM and on Kotlin/JS: an identity map, and a map that
// parallel evaluations share.

/**
 * A map whose keys compare by identity and not by `equals`. The keys in this module are AST nodes and container
 * descriptors, data classes whose `equals` is structural. With it, two rules of the same text at two sites stay two
 * keys. [expectedSize] is the expected maximum number of entries, as for `java.util.IdentityHashMap`.
 */
internal expect fun <K, V> identityMapOf(expectedSize: Int = 16): MutableMap<K, V>

/**
 * A map that parallel evaluations read and write. A `getOrPut` that two evaluations run at the same time may compute
 * the value twice, and each evaluation then gets the value that it computed.
 */
internal expect fun <K, V : Any> threadSafeMapOf(): MutableMap<K, V>
