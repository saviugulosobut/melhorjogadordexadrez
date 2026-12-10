package com.example.chessoverlay

import org.junit.Assert.assertEquals
import org.junit.Test

class EngineConfigTest {
    @Test fun smoothProfileCapsResourcesWithoutChangingSearchSettings() {
        val deep = EngineConfig(5, 128, 3, 30000, 0, 0, 0, 1080, earlyStop = false)
        val smooth = deep.smooth(8)
        assertEquals(deep.copy(threads = 2, hashMb = 64), smooth)
        assertEquals(deep.copy(threads = 1, hashMb = 64), deep.smooth(2))
    }

    @Test fun smoothProfileDoesNotIncreaseResources() {
        val light = EngineConfig(1, 32, 1, 2500, 500, 14, 3, 540)
        assertEquals(light, light.smooth(8))
        assertEquals(light, light.smooth(1))
    }
}
