package fixture.provider

import xdl.annotations.StableContract

class Registry @StableContract constructor(val name: String) {
    @StableContract
    var counter: Int = 0

    @StableContract
    @JvmField
    val tag: String = "t"

    @StableContract
    fun lookup(key: String, limit: Int = 10): List<String>? = if (limit > 0) listOf(key) else null

    fun unannotated(): Int = 1

    @StableContract
    fun neverCalled(): Unit = Unit

    companion object {
        @StableContract
        fun create(): Registry = Registry("r")

        @StableContract
        const val VERSION: String = "1.0"

        const val DEPTH: Int = 8
    }
}
