package com.m1stor.hhtmobile.capture

import kotlin.math.abs

/**
 * Rejects impossible/non-monotonic OCR updates while allowing corroborated
 * low-confidence readings. This mirrors the desktop's paired-frame policy:
 * two nearby readings with the same static target are reconciled by keeping
 * the larger numerator (passive income may move during scanning).
 */
object ClickerIncomePolicy {
    fun areConsistent(
        first: CounterOcr.CounterValue?,
        second: CounterOcr.CounterValue?,
        tolerance: Int = 0
    ): Boolean {
        if (first == null || second == null) return false
        if (first.maximum != second.maximum) return false
        val allowedDifference = maxOf(
            6,
            (first.maximum * 0.01f).toInt(),
            tolerance
        )
        return abs(first.current - second.current) <= allowedDifference
    }

    fun reconcile(
        first: CounterOcr.CounterValue?,
        second: CounterOcr.CounterValue?
    ): CounterOcr.CounterValue? {
        if (!areConsistent(first, second)) return null
        first ?: return null
        second ?: return null
        return if (first.current >= second.current) first else second
    }

    fun isProgress(
        previous: CounterOcr.CounterValue?,
        current: CounterOcr.CounterValue?,
        confidence: Int,
        minimumConfidence: Int = 8,
        lowConfidenceConfirmed: Boolean = false
    ): Boolean {
        if (previous == null || current == null) return false
        if (confidence < minimumConfidence && !lowConfidenceConfirmed) return false
        if (current.maximum != previous.maximum) return false
        return current.current > previous.current
    }
}
