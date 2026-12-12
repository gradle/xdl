package fixture.consumer

import fixture.provider.Registry

class Globs {
    fun patterns(): List<Any> = listOf("**/*.gradle.xdl", Registry.DEPTH, "*/")
}
