package com.m1stor.hhtmobile.capture

/**
 * Accepts an income update only when it is a valid, sufficiently confident,
 * monotonic increase against the last accepted reading.
 *
 * Equal/lower values and a changed maximum are treated as transient OCR or
 * animation states by the caller; they are not proof that the Hammer tap failed.
 */
object ClickerIncomePolicy {
    fun isProgress(
        previous: CounterOcr.CounterValue?,
        current: CounterOcr.CounterValue?,
        confidence: Int,
        minimumConfidence: Int = 8
    ): Boolean {
        if (previous == null || current == null) return false
        if (confidence < minimumConfidence) return false
        if (current.maximum != previous.maximum) return false
        return current.current > previous.current
    }
}
