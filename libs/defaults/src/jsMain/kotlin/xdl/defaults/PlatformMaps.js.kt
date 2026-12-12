package xdl.defaults

// The maps of `PlatformMaps.kt` on Kotlin/JS, which has no `IdentityHashMap`.

internal actual fun <K, V> identityMapOf(expectedSize: Int): MutableMap<K, V> = PortableIdentityMap()

// Kotlin/JS runs on one thread.
internal actual fun <K, V : Any> threadSafeMapOf(): MutableMap<K, V> = HashMap()

/**
 * A key of [PortableIdentityMap], equal only to a key that wraps the same object. Two keys of distinct but equal
 * objects share a bucket and stay two keys.
 */
private class IdentityKey<K>(val key: K) {
    override fun equals(other: Any?): Boolean = other is IdentityKey<*> && other.key === key
    override fun hashCode(): Int = key?.hashCode() ?: 0
}

/** The identity map of Kotlin/JS, a [HashMap] whose keys wrap the keys of the map in an [IdentityKey]. */
private class PortableIdentityMap<K, V> : AbstractMutableMap<K, V>() {
    private val backing = HashMap<IdentityKey<K>, V>()

    override val size: Int get() = backing.size
    override fun isEmpty(): Boolean = backing.isEmpty()
    override fun containsKey(key: K): Boolean = backing.containsKey(IdentityKey(key))
    override fun get(key: K): V? = backing[IdentityKey(key)]
    override fun put(key: K, value: V): V? = backing.put(IdentityKey(key), value)
    override fun remove(key: K): V? = backing.remove(IdentityKey(key))
    override fun clear() = backing.clear()

    override val entries: MutableSet<MutableMap.MutableEntry<K, V>>
        get() = object : AbstractMutableSet<MutableMap.MutableEntry<K, V>>() {
            override val size: Int get() = backing.size
            override fun add(element: MutableMap.MutableEntry<K, V>): Boolean =
                throw UnsupportedOperationException("add via the map, not the entry view")

            override fun iterator(): MutableIterator<MutableMap.MutableEntry<K, V>> {
                val inner = backing.entries.iterator()
                return object : MutableIterator<MutableMap.MutableEntry<K, V>> {
                    override fun hasNext(): Boolean = inner.hasNext()
                    override fun remove(): Unit = inner.remove()
                    override fun next(): MutableMap.MutableEntry<K, V> {
                        val e = inner.next()
                        return object : MutableMap.MutableEntry<K, V> {
                            override val key: K get() = e.key.key
                            override val value: V get() = e.value
                            override fun setValue(newValue: V): V = e.setValue(newValue)
                        }
                    }
                }
            }
        }
}
