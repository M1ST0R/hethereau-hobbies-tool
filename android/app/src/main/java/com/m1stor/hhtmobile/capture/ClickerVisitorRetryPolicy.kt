package com.m1stor.hhtmobile.capture

/**
 * Back off briefly between Hammer batches when the game has not credited
 * income yet. There is deliberately no retry ceiling: each batch is followed
 * by one fresh OCR read, and the clicker continues until progress is confirmed
 * or the user stops it.
 */
object ClickerVisitorRetryPolicy {
    fun retryDelayMs(retryAttempt: Int): Long {
        require(retryAttempt >= 1) { "retryAttempt must be positive" }
        return when (retryAttempt) {
            1 -> 1_500L
            in 2..3 -> 2_000L
            else -> 3_000L
        }
    }
}
