package fixture.provider

import xdl.annotations.StableContract

@StableContract
sealed interface Kind

@StableContract
data object KindA : Kind

@StableContract
fun nullability(): String = ""

@StableContract
fun typeArgument(): List<String> = emptyList()
