package com.m1stor.hhtmobile.capture

import org.junit.Assert.assertEquals
import org.junit.Test

class ClickerVisitorRetryPolicyTest {
    @Test
    fun backsOffForRepeatedNoProgressBatchesWithoutALimit() {
        assertEquals(1_500L, ClickerVisitorRetryPolicy.retryDelayMs(1))
        assertEquals(2_000L, ClickerVisitorRetryPolicy.retryDelayMs(2))
        assertEquals(2_000L, ClickerVisitorRetryPolicy.retryDelayMs(3))
        assertEquals(3_000L, ClickerVisitorRetryPolicy.retryDelayMs(4))
        assertEquals(3_000L, ClickerVisitorRetryPolicy.retryDelayMs(100))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsNonPositiveRetryNumbers() {
        ClickerVisitorRetryPolicy.retryDelayMs(0)
    }
}
