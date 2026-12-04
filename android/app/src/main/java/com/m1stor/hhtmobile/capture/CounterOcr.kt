package com.m1stor.hhtmobile.capture

/**
 * Extracts the income counter from a cropped game HUD region.
 *
 * The caller is responsible for cropping the screen to the income row first.
 * This prevents unrelated ratios elsewhere in the game from being considered.
 */
object CounterOcr {
    data class CounterValue(val current: Int, val maximum: Int)

    private val strictRatioPattern = Regex(
        """(?<![\d/])(\d[\d\s,.'’]{0,10})\s*/\s*(\d[\d\s,.'’]{0,10})(?![\d/])"""
    )

    /**
     * Energy is read only from its dedicated event-menu crop. Require a full
     * current/maximum ratio; never infer a maximum from an ambiguous lone number.
     * Multiple different ratios in the same crop are rejected as ambiguous.
     */
    fun parseEnergy(text: String): CounterValue? {
        val candidates = strictRatioPattern.findAll(text).mapNotNull { match ->
            val current = match.groupValues[1].filter(Char::isDigit).toIntOrNull()
            val maximum = match.groupValues[2].filter(Char::isDigit).toIntOrNull()
            if (current == null || maximum == null ||
                maximum !in 1..100_000 || current !in 0..maximum
            ) null else CounterValue(current, maximum)
        }.distinct().toList()

        return candidates.singleOrNull()
    }

    private val incomePattern = Regex(
        """(?<![\d/])(\d[\d\s,.'’]{0,12})\s*/\s*(\d[\d\s,.'’]{0,12})(?![\d/])"""
    )

    fun parseIncome(text: String): CounterValue? {
        val match = incomePattern.find(text) ?: return null
        val current = match.groupValues[1].filter(Char::isDigit).toIntOrNull()
        val maximum = match.groupValues[2].filter(Char::isDigit).toIntOrNull()
        if (current == null || maximum == null || maximum !in 1..10_000_000) {
            return null
        }

        // Income may legitimately overshoot the static target between game
        // updates/hammer animations. The desktop OCR accepts plausible
        // overshoots; rejecting current > maximum here made the mobile clicker
        // lose the completion signal at values such as 2,101/2,100.
        val upperPlausible = maxOf(maximum.toLong() * 3L, maximum.toLong() + 1_000L)
        if (current.toLong() !in 0L..upperPlausible) return null
        return CounterValue(current, maximum)
    }

    /**
     * A sudden large drop with the same target is often a truncated OCR
     * numerator (for example 2,270 being read as 270), not real game progress.
     * The caller can then retry using separate yellow/white digit masks.
     */
    fun isSuspiciousRegression(
        previous: CounterValue?,
        current: CounterValue?
    ): Boolean {
        if (previous == null || current == null) return false
        if (previous.maximum != current.maximum) return false
        val tolerance = maxOf(10, (previous.maximum * 0.02f).toInt())
        return current.current + tolerance < previous.current
    }

    fun formatIncome(text: String, english: Boolean = false): String {
        val value = parseIncome(text)
        if (value == null) {
            val recognized = text.replace(Regex("""\s+"""), " ").trim().take(70)
            return if (recognized.isBlank()) {
                if (english) "Income not found" else "Доход не найден"
            } else {
                if (english) "Income not recognized: $recognized"
                else "Не удалось распознать доход: $recognized"
            }
        }

        return "${value.current}/${value.maximum}"
    }
}
