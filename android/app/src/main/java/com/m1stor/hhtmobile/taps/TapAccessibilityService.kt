package com.m1stor.hhtmobile.taps

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ComponentName
import android.content.Context
import android.graphics.Path
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.WindowInsets
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import kotlin.math.abs
import kotlin.math.roundToInt

class TapAccessibilityService : AccessibilityService() {
    companion object {
        private const val TAP_DURATION_MS = 110L
        private const val INTER_TAP_DELAY_MS = 600L
        private const val MAX_ASPECT_DELTA = 0.12f

        @Volatile
        private var activeService: TapAccessibilityService? = null

        fun isEnabled(context: Context): Boolean {
            val expected = ComponentName(context, TapAccessibilityService::class.java)
                .flattenToString()
            val enabled = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ).orEmpty()
            return enabled.split(':').any { it.equals(expected, ignoreCase = true) }
        }

        fun isConnected(): Boolean = activeService != null

        fun isRunning(): Boolean = activeService?.sequenceRunning == true

        fun runPoints(
            points: List<TapPoint>,
            screenWidth: Int,
            screenHeight: Int,
            onFinished: (success: Boolean, message: String) -> Unit
        ): Boolean {
            val service = activeService ?: return false
            return service.startSequence(points, screenWidth, screenHeight, onFinished)
        }

        fun stopPoints(): Boolean {
            val service = activeService ?: return false
            if (!service.sequenceRunning) return false
            service.finishSequence(false, "Stopped by user")
            return true
        }
    }

    private val handler = Handler(Looper.getMainLooper())

    @Volatile
    private var sequenceRunning = false

    private var sequencePoints: List<TapPoint> = emptyList()
    private var sequenceIndex = 0
    private var screenWidth = 0
    private var screenHeight = 0
    private var sequenceToken = 0
    private var lastDispatchedX = -1
    private var lastDispatchedY = -1
    private var lastDispatchAdjustedForSystemBars = false
    private var completion: ((Boolean, String) -> Unit)? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        activeService = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // HHT does not inspect other apps' UI or accessibility node contents.
    }

    override fun onInterrupt() {
        if (sequenceRunning) finishSequence(false, "Interrupted by Android")
    }

    override fun onDestroy() {
        if (activeService === this) activeService = null
        if (sequenceRunning) finishSequence(false, "Accessibility service stopped")
        super.onDestroy()
    }

    private fun startSequence(
        points: List<TapPoint>,
        width: Int,
        height: Int,
        onFinished: (success: Boolean, message: String) -> Unit
    ): Boolean {
        if (sequenceRunning || points.isEmpty() || width <= 0 || height <= 0) return false
        if (points.any { !it.xRatio.isFinite() || !it.yRatio.isFinite() || it.xRatio !in 0f..1f || it.yRatio !in 0f..1f || !it.aspectRatio.isFinite() || it.aspectRatio <= 0f }) return false

        val currentAspect = width.toFloat() / height.toFloat()
        if (points.any { abs(it.aspectRatio - currentAspect) > MAX_ASPECT_DELTA }) {
            handler.post { onFinished(false, "Screen orientation changed. Re-add the points.") }
            return true
        }

        sequencePoints = points.toList()
        sequenceIndex = 0
        screenWidth = width
        screenHeight = height
        lastDispatchedX = -1
        lastDispatchedY = -1
        lastDispatchAdjustedForSystemBars = false
        completion = onFinished
        sequenceRunning = true
        sequenceToken += 1
        dispatchNext(sequenceToken)
        return true
    }

    private fun dispatchNext(token: Int) {
        if (!sequenceRunning || token != sequenceToken) return

        if (sequenceIndex >= sequencePoints.size) {
            finishSequence(true, "Completed ${sequencePoints.size} taps")
            return
        }

        val point = sequencePoints[sequenceIndex]
        val (x, y, adjusted) = resolveGesturePosition(point)
        lastDispatchedX = x
        lastDispatchedY = y
        lastDispatchAdjustedForSystemBars = lastDispatchAdjustedForSystemBars || adjusted
        val path = Path().apply { moveTo(x.toFloat(), y.toFloat()) }
        val stroke = GestureDescription.StrokeDescription(path, 0, TAP_DURATION_MS)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()

        try {
            val accepted = dispatchGesture(
                gesture,
                object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        if (!sequenceRunning || token != sequenceToken) return
                        sequenceIndex += 1
                        handler.postDelayed({ dispatchNext(token) }, INTER_TAP_DELAY_MS)
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        if (sequenceRunning && token == sequenceToken) {
                            finishSequence(false, "Tap ${sequenceIndex + 1} was cancelled")
                        }
                    }
                },
                handler
            )
            if (!accepted && sequenceRunning && token == sequenceToken) {
                finishSequence(false, "Android rejected tap ${sequenceIndex + 1}")
            }
        } catch (error: Exception) {
            if (sequenceRunning && token == sequenceToken) {
                finishSequence(false, "Gesture error: ${error.javaClass.simpleName}")
            }
        }
    }

    /**
     * Accessibility gestures are sent in display coordinates. On landscape
     * phones the navigation area may be on the left/right edge, not the bottom.
     * Keep taps out of currently visible navigation/mandatory gesture insets.
     */
    private fun resolveGesturePosition(point: TapPoint): Triple<Int, Int, Boolean> {
        val rawX = (point.xRatio * screenWidth).roundToInt().coerceIn(1, screenWidth - 2)
        val rawY = (point.yRatio * screenHeight).roundToInt().coerceIn(1, screenHeight - 2)

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return Triple(rawX, rawY, false)
        }

        return try {
            val windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
            val windowInsets = windowManager.currentWindowMetrics.windowInsets
            val nav = windowInsets.getInsets(WindowInsets.Type.navigationBars())
            val mandatory = windowInsets.getInsets(WindowInsets.Type.mandatorySystemGestures())
            val density = resources.displayMetrics.density
            val edgePadding = (4f * density).roundToInt()

            val safeLeft = maxOf(nav.left, mandatory.left) + edgePadding
            val safeTop = maxOf(nav.top, mandatory.top) + edgePadding
            val safeRight = screenWidth - maxOf(nav.right, mandatory.right) - edgePadding - 1
            val safeBottom = screenHeight - maxOf(nav.bottom, mandatory.bottom) - edgePadding - 1

            val minX = safeLeft.coerceAtMost(screenWidth - 2)
            val maxX = safeRight.coerceAtLeast(minX)
            val minY = safeTop.coerceAtMost(screenHeight - 2)
            val maxY = safeBottom.coerceAtLeast(minY)

            val x = rawX.coerceIn(minX, maxX)
            val y = rawY.coerceIn(minY, maxY)
            Triple(x, y, x != rawX || y != rawY)
        } catch (_: Exception) {
            Triple(rawX, rawY, false)
        }
    }

    private fun finishSequence(success: Boolean, message: String) {
        if (!sequenceRunning && completion == null) return
        sequenceRunning = false
        sequenceToken += 1
        sequencePoints = emptyList()
        sequenceIndex = 0
        val callback = completion
        completion = null
        val coordinateSuffix = if (lastDispatchedX >= 0 && lastDispatchedY >= 0) {
            val adjusted = if (lastDispatchAdjustedForSystemBars) " · system-edge adjusted" else ""
            " · last tap ($lastDispatchedX, $lastDispatchedY)$adjusted"
        } else {
            ""
        }
        handler.post { callback?.invoke(success, message + coordinateSuffix) }
    }
}
