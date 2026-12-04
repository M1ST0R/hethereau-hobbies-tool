package com.m1stor.hhtmobile.capture

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClickerCyclePolicyTest {
    @Test
    fun acceptsExactlyMinimumEnergy() {
        assertTrue(ClickerCyclePolicy.hasEnoughEnergy(32, 700))
    }

    @Test
    fun rejectsEnergyBelowMinimum() {
        assertFalse(ClickerCyclePolicy.hasEnoughEnergy(31, 700))
    }

    @Test
    fun rejectsInvalidCounters() {
        assertFalse(ClickerCyclePolicy.hasEnoughEnergy(-1, 700))
        assertFalse(ClickerCyclePolicy.hasEnoughEnergy(701, 700))
        assertFalse(ClickerCyclePolicy.hasEnoughEnergy(50, 0))
    }
}
