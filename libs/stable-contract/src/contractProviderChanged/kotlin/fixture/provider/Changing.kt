package fixture.provider

import xdl.annotations.StableContract

@StableContract
sealed interface Kind

@StableContract
data object KindA : Kind

@StableContract
data object KindB : Kind

@StableContract
fun nullability(): String? = null

@StableContract
fun typeArgument(): List<Int> = emptyList()
