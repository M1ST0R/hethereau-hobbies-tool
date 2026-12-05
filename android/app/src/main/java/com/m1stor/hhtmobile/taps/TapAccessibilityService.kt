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
        private const val SHOP_TRANSITION_DELAY_MS = 3_000L
        private const val HAMMER_ANIMATION_DELAY_MS = 180L
        private const val EXIT_TRANSITION_DELAY_MS = 2_200L
        private const val CLAIM_SETTLE_DELAY_MS = 800L
        private const val MAX_ASPECT_DELTA = 0.12f
        private const val MAX_GESTURE_ATTEMPTS = 3
        private const val GESTURE_RETRY_DELAY_MS = 300L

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
    private var gestureAttempts = 0
    private var gestureRetryScheduled = false
    private var lastDispatchedX = -1
    private var lastDispatchedY = -1
    private var completion: ((Boolean, String) -> Unit)? = null
    private val completedEndpoints = mutableListOf<TapEndpoint>()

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
        gestureAttempts = 0
        gestureRetryScheduled = false
        screenWidth = width
        screenHeight = height
        lastDispatchedX = -1
        lastDispatchedY = -1
        completedEndpoints.clear()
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
        val currentStep = sequenceIndex + 1
        gestureAttempts += 1
        gestureRetryScheduled = false
        val totalSteps = sequencePoints.size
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
                        gestureAttempts = 0
                        gestureRetryScheduled = false
                        completedEndpoints += point.endpoint
                        sequenceIndex += 1
                        publishStepProgress(point.endpoint, sequenceIndex, totalSteps)
                        handler.postDelayed(
                            { dispatchNext(token) },
                            delayAfter(point.endpoint)
                        )
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        retryCurrentGesture(
                            token = token,
                            currentStep = currentStep,
                            totalSteps = totalSteps,
                            endpoint = point.endpoint,
                            reason = "Android cancelled the gesture"
                        )
                    }
                },
                handler
            )
            if (!accepted && sequenceRunning && token == sequenceToken) {
                retryCurrentGesture(
                    token = token,
                    currentStep = currentStep,
                    totalSteps = totalSteps,
                    endpoint = point.endpoint,
                    reason = "Android rejected the gesture"
                )
            }
        } catch (error: Exception) {
            retryCurrentGesture(
                token = token,
                currentStep = currentStep,
                totalSteps = totalSteps,
                endpoint = point.endpoint,
                reason = "Gesture error: ${error.javaClass.simpleName}"
            )
        }
    }

    /**
     * Retry only gestures that Android explicitly rejects or cancels. A completed
     * gesture is not replayed here; the clicker verifies game progress with OCR.
     */
    private fun retryCurrentGesture(
        token: Int,
        currentStep: Int,
        totalSteps: Int,
        endpoint: TapEndpoint,
        reason: String
    ) {
        if (!sequenceRunning || token != sequenceToken || gestureRetryScheduled) return

        if (gestureAttempts >= MAX_GESTURE_ATTEMPTS) {
            finishSequence(
                false,
                "$reason at step $currentStep/$totalSteps (${endpointLabel(endpoint)}) after $gestureAttempts attempts"
            )
            return
        }

        val nextAttempt = gestureAttempts + 1
        gestureRetryScheduled = true
        val english = getSharedPreferences("hht_mobile", MODE_PRIVATE)
            .getString("lang", "en") != "ru"
        val retryMessage = if (english) {
            "Retrying ${endpointLabel(endpoint)} · attempt $nextAttempt/$MAX_GESTURE_ATTEMPTS"
        } else {
            "Повторяю нажатие «${endpointLabel(endpoint)}» · попытка $nextAttempt/$MAX_GESTURE_ATTEMPTS"
        }
        sendBroadcast(
            Intent(AppActions.ACTION_TAP_SEQUENCE_STATE)
                .setPackage(packageName)
                .putExtra(AppActions.EXTRA_TAP_RUNNING, true)
                .putExtra(AppActions.EXTRA_TAP_STATUS, retryMessage)
        , AppActions.INTERNAL_CONTROL_PERMISSION)
        handler.postDelayed({
            if (!sequenceRunning || token != sequenceToken) return@postDelayed
            gestureRetryScheduled = false
            dispatchNext(token)
        }, GESTURE_RETRY_DELAY_MS)
    }

    private fun endpointLabel(endpoint: TapEndpoint): String {
        val english = getSharedPreferences("hht_mobile", MODE_PRIVATE)
            .getString("lang", "en") != "ru"
        return endpoint.label(english)
    }

    /**
     * Navigation actions change the game screen. Wait for those transitions
     * instead of sending the next endpoint 600 ms after the previous tap.
     */
    private fun delayAfter(endpoint: TapEndpoint): Long = when (endpoint) {
        TapEndpoint.SHOP -> SHOP_TRANSITION_DELAY_MS
        TapEndpoint.HAMMER -> HAMMER_ANIMATION_DELAY_MS
        TapEndpoint.EXIT -> EXIT_TRANSITION_DELAY_MS
        TapEndpoint.CLAIM -> CLAIM_SETTLE_DELAY_MS
    }

    private fun publishStepProgress(endpoint: TapEndpoint, completed: Int, total: Int) {
        val message = "Step $completed/$total completed by Android: ${endpointLabel(endpoint)}"
        sendBroadcast(
            Intent(AppActions.ACTION_TAP_SEQUENCE_STATE)
                .setPackage(packageName)
                .putExtra(AppActions.EXTRA_TAP_RUNNING, true)
                .putExtra(AppActions.EXTRA_TAP_STATUS, message)
        , AppActions.INTERNAL_CONTROL_PERMISSION)
    }

    private fun finishSequence(success: Boolean, message: String) {
        if (!sequenceRunning && completion == null) return
        val completedSummary = if (completedEndpoints.isNotEmpty()) {
            " · completed ${completedEndpoints.size}/${sequencePoints.size}: " +
                completedEndpoints.joinToString(" → ") { endpointLabel(it) }
        } else {
            ""
        }
        sequenceRunning = false
        sequenceToken += 1
        gestureAttempts = 0
        gestureRetryScheduled = false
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
            , AppActions.INTERNAL_CONTROL_PERMISSION)
        }
        val coordinateSuffix = if (lastDispatchedX >= 0 && lastDispatchedY >= 0) {
            " · exact display pixel ($lastDispatchedX, $lastDispatchedY) of ${screenWidth}×${screenHeight}"
        } else {
            ""
        }
        handler.post { callback?.invoke(success, message + completedSummary + coordinateSuffix) }
    }
}
