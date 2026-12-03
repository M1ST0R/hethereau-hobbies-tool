package com.m1stor.hhtmobile.taps

import android.content.Context
import android.util.DisplayMetrics
import android.view.WindowManager
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs

/**
 * Named coordinates used by the Owner Selection flow.
 * The visible in-game Exit/ESC button is a coordinate endpoint. Android system Back remains separate.
 *
 * Built-in coordinates are shipped in assets/tap_profiles.json. User calibration is stored separately
 * and takes precedence over the built-in profile.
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
    private const val PROFILE_ASSET = "tap_profiles.json"
    private const val PROFILE_SCHEMA_VERSION = 1

    private data class BuiltInProfile(
        val id: String,
        val name: String,
        val points: Map<TapEndpoint, TapPoint>
    )

    /**
     * Load saved user coordinates first. If none exist, use a built-in profile that
     * matches the current full-display aspect ratio. Unsupported layouts stay empty.
     */
    fun load(context: Context): Map<TapEndpoint, TapPoint> {
        val metrics = currentDisplayMetrics(context) ?: return loadSavedPoints(context)
        return load(context, metrics.widthPixels, metrics.heightPixels)
    }

    /**
     * Explicit dimensions are exposed for the point editor and deterministic tests.
     * Coordinates are normalized and dispatched in full-display pixel space.
     */
    fun load(context: Context, screenWidth: Int, screenHeight: Int): Map<TapEndpoint, TapPoint> {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (prefs.getInt(KEY_COORDINATE_VERSION, 0) != COORDINATE_VERSION) {
            // Previous builds could add the overlay window origin to a tap coordinate.
            // Do not execute potentially shifted saved endpoints.
            prefs.edit()
                .remove(KEY_POINTS)
                .putInt(KEY_COORDINATE_VERSION, COORDINATE_VERSION)
                .apply()
        }

        val saved = loadSavedPoints(context)
        if (saved.isNotEmpty()) return saved

        return loadBuiltInProfile(context, screenWidth, screenHeight)
    }

    fun loadBuiltInProfile(
        context: Context,
        screenWidth: Int,
        screenHeight: Int
    ): Map<TapEndpoint, TapPoint> =
        findBuiltInProfile(context, screenWidth, screenHeight)?.points.orEmpty()

    fun profileLabel(context: Context): String? {
        val metrics = currentDisplayMetrics(context) ?: return null
        return findBuiltInProfile(context, metrics.widthPixels, metrics.heightPixels)?.name
    }

    fun isUsingBuiltInProfile(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (prefs.contains(KEY_POINTS)) return false
        return profileLabel(context) != null
    }

    /**
     * Persist only user-edited coordinates. An empty map removes the override so
     * the matching built-in profile becomes active again.
     */
    fun save(context: Context, points: Map<TapEndpoint, TapPoint>) {
        if (points.isEmpty()) {
            resetToBuiltIn(context)
            return
        }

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

    fun resetToBuiltIn(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY_POINTS)
            .putInt(KEY_COORDINATE_VERSION, COORDINATE_VERSION)
            .apply()
    }

    private fun loadSavedPoints(context: Context): Map<TapEndpoint, TapPoint> {
        val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_POINTS, null) ?: return emptyMap()

        return try {
            val json = JSONArray(raw)
            val points = linkedMapOf<TapEndpoint, TapPoint>()
            // Legacy anonymous maps used the established order Shop, Hammer, Claim.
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

    private fun findBuiltInProfile(
        context: Context,
        screenWidth: Int,
        screenHeight: Int
    ): BuiltInProfile? {
        if (screenWidth <= 0 || screenHeight <= 0 || screenWidth <= screenHeight) return null

        return try {
            val root = context.assets.open(PROFILE_ASSET).bufferedReader(Charsets.UTF_8).use {
                JSONObject(it.readText())
            }
            if (root.optInt("schemaVersion", -1) != PROFILE_SCHEMA_VERSION) return null

            val currentAspect = screenWidth.toFloat() / screenHeight.toFloat()
            val profiles = root.optJSONArray("profiles") ?: return null
            for (index in 0 until profiles.length()) {
                val profile = profiles.optJSONObject(index) ?: continue
                val match = profile.optJSONObject("match") ?: continue
                if (!match.optString("orientation").equals("landscape", ignoreCase = true)) continue

                val targetAspect = match.optDouble("aspectRatio", Double.NaN).toFloat()
                val tolerance = match.optDouble("aspectTolerance", 0.0).toFloat()
                if (!targetAspect.isFinite() || !tolerance.isFinite() ||
                    abs(currentAspect - targetAspect) > tolerance
                ) continue

                val pointArray = profile.optJSONArray("points") ?: continue
                val points = linkedMapOf<TapEndpoint, TapPoint>()
                for (pointIndex in 0 until pointArray.length()) {
                    val item = pointArray.optJSONObject(pointIndex) ?: continue
                    val endpoint = TapEndpoint.fromId(item.optString("endpoint", "")) ?: continue
                    val x = item.optDouble("x", Double.NaN).toFloat()
                    val y = item.optDouble("y", Double.NaN).toFloat()
                    if (x.isFinite() && y.isFinite() && x in 0f..1f && y in 0f..1f) {
                        points[endpoint] = TapPoint(endpoint, x, y, currentAspect)
                    }
                }
                if (points.keys.containsAll(TapEndpoint.required)) {
                    return BuiltInProfile(
                        id = profile.optString("id", "unnamed"),
                        name = profile.optString("name", "Built-in NTE profile"),
                        points = points
                    )
                }
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    private fun currentDisplayMetrics(context: Context): DisplayMetrics? {
        val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
            ?: return null
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        windowManager.defaultDisplay.getRealMetrics(metrics)
        return metrics.takeIf { it.widthPixels > 0 && it.heightPixels > 0 }
    }
}
