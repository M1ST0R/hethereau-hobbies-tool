package com.m1stor.hhtmobile.capture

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
