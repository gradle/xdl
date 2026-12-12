package xdl.defaults

import java.util.IdentityHashMap
import java.util.concurrent.ConcurrentHashMap

// The maps of `PlatformMaps.kt` on the JVM.

internal actual fun <K, V> identityMapOf(expectedSize: Int): MutableMap<K, V> =
    IdentityHashMap(expectedSize)

internal actual fun <K, V : Any> threadSafeMapOf(): MutableMap<K, V> = ConcurrentHashMap()
