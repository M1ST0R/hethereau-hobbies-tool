package com.m1stor.hhtmobile.capture

import org.junit.Assert.assertEquals
import org.junit.Test

class ClickerVisitorRetryPolicyTest {
    @Test
    fun retriesSeveralTimesForTemporaryVisitorAbsence() {
        assertEquals(6, ClickerVisitorRetryPolicy.MAX_NO_PROGRESS_RETRIES)
    }

    @Test
    fun graduallyIncreasesWaitBetweenRetries() {
        assertEquals(1_500L, ClickerVisitorRetryPolicy.retryDelayMs(1))
        assertEquals(1_500L, ClickerVisitorRetryPolicy.retryDelayMs(3))
        assertEquals(2_000L, ClickerVisitorRetryPolicy.retryDelayMs(4))
        assertEquals(2_000L, ClickerVisitorRetryPolicy.retryDelayMs(6))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsRetryNumbersOutsideConfiguredWindow() {
        ClickerVisitorRetryPolicy.retryDelayMs(7)
    }
}
