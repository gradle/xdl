package fixture.provider

import xdl.annotations.StableContract

class Overloaded @StableContract constructor(val key: String, val limit: Int = 10) {
    constructor() : this("")

    fun lookup(): Int = 0

    @StableContract
    fun lookup(key: String, limit: Int = 10): Int = key.length + limit
}
