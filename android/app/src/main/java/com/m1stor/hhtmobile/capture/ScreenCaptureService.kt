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
import android.view.WindowManager
import android.content.pm.ServiceInfo
import com.m1stor.hhtmobile.AppActions
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean

class ScreenCaptureService : Service() {
    companion object {
        private const val CHANNEL_ID = "hht_screen_capture"
        private const val NOTIFICATION_ID = 7401
        private const val MIN_FRAME_INTERVAL_MS = 320L
        private const val ENERGY_PROBE_INTERVAL_MS = 1_400L
        private const val ENERGY_MENU_MISSES_TO_EXIT = 3
    }

    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var projectionCallback: MediaProjection.Callback? = null
    private var receiverRegistered = false

    private lateinit var imageThread: HandlerThread
    private lateinit var imageHandler: Handler
    private val ocrInFlight = AtomicBoolean(false)
    private lateinit var ocrThread: HandlerThread
    private lateinit var ocrHandler: Handler
    // Accessed only from ocrHandler; TessBaseAPI is not thread-safe.
    private var counterRecognizer: TesseractCounterOcr? = null

    @Volatile private var paused = false
    @Volatile private var forceNextFrame = true
    @Volatile private var lastOcrAt = 0L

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
                AppActions.ACTION_SCAN_NOW -> {
                    forceNextFrame = true
                    lastEnergyProbeAt = 0L
                }
                AppActions.ACTION_PAUSE_CAPTURE -> {
                    paused = true
                    getSharedPreferences("hht_mobile", MODE_PRIVATE).edit().putBoolean("capture_paused", true).apply()
                }
                AppActions.ACTION_RESUME_CAPTURE -> {
                    paused = false
                    getSharedPreferences("hht_mobile", MODE_PRIVATE).edit().putBoolean("capture_paused", false).apply()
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
            addAction(AppActions.ACTION_SCAN_NOW)
            addAction(AppActions.ACTION_PAUSE_CAPTURE)
            addAction(AppActions.ACTION_RESUME_CAPTURE)
            addAction(AppActions.ACTION_STOP_CAPTURE)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(controlReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(controlReceiver, filter)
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
        paused = false
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        (getSystemService(WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(metrics)

        val width = metrics.widthPixels
        val height = metrics.heightPixels
        val density = metrics.densityDpi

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
        getSharedPreferences("hht_mobile", MODE_PRIVATE).edit().putBoolean("capture_paused", false).apply()
        setCaptureActive(true)
        publishOcr(if (isEnglish()) "Capture active · waiting for frames…" else "Захват активен · ожидаю кадры…")
    }

    private fun processLatestFrame(source: ImageReader) {
        val image = try {
            source.acquireLatestImage()
        } catch (_: Exception) {
            null
        } ?: return

        val now = SystemClock.elapsedRealtime()
        if (paused || (!forceNextFrame && now - lastOcrAt < MIN_FRAME_INTERVAL_MS)) {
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

        val probeEnergy = eventMenuEnergyVisible ||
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
        val queued = ocrHandler.post {
            val result = runCatching {
                val recognizer = tesseractCounter()
                val first = recognizer.recognize(energyBitmap)
                if (CounterOcr.parseEnergy(first.text) == null && allowRetry) {
                    val retry = createContrastRetry(energyBitmap)
                    try {
                        recognizer.recognize(retry).text
                    } finally {
                        retry.recycle()
                    }
                } else {
                    first.text
                }
            }
            energyBitmap.recycle()

            imageHandler.post {
                result.fold(
                    onSuccess = { recognizedText ->
                        lastEnergyOcrText = recognizedText
                            .replace(Regex("""\\s+"""), " ")
                            .trim()
                            .take(80)
                        val reading = CounterOcr.parseEnergy(recognizedText)
                        if (reading != null && hasOpenShopButtonFingerprint(sourceBitmap)) {
                            eventMenuEnergyVisible = true
                            energyMenuMisses = 0
                            energyNotFoundPublished = false
                            recordEnergyReading(reading)
                            sourceBitmap.recycle()
                            ocrInFlight.set(false)
                        } else {
                            handleEnergyMiss(sourceBitmap)
                        }
                    },
                    onFailure = { error ->
                        lastEnergyOcrText = ""
                        publishEnergyState(
                            if (isEnglish()) "Energy OCR error: ${error.javaClass.simpleName}"
                            else "Ошибка OCR энергии: ${error.javaClass.simpleName}",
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

    private fun tesseractCounter(): TesseractCounterOcr =
        counterRecognizer ?: TesseractCounterOcr(this).also {
            counterRecognizer = it
        }

    private fun createContrastRetry(source: Bitmap): Bitmap {
        val scaled = Bitmap.createScaledBitmap(
            source,
            (source.width * 2).coerceAtLeast(2),
            (source.height * 2).coerceAtLeast(2),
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

    private fun recordEnergyReading(reading: CounterOcr.CounterValue) {
        if (pendingEnergy == reading) {
            pendingEnergyMatches += 1
        } else {
            pendingEnergy = reading
            pendingEnergyMatches = 1
        }

        if (pendingEnergyMatches < 2) {
            publishEnergyState(
                if (isEnglish()) "Event menu detected · confirming energy ${reading.current}/${reading.maximum} (1/2)"
                else "Обнаружена энергия в меню · подтверждаю ${reading.current}/${reading.maximum} (1/2)",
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
                if (isEnglish()) "Confirmed event-menu energy: ${reading.current}/${reading.maximum}"
                else "Энергия подтверждена в меню события: ${reading.current}/${reading.maximum}",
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
            .apply()
        sendBroadcast(
            Intent(AppActions.ACTION_ENERGY_RESULT)
                .setPackage(packageName)
                .putExtra(AppActions.EXTRA_ENERGY_TEXT, message)
                .putExtra(AppActions.EXTRA_ENERGY_CONFIRMED, confirmed)
                .putExtra(AppActions.EXTRA_ENERGY_IN_EVENT_MENU, inEventMenu)
        )
    }

    private fun processIncomeFrame(sourceBitmap: Bitmap) {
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
        sourceBitmap.recycle()
        recognizeIncome(incomeBitmap, allowRetry = true)
    }

    private fun recognizeIncome(incomeBitmap: Bitmap, allowRetry: Boolean) {
        val queued = ocrHandler.post {
            val result = runCatching {
                val recognizer = tesseractCounter()
                val first = recognizer.recognize(incomeBitmap)
                if (CounterOcr.parseIncome(first.text) == null && allowRetry) {
                    val retry = createContrastRetry(incomeBitmap)
                    try {
                        recognizer.recognize(retry).text
                    } finally {
                        retry.recycle()
                    }
                } else {
                    first.text
                }
            }
            incomeBitmap.recycle()

            imageHandler.post {
                val english = getSharedPreferences("hht_mobile", MODE_PRIVATE)
                    .getString("lang", "en") != "ru"
                result.fold(
                    onSuccess = { recognizedText ->
                        publishOcr(CounterOcr.formatIncome(recognizedText, english))
                    },
                    onFailure = { error ->
                        publishOcr(
                            if (english) "OCR error: ${error.javaClass.simpleName}"
                            else "Ошибка OCR: ${error.javaClass.simpleName}"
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

    private fun cropIncomeRegion(source: Bitmap): Bitmap {
        // Numeric part of the upper-right income row, calibrated against
        // the supplied 2244×1008 phone screenshots.
        val left = (source.width * 0.835f).toInt().coerceIn(0, source.width - 1)
        val top = (source.height * 0.085f).toInt().coerceIn(0, source.height - 1)
        val right = (source.width * 0.925f).toInt().coerceIn(left + 1, source.width)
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

    private fun publishOcr(value: String) {
        sendBroadcast(
            Intent(AppActions.ACTION_OCR_RESULT)
                .setPackage(packageName)
                .putExtra(AppActions.EXTRA_OCR_TEXT, value)
        )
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
        val editor = getSharedPreferences("hht_mobile", MODE_PRIVATE).edit().putBoolean("capture_active", active)
        if (!active) editor.putBoolean("capture_paused", false)
        editor.apply()
        sendBroadcast(Intent(AppActions.ACTION_CAPTURE_STATE).setPackage(packageName))
    }

    private fun stopCapture() {
        paused = false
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
