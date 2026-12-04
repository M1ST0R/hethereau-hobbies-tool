package com.m1stor.hhtmobile.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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
    fun parsesEnergyRatioFromTheSuppliedPhoneScreenshot() {
        assertEquals(
            CounterOcr.CounterValue(538, 700),
            CounterOcr.parseEnergy("538/700")
        )
    }

    @Test
    fun parsesIncomeRatioFromTheSuppliedPhoneScreenshot() {
        assertEquals(
            CounterOcr.CounterValue(0, 2_100),
            CounterOcr.parseIncome("0/2100")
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
    fun parsesIncomeRatioWithLeadingLabelAndGroupedMaximum() {
        assertEquals(
            CounterOcr.CounterValue(0, 2_100),
            CounterOcr.parseIncome("Доход 0 / 2 100")
        )
    }

    @Test
    fun acceptsIncomeSlightlyAboveTarget() {
        assertEquals(
            CounterOcr.CounterValue(2_101, 2_100),
            CounterOcr.parseIncome("2 101 / 2 100")
        )
    }

    @Test
    fun acceptsIncomeOvershootAboveTwoThousand() {
        assertEquals(
            CounterOcr.CounterValue(2_303, 1_900),
            CounterOcr.parseIncome("2303/1900")
        )
    }

    @Test
    fun rejectsImplausiblyLargeIncomeOvershoot() {
        assertNull(CounterOcr.parseIncome("9000/2100"))
    }


    @Test
    fun detectsTruncatedNumeratorAsSuspiciousRegression() {
        assertTrue(
            CounterOcr.isSuspiciousRegression(
                CounterOcr.CounterValue(2_270, 1_900),
                CounterOcr.CounterValue(270, 1_900)
            )
        )
    }

    @Test
    fun doesNotFlagSmallIncomeFluctuationAsRegression() {
        assertFalse(
            CounterOcr.isSuspiciousRegression(
                CounterOcr.CounterValue(2_270, 1_900),
                CounterOcr.CounterValue(2_265, 1_900)
            )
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
