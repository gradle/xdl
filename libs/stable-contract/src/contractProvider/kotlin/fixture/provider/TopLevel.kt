package fixture.provider

import xdl.annotations.StableContract

@StableContract
fun topLevel(x: Int, scale: Int = 2, vararg rest: String): Int = x * scale + rest.size

@StableContract
const val LIMIT: Int = 3

@StableContract
typealias Names = List<String>
