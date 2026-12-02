package com.m1stor.hhtmobile.taps

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityEvent
import com.m1stor.hhtmobile.AppActions
import kotlin.math.abs
import kotlin.math.roundToInt

class TapAccessibilityService : AccessibilityService() {
    companion object {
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
        // TapPoint is calibrated in full-display pixels. GestureDescription
        // also uses screen pixels, so dispatch the exact saved position.
        // Never clamp to navigation/gesture insets: that moves a valid tap
        // away from the actual game button.
        val x = (point.xRatio * screenWidth).roundToInt().coerceIn(0, screenWidth - 1)
        val y = (point.yRatio * screenHeight).roundToInt().coerceIn(0, screenHeight - 1)
        lastDispatchedX = x
        lastDispatchedY = y
        val path = Path().apply { moveTo(x.toFloat(), y.toFloat()) }
        // Follow Android CTS and the platform's own tap example: a normal
        // injected tap lasts exactly the device-configured tap timeout.
        val stroke = GestureDescription.StrokeDescription(
            path,
            0,
            ViewConfiguration.getTapTimeout().toLong()
        )
        val gesture = GestureDescription.Builder().addStroke(stroke).build()

        try {
            val accepted = dispatchGesture(
                gesture,
                object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        if (!sequenceRunning || token != sequenceToken) return
                        // Do not create a SAW overlay between taps. On Android 12+
                        // an untrusted overlay can block subsequent injected input.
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

    private fun finishSequence(success: Boolean, message: String) {
        if (!sequenceRunning && completion == null) return
        sequenceRunning = false
        sequenceToken += 1
        sequencePoints = emptyList()
        sequenceIndex = 0
        val callback = completion
        completion = null
        // Publish only the final attempted point, after the complete sequence.
        // The overlay can then show diagnostics without covering later taps.
        if (lastDispatchedX >= 0 && lastDispatchedY >= 0) {
            sendBroadcast(
                Intent(AppActions.ACTION_TAP_DEBUG_POSITION)
                    .setPackage(packageName)
                    .putExtra(AppActions.EXTRA_TAP_DEBUG_X, lastDispatchedX)
                    .putExtra(AppActions.EXTRA_TAP_DEBUG_Y, lastDispatchedY)
            )
        }
        val coordinateSuffix = if (lastDispatchedX >= 0 && lastDispatchedY >= 0) {
            " · exact display pixel ($lastDispatchedX, $lastDispatchedY) of ${screenWidth}×${screenHeight}"
        } else {
            ""
        }
        handler.post { callback?.invoke(success, message + coordinateSuffix) }
    }
}
