package com.m1stor.hhtmobile.capture

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClickerCyclePolicyTest {
    @Test
    fun acceptsOneEnergy() {
        assertTrue(ClickerCyclePolicy.hasEnoughEnergy(1, 700))
    }

    @Test
    fun acceptsTwoEnergy() {
        assertTrue(ClickerCyclePolicy.hasEnoughEnergy(2, 700))
    }

    @Test
    fun rejectsZeroEnergy() {
        assertFalse(ClickerCyclePolicy.hasEnoughEnergy(0, 700))
    }

    @Test
    fun rejectsInvalidCounters() {
        assertFalse(ClickerCyclePolicy.hasEnoughEnergy(-1, 700))
        assertFalse(ClickerCyclePolicy.hasEnoughEnergy(701, 700))
        assertFalse(ClickerCyclePolicy.hasEnoughEnergy(50, 0))
    }
}
