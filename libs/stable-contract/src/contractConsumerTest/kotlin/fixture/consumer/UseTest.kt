package fixture.consumer

import fixture.provider.Circle

class UseTest {
    fun circle(): Double = Circle(1.0).radius
}
