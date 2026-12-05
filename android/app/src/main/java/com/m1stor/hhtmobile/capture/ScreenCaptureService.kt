package com.m1stor.hhtmobile.capture

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.SystemClock
import android.util.DisplayMetrics
import android.util.Log
import android.view.WindowManager
import android.content.pm.ServiceInfo
import com.m1stor.hhtmobile.AppActions
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean

class ScreenCaptureService : Service() {
    companion object {
        private const val CHANNEL_ID = "hht_screen_capture"
        private const val NOTIFICATION_ID = 7401
        private const val BACKGROUND_SCAN_INTERVAL_MS = 7_000L
        private const val ENERGY_PROBE_INTERVAL_MS = 1_400L
        private const val ENERGY_MENU_MISSES_TO_EXIT = 3
        // A valid reading at the clicker's acceptance threshold should not
        // trigger a costly contrast + split-digit pass on every OCR cycle.
        private const val CONFIDENCE_RETRY_THRESHOLD = 8
        private const val OCR_OPERATION_TIMEOUT_MS = 8_000L
    }

    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var projectionCallback: MediaProjection.Callback? = null
    private var receiverRegistered = false
    // MediaProjection can switch from full-display capture to a selected app window.
    // Android 14+ reports the real captured-content size through onCapturedContentResize.
    private var requestedCaptureWidth = 0
    private var requestedCaptureHeight = 0
    private var captureWidth = 0
    private var captureHeight = 0
    private var captureDensityDpi = 0

    private lateinit var imageThread: HandlerThread
    private lateinit var imageHandler: Handler
    private val ocrInFlight = AtomicBoolean(false)
    private lateinit var ocrThread: HandlerThread
    private lateinit var ocrHandler: Handler
    // Recognition runs on ocrHandler. The watchdog may call TessBaseAPI.stop()
    // from imageHandler to cancel a native recognition that exceeds its deadline.
    @Volatile private var counterRecognizer: TesseractCounterOcr? = null

    @Volatile private var forceNextFrame = true
    @Volatile private var forceIncomeNextFrame = false
    @Volatile private var forceEnergyNextFrame = false
    @Volatile private var lastOcrAt = 0L
    @Volatile private var lastIncomeValue: CounterOcr.CounterValue? = null

    // Energy is visible in the dedicated event-menu HUD region. Keep the last
    // confirmed value while that region is absent during the challenge/reward.
    @Volatile private var eventMenuEnergyVisible = false
    private var lastEnergyProbeAt = 0L
    private var energyMenuMisses = 0
    private var energyNotFoundPublished = false
    private var lastEnergyOcrText = ""
    private var pendingEnergy: CounterOcr.CounterValue? = null
    private var pendingEnergyMatches = 0
    private var confirmedEnergy: CounterOcr.CounterValue? = null

    private val controlReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                AppActions.ACTION_SCAN_INCOME_NOW -> {
                    forceIncomeNextFrame = true
                    forceEnergyNextFrame = false
                    forceNextFrame = true
                }
                AppActions.ACTION_SCAN_ENERGY_NOW -> {
                    forceEnergyNextFrame = true
                    forceIncomeNextFrame = false
                    forceNextFrame = true
                }
                AppActions.ACTION_STOP_CAPTURE -> stopCapture()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        imageThread = HandlerThread("HHT-Mobile-Capture").apply { start() }
        imageHandler = Handler(imageThread.looper)
        ocrThread = HandlerThread("HHT-Mobile-OCR").apply { start() }
        ocrHandler = Handler(ocrThread.looper)

        val filter = IntentFilter().apply {
            addAction(AppActions.ACTION_SCAN_INCOME_NOW)
            addAction(AppActions.ACTION_SCAN_ENERGY_NOW)
            addAction(AppActions.ACTION_STOP_CAPTURE)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(
                controlReceiver, filter, AppActions.INTERNAL_CONTROL_PERMISSION, null,
                Context.RECEIVER_NOT_EXPORTED
            )
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(controlReceiver, filter, AppActions.INTERNAL_CONTROL_PERMISSION, null)
        }
        receiverRegistered = true

        val stored = getSharedPreferences("hht_mobile", MODE_PRIVATE)
        val current = stored.getInt("energy_current", -1)
        val maximum = stored.getInt("energy_max", -1)
        if (current >= 0 && maximum > 0 && current <= maximum) {
            confirmedEnergy = CounterOcr.CounterValue(current, maximum)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action != AppActions.ACTION_START_CAPTURE || projection != null) {
            return START_NOT_STICKY
        }

        val resultCode = intent.getIntExtra(AppActions.EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
        val resultData = if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(AppActions.EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(AppActions.EXTRA_RESULT_DATA)
        }

        if (resultCode != Activity.RESULT_OK || resultData == null) {
            stopSelf()
            return START_NOT_STICKY
        }

        try {
            startAsForegroundService()
            val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val activeProjection = manager.getMediaProjection(resultCode, resultData)
                ?: throw IllegalStateException("Android did not create a MediaProjection session")
            projection = activeProjection

            val callback = object : MediaProjection.Callback() {
                override fun onStop() {
                    projection = null
                    setCaptureActive(false)
                    releaseDisplayResources()
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }

                override fun onCapturedContentResize(width: Int, height: Int) {
                    resizeCapturedContent(width, height)
                }
            }
            projectionCallback = callback
            activeProjection.registerCallback(callback, imageHandler)
            createVirtualDisplay(activeProjection)
        } catch (error: Exception) {
            publishOcr(if (isEnglish()) "Could not start capture: ${error.javaClass.simpleName}" else "Не удалось запустить захват: ${error.javaClass.simpleName}")
            stopCapture()
        }

        return START_NOT_STICKY
    }

    private fun createVirtualDisplay(activeProjection: MediaProjection) {
        forceNextFrame = true
        forceIncomeNextFrame = false
        lastOcrAt = 0L
        lastIncomeValue = null
        getSharedPreferences("hht_mobile", MODE_PRIVATE).edit()
            .putBoolean("energy_in_event_menu", false)
            .putBoolean("energy_menu_confirmed", false)
            .apply()
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        (getSystemService(WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(metrics)

        val width = requestedCaptureWidth.takeIf { it > 0 } ?: metrics.widthPixels
        val height = requestedCaptureHeight.takeIf { it > 0 } ?: metrics.heightPixels
        val density = metrics.densityDpi
        captureWidth = width
        captureHeight = height
        captureDensityDpi = density

        val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        imageReader = reader
        reader.setOnImageAvailableListener({ source -> processLatestFrame(source) }, imageHandler)

        // Android 14+ permits one VirtualDisplay creation per projection token.
        // A fresh system consent is requested by MainActivity for every new run.
        virtualDisplay = activeProjection.createVirtualDisplay(
            "HHT Mobile screen capture",
            width,
            height,
            density,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader.surface,
            null,
            imageHandler
        )
        setCaptureActive(true)
        publishOcr(
            if (isEnglish()) "Auto OCR active · every 7 s · ${width}×${height}"
            else "Автораспознавание активно · каждые 7 с · ${width}×${height}"
        )
    }

    /**
     * App-window capture can have a different size/aspect ratio from the device
     * display. Resize both the virtual display and ImageReader surface to the
     * actual selected content size; otherwise Android letterboxes the frame
     * and fixed HUD crops can land on black bars.
     */
    private fun resizeCapturedContent(width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        requestedCaptureWidth = width
        requestedCaptureHeight = height

        val display = virtualDisplay ?: return
        if (width == captureWidth && height == captureHeight) return

        val density = captureDensityDpi.takeIf { it > 0 } ?: resources.displayMetrics.densityDpi
        val replacement = try {
            ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        } catch (error: Exception) {
            publishOcr(
                if (isEnglish()) "Capture resize failed: ${error.javaClass.simpleName}"
                else "Не удалось изменить размер захвата: ${error.javaClass.simpleName}"
            )
            return
        }
        replacement.setOnImageAvailableListener(
            { source -> processLatestFrame(source) },
            imageHandler
        )

        val previous = imageReader
        try {
            display.resize(width, height, density)
            display.setSurface(replacement.surface)
            imageReader = replacement
            captureWidth = width
            captureHeight = height
            forceNextFrame = true
            lastOcrAt = 0L

            previous?.setOnImageAvailableListener(null, null)
            previous?.close()

            Log.i("HHT_OCR", "MediaProjection content resized to ${width}x${height}")
            publishOcr(
                if (isEnglish()) "Capture region: ${width}×${height}"
                else "Область захвата: ${width}×${height}"
            )
        } catch (error: Exception) {
            replacement.setOnImageAvailableListener(null, null)
            replacement.close()
            Log.e("HHT_OCR", "Could not resize MediaProjection output", error)
            publishOcr(
                if (isEnglish()) "Capture resize error: ${error.javaClass.simpleName}"
                else "Ошибка изменения размера захвата: ${error.javaClass.simpleName}"
            )
        }
    }

    private fun processLatestFrame(source: ImageReader) {
        val image = try {
            source.acquireLatestImage()
        } catch (_: Exception) {
            null
        } ?: return

        val now = SystemClock.elapsedRealtime()
        if (!forceNextFrame && now - lastOcrAt < BACKGROUND_SCAN_INTERVAL_MS) {
            image.close()
            return
        }
        if (!ocrInFlight.compareAndSet(false, true)) {
            // Never queue stale frames: the next callback will acquireLatestImage().
            image.close()
            return
        }

        forceNextFrame = false
        lastOcrAt = now
        val bitmap = try {
            imageToBitmap(image)
        } catch (error: Exception) {
            publishOcr(if (isEnglish()) "Frame error: ${error.javaClass.simpleName}" else "Ошибка кадра: ${error.javaClass.simpleName}")
            null
        } finally {
            image.close()
        }

        if (bitmap == null) {
            ocrInFlight.set(false)
            return
        }

        if (forceIncomeNextFrame) {
            forceIncomeNextFrame = false
            forceEnergyNextFrame = false
            eventMenuEnergyVisible = false
            energyMenuMisses = 0
            processIncomeFrame(bitmap)
            return
        }
        if (forceEnergyNextFrame) {
            forceEnergyNextFrame = false
            processEnergyProbe(bitmap)
            return
        }

        val probeEnergy =
            now - lastEnergyProbeAt >= ENERGY_PROBE_INTERVAL_MS
        if (probeEnergy) {
            lastEnergyProbeAt = now
            processEnergyProbe(bitmap)
        } else {
            processIncomeFrame(bitmap)
        }
    }

    /**
     * Energy counter crop calibrated against the supplied 2244×1008 phone
     * screenshots. Keep only the digits and slash; adjacent icons are noise.
     */
    private fun cropEnergyRegion(source: Bitmap): Bitmap {
        val left = (source.width * 0.77f).toInt().coerceIn(0, source.width - 1)
        val top = (source.height * 0.005f).toInt().coerceIn(0, source.height - 1)
        val right = (source.width * 0.845f).toInt().coerceIn(left + 1, source.width)
        val bottom = (source.height * 0.08f).toInt().coerceIn(top + 1, source.height)
        return Bitmap.createBitmap(source, left, top, right - left, bottom - top)
    }

    /**
     * Visual gate for the event menu's light "Открыть магазин" button.
     * The energy ratio also exists on the reward screen, so the ratio alone
     * is not sufficient to classify the screen. In the supplied 1600×900
     * client captures this button occupies the bottom-right, around x=0.83..0.96
     * and y=0.90..0.97. The wider ROI tolerates the HHT editor marker partially
     * covering the button. Detect its wide, bright, nearly-neutral fill without
     * depending on Cyrillic OCR support in the Latin ML Kit model.
     */
    private fun hasOpenShopButtonFingerprint(source: Bitmap): Boolean {
        val left = (source.width * 0.75f).toInt().coerceIn(0, source.width - 1)
        val right = (source.width * 0.985f).toInt().coerceIn(left + 1, source.width)
        val top = (source.height * 0.86f).toInt().coerceIn(0, source.height - 1)
        val bottom = (source.height * 0.999f).toInt().coerceIn(top + 1, source.height)
        val regionWidth = right - left
        val requiredBrightPixels = (regionWidth * 0.20f).toInt()
        val requiredRows = maxOf(8, ((bottom - top) * 0.08f).toInt())
        var consecutiveRows = 0

        for (y in top until bottom) {
            var brightPixels = 0
            for (x in left until right) {
                val pixel = source.getPixel(x, y)
                val red = android.graphics.Color.red(pixel)
                val green = android.graphics.Color.green(pixel)
                val blue = android.graphics.Color.blue(pixel)
                if (minOf(red, green, blue) > 185 &&
                    maxOf(red, green, blue) - minOf(red, green, blue) < 65
                ) {
                    brightPixels += 1
                }
            }

            if (brightPixels >= requiredBrightPixels) {
                consecutiveRows += 1
                if (consecutiveRows >= requiredRows) return true
            } else {
                consecutiveRows = 0
            }
        }
        return false
    }

    private fun processEnergyProbe(sourceBitmap: Bitmap) {
        val energyBitmap = try {
            cropEnergyRegion(sourceBitmap)
        } catch (error: Exception) {
            publishEnergyState(
                if (isEnglish()) "Energy crop error: ${error.javaClass.simpleName}"
                else "Ошибка области энергии: ${error.javaClass.simpleName}",
                confirmed = false,
                inEventMenu = eventMenuEnergyVisible
            )
            processIncomeFrame(sourceBitmap)
            return
        }
        recognizeEnergy(sourceBitmap, energyBitmap, allowRetry = true)
    }

    private fun recognizeEnergy(
        sourceBitmap: Bitmap,
        energyBitmap: Bitmap,
        allowRetry: Boolean
    ) {
        val frameSize = "${sourceBitmap.width}x${sourceBitmap.height}"
        val cropSize = "${energyBitmap.width}x${energyBitmap.height}"
        val cropStats = bitmapLuminanceStats(energyBitmap)
        val queued = ocrHandler.post {
            val result = runCatching {
                val recognizer = tesseractCounter()
                recognizer.beginOperation()
                val watchdog = Runnable {
                    Log.w("HHT_OCR", "Energy OCR exceeded ${OCR_OPERATION_TIMEOUT_MS} ms; requesting cancellation")
                    recognizer.stop()
                }
                imageHandler.postDelayed(watchdog, OCR_OPERATION_TIMEOUT_MS)
                try {
                    val first = recognizer.recognize(energyBitmap)
                    if (CounterOcr.parseEnergy(first.text) == null && allowRetry) {
                        val retry = createContrastRetry(energyBitmap)
                        try {
                            recognizer.recognize(retry)
                        } finally {
                            retry.recycle()
                        }
                    } else {
                        first
                    }
                } finally {
                    imageHandler.removeCallbacks(watchdog)
                }
            }
            energyBitmap.recycle()

            imageHandler.post {
                result.fold(
                    onSuccess = { recognition ->
                        val recognizedText = recognition.text
                            .replace(Regex("""\s+"""), " ")
                            .trim()
                            .take(48)
                        val raw = recognizedText.ifBlank { "<empty>" }
                        val diagnostics = "frame=$frameSize crop=$cropSize conf=${recognition.confidence} luma={$cropStats} raw=$raw"
                        lastEnergyOcrText = diagnostics.take(160)
                        Log.i("HHT_OCR", "energy $diagnostics")
                        val reading = CounterOcr.parseEnergy(recognizedText)
                        if (reading != null && hasOpenShopButtonFingerprint(sourceBitmap)) {
                            eventMenuEnergyVisible = true
                            energyMenuMisses = 0
                            energyNotFoundPublished = false
                            recordEnergyReading(reading, diagnostics)
                            sourceBitmap.recycle()
                            ocrInFlight.set(false)
                        } else {
                            handleEnergyMiss(sourceBitmap)
                        }
                    },
                    onFailure = { error ->
                        lastEnergyOcrText = "frame=$frameSize crop=$cropSize luma={$cropStats} error=${error.javaClass.simpleName}"
                        Log.e("HHT_OCR", "energy OCR failed: $lastEnergyOcrText", error)
                        publishEnergyState(
                            if (isEnglish()) "Energy OCR error: ${error.javaClass.simpleName} · $lastEnergyOcrText"
                            else "Ошибка OCR энергии: ${error.javaClass.simpleName} · $lastEnergyOcrText",
                            confirmed = false,
                            inEventMenu = eventMenuEnergyVisible
                        )
                        handleEnergyMiss(sourceBitmap)
                    }
                )
            }
        }

        if (!queued) {
            energyBitmap.recycle()
            sourceBitmap.recycle()
            ocrInFlight.set(false)
        }
    }

    /**
     * Sample the crop before OCR so an empty/letterboxed frame can be
     * distinguished from a Tesseract recognition failure.
     */
    private fun bitmapLuminanceStats(bitmap: Bitmap): String {
        if (bitmap.width <= 0 || bitmap.height <= 0) return "empty-bitmap"
        val pixelCount = bitmap.width * bitmap.height
        val sampleStep = maxOf(1, pixelCount / 900)
        var samples = 0
        var minLuma = 255
        var maxLuma = 0
        var bright = 0
        var dark = 0
        var transparent = 0

        var index = 0
        while (index < pixelCount) {
            val x = index % bitmap.width
            val y = index / bitmap.width
            val pixel = bitmap.getPixel(x, y)
            val red = android.graphics.Color.red(pixel)
            val green = android.graphics.Color.green(pixel)
            val blue = android.graphics.Color.blue(pixel)
            val alpha = android.graphics.Color.alpha(pixel)
            val luma = (red * 299 + green * 587 + blue * 114) / 1000
            minLuma = minOf(minLuma, luma)
            maxLuma = maxOf(maxLuma, luma)
            if (luma >= 180) bright += 1
            if (luma <= 60) dark += 1
            if (alpha <= 16) transparent += 1
            samples += 1
            index += sampleStep
        }

        fun percent(value: Int) = if (samples == 0) 0 else value * 100 / samples
        return "Y=$minLuma-$maxLuma white=${percent(bright)}% black=${percent(dark)}% alpha0=${percent(transparent)}%"
    }

    private fun tesseractCounter(): TesseractCounterOcr =
        counterRecognizer ?: TesseractCounterOcr(this).also {
            counterRecognizer = it
        }

    private fun createContrastRetry(source: Bitmap): Bitmap {
        val scaled = Bitmap.createScaledBitmap(
            source,
            (source.width * 3).coerceAtLeast(3),
            (source.height * 3).coerceAtLeast(3),
            true
        )
        val pixels = IntArray(scaled.width * scaled.height)
        scaled.getPixels(pixels, 0, scaled.width, 0, 0, scaled.width, scaled.height)
        for (index in pixels.indices) {
            val color = pixels[index]
            val red = android.graphics.Color.red(color)
            val green = android.graphics.Color.green(color)
            val blue = android.graphics.Color.blue(color)
            val gray = (red * 299 + green * 587 + blue * 114) / 1000
            val boosted = ((gray - 38) * 255 / 190).coerceIn(0, 255)
            pixels[index] = android.graphics.Color.rgb(boosted, boosted, boosted)
        }
        scaled.setPixels(pixels, 0, scaled.width, 0, 0, scaled.width, scaled.height)
        return scaled
    }

    private fun handleEnergyMiss(sourceBitmap: Bitmap) {
        pendingEnergy = null
        pendingEnergyMatches = 0
        energyMenuMisses += 1
        if (eventMenuEnergyVisible && energyMenuMisses >= ENERGY_MENU_MISSES_TO_EXIT) {
            eventMenuEnergyVisible = false
            energyMenuMisses = 0
            pendingEnergy = null
            pendingEnergyMatches = 0
            val retained = confirmedEnergy?.let { "${it.current}/${it.maximum}" }
            val message = if (retained != null) {
                if (isEnglish()) "Outside event menu · keeping last confirmed energy $retained"
                else "Вне меню события · сохранено последнее значение энергии $retained"
            } else {
                if (isEnglish()) "Energy region disappeared · no confirmed value to retain"
                else "Область энергии исчезла · подтверждённого значения пока нет"
            }
            publishEnergyState(message, confirmed = confirmedEnergy != null, inEventMenu = false)
            energyNotFoundPublished = true
        } else if (!eventMenuEnergyVisible &&
            energyMenuMisses >= ENERGY_MENU_MISSES_TO_EXIT &&
            !energyNotFoundPublished
        ) {
            val raw = lastEnergyOcrText.ifBlank { "пусто" }
            publishEnergyState(
                if (isEnglish()) "Energy ratio not found in menu crop · OCR: $raw"
                else "Не найдено отношение энергии в области меню · OCR: $raw",
                confirmed = confirmedEnergy != null,
                inEventMenu = false
            )
            energyNotFoundPublished = true
            energyMenuMisses = 0
        }

        if (eventMenuEnergyVisible) {
            sourceBitmap.recycle()
            ocrInFlight.set(false)
        } else {
            processIncomeFrame(sourceBitmap)
        }
    }

    private fun recordEnergyReading(
        reading: CounterOcr.CounterValue,
        diagnostics: String
    ) {
        if (pendingEnergy == reading) {
            pendingEnergyMatches += 1
        } else {
            pendingEnergy = reading
            pendingEnergyMatches = 1
        }

        if (pendingEnergyMatches < 2) {
            publishEnergyState(
                if (isEnglish()) "Event menu detected · confirming energy ${reading.current}/${reading.maximum} (1/2) · $diagnostics"
                else "Обнаружена энергия в меню · подтверждаю ${reading.current}/${reading.maximum} (1/2) · $diagnostics",
                confirmed = false,
                inEventMenu = true
            )
            return
        }

        if (pendingEnergyMatches == 2) {
            confirmedEnergy = reading
            getSharedPreferences("hht_mobile", MODE_PRIVATE).edit()
                .putInt("energy_current", reading.current)
                .putInt("energy_max", reading.maximum)
                .putString("last_energy_readout", "${reading.current}/${reading.maximum}")
                .putBoolean("energy_confirmed", true)
                .apply()

            publishEnergyState(
                if (isEnglish()) "Confirmed event-menu energy: ${reading.current}/${reading.maximum} · $diagnostics"
                else "Энергия подтверждена в меню события: ${reading.current}/${reading.maximum} · $diagnostics",
                confirmed = true,
                inEventMenu = true
            )
        }
    }

    private fun publishEnergyState(message: String, confirmed: Boolean, inEventMenu: Boolean) {
        getSharedPreferences("hht_mobile", MODE_PRIVATE).edit()
            .putString("last_energy_status", message)
            .putBoolean("energy_confirmed", confirmed || getSharedPreferences("hht_mobile", MODE_PRIVATE)
                .getBoolean("energy_confirmed", false))
            .putBoolean("energy_in_event_menu", inEventMenu)
            .putBoolean("energy_menu_confirmed", confirmed && inEventMenu)
            .apply()
        sendBroadcast(
            Intent(AppActions.ACTION_ENERGY_RESULT)
                .setPackage(packageName)
                .putExtra(AppActions.EXTRA_ENERGY_TEXT, message)
                .putExtra(AppActions.EXTRA_ENERGY_CONFIRMED, confirmed)
                .putExtra(AppActions.EXTRA_ENERGY_IN_EVENT_MENU, inEventMenu)
        , AppActions.INTERNAL_CONTROL_PERMISSION)
    }

    private fun processIncomeFrame(sourceBitmap: Bitmap) {
        val frameSize = "${sourceBitmap.width}x${sourceBitmap.height}"
        val incomeBitmap = try {
            cropIncomeRegion(sourceBitmap)
        } catch (error: Exception) {
            sourceBitmap.recycle()
            publishOcr(
                if (isEnglish()) "Income crop error: ${error.javaClass.simpleName}"
                else "Ошибка области дохода: ${error.javaClass.simpleName}"
            )
            ocrInFlight.set(false)
            return
        }
        val cropStats = bitmapLuminanceStats(incomeBitmap)
        val cropSize = "${incomeBitmap.width}x${incomeBitmap.height}"
        sourceBitmap.recycle()
        recognizeIncome(incomeBitmap, allowRetry = true, frameSize = frameSize, cropStats = cropStats, cropSize = cropSize)
    }

    private fun recognizeIncome(
        incomeBitmap: Bitmap,
        allowRetry: Boolean,
        frameSize: String,
        cropStats: String,
        cropSize: String
    ) {
        val queued = ocrHandler.post {
            val result = runCatching {
                val recognizer = tesseractCounter()
                recognizer.beginOperation()
                val watchdog = Runnable {
                    Log.w("HHT_OCR", "Income OCR exceeded ${OCR_OPERATION_TIMEOUT_MS} ms; requesting cancellation")
                    recognizer.stop()
                }
                imageHandler.postDelayed(watchdog, OCR_OPERATION_TIMEOUT_MS)
                try {
                    val first = recognizer.recognize(incomeBitmap)
                    val firstValue = CounterOcr.parseIncome(first.text)
                val second = if (allowRetry &&
                    (firstValue == null || first.confidence < CONFIDENCE_RETRY_THRESHOLD)
                ) {
                    // Follow the desktop rule: expensive preprocessing is a
                    // fallback for uncertain OCR, not a mandatory second pass
                    // when the first pass already reads the complete ratio well.
                    val retry = createContrastRetry(incomeBitmap)
                    try {
                        recognizer.recognize(retry)
                    } finally {
                        retry.recycle()
                    }
                } else {
                    first
                }
                val secondValue = CounterOcr.parseIncome(second.text)
                var selected = when {
                    firstValue != null && secondValue != null &&
                        firstValue.maximum == secondValue.maximum -> {
                        if (firstValue.current >= secondValue.current) first else second
                    }
                    firstValue != null -> first
                    secondValue != null -> second
                    second.confidence > first.confidence -> second
                    else -> first
                }
                var parsed = CounterOcr.parseIncome(selected.text)

                // Desktop OCR separates the animated yellow numerator from
                // the static white target. Retry the split pipeline both when
                // the full ratio is missing and when it suddenly regresses:
                // that often means a leading digit was dropped by whole-line OCR.
                val previous = lastIncomeValue
                val suspiciousRegression = CounterOcr.isSuspiciousRegression(previous, parsed)
                if ((parsed == null || suspiciousRegression) && allowRetry) {
                    val split = recognizeSeparatedIncome(incomeBitmap, recognizer)
                    if (split != null && (
                        parsed == null ||
                            (split.first.maximum == parsed.maximum &&
                                split.first.current > parsed.current)
                    )) {
                        parsed = split.first
                        selected = TesseractCounterOcr.ResultText(
                            "${split.first.current}/${split.first.maximum}",
                            split.second
                        )
                    }
                }

                    parsed?.let { lastIncomeValue = it }
                    selected to parsed
                } finally {
                    imageHandler.removeCallbacks(watchdog)
                }
            }
            incomeBitmap.recycle()

            imageHandler.post {
                val english = getSharedPreferences("hht_mobile", MODE_PRIVATE)
                    .getString("lang", "en") != "ru"
                result.fold(
                    onSuccess = { resultPair ->
                        val recognition = resultPair.first
                        val parsedIncome = resultPair.second
                        val recognizedText = recognition.text
                        val raw = recognizedText.replace(Regex("""\s+"""), " ").trim().take(48).ifBlank { "<empty>" }
                        val formatted = CounterOcr.formatIncome(recognizedText, english)
                        val diagnostics = "frame=$frameSize crop=$cropSize conf=${recognition.confidence} luma={$cropStats} raw=$raw"
                        Log.i("HHT_OCR", "income $diagnostics")
                        publishOcr("$formatted\n$diagnostics", parsedIncome, recognition.confidence)
                    },
                    onFailure = { error ->
                        Log.e("HHT_OCR", "income OCR failed for frame=$frameSize crop=$cropSize", error)
                        publishOcr(
                            if (english) "OCR error: ${error.javaClass.simpleName} · frame=$frameSize crop=$cropSize luma={$cropStats}"
                            else "Ошибка OCR: ${error.javaClass.simpleName} · frame=$frameSize crop=$cropSize luma={$cropStats}"
                        )
                    }
                )
                ocrInFlight.set(false)
            }
        }

        if (!queued) {
            incomeBitmap.recycle()
            publishOcr(if (isEnglish()) "OCR worker is unavailable" else "Поток OCR недоступен")
            ocrInFlight.set(false)
        }
    }

    private fun recognizeSeparatedIncome(
        source: Bitmap,
        recognizer: TesseractCounterOcr
    ): Pair<CounterOcr.CounterValue, Int>? {
        val width = source.width
        val height = source.height
        if (width < 4 || height < 4) return null
        val splitX = (width * 0.54f).toInt().coerceIn(1, width - 1)
        val maximum = recognizeDigitMask(
            source, splitX, 0, width, height, recognizer, DigitColorMode.WHITE
        )?.first ?: return null
        if (maximum !in 100..10_000_000) return null
        val currentResult = recognizeDigitMask(
            source, 0, 0, splitX, height, recognizer, DigitColorMode.YELLOW,
            expectedMaximum = maximum
        ) ?: return null
        return CounterOcr.CounterValue(currentResult.first, maximum) to currentResult.second
    }

    private enum class DigitColorMode { YELLOW, WHITE }

    private fun recognizeDigitMask(
        source: Bitmap,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        recognizer: TesseractCounterOcr,
        colorMode: DigitColorMode,
        expectedMaximum: Int? = null
    ): Pair<Int, Int>? {
        val cropWidth = right - left
        val cropHeight = bottom - top
        if (cropWidth <= 0 || cropHeight <= 0) return null
        val sourcePixels = IntArray(cropWidth * cropHeight)
        source.getPixels(sourcePixels, 0, cropWidth, left, top, cropWidth, cropHeight)
        val maskPixels = IntArray(sourcePixels.size)
        var selectedPixels = 0
        for (index in sourcePixels.indices) {
            val pixel = sourcePixels[index]
            val red = android.graphics.Color.red(pixel)
            val green = android.graphics.Color.green(pixel)
            val blue = android.graphics.Color.blue(pixel)
            val minimum = minOf(red, green, blue)
            val maximum = maxOf(red, green, blue)
            val selected = when (colorMode) {
                DigitColorMode.YELLOW ->
                    red > 120 && green > 80 && blue < 150 &&
                        red > green * 1.04f && green > blue * 1.12f
                DigitColorMode.WHITE ->
                    minimum > 150 && maximum - minimum < 75
            }
            if (selected) {
                maskPixels[index] = android.graphics.Color.WHITE
                selectedPixels += 1
            } else {
                maskPixels[index] = android.graphics.Color.BLACK
            }
        }
        if (selectedPixels < 6) return null

        val mask = Bitmap.createBitmap(cropWidth, cropHeight, Bitmap.Config.ARGB_8888)
        try {
            mask.setPixels(maskPixels, 0, cropWidth, 0, 0, cropWidth, cropHeight)
            val scaled = Bitmap.createScaledBitmap(mask, cropWidth * 4, cropHeight * 4, true)
            try {
                val result = recognizer.recognize(scaled)
                val numbers = Regex("""\\d{1,7}""").findAll(result.text)
                    .mapNotNull { it.value.toIntOrNull() }
                    .toList()
                val chosen = if (colorMode == DigitColorMode.YELLOW) {
                    val target = expectedMaximum ?: return null
                    val upper = maxOf(target.toLong() * 3L, target.toLong() + 1_000L)
                    numbers.filter { it.toLong() in 0L..upper }.maxOrNull()
                } else {
                    numbers.filter { it in 100..10_000_000 }.maxOrNull()
                } ?: return null
                return chosen to result.confidence
            } finally {
                scaled.recycle()
            }
        } finally {
            mask.recycle()
        }
    }

    private fun cropIncomeRegion(source: Bitmap): Bitmap {
        // Numeric part of the upper-right income row, calibrated against
        // the supplied 2244×1008 phone screenshots.
        val left = (source.width * 0.80f).toInt().coerceIn(0, source.width - 1)
        val top = (source.height * 0.085f).toInt().coerceIn(0, source.height - 1)
        val right = (source.width * 0.945f).toInt().coerceIn(left + 1, source.width)
        val bottom = (source.height * 0.16f).toInt().coerceIn(top + 1, source.height)
        return Bitmap.createBitmap(source, left, top, right - left, bottom - top)
    }

    /**
     * Copies the RGBA Image.Plane row-by-row into a tightly packed Bitmap.
     * This avoids relying on row padding being divisible by pixelStride and
     * validates the buffer layout before copying, following ScreenTranslation's
     * proven BitmapExtractor approach.
     */
    private fun imageToBitmap(image: Image): Bitmap {
        require(image.format == PixelFormat.RGBA_8888) {
            "Expected RGBA_8888 frame, received ${image.format}"
        }
        val plane = image.planes.firstOrNull()
            ?: throw IllegalArgumentException("The captured frame has no pixel plane")
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        require(pixelStride == 4) {
            "Unsupported RGBA pixel stride: $pixelStride"
        }

        val rowBytes = image.width * pixelStride
        require(rowStride >= rowBytes) {
            "Invalid row stride $rowStride for frame width ${image.width}"
        }

        val source = plane.buffer.duplicate()
        val requiredBytes = (image.height - 1) * rowStride + rowBytes
        require(requiredBytes <= source.limit()) {
            "Image plane is truncated: need $requiredBytes bytes, have ${source.limit()}"
        }

        val destination = ByteBuffer.allocateDirect(rowBytes * image.height)
        val row = ByteArray(rowBytes)
        for (y in 0 until image.height) {
            source.position(y * rowStride)
            source.get(row, 0, rowBytes)
            destination.put(row)
        }
        destination.rewind()

        val bitmap = Bitmap.createBitmap(
            image.width,
            image.height,
            Bitmap.Config.ARGB_8888
        )
        return try {
            bitmap.copyPixelsFromBuffer(destination)
            bitmap
        } catch (error: Throwable) {
            bitmap.recycle()
            throw error
        }
    }

    private fun publishOcr(
        value: String,
        income: CounterOcr.CounterValue? = null,
        confidence: Int = -1
    ) {
        sendBroadcast(
            Intent(AppActions.ACTION_OCR_RESULT)
                .setPackage(packageName)
                .putExtra(AppActions.EXTRA_OCR_TEXT, value)
                .putExtra(AppActions.EXTRA_INCOME_VALID, income != null)
                .putExtra(AppActions.EXTRA_INCOME_CURRENT, income?.current ?: -1)
                .putExtra(AppActions.EXTRA_INCOME_MAXIMUM, income?.maximum ?: -1)
                .putExtra(AppActions.EXTRA_INCOME_CONFIDENCE, confidence)
        , AppActions.INTERNAL_CONTROL_PERMISSION)
    }

    private fun startAsForegroundService() {
        val notification = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentTitle("HHT Mobile")
            .setContentText(if (isEnglish()) "Screen capture and counter OCR active" else "Захват экрана и распознавание счётчиков активно")
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            if (isEnglish()) "HHT screen capture" else "Захват экрана HHT",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = if (isEnglish()) "Screen capture notification for OCR" else "Уведомление о захвате экрана для OCR"
        }
        (getSystemService(NOTIFICATION_SERVICE) as NotificationManager)
            .createNotificationChannel(channel)
    }

    private fun isEnglish() = getSharedPreferences("hht_mobile", MODE_PRIVATE).getString("lang", "en") != "ru"

    private fun releaseDisplayResources() {
        try { virtualDisplay?.release() } catch (_: Exception) { }
        virtualDisplay = null
        try { imageReader?.setOnImageAvailableListener(null, null) } catch (_: Exception) { }
        try { imageReader?.close() } catch (_: Exception) { }
        imageReader = null
    }

    private fun setCaptureActive(active: Boolean) {
        val editor = getSharedPreferences("hht_mobile", MODE_PRIVATE).edit()
            .putBoolean("capture_active", active)
        if (!active) editor.putBoolean("assistant_enabled", false)
        editor.apply()
        sendBroadcast(Intent(AppActions.ACTION_CAPTURE_STATE).setPackage(packageName), AppActions.INTERNAL_CONTROL_PERMISSION)
    }

    private fun stopCapture() {
        setCaptureActive(false)
        val currentProjection = projection
        projection = null
        if (currentProjection != null) {
            try {
                projectionCallback?.let { currentProjection.unregisterCallback(it) }
                currentProjection.stop()
            } catch (_: Exception) { }
        }
        projectionCallback = null
        releaseDisplayResources()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        stopCapture()
        if (receiverRegistered) {
            try { unregisterReceiver(controlReceiver) } catch (_: Exception) { }
        }
        if (::ocrHandler.isInitialized && ::ocrThread.isInitialized) {
            ocrHandler.post {
                try { counterRecognizer?.close() } catch (_: Exception) { }
                counterRecognizer = null
            }
            ocrThread.quitSafely()
        }
        if (::imageThread.isInitialized) imageThread.quitSafely()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
