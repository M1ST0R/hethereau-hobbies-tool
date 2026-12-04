package com.m1stor.hhtmobile.capture

import org.junit.Assert.assertEquals
import org.junit.Test

class ClickerVisitorRetryPolicyTest {
    @Test
    fun retriesSeveralTimesForTemporaryVisitorAbsence() {
        assertEquals(12, ClickerVisitorRetryPolicy.MAX_NO_PROGRESS_RETRIES)
    }

    @Test
    fun graduallyIncreasesWaitBetweenRetries() {
        assertEquals(1_000L, ClickerVisitorRetryPolicy.retryDelayMs(1))
        assertEquals(1_000L, ClickerVisitorRetryPolicy.retryDelayMs(3))
        assertEquals(1_500L, ClickerVisitorRetryPolicy.retryDelayMs(4))
        assertEquals(1_500L, ClickerVisitorRetryPolicy.retryDelayMs(8))
        assertEquals(2_000L, ClickerVisitorRetryPolicy.retryDelayMs(9))
        assertEquals(2_000L, ClickerVisitorRetryPolicy.retryDelayMs(12))
    }

    @Test
    fun retryHammerBatchContainsThreeTaps() {
        assertEquals(3, ClickerVisitorRetryPolicy.RETRY_HAMMER_BATCH_SIZE)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsRetryNumbersOutsideConfiguredWindow() {
        ClickerVisitorRetryPolicy.retryDelayMs(13)
    }
}
