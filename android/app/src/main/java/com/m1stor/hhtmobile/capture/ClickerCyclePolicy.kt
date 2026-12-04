package com.m1stor.hhtmobile.capture

/**
 * Energy guard shared by the Android cycle state machine and its unit tests.
 * Desktop HHT reserves 24 energy for claiming and up to 8 for opening a cycle.
 */
object ClickerCyclePolicy {
    const val MINIMUM_ENERGY_PER_CYCLE = 32

    fun hasEnoughEnergy(current: Int, maximum: Int): Boolean {
        if (maximum <= 0 || current !in 0..maximum) return false
        return current >= MINIMUM_ENERGY_PER_CYCLE
    }
}
