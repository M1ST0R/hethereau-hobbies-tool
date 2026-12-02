package com.m1stor.hhtmobile.taps

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Named coordinates used by the Owner Selection flow.
 * The visible in-game Exit/ESC button is a coordinate endpoint. Android system Back remains separate.
 */
enum class TapEndpoint(
    val id: String,
    val labelRu: String,
    val labelEn: String,
    val shortLabel: String
) {
    SHOP("shop", "Магазин", "Open shop", "1"),
    HAMMER("hammer", "Молоток", "Hammer", "2"),
    EXIT("exit", "Выход (ESC)", "Exit button", "3"),
    CLAIM("claim", "Получить", "Claim reward", "4");

    companion object {
        val required: List<TapEndpoint> = listOf(SHOP, HAMMER, EXIT, CLAIM)

        fun fromId(id: String): TapEndpoint? =
            values().firstOrNull { it.id == id }
    }

    fun label(english: Boolean): String = if (english) labelEn else labelRu
}

data class TapPoint(
    val endpoint: TapEndpoint,
    val xRatio: Float,
    val yRatio: Float,
    val aspectRatio: Float
)

object TapPointStore {
    private const val PREFS_NAME = "hht_mobile"
    private const val KEY_POINTS = "tap_points_json"
    private const val KEY_COORDINATE_VERSION = "tap_coordinate_version"
    private const val COORDINATE_VERSION = 4

    /**
     * Load the named endpoint map. A coordinate-version change invalidates
     * prior calibrations because earlier builds mixed raw display and local
     * overlay-window coordinates.
     *
     * Older builds stored an anonymous ordered list. Migrate its first three
     * entries in the established HHT order: Shop, Hammer, Claim reward.
     */
    fun load(context: Context): Map<TapEndpoint, TapPoint> {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (prefs.getInt(KEY_COORDINATE_VERSION, 0) != COORDINATE_VERSION) {
            // Previous builds could add the overlay window origin to a tap
            // coordinate. Do not execute potentially shifted saved endpoints.
            prefs.edit()
                .remove(KEY_POINTS)
                .putInt(KEY_COORDINATE_VERSION, COORDINATE_VERSION)
                .apply()
            return emptyMap()
        }

        val raw = prefs.getString(KEY_POINTS, null) ?: return emptyMap()

        return try {
            val json = JSONArray(raw)
            val points = linkedMapOf<TapEndpoint, TapPoint>()
            // Older anonymous profiles used the order Shop, Hammer, Claim.
            // Keep that mapping when adding the new Exit endpoint.
            val legacyOrder = listOf(TapEndpoint.SHOP, TapEndpoint.HAMMER, TapEndpoint.CLAIM)
            var legacyIndex = 0
            for (index in 0 until json.length()) {
                val item = json.optJSONObject(index) ?: continue
                val endpointId = item.optString("endpoint", "")
                val endpoint = if (endpointId.isBlank()) {
                    legacyOrder.getOrNull(legacyIndex++)
                } else {
                    TapEndpoint.fromId(endpointId)
                } ?: continue
                val x = item.optDouble("x", Double.NaN).toFloat()
                val y = item.optDouble("y", Double.NaN).toFloat()
                val aspect = item.optDouble("aspect", Double.NaN).toFloat()
                if (x.isFinite() && y.isFinite() && aspect.isFinite() &&
                    x in 0f..1f && y in 0f..1f && aspect > 0f
                ) {
                    points[endpoint] = TapPoint(endpoint, x, y, aspect)
                }
            }
            points
        } catch (_: Exception) {
            emptyMap()
        }
    }

    fun save(context: Context, points: Map<TapEndpoint, TapPoint>) {
        val json = JSONArray()
        TapEndpoint.required.forEach { endpoint ->
            val point = points[endpoint] ?: return@forEach
            json.put(
                JSONObject()
                    .put("endpoint", endpoint.id)
                    .put("x", point.xRatio.toDouble())
                    .put("y", point.yRatio.toDouble())
                    .put("aspect", point.aspectRatio.toDouble())
            )
        }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_COORDINATE_VERSION, COORDINATE_VERSION)
            .putString(KEY_POINTS, json.toString())
            .apply()
    }
}
