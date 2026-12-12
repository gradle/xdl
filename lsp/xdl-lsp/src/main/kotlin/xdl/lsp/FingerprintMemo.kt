package xdl.lsp

import java.util.concurrent.ConcurrentHashMap

/**
 * A memo of values by key, each valid while the [Universe] it was computed against and a fingerprint stay the same.
 * Several memos of [CoordinatorCaches] are instances. The fingerprint is any value that witnesses the inputs that a
 * computation read, such as a list of `(uri, revision)` pairs. It is compared by equality, and null equals null. The
 * universe is compared by identity, as in each check of the freshness of a universe in this module. A universe built
 * again with the same content then misses.
 *
 * [getOrCompute] is the only read of production code, so each value that a caller holds was checked against the
 * universe and the fingerprint it passed. A caller that reads two parts of a value takes the value from [getOrCompute]
 * and reads both from it. A second read of the entry by its key could find an entry that another thread stored for
 * another universe, or none after an invalidation.
 *
 * Deliberate: [getOrCompute] reads and then stores, and is not atomic. Two threads, the writer and a request thread or
 * two request threads, can both miss one key and both compute. Both compute from the inputs that the fingerprint
 * witnesses, so the later store keeps an equal value, and each caller has a valid one.
 *
 * A null value is not stored, so that the next call computes again, as for a sibling descriptor that does not parse.
 */
internal class FingerprintMemo<K : Any, V : Any> {
    private class Entry<V : Any>(val universe: Universe, val fingerprint: Any?, val value: V)

    private val byKey = ConcurrentHashMap<K, Entry<V>>()

    /**
     * The value of [key] computed against [universe] and an equal [fingerprint], or else the value of [compute]. Stores
     * a value of [compute] that is not null.
     */
    fun getOrCompute(key: K, universe: Universe, fingerprint: Any?, compute: () -> V?): V? {
        byKey[key]?.let { entry ->
            if (entry.universe === universe && entry.fingerprint == fingerprint) return entry.value
        }
        val value = compute() ?: return null
        byKey[key] = Entry(universe, fingerprint, value)
        return value
    }

    /**
     * The value stored for [key], with no check of its universe or fingerprint. A test reads it to assert what an
     * invalidation drops, which [getOrCompute] would store again. Production code does not read it, since such a value
     * was checked against no caller's universe or fingerprint.
     */
    fun peek(key: K): V? = byKey[key]?.value

    fun remove(key: K) {
        byKey.remove(key)
    }

    fun clear() {
        byKey.clear()
    }
}
