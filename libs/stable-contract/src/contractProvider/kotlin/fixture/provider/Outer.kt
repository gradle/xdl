package fixture.provider

import xdl.annotations.StableContract

@StableContract
class Outer {
    fun outerFun(): Int = 1

    class Inner {
        fun innerFun(): Int = 2
    }
}

@StableContract
data class Circle(val radius: Double)
