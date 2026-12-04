package com.m1stor.hhtmobile.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClickerIncomePolicyTest {
    private val baseline = CounterOcr.CounterValue(120, 2_100)

    @Test
    fun acceptsMonotonicIncreaseWithSameMaximum() {
        assertTrue(
            ClickerIncomePolicy.isProgress(
                previous = baseline,
                current = CounterOcr.CounterValue(140, 2_100),
                confidence = 11
            )
        )
    }

    @Test
    fun rejectsUnchangedIncomeSoCallerCanRetry() {
        assertFalse(
            ClickerIncomePolicy.isProgress(
                previous = baseline,
                current = baseline,
                confidence = 95
            )
        )
    }

    @Test
    fun rejectsLowerIncomeSoCallerCanRetry() {
        assertFalse(
            ClickerIncomePolicy.isProgress(
                previous = baseline,
                current = CounterOcr.CounterValue(110, 2_100),
                confidence = 95
            )
        )
    }

    @Test
    fun rejectsChangedMaximumSoCallerCanRetry() {
        assertFalse(
            ClickerIncomePolicy.isProgress(
                previous = baseline,
                current = CounterOcr.CounterValue(140, 2_000),
                confidence = 95
            )
        )
    }

    @Test
    fun rejectsLowConfidenceReading() {
        assertFalse(
            ClickerIncomePolicy.isProgress(
                previous = baseline,
                current = CounterOcr.CounterValue(140, 2_100),
                confidence = 7
            )
        )
    }


    @Test
    fun acceptsCorroboratedLowConfidenceProgress() {
        val first = CounterOcr.CounterValue(2_003, 2_100)
        val second = CounterOcr.CounterValue(2_008, 2_100)
        assertTrue(ClickerIncomePolicy.areConsistent(first, second))
        val reconciled = ClickerIncomePolicy.reconcile(first, second)
        assertEquals(CounterOcr.CounterValue(2_008, 2_100), reconciled)
        assertTrue(
            ClickerIncomePolicy.isProgress(
                previous = CounterOcr.CounterValue(1_990, 2_100),
                current = reconciled,
                confidence = 4,
                lowConfidenceConfirmed = true
            )
        )
    }

    @Test
    fun rejectsCorroboratedReadingsWithDifferentMaximum() {
        assertFalse(
            ClickerIncomePolicy.areConsistent(
                CounterOcr.CounterValue(1_200, 2_100),
                CounterOcr.CounterValue(1_202, 1_900)
            )
        )
    }

    @Test
    fun rejectsMissingValues() {
        assertFalse(
            ClickerIncomePolicy.isProgress(
                previous = baseline,
                current = null,
                confidence = 95
            )
        )
        assertFalse(
            ClickerIncomePolicy.isProgress(
                previous = null,
                current = CounterOcr.CounterValue(140, 2_100),
                confidence = 95
            )
        )
    }
}
