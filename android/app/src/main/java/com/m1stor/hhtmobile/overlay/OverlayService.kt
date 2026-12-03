package com.m1stor.hhtmobile.overlay

import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.IBinder
import android.provider.Settings
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.m1stor.hhtmobile.AppActions
import com.m1stor.hhtmobile.capture.ScreenCaptureService
import com.m1stor.hhtmobile.taps.TapAccessibilityService
import com.m1stor.hhtmobile.taps.TapEndpoint
import com.m1stor.hhtmobile.taps.TapPoint
import com.m1stor.hhtmobile.taps.TapPointStore
import kotlin.math.abs
import kotlin.math.roundToInt

class OverlayService : Service() {
    private lateinit var wm: WindowManager
    private var view: View? = null
    private var pointEditorView: FrameLayout? = null
    private var pointEditorParams: WindowManager.LayoutParams? = null
    private var tapDebugMarkerView: View? = null
    private var registered = false
    private var paused = false
    private var params: WindowManager.LayoutParams? = null
    private var metrics: TextView? = null
    private var energyMetrics: TextView? = null
    private var status: TextView? = null
    private var pauseBtn: Button? = null
    private var scanButton: Button? = null
    private var pointsButton: Button? = null
    private var testEndpointButton: Button? = null
    private var tapStatus: TextView? = null
    private var selectedEndpoint = TapEndpoint.SHOP

    private val prefs by lazy { getSharedPreferences("hht_mobile", MODE_PRIVATE) }
    private val ru get() = prefs.getString("lang", "en") == "ru"
    private fun t(en: String, rus: String) = if (ru) rus else en
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                AppActions.ACTION_OCR_RESULT -> {
                    val value = intent.getStringExtra(AppActions.EXTRA_OCR_TEXT)
                        ?: t("Income not found", "Доход не найден")
                    prefs.edit().putString("last_ocr_readout", value).apply()
                    metrics?.text = value
                    status?.text = t("Income crop checked", "Область дохода проверена")
                }
                AppActions.ACTION_ENERGY_RESULT -> {
                    val value = intent.getStringExtra(AppActions.EXTRA_ENERGY_TEXT)
                        ?: t("Energy status unavailable", "Статус энергии недоступен")
                    prefs.edit().putString("last_energy_status", value).apply()
                    energyMetrics?.text = value
                }
                AppActions.ACTION_CAPTURE_STATE -> updateCaptureControls()
                AppActions.ACTION_TAP_DEBUG_POSITION -> {
                    val x = intent.getIntExtra(AppActions.EXTRA_TAP_DEBUG_X, -1)
                    val y = intent.getIntExtra(AppActions.EXTRA_TAP_DEBUG_Y, -1)
                    if (x >= 0 && y >= 0) showTapDebugMarker(x, y)
                }
                AppActions.ACTION_TAP_SEQUENCE_STATE -> {
                    val running = intent.getBooleanExtra(AppActions.EXTRA_TAP_RUNNING, false)
                    val message = intent.getStringExtra(AppActions.EXTRA_TAP_STATUS)
                        ?: t("Tap status unavailable", "Статус нажатий недоступен")
                    prefs.edit()
                        .putBoolean("tap_sequence_running", running)
                        .putString("tap_sequence_status", message)
                        .apply()
                    updateTapControls()
                }
                AppActions.ACTION_QUIT_OVERLAY -> quitAssistant()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        paused = prefs.getBoolean("capture_paused", false)
        val filter = IntentFilter().apply {
            addAction(AppActions.ACTION_OCR_RESULT)
            addAction(AppActions.ACTION_ENERGY_RESULT)
            addAction(AppActions.ACTION_CAPTURE_STATE)
            addAction(AppActions.ACTION_TAP_SEQUENCE_STATE)
            addAction(AppActions.ACTION_TAP_DEBUG_POSITION)
            addAction(AppActions.ACTION_QUIT_OVERLAY)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(receiver, filter)
        }
        registered = true
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (view == null && pointEditorView == null) bubble()
        return START_STICKY
    }

    private fun bubble() {
        val bubble = TextView(this).apply {
            text = "HHT"
            textSize = 13f
            typeface = Typeface.create("sans-serif-black", 0)
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = shape(Color.rgb(28, 166, 164), dp(30))
            elevation = dp(5).toFloat()
        }
        val layout = WindowManager.LayoutParams(
            dp(54),
            dp(54),
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = params?.x ?: dp(14)
            y = params?.y ?: dp(180)
        }
        params = layout
        bubble.setOnTouchListener(drag())
        view = bubble
        wm.addView(bubble, layout)
        clampWindowPosition(bubble)
    }

    private fun panel() {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(15), dp(13), dp(15), dp(13))
            background = shape(Color.rgb(15, 22, 32), dp(20))
            elevation = dp(7).toFloat()
        }

        val panelDragHandle = TextView(this).apply {
            text = t("⠿  DRAG WINDOW", "⠿  ПЕРЕМЕСТИТЬ ОКНО")
            textSize = 10f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(Color.rgb(108, 216, 213))
            setPadding(0, dp(3), 0, dp(5))
            isClickable = true
        }
        card.addView(panelDragHandle, LinearLayout.LayoutParams(-1, dp(24)))

        val header = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        header.addView(
            TextView(this).apply {
                text = "HHT"
                textSize = 15f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.WHITE)
            },
            LinearLayout.LayoutParams(0, dp(32), 1f)
        )
        header.addView(btn("⌄") { collapse() })
        card.addView(header)

        label(card, t("INCOME OCR", "РАСПОЗНАВАНИЕ ДОХОДА"), 10, "#6F879D", top = 9, bold = true)
        val savedReadout = prefs.getString("last_ocr_readout", null)
        metrics = label(
            card,
            savedReadout ?: t("Waiting for income…", "Ожидаю доход…"),
            15,
            "#F3F7FA",
            top = 5,
            bold = true
        )
        label(card, t("ENERGY · EVENT MENU", "ЭНЕРГИЯ · МЕНЮ СОБЫТИЯ"), 10, "#6F879D", top = 9, bold = true)
        energyMetrics = label(
            card,
            prefs.getString("last_energy_status", null)
                ?: t("Waiting for event-menu energy…", "Ожидаю энергию в меню события…"),
            12,
            "#F3F7FA",
            top = 4,
            bold = true
        )

        val captureActive = prefs.getBoolean("capture_active", false)
        status = label(
            card,
            if (captureActive) t("Capture active", "Захват активен")
            else t("Capture stopped · last reading kept", "Захват остановлен · последние данные сохранены"),
            11,
            "#9EADBF",
            top = 9
        )

        val captureRow = LinearLayout(this).apply { gravity = Gravity.CENTER }
        scanButton = btn(if (captureActive) t("Scan", "Скан") else t("Start", "Старт")) {
            if (prefs.getBoolean("capture_active", false)) {
                sendCapture(AppActions.ACTION_SCAN_NOW)
                status?.text = t("Scan requested", "Запрошен скан")
            } else {
                requestCaptureFromOverlay()
            }
        }
        captureRow.addView(scanButton, weight())
        paused = prefs.getBoolean("capture_paused", false)
        pauseBtn = btn(if (paused) t("Resume", "Продолжить") else t("Pause", "Пауза")) {
            paused = !paused
            prefs.edit().putBoolean("capture_paused", paused).apply()
            sendCapture(if (paused) AppActions.ACTION_PAUSE_CAPTURE else AppActions.ACTION_RESUME_CAPTURE)
            pauseBtn?.text = if (paused) t("Resume", "Продолжить") else t("Pause", "Пауза")
            status?.text = if (paused) t("OCR paused", "OCR на паузе") else t("OCR resumed", "OCR продолжен")
        }
        pauseBtn?.isEnabled = captureActive
        captureRow.addView(pauseBtn, weight())
        captureRow.addView(
            btn(t("Stop", "Стоп")) {
                paused = false
                prefs.edit().putBoolean("capture_active", false).putBoolean("capture_paused", false).apply()
                sendCapture(AppActions.ACTION_STOP_CAPTURE)
                scanButton?.text = t("Start", "Старт")
                pauseBtn?.text = t("Pause", "Пауза")
                pauseBtn?.isEnabled = false
                status?.text = t(
                    "Capture stopped · last reading kept",
                    "Захват остановлен · последние данные сохранены"
                )
            },
            weight()
        )
        card.addView(captureRow)

        val savedPoints = TapPointStore.load(this)
        selectedEndpoint = TapEndpoint.required.firstOrNull { it !in savedPoints }
            ?: TapEndpoint.SHOP
        label(
            card,
            t("ACTION ENDPOINTS · ${savedPoints.size}/${TapEndpoint.required.size}", "ТОЧКИ ДЕЙСТВИЙ · ${savedPoints.size}/${TapEndpoint.required.size}"),
            10,
            "#6F879D",
            top = 12,
            bold = true
        )

        val tapRow = LinearLayout(this).apply { gravity = Gravity.CENTER }
        pointsButton = btn(t("Configure", "Настроить")) { openPointEditor() }
        tapRow.addView(pointsButton, weight())
        testEndpointButton = btn(t("Test: Shop", "Тест: Магазин")) { testSelectedEndpoint() }
        tapRow.addView(testEndpointButton, weight())
        tapRow.addView(btn(t("Run tap sequence", "Проверить цикл")) { testEndpointSequence() }, weight())
        card.addView(tapRow)
        updateTapControls()

        card.addView(
            btn(t("Quit HHT", "Выйти из HHT")) { quitAssistant() },
            LinearLayout.LayoutParams(-1, dp(40)).apply { topMargin = dp(8) }
        )

        val layout = params ?: WindowManager.LayoutParams(
            dp(54),
            dp(54),
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        )
        layout.width = dp(310)
        layout.height = -2
        view?.let { try { wm.removeView(it) } catch (_: Exception) { } }
        view = card
        wm.addView(card, layout)
        params = layout
        panelDragHandle.setOnTouchListener(dragPanelWindow(card))
        clampWindowPosition(card)
    }

    private fun initialTapStatus(points: Map<TapEndpoint, TapPoint>): String {
        if (TapAccessibilityService.isRunning()) return t("Testing an endpoint…", "Проверяю точку…")
        if (!TapAccessibilityService.isEnabled(this)) {
            return t("Tap access is not enabled", "Доступ для нажатий не включён")
        }
        val missing = TapEndpoint.required.filterNot { points.containsKey(it) }
        if (missing.isNotEmpty()) {
            val names = missing.joinToString(", ") { it.label(!ru) }
            return t("Configure: $names", "Не заданы: $names")
        }
        if (TapPointStore.isUsingBuiltInProfile(this)) {
            val profile = TapPointStore.profileLabel(this) ?: "NTE"
            return t(
                "Built-in profile loaded: $profile · verify each endpoint individually",
                "Загружен встроенный профиль: $profile · проверь каждую точку отдельно"
            )
        }
        return t("All ${TapEndpoint.required.size} endpoints configured · test them individually", "Все ${TapEndpoint.required.size} точки заданы · проверь каждую отдельно")
    }

    private fun updateTapControls() {
        val points = TapPointStore.load(this)
        pointsButton?.text = if (TapPointStore.isUsingBuiltInProfile(this)) {
            t("Edit profile", "Профиль")
        } else {
            t("Endpoints (${points.size}/${TapEndpoint.required.size})", "Точки (${points.size}/${TapEndpoint.required.size})")
        }
        testEndpointButton?.text = t(
            "Test: ${selectedEndpoint.label(true)}",
            "Тест: ${selectedEndpoint.label(false)}"
        )
        val running = TapAccessibilityService.isRunning() ||
            prefs.getBoolean("tap_sequence_running", false)
        testEndpointButton?.isEnabled = points.containsKey(selectedEndpoint) && !running
        tapStatus?.text = if (running) {
            t("Testing an endpoint…", "Проверяю точку…")
        } else {
            prefs.getString("tap_sequence_status", null)
                ?.takeIf { it.isNotBlank() }
                ?: initialTapStatus(points)
        }
    }

    private fun openPointEditor() {
        if (pointEditorView != null) return

        val display = DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(display)
        val screenWidth = display.widthPixels.coerceAtLeast(1)
        val screenHeight = display.heightPixels.coerceAtLeast(1)
        val aspectRatio = screenWidth.toFloat() / screenHeight.toFloat()
        val points = TapPointStore.load(this).toMutableMap()
        val history = mutableListOf<Map<TapEndpoint, TapPoint>>()
        selectedEndpoint = TapEndpoint.required.firstOrNull { it !in points }
            ?: TapEndpoint.SHOP

        val root = FrameLayout(this).apply {
            setBackgroundColor(0x22000000)
            isClickable = true
        }
        val markerLayer = FrameLayout(this).apply {
            isClickable = false
            isFocusable = false
        }
        root.addView(
            markerLayer,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        val instruction = TextView(this).apply {
            text = t(
                "Select an action and tap its target. Drag markers to fine-tune positions.",
                "Выбери действие и нажми кнопку в игре. Маркеры можно перетаскивать для точной настройки."
            )
            textSize = 12f
            setTextColor(Color.WHITE)
        }
        val countText = TextView(this).apply {
            textSize = 11f
            setTextColor(Color.rgb(108, 216, 213))
            typeface = Typeface.DEFAULT_BOLD
        }

        val toolbar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = shape(Color.rgb(15, 22, 32), dp(16))
            elevation = dp(8).toFloat()
        }
        val dragHandle = TextView(this).apply {
            text = t("⠿  DRAG PANEL", "⠿  ПЕРЕМЕСТИТЬ ПАНЕЛЬ")
            textSize = 10f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(Color.rgb(108, 216, 213))
            setPadding(0, dp(3), 0, dp(5))
            isClickable = true
        }
        toolbar.addView(dragHandle, LinearLayout.LayoutParams(-1, dp(24)))
        toolbar.addView(instruction)
        toolbar.addView(countText, LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = dp(5)
        })

        val endpointButtons = linkedMapOf<TapEndpoint, Button>()
        val endpointRow = LinearLayout(this).apply { gravity = Gravity.CENTER }
        TapEndpoint.required.forEach { endpoint ->
            val button = btn(endpoint.label(!ru)) {
                selectedEndpoint = endpoint
                refreshEndpointButtons(endpointButtons)
                updateEditorCount(countText, points)
                instruction.text = t(
                    "Now tap the game button: ${endpoint.label(true)}",
                    "Теперь нажми игровую кнопку: ${endpoint.label(false)}"
                )
            }
            endpointButtons[endpoint] = button
            endpointRow.addView(button, weight())
        }
        toolbar.addView(endpointRow, LinearLayout.LayoutParams(-1, dp(40)).apply {
            topMargin = dp(8)
        })

        val toolbarButtons = LinearLayout(this).apply { gravity = Gravity.CENTER }
        val undoButton = btn(t("Undo", "Назад")) {
            if (history.isNotEmpty()) {
                points.clear()
                points.putAll(history.removeAt(history.lastIndex))
                TapPointStore.save(this@OverlayService, points)
                redrawPointMarkers(markerLayer, root, points, history, screenWidth, screenHeight)
                updateEditorCount(countText, points)
                refreshEndpointButtons(endpointButtons)
            }
        }
        val clearButton = btn(t("Defaults", "Сброс")) {
            history.add(points.toMap())
            TapPointStore.resetToBuiltIn(this@OverlayService)
            points.clear()
            points.putAll(
                TapPointStore.loadBuiltInProfile(this@OverlayService, screenWidth, screenHeight)
            )
            redrawPointMarkers(markerLayer, root, points, history, screenWidth, screenHeight)
            updateEditorCount(countText, points)
            refreshEndpointButtons(endpointButtons)
        }
        val doneButton = btn(t("Done", "Готово")) { finishPointEditor() }
        toolbarButtons.addView(undoButton, weight())
        toolbarButtons.addView(clearButton, weight())
        toolbarButtons.addView(doneButton, weight())
        toolbar.addView(toolbarButtons, LinearLayout.LayoutParams(-1, dp(40)).apply {
            topMargin = dp(8)
        })

        val toolbarWidth = (screenWidth - dp(24)).coerceAtLeast(dp(240)).coerceAtMost(dp(420))
        val toolbarLayout = FrameLayout.LayoutParams(toolbarWidth, -2).apply {
            gravity = Gravity.TOP or Gravity.START
            leftMargin = dp(12)
            topMargin = statusBarInset() + dp(8)
        }
        root.addView(toolbar, toolbarLayout)

        var dragStartRawX = 0f
        var dragStartRawY = 0f
        var dragStartLeft = toolbarLayout.leftMargin
        var dragStartTop = toolbarLayout.topMargin
        dragHandle.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    dragStartRawX = event.rawX
                    dragStartRawY = event.rawY
                    dragStartLeft = toolbarLayout.leftMargin
                    dragStartTop = toolbarLayout.topMargin
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val maxLeft = (screenWidth - toolbar.width).coerceAtLeast(0)
                    val maxTop = (screenHeight - toolbar.height).coerceAtLeast(0)
                    toolbarLayout.leftMargin = (dragStartLeft + event.rawX - dragStartRawX)
                        .roundToInt().coerceIn(0, maxLeft)
                    toolbarLayout.topMargin = (dragStartTop + event.rawY - dragStartRawY)
                        .roundToInt().coerceIn(0, maxTop)
                    toolbar.layoutParams = toolbarLayout
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> true
                else -> true
            }
        }

        root.setOnTouchListener { _, event ->
            if (event.action == MotionEvent.ACTION_UP) {
                // This window is full-screen (LAYOUT_IN_SCREEN | LAYOUT_NO_LIMITS).
                // Capture raw display pixels, the same coordinate space consumed
                // by GestureDescription and used by the fullscreen marker layer.
                // MotionEvent.getX/getY are local to the overlay view.
                // Convert through the actual view origin instead of relying
                // on getRawX/getRawY, which can diverge under magnification
                // and window positioning.
                val rootOrigin = IntArray(2)
                root.getLocationOnScreen(rootOrigin)
                val x = (rootOrigin[0] + event.x).roundToInt().coerceIn(0, screenWidth - 1)
                val y = (rootOrigin[1] + event.y).roundToInt().coerceIn(0, screenHeight - 1)
                if (x in 0 until screenWidth && y in 0 until screenHeight) {
                    history.add(points.toMap())
                    points[selectedEndpoint] = TapPoint(
                        endpoint = selectedEndpoint,
                        xRatio = x.toFloat() / screenWidth,
                        yRatio = y.toFloat() / screenHeight,
                        aspectRatio = aspectRatio
                    )
                    TapPointStore.save(this@OverlayService, points)
                    instruction.text = t(
                        "Saved ${selectedEndpoint.label(true)}. Select another action or finish.",
                        "Сохранена точка «${selectedEndpoint.label(false)}». Выбери следующую или нажми «Готово»."
                    )
                    redrawPointMarkers(markerLayer, root, points, history, screenWidth, screenHeight)
                    updateEditorCount(countText, points)
                    refreshEndpointButtons(endpointButtons)
                }
            }
            true
        }

        refreshEndpointButtons(endpointButtons)
        updateEditorCount(countText, points)
        val layout = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = 0
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                setFitInsetsTypes(0)
                setFitInsetsSides(0)
            }
        }
        pointEditorView = root
        pointEditorParams = layout
        wm.addView(root, layout)
        root.requestApplyInsets()
        root.post {
            redrawPointMarkers(markerLayer, root, points, history, screenWidth, screenHeight)
        }
    }

    private fun refreshEndpointButtons(buttons: Map<TapEndpoint, Button>) {
        val points = TapPointStore.load(this)
        buttons.forEach { (endpoint, button) ->
            val configured = points.containsKey(endpoint)
            val selected = endpoint == selectedEndpoint
            button.text = buildString {
                append(endpoint.label(!ru))
                if (configured) append(" ✓")
            }
            button.background = shape(
                if (selected) Color.rgb(28, 126, 128) else Color.rgb(34, 48, 64),
                dp(10)
            )
        }
    }

    private fun updateEditorCount(view: TextView, points: Map<TapEndpoint, TapPoint>) {
        val summary = TapEndpoint.required.joinToString("  ·  ") { endpoint ->
            "${endpoint.shortLabel}: ${if (points.containsKey(endpoint)) "✓" else "—"}"
        }
        view.text = t(
            "Configured ${points.size}/${TapEndpoint.required.size}  ·  $summary",
            "Настроено ${points.size}/${TapEndpoint.required.size}  ·  $summary"
        )
    }

    private fun redrawPointMarkers(
        layer: FrameLayout,
        root: FrameLayout,
        points: MutableMap<TapEndpoint, TapPoint>,
        history: MutableList<Map<TapEndpoint, TapPoint>>,
        screenWidth: Int,
        screenHeight: Int
    ) {
        layer.removeAllViews()
        val layerOrigin = IntArray(2)
        layer.getLocationOnScreen(layerOrigin)
        TapEndpoint.required.forEach { endpoint ->
            val point = points[endpoint] ?: return@forEach
            val markerSize = dp(36)
            val marker = TextView(this).apply {
                text = endpoint.shortLabel
                textSize = 12f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                setTextColor(Color.WHITE)
                background = shape(
                    if (endpoint == selectedEndpoint) Color.rgb(28, 126, 128)
                    else Color.rgb(28, 166, 164),
                    markerSize
                )
                elevation = dp(4).toFloat()
            }
            val layout = FrameLayout.LayoutParams(markerSize, markerSize).apply {
                // Saved values are display coordinates; FrameLayout margins
                // are local to this overlay window.
                leftMargin = (point.xRatio * screenWidth).roundToInt() - layerOrigin[0] - markerSize / 2
                topMargin = (point.yRatio * screenHeight).roundToInt() - layerOrigin[1] - markerSize / 2
            }
            var markerDownX = 0f
            var markerDownY = 0f
            val original = points[endpoint] ?: return@forEach
            marker.setOnTouchListener { markerView, event ->
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        history.add(points.toMap())
                        markerDownX = event.rawX
                        markerDownY = event.rawY
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val lp = markerView.layoutParams as FrameLayout.LayoutParams
                        lp.leftMargin = (lp.leftMargin + event.rawX - markerDownX).roundToInt()
                            .coerceIn(0, (layer.width - markerSize).coerceAtLeast(0))
                        lp.topMargin = (lp.topMargin + event.rawY - markerDownY).roundToInt()
                            .coerceIn(0, (layer.height - markerSize).coerceAtLeast(0))
                        markerDownX = event.rawX
                        markerDownY = event.rawY
                        markerView.layoutParams = lp
                        true
                    }
                    MotionEvent.ACTION_UP -> {
                        val lp = markerView.layoutParams as FrameLayout.LayoutParams
                        val currentLayerOrigin = IntArray(2)
                        layer.getLocationOnScreen(currentLayerOrigin)
                        val clampedX = (currentLayerOrigin[0] + lp.leftMargin + markerSize / 2)
                            .coerceIn(0, screenWidth - 1)
                        val clampedY = (currentLayerOrigin[1] + lp.topMargin + markerSize / 2)
                            .coerceIn(0, screenHeight - 1)
                        points[endpoint] = TapPoint(
                            endpoint = endpoint,
                            xRatio = clampedX.toFloat() / screenWidth,
                            yRatio = clampedY.toFloat() / screenHeight,
                            aspectRatio = original.aspectRatio
                        )
                        TapPointStore.save(this@OverlayService, points)
                        true
                    }
                    MotionEvent.ACTION_CANCEL -> true
                    else -> true
                }
            }
            layer.addView(marker, layout)
        }
    }

    private fun finishPointEditor() {
        pointEditorView?.let {
            try { wm.removeView(it) } catch (_: Exception) { }
        }
        pointEditorView = null
        pointEditorParams = null
        panel()
    }

    private fun testEndpointSequence() {
        if (TapAccessibilityService.isRunning()) {
            tapStatus?.text = t("A tap sequence is already running", "Последовательность уже выполняется")
            return
        }
        try {
            val savedPoints = TapPointStore.load(this)
            val points = TapEndpoint.required.map { endpoint ->
                savedPoints[endpoint] ?: run {
                    tapStatus?.text = t("Configure all endpoints first", "Сначала настрой все точки")
                    openPointEditor()
                    return
                }
            }
            if (!TapAccessibilityService.isEnabled(this) || !TapAccessibilityService.isConnected()) {
                tapStatus?.text = t("Enable and connect HHT Tap Control first", "Сначала включи и подключи HHT Tap Control")
                try { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) { }
                return
            }
            val display = DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(display)
            val aspect = display.widthPixels.toFloat() / display.heightPixels.toFloat()
            if (points.any { abs(it.aspectRatio - aspect) > 0.12f }) {
                tapStatus?.text = t("Screen orientation changed. Re-add the endpoints.", "Ориентация изменилась. Добавь точки заново.")
                return
            }
            val dialog = android.app.AlertDialog.Builder(this)
                .setTitle(t("Test endpoint sequence", "Проверка последовательности"))
                .setMessage(t("This taps Shop → Hammer (once) → Exit → Claim reward. It is not the OCR-controlled full automation loop. Continue only while the Owner Selection screen is open.", "Будут нажаты Магазин → Молоток (один раз) → Выход → Получить. Это не полный OCR-цикл. Запускай только на экране «Подборка владельца»."))
                .setNegativeButton(t("Cancel", "Отмена"), null)
                .setPositiveButton(t("Run", "Запустить")) { dialogInterface, _ ->
                    // Dismiss the confirmation window first. A SAW dialog can
                    // remain in the compositor for a frame after dismiss().
                    dialogInterface.dismiss()
                    Handler(Looper.getMainLooper()).post {
                        try {
                            hideAssistantOverlaysForTap()
                            publishTapState(
                                true,
                                t("Preparing sequence…", "Подготавливаю последовательность…")
                            )
                            // Give WindowManager/compositor time to remove every
                            // HHT overlay before the first injected game touch.
                            Handler(Looper.getMainLooper()).postDelayed({
                                startEndpointSequence(
                                    points,
                                    display.widthPixels,
                                    display.heightPixels
                                )
                            }, 450L)
                        } catch (error: Exception) {
                            val result = t(
                                "Sequence setup error: ${error.javaClass.simpleName}",
                                "Ошибка подготовки последовательности: ${error.javaClass.simpleName}"
                            )
                            panel()
                            tapStatus?.text = result
                            publishTapState(false, result)
                        }
                    }
                }
                .create()
            dialog.window?.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
            try {
                dialog.show()
            } catch (error: Exception) {
                tapStatus?.text = t("Could not show test confirmation: ${error.javaClass.simpleName}", "Не удалось показать подтверждение теста: ${error.javaClass.simpleName}")
            }
        } catch (error: Exception) {
            tapStatus?.text = t("Test setup error: ${error.javaClass.simpleName}", "Ошибка подготовки теста: ${error.javaClass.simpleName}")
        }
    }

    private fun startEndpointSequence(
        points: List<TapPoint>,
        screenWidth: Int,
        screenHeight: Int
    ) {
        try {
            val started = TapAccessibilityService.runPoints(
                points,
                screenWidth,
                screenHeight
            ) { success, message ->
                val result = if (success) {
                    t(
                        "All ${points.size} Android gestures were dispatched; game response is not verified. $message",
                        "Android отправил все жесты (${points.size}); реакция игры не подтверждена. $message"
                    )
                } else {
                    t("Sequence failed: $message", "Последовательность прервана: $message")
                }
                publishTapState(false, result)
                restorePanelAfterTap(result)
            }

            if (started) {
                publishTapState(true, t("Running endpoint sequence…", "Выполняю последовательность…"))
            } else {
                val result = t(
                    "Could not start sequence. Check Accessibility service and retry.",
                    "Не удалось запустить последовательность. Проверь службу специальных возможностей и повтори."
                )
                panel()
                tapStatus?.text = result
                publishTapState(false, result)
            }
        } catch (error: Exception) {
            val result = t(
                "Sequence error: ${error.javaClass.simpleName}",
                "Ошибка последовательности: ${error.javaClass.simpleName}"
            )
            panel()
            tapStatus?.text = result
            publishTapState(false, result)
        }
    }

    private fun testSelectedEndpoint() {
        val endpoint = selectedEndpoint
        try {
            val point = TapPointStore.load(this)[endpoint]
            if (point == null) {
                tapStatus?.text = t(
                    "Configure ${endpoint.label(true)} first",
                    "Сначала настрой точку «${endpoint.label(false)}»"
                )
                openPointEditor()
                return
            }

            if (!TapAccessibilityService.isEnabled(this)) {
                tapStatus?.text = t(
                    "Enable HHT Tap Control in Accessibility settings",
                    "Включи HHT Tap Control в настройках специальных возможностей"
                )
                try {
                    startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                } catch (_: Exception) { }
                return
            }
            if (!TapAccessibilityService.isConnected()) {
                tapStatus?.text = t(
                    "HHT Tap Control is enabled but not connected. Reopen HHT or re-enable the service.",
                    "HHT Tap Control включён, но не подключён. Перезапусти HHT или повторно включи службу."
                )
                return
            }

            val display = DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(display)
            val currentAspect = display.widthPixels.toFloat() / display.heightPixels.toFloat()
            if (abs(point.aspectRatio - currentAspect) > 0.12f) {
                tapStatus?.text = t(
                    "Screen orientation changed. Re-add this endpoint.",
                    "Ориентация экрана изменилась. Добавь эту точку заново."
                )
                return
            }

            try {
                hideAssistantOverlaysForTap()
                val started = TapAccessibilityService.runPoints(
                    listOf(point),
                    display.widthPixels,
                    display.heightPixels
                ) { success, message ->
                    val result = if (success) {
                        t(
                            "Android completed the gesture for ${endpoint.label(true)}; game response is not confirmed.",
                            "Android завершил жест для «${endpoint.label(false)}», но реакция игры не подтверждена."
                        )
                    } else {
                        t("Test tap failed: $message", "Тестовое нажатие не выполнено: $message")
                    }
                    publishTapState(false, result)
                    restorePanelAfterTap(result)
                }

                if (!started) {
                    panel()
                    tapStatus?.text = t(
                        "HHT Tap Control could not start the test tap.",
                        "Не удалось выполнить тестовое нажатие."
                    )
                    publishTapState(false, t("Test tap could not start", "Не удалось запустить тест"))
                    return
                }
                publishTapState(
                    true,
                    t("Testing ${endpoint.label(true)}…", "Проверяю точку «${endpoint.label(false)}»…")
                )
            } catch (error: Exception) {
                try {
                    panel()
                    tapStatus?.text = t("Tap test error: ${error.javaClass.simpleName}", "Ошибка теста: ${error.javaClass.simpleName}")
                } catch (_: Exception) { }
                publishTapState(false, t("Tap test error: ${error.javaClass.simpleName}", "Ошибка теста: ${error.javaClass.simpleName}"))
            }
        } catch (error: Exception) {
            try { tapStatus?.text = t("Test setup error: ${error.javaClass.simpleName}", "Ошибка подготовки теста: ${error.javaClass.simpleName}") } catch (_: Exception) { }
        }
    }

    /**
     * Remove every HHT application-overlay window before injecting a touch.
     * Android 12+ can reject pass-through input when an untrusted SAW window
     * obscures the target application, even when the overlay is not clickable.
     */
    private fun hideAssistantOverlaysForTap() {
        tapDebugMarkerView?.let {
            try { wm.removeView(it) } catch (_: Exception) { }
        }
        tapDebugMarkerView = null
        finishPointEditorIfOpen()
        view?.let {
            try { wm.removeView(it) } catch (_: Exception) { }
        }
        view = null
        metrics = null
        energyMetrics = null
        status = null
        pauseBtn = null
        scanButton = null
        pointsButton = null
        testEndpointButton = null
        tapStatus = null
    }

    /**
     * The diagnostic marker is removed after 650 ms. Restore the HHT panel
     * only after it has gone, so no SAW overlay overlaps the next game input.
     */
    private fun restorePanelAfterTap(message: String) {
        Handler(Looper.getMainLooper()).postDelayed({
            try {
                panel()
                tapStatus?.text = message
            } catch (error: Exception) {
                publishTapState(false, t(
                    "Panel restore failed: ${error.javaClass.simpleName}",
                    "Не удалось восстановить панель: ${error.javaClass.simpleName}"
                ))
            }
        }, 850L)
    }

    /**
     * Draw a non-touchable crosshair at the exact pixel sent to dispatchGesture().
     * This is diagnostic only; it must never intercept the game's own touch.
     */
    private fun showTapDebugMarker(x: Int, y: Int) {
        tapDebugMarkerView?.let { old ->
            try { wm.removeView(old) } catch (_: Exception) { }
        }
        tapDebugMarkerView = null

        val tapX = x.toFloat()
        val tapY = y.toFloat()
        val marker = object : View(this) {
            private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

            override fun onDraw(canvas: Canvas) {
                super.onDraw(canvas)
                // Translate display pixels into this overlay window's local
                // canvas coordinates. The window origin is not assumed to be 0,0.
                val windowOrigin = IntArray(2)
                getLocationOnScreen(windowOrigin)
                val cx = tapX - windowOrigin[0]
                val cy = tapY - windowOrigin[1]
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = dp(3).toFloat()
                paint.color = Color.RED
                canvas.drawCircle(cx, cy, dp(15).toFloat(), paint)
                canvas.drawLine(cx - dp(21), cy, cx + dp(21), cy, paint)
                canvas.drawLine(cx, cy - dp(21), cx, cy + dp(21), paint)
                paint.style = Paint.Style.FILL
                paint.color = Color.YELLOW
                canvas.drawCircle(cx, cy, dp(3).toFloat(), paint)
            }
        }

        val markerParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            // A non-touchable SAW window above the Android 12 obscuring
            // opacity limit can block pass-through touches. Keep it at 0.5
            // and show it only after dispatchGesture has completed.
            alpha = 0.5f
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                setFitInsetsTypes(0)
                setFitInsetsSides(0)
            }
        }

        try {
            wm.addView(marker, markerParams)
            tapDebugMarkerView = marker
            marker.post { marker.invalidate() }
            Handler(Looper.getMainLooper()).postDelayed({
                if (tapDebugMarkerView === marker) {
                    try { wm.removeView(marker) } catch (_: Exception) { }
                    tapDebugMarkerView = null
                }
            }, 650L)
        } catch (_: Exception) {
            tapDebugMarkerView = null
        }
    }

    private fun publishTapState(running: Boolean, message: String) {
        prefs.edit()
            .putBoolean("tap_sequence_running", running)
            .putString("tap_sequence_status", message)
            .apply()
        sendBroadcast(
            Intent(AppActions.ACTION_TAP_SEQUENCE_STATE)
                .setPackage(packageName)
                .putExtra(AppActions.EXTRA_TAP_RUNNING, running)
                .putExtra(AppActions.EXTRA_TAP_STATUS, message)
        )
    }

    private fun finishPointEditorIfOpen() {
        pointEditorView?.let {
            try { wm.removeView(it) } catch (_: Exception) { }
        }
        pointEditorView = null
        pointEditorParams = null
    }

    private fun collapse() {
        view?.let { try { wm.removeView(it) } catch (_: Exception) { } }
        view = null
        metrics = null
        energyMetrics = null
        status = null
        pauseBtn = null
        scanButton = null
        pointsButton = null
        testEndpointButton = null
        tapStatus = null
        bubble()
    }

    private fun dragPanelWindow(target: View): View.OnTouchListener {
        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var moved = false

        return View.OnTouchListener { _, event ->
            val currentParams = params
            if (currentParams == null) {
                false
            } else {
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        downX = event.rawX
                        downY = event.rawY
                        startX = currentParams.x
                        startY = currentParams.y
                        moved = false
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = (event.rawX - downX).roundToInt()
                        val dy = (event.rawY - downY).roundToInt()
                        if (abs(dx) + abs(dy) > dp(5)) moved = true

                        val display = DisplayMetrics()
                        @Suppress("DEPRECATION")
                        wm.defaultDisplay.getRealMetrics(display)
                        val maxX = (display.widthPixels - target.width - dp(8)).coerceAtLeast(dp(8))
                        val minY = dp(8)
                        val maxY = (display.heightPixels - target.height - dp(8)).coerceAtLeast(minY)
                        currentParams.x = (startX + dx).coerceIn(dp(8), maxX)
                        currentParams.y = (startY + dy).coerceIn(minY, maxY)
                        try { wm.updateViewLayout(target, currentParams) } catch (_: Exception) { }
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> true
                    else -> false
                }
            }
        }
    }

    private fun drag(): View.OnTouchListener {
        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var moved = false

        return View.OnTouchListener { _, event ->
            val currentParams = params
            if (currentParams == null) {
                false
            } else {
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        downX = event.rawX
                        downY = event.rawY
                        startX = currentParams.x
                        startY = currentParams.y
                        moved = false
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = (event.rawX - downX).toInt()
                        val dy = (event.rawY - downY).toInt()
                        if (abs(dx) + abs(dy) > dp(5)) moved = true
                        val display = DisplayMetrics()
                        @Suppress("DEPRECATION")
                        wm.defaultDisplay.getRealMetrics(display)
                        val target = view
                        val targetWidth = target?.width?.takeIf { it > 0 } ?: dp(54)
                        val targetHeight = target?.height?.takeIf { it > 0 } ?: dp(54)
                        val minY = statusBarInset() + dp(8)
                        val maxX = (display.widthPixels - targetWidth - dp(8)).coerceAtLeast(dp(8))
                        val maxY = (display.heightPixels - navigationBarInset() - targetHeight - dp(8))
                            .coerceAtLeast(minY)
                        currentParams.x = (startX + dx).coerceIn(dp(8), maxX)
                        currentParams.y = (startY + dy).coerceIn(minY, maxY)
                        target?.let { wm.updateViewLayout(it, currentParams) }
                        true
                    }
                    MotionEvent.ACTION_UP -> {
                        if (!moved) panel()
                        true
                    }
                    else -> false
                }
            }
        }
    }

    private fun statusBarInset(): Int {
        val id = resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (id > 0) resources.getDimensionPixelSize(id) else dp(24)
    }

    private fun navigationBarInset(): Int {
        val id = resources.getIdentifier("navigation_bar_height", "dimen", "android")
        return if (id > 0) resources.getDimensionPixelSize(id) else dp(24)
    }

    private fun clampWindowPosition(target: View) {
        target.post {
            val p = params ?: return@post
            val display = DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(display)
            val minY = statusBarInset() + dp(8)
            val maxX = (display.widthPixels - target.width - dp(8)).coerceAtLeast(dp(8))
            val maxY = (display.heightPixels - navigationBarInset() - target.height - dp(8))
                .coerceAtLeast(minY)
            p.x = p.x.coerceIn(dp(8), maxX)
            p.y = p.y.coerceIn(minY, maxY)
            try { wm.updateViewLayout(target, p) } catch (_: Exception) { }
        }
    }

    private fun requestCaptureFromOverlay() {
        val launch = Intent(this, com.m1stor.hhtmobile.MainActivity::class.java).apply {
            action = AppActions.ACTION_REQUEST_CAPTURE
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
            )
        }
        try {
            startActivity(launch)
        } catch (_: Exception) {
            status?.text = t("Open HHT to start screen capture", "Открой HHT для запуска захвата экрана")
        }
    }

    private fun updateCaptureControls() {
        val active = prefs.getBoolean("capture_active", false)
        scanButton?.text = if (active) t("Scan", "Скан") else t("Start", "Старт")
        val isPaused = prefs.getBoolean("capture_paused", false)
        paused = isPaused
        pauseBtn?.text = if (isPaused) t("Resume", "Продолжить") else t("Pause", "Пауза")
        pauseBtn?.isEnabled = active
        status?.text = when {
            !active -> t("Capture stopped · last reading kept", "Захват остановлен · последние данные сохранены")
            isPaused -> t("OCR paused", "OCR на паузе")
            else -> t("Capture active", "Захват активен")
        }
    }

    private fun btn(text: String, action: () -> Unit) = Button(this).apply {
        this.text = text
        isAllCaps = false
        textSize = 11f
        minHeight = dp(38)
        minimumHeight = dp(38)
        setTextColor(Color.WHITE)
        background = shape(Color.rgb(34, 48, 64), dp(10))
        setOnClickListener { action() }
    }

    private fun weight() = LinearLayout.LayoutParams(0, dp(40), 1f).apply {
        marginEnd = dp(5)
    }

    private fun label(
        parent: LinearLayout,
        text: String,
        size: Int,
        color: String,
        top: Int = 0,
        bold: Boolean = false
    ): TextView = TextView(this).apply {
        this.text = text
        textSize = size.toFloat()
        setTextColor(Color.parseColor(color))
        if (bold) typeface = Typeface.DEFAULT_BOLD
        parent.addView(this, LinearLayout.LayoutParams(-1, -2).apply {
            if (top > 0) topMargin = dp(top)
        })
    }

    private fun shape(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = radius.toFloat()
    }

    private fun quitAssistant() {
        TapAccessibilityService.stopPoints()
        prefs.edit()
            .putBoolean("assistant_enabled", false)
            .putBoolean("capture_active", false)
            .putBoolean("capture_paused", false)
            .apply()
        sendCapture(AppActions.ACTION_STOP_CAPTURE)
        stopService(Intent(this, ScreenCaptureService::class.java))
        stopSelf()
    }

    private fun sendCapture(action: String) {
        sendBroadcast(Intent(action).setPackage(packageName))
    }

    override fun onDestroy() {
        finishPointEditorIfOpen()
        view?.let { try { wm.removeView(it) } catch (_: Exception) { } }
        view = null
        tapDebugMarkerView?.let { try { wm.removeView(it) } catch (_: Exception) { } }
        tapDebugMarkerView = null
        if (registered) try { unregisterReceiver(receiver) } catch (_: Exception) { }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
