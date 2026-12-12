package fixture.consumer

import fixture.provider.Factory
import fixture.provider.LIMIT
import fixture.provider.Names
import fixture.provider.Outer
import fixture.provider.Overloaded
import fixture.provider.Registry
import fixture.provider.topLevel
import fixture.unpublished.Helper

class Use {
    fun all(registry: Registry): List<Any?> {
        registry.counter = registry.counter + 1
        val names: Names = listOf(registry.tag, Registry.VERSION)
        return listOf(
            Registry.create(),
            Registry("x"),
            registry.lookup("k"),
            topLevel(1),
            LIMIT,
            names,
            Outer().outerFun(),
            Outer.Inner().innerFun(),
            Helper().help(),
            registry.unannotated(),
            Factory.create(),
            Overloaded("k").lookup("k"),
        )
    }
}
