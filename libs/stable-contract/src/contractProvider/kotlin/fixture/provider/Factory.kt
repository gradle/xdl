package fixture.provider

import xdl.annotations.StableContract

class Factory {
    @StableContract
    companion object {
        fun create(): Factory = Factory()
    }
}
