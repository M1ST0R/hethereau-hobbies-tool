package com.m1stor.hhtmobile.capture

/**
 * Android-specific energy guard shared by the cycle state machine and its tests.
 * A cycle may start with any positive confirmed energy; only zero blocks another run.
 * The desktop energy reserve is intentionally not applied to the Android prototype.
 */
object ClickerCyclePolicy {
    const val MINIMUM_ENERGY_PER_CYCLE = 1

    fun hasEnoughEnergy(current: Int, maximum: Int): Boolean {
        if (maximum <= 0 || current !in 0..maximum) return false
        return current >= MINIMUM_ENERGY_PER_CYCLE
    }
}
