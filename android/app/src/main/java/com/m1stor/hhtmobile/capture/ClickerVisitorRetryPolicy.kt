package com.m1stor.hhtmobile.capture

/**
 * Retry pacing for intermittent customer availability in Owner Selection.
 *
 * The Android Accessibility service intentionally does not inspect another
 * app's accessibility tree. Income change is therefore the observable signal:
 * if a complete Hammer batch produces no confirmed increase, wait briefly and
 * retry later in case the next visitor has arrived.
 */
object ClickerVisitorRetryPolicy {
    const val MAX_NO_PROGRESS_RETRIES = 12
    const val RETRY_HAMMER_BATCH_SIZE = 3

    fun retryDelayMs(retry: Int): Long {
        require(retry in 1..MAX_NO_PROGRESS_RETRIES) {
            "retry must be between 1 and $MAX_NO_PROGRESS_RETRIES"
        }
        return when (retry) {
            in 1..3 -> 1_000L
            in 4..8 -> 1_500L
            else -> 2_000L
        }
    }
}
