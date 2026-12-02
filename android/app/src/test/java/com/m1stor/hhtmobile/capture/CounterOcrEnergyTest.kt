package com.m1stor.hhtmobile.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CounterOcrEnergyTest {
    @Test
    fun parsesPlainEnergyRatio() {
        assertEquals(
            CounterOcr.CounterValue(292, 700),
            CounterOcr.parseEnergy("292/700")
        )
    }

    @Test
    fun parsesRatioWithSpacesAndGroupingSeparators() {
        assertEquals(
            CounterOcr.CounterValue(1_250, 2_000),
            CounterOcr.parseEnergy("1 250 / 2 000")
        )
    }

    @Test
    fun rejectsNumeratorAboveMaximum() {
        assertNull(CounterOcr.parseEnergy("710/700"))
    }

    @Test
    fun rejectsDenominatorOnlyAndLoneNumbers() {
        assertNull(CounterOcr.parseEnergy("700"))
        assertNull(CounterOcr.parseEnergy("292"))
    }

    @Test
    fun rejectsConflictingRatiosInTheSameCrop() {
        assertNull(CounterOcr.parseEnergy("292/700 18/24"))
    }

    @Test
    fun acceptsRepeatedIdenticalRatioButNotAmbiguousValues() {
        assertEquals(
            CounterOcr.CounterValue(292, 700),
            CounterOcr.parseEnergy("292/700 292/700")
        )
        assertNull(CounterOcr.parseEnergy("292/700 293/700"))
    }
}
