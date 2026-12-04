package com.m1stor.hhtmobile.overlay

import android.app.Service
import android.app.ActivityManager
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
import com.m1stor.hhtmobile.BuildConfig
import com.m1stor.hhtmobile.capture.ScreenCaptureService
import com.m1stor.hhtmobile.capture.CounterOcr
import com.m1stor.hhtmobile.capture.ClickerIncomePolicy
import com.m1stor.hhtmobile.capture.ClickerCyclePolicy
import com.m1stor.hhtmobile.capture.ClickerVisitorRetryPolicy
import com.m1stor.hhtmobile.taps.TapAccessibilityService
import com.m1stor.hhtmobile.taps.TapEndpoint
import com.m1stor.hhtmobile.taps.TapPoint
import com.m1stor.hhtmobile.taps.TapPointStore
import kotlin.math.abs
import kotlin.math.roundToInt

class OverlayService : Service() {
    private enum class ClickerState {
        IDLE,
        WAITING_FOR_EVENT_MENU,
        OPENING_SHOP,
        CONFIRMING_INCOME,
        HAMMERING,
        VERIFYING_HIT,
        EXITING_SHOP,
        CLAIMING_REWARD
    }

    private companion object {
        const val CLICKER_SCAN_RETRY_DELAY_MS = 300L
        const val CLICKER_SCAN_TIMEOUT_MS = 10_000L
        const val CLICKER_MIN_OCR_CONFIDENCE = 8
        const val CLICKER_INITIAL_READ_ATTEMPTS = 6
        const val CLICKER_MAX_SHOP_ATTEMPTS = 2
        const val CLICKER_MAX_OCR_TIMEOUTS = 2
        const val CLICKER_MAX_INVALID_OCR_RESULTS = 3
        const val CLICKER_MENU_POLL_INTERVAL_MS = 500L
        const val CLICKER_MENU_MAX_WAIT_MS = 20_000L
        const val CLICKER_FIRST_TAP_SETTLE_MS = 450L
        const val CLICKER_POST_SHOP_LOAD_DELAY_MS = 4_000L
    }

    private lateinit var wm: WindowManager
    private var view: View? = null
    private var pointEditorView: FrameLayout? = null
    private var pointEditorParams: WindowManager.LayoutParams? = null
    private var tapDebugMarkerView: View? = null
    private var registered = false
    private var params: WindowManager.LayoutParams? = null
    private var metrics: TextView? = null
    private var energyMetrics: TextView? = null
    private var pointsButton: Button? = null
    private var testEndpointButton: Button? = null
    private var clickerButton: Button? = null
    private var tapStatus: TextView? = null
    private var selectedEndpoint = TapEndpoint.SHOP

    private val clickerHandler = Handler(Looper.getMainLooper())
    private var clickerRunning = false
    private var clickerState = ClickerState.IDLE
    private var clickerGeneration = 0
    private var clickerAwaitingOcr = false
    private var clickerScanTimeout: Runnable? = null
    private var clickerLastConfirmed: CounterOcr.CounterValue? = null
    private var clickerReadAttempts = 0
    private var clickerShopAttempts = 0
    private var clickerNoProgressHammerRetries = 0
    private var clickerConsecutiveOcrTimeouts = 0
    private var clickerConsecutiveInvalidOcrResults = 0
    private var clickerCyclesCompleted = 0
    private var clickerBaselineCandidate: CounterOcr.CounterValue? = null
    private var clickerScreenWidth = 0
    private var clickerScreenHeight = 0

    private val prefs by lazy { getSharedPreferences("hht_mobile", MODE_PRIVATE) }
    private val ru get() = prefs.getString("lang", "en") == "ru"
    private fun t(en: String, rus: String) = if (ru) rus else en
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                AppActions.ACTION_OCR_RESULT -> {
                    val rawValue = intent.getStringExtra(AppActions.EXTRA_OCR_TEXT)
                        ?: t("Income not found", "Доход не найден")
                    val valid = intent.getBooleanExtra(AppActions.EXTRA_INCOME_VALID, false)
                    val current = intent.getIntExtra(AppActions.EXTRA_INCOME_CURRENT, -1)
                    val maximum = intent.getIntExtra(AppActions.EXTRA_INCOME_MAXIMUM, -1)
                    val value = if (BuildConfig.IS_DEV_BUILD) {
                        rawValue
                    } else if (valid && current >= 0 && maximum > 0) {
                        t("Income found: $current/$maximum", "Доход найден: $current/$maximum")
                    } else {
                        t("Income not found", "Доход не найден")
                    }
                    prefs.edit().putString("last_ocr_readout", value).apply()
                    metrics?.text = value
                    handleClickerOcr(intent)
                }
                AppActions.ACTION_ENERGY_RESULT -> {
                    val rawValue = intent.getStringExtra(AppActions.EXTRA_ENERGY_TEXT)
                        ?: t("Energy status unavailable", "Статус энергии недоступен")
                    val inEventMenu = intent.getBooleanExtra(
                        AppActions.EXTRA_ENERGY_IN_EVENT_MENU, false
                    )
                    val confirmed = intent.getBooleanExtra(
                        AppActions.EXTRA_ENERGY_CONFIRMED, false
                    )
                    val displayValue = if (BuildConfig.IS_DEV_BUILD) {
                        rawValue
                    } else {
                        stableEnergyDisplay(inEventMenu)
                    }
                    prefs.edit()
                        .putString("last_energy_status", displayValue)
                        .putBoolean("energy_in_event_menu", inEventMenu)
                        .putBoolean("energy_menu_confirmed", confirmed && inEventMenu)
                        .apply()
                    energyMetrics?.text = displayValue
                }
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
        header.addView(
            btn("⌄") { collapse() }.apply {
                minimumWidth = 0
                setPadding(0, 0, 0, 0)
                textSize = 11f
            },
            LinearLayout.LayoutParams(dp(40), dp(38))
        )
        header.addView(
            btn("✕") { exitApplication() }.apply {
                contentDescription = t("Close and exit HHT", "Закрыть и выйти из HHT")
                minimumWidth = 0
                setPadding(0, 0, 0, 0)
                textSize = 11f
                background = shape(Color.rgb(190, 48, 63), dp(10))
                setTextColor(Color.WHITE)
            },
            LinearLayout.LayoutParams(dp(40), dp(38))
        )
        card.addView(header)

        label(
            card,
            if (BuildConfig.IS_DEV_BUILD) t("INCOME OCR", "РАСПОЗНАВАНИЕ ДОХОДА") else t("INCOME", "ДОХОД"),
            10,
            "#6F879D",
            top = 9,
            bold = true
        )
        val savedReadout = prefs.getString("last_ocr_readout", null)
        metrics = label(
            card,
            savedReadout ?: t("Waiting for income…", "Ожидаю доход…"),
            15,
            "#F3F7FA",
            top = 5,
            bold = true
        )
        label(
            card,
            if (BuildConfig.IS_DEV_BUILD) t("ENERGY · EVENT MENU", "ЭНЕРГИЯ · МЕНЮ СОБЫТИЯ") else t("ENERGY", "ЭНЕРГИЯ"),
            10,
            "#6F879D",
            top = 9,
            bold = true
        )
        energyMetrics = label(
            card,
            if (BuildConfig.IS_DEV_BUILD) {
                prefs.getString("last_energy_status", null)
                    ?: t("Waiting for event-menu energy…", "Ожидаю энергию в меню события…")
            } else {
                stableEnergyDisplay(prefs.getBoolean("energy_in_event_menu", false))
            },
            12,
            "#F3F7FA",
            top = 4,
            bold = true
        )

        val savedPoints = TapPointStore.load(this)
        selectedEndpoint = TapEndpoint.required.firstOrNull { it !in savedPoints }
            ?: TapEndpoint.SHOP

        val tapRow = LinearLayout(this).apply { gravity = Gravity.CENTER }
        if (BuildConfig.IS_DEV_BUILD) {
            pointsButton = btn(t("Configure", "Настроить")) { openPointEditor() }
            tapRow.addView(pointsButton, weight())
            testEndpointButton = btn(t("Test: Shop", "Тест: Магазин")) { testSelectedEndpoint() }
            tapRow.addView(testEndpointButton, weight())
        }
        clickerButton = btn(
            if (BuildConfig.IS_DEV_BUILD) t("Start clicker", "Запустить кликер")
            else t("Start", "Запустить")
        ) {
            if (clickerRunning) {
                finishClicker(false, t("Clicker stopped by user", "Кликер остановлен пользователем"))
            } else {
                startClicker()
            }
        }
        if (BuildConfig.IS_DEV_BUILD) {
            tapRow.addView(clickerButton, weight())
        } else {
            tapRow.addView(clickerButton, LinearLayout.LayoutParams(-1, dp(44)))
        }
        card.addView(tapRow)
        if (BuildConfig.IS_DEV_BUILD) {
            tapStatus = label(
                card,
                prefs.getString("tap_sequence_status", null)
                    ?.takeIf { it.isNotBlank() }
                    ?: initialTapStatus(savedPoints),
                11,
                "#9EADBF",
                top = 8
            )
        }
        updateTapControls()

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

    private fun stableEnergyDisplay(inEventMenu: Boolean): String {
        val current = prefs.getInt("energy_current", -1)
        val maximum = prefs.getInt("energy_max", -1)
        return when {
            prefs.getBoolean("energy_confirmed", false) && current >= 0 && maximum > 0 ->
                t("Energy: $current/$maximum", "Энергия: $current/$maximum")
            inEventMenu ->
                t("Checking event-menu energy…", "Проверяю энергию в меню события…")
            else ->
                t("Energy not found", "Энергия не найдена")
        }
    }

    private fun initialTapStatus(points: Map<TapEndpoint, TapPoint>): String {
        if (!BuildConfig.IS_DEV_BUILD) {
            if (!TapAccessibilityService.isEnabled(this) || !TapAccessibilityService.isConnected()) {
                return t("Enable tap control to continue", "Включи службу нажатий")
            }
            if (!points.keys.containsAll(TapEndpoint.required)) {
                return t("This screen layout is not supported", "Этот формат экрана не поддерживается")
            }
            return t("Ready to start", "Готово к запуску")
        }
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
                "Built-in profile active: $profile",
                "Встроенный профиль активен: $profile"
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
        val running = clickerRunning || TapAccessibilityService.isRunning() ||
            prefs.getBoolean("tap_sequence_running", false)
        testEndpointButton?.isEnabled = points.containsKey(selectedEndpoint) && !running
        pointsButton?.isEnabled = !running
        clickerButton?.text = if (clickerRunning) {
            if (BuildConfig.IS_DEV_BUILD) t("Stop clicker", "Остановить кликер")
            else t("Stop", "Остановить")
        } else {
            if (BuildConfig.IS_DEV_BUILD) t("Start clicker", "Запустить кликер")
            else t("Start", "Запустить")
        }
        clickerButton?.isEnabled = clickerRunning || !running
        tapStatus?.text = if (clickerRunning) {
            prefs.getString("tap_sequence_status", null)
                ?.takeIf { it.isNotBlank() }
                ?: t("Clicker is running…", "Кликер работает…")
        } else if (running) {
            t("Tap action in progress…", "Выполняется нажатие…")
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

    private fun startClicker() {
        if (clickerRunning) return
        if (!prefs.getBoolean("capture_active", false)) {
            tapStatus?.text = t("Turn HHT on first", "Сначала включи HHT")
            return
        }
        if (TapAccessibilityService.isRunning()) {
            tapStatus?.text = t(
                "Another tap action is already running",
                "Другое нажатие уже выполняется"
            )
            return
        }
        if (!TapAccessibilityService.isEnabled(this) || !TapAccessibilityService.isConnected()) {
            tapStatus?.text = t(
                "Enable and connect HHT Tap Control first",
                "Сначала включи и подключи HHT Tap Control"
            )
            try {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (_: Exception) { }
            return
        }

        val points = TapPointStore.load(this)
        val missing = TapEndpoint.required.filterNot { points.containsKey(it) }
        if (missing.isNotEmpty()) {
            tapStatus?.text = t(
                "Missing clicker endpoints: ${missing.joinToString { it.label(true) }}",
                "Не заданы точки кликера: ${missing.joinToString { it.label(false) }}"
            )
            return
        }

        val display = DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(display)
        clickerScreenWidth = display.widthPixels
        clickerScreenHeight = display.heightPixels

        val dialog = android.app.AlertDialog.Builder(this)
            .setTitle(t("Start guarded clicker?", "Запустить защищённый кликер?"))
            .setMessage(
                t(
                    "Start from the Owner Selection event menu. HHT starts with any positive energy, farms income, taps Exit and Claim, then repeats after confirming the event menu. It stops when energy reaches 0. Stop is always available.",
                    "Запускай из меню «Подборка владельца». HHT начнёт цикл при любом количестве энергии выше нуля, наберёт доход, нажмёт Exit и Claim и повторит цикл после подтверждения меню. При 0 энергии остановится. Остановить можно в любой момент."
                )
            )
            .setNegativeButton(t("Cancel", "Отмена"), null)
            .setPositiveButton(t("Start", "Запустить")) { dialogInterface, _ ->
                dialogInterface.dismiss()
                // Give Android time to dismiss the overlay dialog before injecting a game tap.
                clickerHandler.postDelayed({ beginClicker() }, CLICKER_FIRST_TAP_SETTLE_MS)
            }
            .create()
        dialog.window?.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
        try {
            dialog.show()
        } catch (error: Exception) {
            tapStatus?.text = t(
                "Could not show clicker confirmation: ${error.javaClass.simpleName}",
                "Не удалось показать подтверждение кликера: ${error.javaClass.simpleName}"
            )
        }
    }

    private fun beginClicker() {
        if (clickerRunning) return
        clickerRunning = true
        clickerState = ClickerState.IDLE
        clickerGeneration += 1
        clickerAwaitingOcr = false
        clickerLastConfirmed = null
        clickerReadAttempts = 0
        clickerShopAttempts = 0
        clickerNoProgressHammerRetries = 0
        clickerConsecutiveOcrTimeouts = 0
        clickerConsecutiveInvalidOcrResults = 0
        clickerCyclesCompleted = 0
        clickerBaselineCandidate = null

        awaitEventMenuAndContinue()
    }

    /**
     * The energy OCR service marks the event menu only after it has recognized
     * the ratio twice and matched the visible Open shop button. This is the
     * gate before the first cycle and after every reward claim.
     */
    private fun awaitEventMenuAndContinue(attempt: Int = 0) {
        if (!clickerRunning) return
        clickerState = ClickerState.WAITING_FOR_EVENT_MENU

        val menuConfirmed = prefs.getBoolean("energy_in_event_menu", false) &&
            prefs.getBoolean("energy_menu_confirmed", false)
        val current = prefs.getInt("energy_current", -1)
        val maximum = prefs.getInt("energy_max", -1)

        if (menuConfirmed && current in 0..maximum && maximum > 0) {
            if (!ClickerCyclePolicy.hasEnoughEnergy(current, maximum)) {
                val summary = t(
                    "Completed ${clickerCyclesCompleted} cycle(s). Energy is ${current}/${maximum}; another run requires energy above 0.",
                    "Завершено циклов: ${clickerCyclesCompleted}. Энергия ${current}/${maximum}; для следующего запуска нужна энергия выше 0."
                )
                finishClicker(true, summary)
                return
            }

            clickerShopAttempts = 0
            clickerReadAttempts = 0
            publishTapState(
                true,
                t(
                    "Event menu confirmed · energy ${current}/${maximum} · starting cycle ${clickerCyclesCompleted + 1}",
                    "Меню события подтверждено · энергия ${current}/${maximum} · запускаю цикл ${clickerCyclesCompleted + 1}"
                )
            )
            tapShop()
            return
        }

        if (attempt * CLICKER_MENU_POLL_INTERVAL_MS >= CLICKER_MENU_MAX_WAIT_MS) {
            finishClicker(
                false,
                t(
                    "Event menu / energy was not confirmed within 20 seconds. No next taps were sent.",
                    "Меню события и энергия не подтвердились за 20 секунд. Следующие нажатия не отправлял."
                )
            )
            return
        }

        if (attempt == 0 || attempt % 3 == 0) {
            sendCapture(AppActions.ACTION_SCAN_ENERGY_NOW)
        }
        publishTapState(
            true,
            t(
                "Waiting for a confirmed event menu and energy reading…",
                "Ожидаю подтверждения меню события и распознавания энергии…"
            )
        )
        val generation = clickerGeneration
        clickerHandler.postDelayed({
            if (clickerRunning && clickerGeneration == generation) {
                awaitEventMenuAndContinue(attempt + 1)
            }
        }, CLICKER_MENU_POLL_INTERVAL_MS)
    }

    /**
     * Shop is always the first action in a clicker run. TapAccessibilityService
     * waits 3 seconds after the Shop gesture before invoking the completion callback.
     * If the income HUD never appears, retry the Shop endpoint once.
     */
    private fun tapShop() {
        if (!clickerRunning) return
        if (clickerShopAttempts >= CLICKER_MAX_SHOP_ATTEMPTS) {
            finishClicker(
                false,
                t("Could not open the shop after two attempts", "Не удалось открыть магазин после двух попыток")
            )
            return
        }

        clickerShopAttempts += 1
        clickerState = ClickerState.OPENING_SHOP
        clickerReadAttempts = 0
        clickerLastConfirmed = null
        hideAssistantOverlaysForTap()
        publishTapState(
            true,
            if (clickerShopAttempts == 1) {
                t("Opening shop · attempt 1/2…", "Открываю магазин · попытка 1/2…")
            } else {
                t("Retrying Shop · attempt 2/2…", "Повторно нажимаю Shop · попытка 2/2…")
            }
        )

        val generation = clickerGeneration
        clickerHandler.postDelayed({
            if (!clickerRunning || clickerGeneration != generation) return@postDelayed
            dispatchClickerEndpoint(TapEndpoint.SHOP) {
            if (!clickerRunning) return@dispatchClickerEndpoint
            clickerState = ClickerState.CONFIRMING_INCOME
            clickerReadAttempts = 0
            publishTapState(
                true,
                t(
                    "Shop tapped · waiting for the game countdown and income HUD…",
                    "Shop нажат · ожидаю завершения отсчёта и появления счётчика дохода…"
                )
            )
            restorePanelAfterTap(
                t("Waiting for the income counter…", "Ожидаю появления счётчика дохода…")
            )
            clickerHandler.postDelayed({
                if (clickerRunning && clickerGeneration == generation &&
                    clickerState == ClickerState.CONFIRMING_INCOME
                ) {
                    requestClickerIncomeScan()
                }
            }, CLICKER_POST_SHOP_LOAD_DELAY_MS)
            }
        }, CLICKER_FIRST_TAP_SETTLE_MS)
    }

    private fun dispatchClickerEndpoint(endpoint: TapEndpoint, onCompleted: () -> Unit) {
        if (!clickerRunning) return
        val point = TapPointStore.load(this)[endpoint]
        if (point == null) {
            finishClicker(
                false,
                t("Missing endpoint: ${endpoint.label(true)}", "Не задана точка: ${endpoint.label(false)}")
            )
            return
        }

        val started = TapAccessibilityService.runPoints(
            listOf(point),
            clickerScreenWidth,
            clickerScreenHeight
        ) { success, message ->
            if (!clickerRunning) return@runPoints
            if (!success) {
                finishClicker(
                    false,
                    t("Clicker tap failed: $message", "Нажатие кликера не выполнено: $message")
                )
            } else {
                onCompleted()
            }
        }
        if (!started) {
            finishClicker(
                false,
                t(
                    "Android could not start the ${endpoint.label(true)} gesture",
                    "Android не смог запустить нажатие «${endpoint.label(false)}»"
                )
            )
        }
    }

    private fun requestClickerIncomeScan() {
        if (!clickerRunning || clickerAwaitingOcr) return
        if (!prefs.getBoolean("capture_active", false)) {
            finishClicker(false, t("Screen capture stopped", "Захват экрана остановлен"))
            return
        }

        clickerReadAttempts += 1
        clickerAwaitingOcr = true
        val generation = clickerGeneration
        val timeout = Runnable {
            if (clickerRunning && clickerGeneration == generation && clickerAwaitingOcr) {
                clickerAwaitingOcr = false
                clickerConsecutiveOcrTimeouts += 1
                if (clickerState == ClickerState.VERIFYING_HIT) {
                    finishClicker(
                        false,
                        t(
                            "Income OCR did not respond after Hammer. Automation stopped instead of tapping blindly.",
                            "OCR не ответил после Hammer. Автоматизация остановлена, чтобы не нажимать вслепую."
                        )
                    )
                } else if (clickerConsecutiveOcrTimeouts >= CLICKER_MAX_OCR_TIMEOUTS) {
                    finishClicker(
                        false,
                        t(
                            "OCR timed out twice. Automation stopped safely instead of waiting indefinitely.",
                            "OCR дважды не ответил вовремя. Автоматизация безопасно остановлена."
                        )
                    )
                } else {
                    scheduleClickerScanRetry(
                        t("OCR response timed out · one retry", "OCR не ответил вовремя · одна повторная проверка")
                    )
                }
            }
        }
        clickerScanTimeout = timeout
        clickerHandler.postDelayed(timeout, CLICKER_SCAN_TIMEOUT_MS)
        sendCapture(AppActions.ACTION_SCAN_INCOME_NOW)
    }

    private fun handleClickerOcr(intent: Intent) {
        if (!clickerRunning || !clickerAwaitingOcr) return
        clickerScanTimeout?.let { clickerHandler.removeCallbacks(it) }
        clickerScanTimeout = null
        clickerAwaitingOcr = false
        clickerConsecutiveOcrTimeouts = 0

        val valid = intent.getBooleanExtra(AppActions.EXTRA_INCOME_VALID, false)
        val current = intent.getIntExtra(AppActions.EXTRA_INCOME_CURRENT, -1)
        val maximum = intent.getIntExtra(AppActions.EXTRA_INCOME_MAXIMUM, -1)
        val confidence = intent.getIntExtra(AppActions.EXTRA_INCOME_CONFIDENCE, -1)
        val reading = if (valid && current >= 0 && maximum > 0) {
            CounterOcr.CounterValue(current, maximum)
        } else {
            null
        }
        if (reading == null) {
            clickerConsecutiveInvalidOcrResults += 1
            if (clickerConsecutiveInvalidOcrResults >= CLICKER_MAX_INVALID_OCR_RESULTS) {
                finishClicker(
                    false,
                    t(
                        "Three consecutive OCR scans returned no valid income value. Automation stopped safely.",
                        "Три сканирования подряд не вернули корректный доход. Автоматизация безопасно остановлена."
                    )
                )
                return
            }
        } else {
            clickerConsecutiveInvalidOcrResults = 0
        }

        when (clickerState) {
            ClickerState.CONFIRMING_INCOME -> {
                if (reading == null) {
                    scheduleClickerScanRetry(
                        t(
                            "Income HUD not detected after Shop · scan ${clickerReadAttempts}/$CLICKER_INITIAL_READ_ATTEMPTS",
                            "После Shop счётчик дохода пока не найден · проверка ${clickerReadAttempts}/$CLICKER_INITIAL_READ_ATTEMPTS"
                        )
                    )
                    return
                }

                val first = clickerBaselineCandidate
                val tolerance = maxOf(6, (reading.maximum * 0.01f).toInt())
                if (first == null || first.maximum != reading.maximum ||
                    kotlin.math.abs(first.current - reading.current) > tolerance
                ) {
                    clickerBaselineCandidate = reading
                    scheduleClickerScanRetry(
                        t(
                            "Confirming initial income reading · ${reading.current}/${reading.maximum}",
                            "Подтверждаю начальный доход · ${reading.current}/${reading.maximum}"
                        )
                    )
                    return
                }

                val baseline = if (reading.current >= first.current) reading else first
                clickerBaselineCandidate = null
                clickerLastConfirmed = baseline
                clickerReadAttempts = 0
                publishTapState(
                    true,
                    t(
                        "Income confirmed: ${baseline.current}/${baseline.maximum}",
                        "Доход подтверждён: ${baseline.current}/${baseline.maximum}"
                    )
                )
                if (baseline.current >= baseline.maximum) {
                    completeChallengeAndClaimReward(baseline)
                } else {
                    startClickerHammer(precisionMode = baseline.current >= (baseline.maximum * 0.70f).toInt())
                }
            }

            ClickerState.VERIFYING_HIT -> {
                if (reading == null) {
                    finishClicker(
                        false,
                        t(
                            "Income was not recognized after Hammer. Automation stopped instead of tapping blindly.",
                            "Доход не распознан после Hammer. Автоматизация остановлена, чтобы не нажимать вслепую."
                        )
                    )
                    return
                }

                if (confidence < CLICKER_MIN_OCR_CONFIDENCE) {
                    finishClicker(
                        false,
                        t(
                            "Income OCR confidence was too low after Hammer. Check the game capture and try again.",
                            "У OCR слишком низкая уверенность после Hammer. Проверь захват игры и запусти снова."
                        )
                    )
                    return
                }

                val previous = clickerLastConfirmed
                if (!ClickerIncomePolicy.isProgress(
                        previous = previous,
                        current = reading,
                        confidence = confidence,
                        minimumConfidence = CLICKER_MIN_OCR_CONFIDENCE
                    )
                ) {
                    val reason = when {
                        previous == null -> t("No previous income value", "Нет предыдущего значения дохода")
                        reading.maximum != previous.maximum -> t("Income maximum changed during the hit", "Максимум дохода изменился после удара")
                        reading.current <= previous.current -> t("Income has not increased yet", "Доход пока не увеличился")
                        else -> t("Income progress not confirmed", "Прирост дохода не подтверждён")
                    }
                    scheduleNextHammerSeries(reason)
                    return
                }

                clickerLastConfirmed = reading
                clickerReadAttempts = 0
                clickerNoProgressHammerRetries = 0
                publishTapState(
                    true,
                    t(
                        "Income increased: ${reading.current}/${reading.maximum}",
                        "Доход увеличился: ${reading.current}/${reading.maximum}"
                    )
                )
                val precisionThreshold = (reading.maximum * 0.70f).toInt()
                if (reading.current >= reading.maximum) {
                    completeChallengeAndClaimReward(reading)
                } else {
                    startClickerHammer(precisionMode = reading.current >= precisionThreshold)
                }
            }

            else -> Unit
        }
    }

    private fun scheduleClickerScanRetry(reason: String) {
        if (clickerState != ClickerState.CONFIRMING_INCOME) {
            finishClicker(false, reason)
            return
        }

        if (clickerReadAttempts >= CLICKER_INITIAL_READ_ATTEMPTS) {
            if (clickerShopAttempts < CLICKER_MAX_SHOP_ATTEMPTS) {
                tapShop()
            } else {
                finishClicker(
                    false,
                    t(
                        "Shop did not open: income HUD was not detected. $reason",
                        "Магазин не открылся: счётчик дохода не найден. $reason"
                    )
                )
            }
            return
        }

        val generation = clickerGeneration
        publishTapState(
            true,
            t(
                "$reason · scan $clickerReadAttempts/$CLICKER_INITIAL_READ_ATTEMPTS",
                "$reason · проверка $clickerReadAttempts/$CLICKER_INITIAL_READ_ATTEMPTS"
            )
        )
        clickerHandler.postDelayed({
            if (clickerRunning && clickerGeneration == generation) {
                requestClickerIncomeScan()
            }
        }, CLICKER_SCAN_RETRY_DELAY_MS)
    }

    private fun scheduleNextHammerSeries(reason: String) {
        if (!clickerRunning) return
        clickerNoProgressHammerRetries += 1
        clickerReadAttempts = 0
        val retryDelay = ClickerVisitorRetryPolicy.retryDelayMs(clickerNoProgressHammerRetries)
        publishTapState(
            true,
            t(
                "No income progress ($reason) · repeating Hammer until it increases",
                "Доход не изменился ($reason) · повторяю Hammer до прироста"
            )
        )
        val generation = clickerGeneration
        clickerHandler.postDelayed({
            if (clickerRunning && clickerGeneration == generation) {
                startClickerHammer(retrySeries = true)
            }
        }, retryDelay)
    }

    private fun startClickerHammer(
        precisionMode: Boolean = clickerLastConfirmed?.let {
            it.current >= (it.maximum * 0.70f).toInt()
        } ?: false,
        retrySeries: Boolean = false
    ) {
        if (!clickerRunning) return
        clickerState = ClickerState.HAMMERING
        hideAssistantOverlaysForTap()
        val point = TapPointStore.load(this)[TapEndpoint.HAMMER]
        if (point == null) {
            finishClicker(false, t("Missing Hammer endpoint", "Не задана точка Hammer"))
            return
        }
        // Keep a slightly slower Android cadence to reduce dropped game inputs.
        // Every completed batch gets exactly one fresh income OCR verification.
        // If the counter has not increased, schedule another batch with backoff.
        // Keep one-hit/one-scan precision mode in the final 30%.
        val batchSize = if (precisionMode) 1 else 5
        publishTapState(
            true,
            when {
                retrySeries -> t(
                    "Repeating Hammer · $batchSize hits, then OCR",
                    "Повторяю Hammer · $batchSize удара, затем OCR"
                )
                precisionMode -> t("Precision mode · one Hammer hit, then OCR", "Точный режим · один удар Hammer, затем OCR")
                else -> t("Hammer batch · $batchSize hits, then OCR", "Серия Hammer · $batchSize удара, затем OCR")
            }
        )
        val started = TapAccessibilityService.runPoints(
            List(batchSize) { point },
            clickerScreenWidth,
            clickerScreenHeight
        ) { success, message ->
            if (!clickerRunning) return@runPoints
            if (!success) {
                finishClicker(false, t("Hammer batch failed: $message", "Серия Hammer не выполнена: $message"))
                return@runPoints
            }
            // Every successful Hammer series, including every retry series,
            // must be followed by a fresh income OCR scan before another series.
            verifyClickerHammerSeries(batchSize)
        }
        if (!started) {
            finishClicker(false, t("Android could not start Hammer", "Android не смог запустить Hammer"))
        }
    }

    private fun verifyClickerHammerSeries(batchSize: Int) {
        if (!clickerRunning) return
        clickerState = ClickerState.VERIFYING_HIT
        clickerReadAttempts = 0
        restorePanelAfterTap(
            t(
                "Checking income after $batchSize hits…",
                "Проверяю доход после $batchSize ударов…"
            )
        )
        requestClickerIncomeScan()
    }

    private fun completeChallengeAndClaimReward(value: CounterOcr.CounterValue) {
        if (!clickerRunning) return
        clickerState = ClickerState.EXITING_SHOP
        publishTapState(
            true,
            t(
                "Target reached: ${value.current}/${value.maximum} · exiting challenge",
                "Цель достигнута: ${value.current}/${value.maximum} · выхожу из испытания"
            )
        )
        hideAssistantOverlaysForTap()
        dispatchClickerEndpoint(TapEndpoint.EXIT) {
            if (!clickerRunning) return@dispatchClickerEndpoint
            clickerState = ClickerState.CLAIMING_REWARD
            publishTapState(true, t("Exit completed · claiming reward", "Выход выполнен · забираю награду"))
            dispatchClickerEndpoint(TapEndpoint.CLAIM) {
                if (!clickerRunning) return@dispatchClickerEndpoint
                clickerCyclesCompleted += 1
                // Invalidate the previous menu reading. The next cycle may start
                // only after ScreenCaptureService recognizes the event menu again.
                prefs.edit()
                    .putBoolean("energy_in_event_menu", false)
                    .putBoolean("energy_menu_confirmed", false)
                    .apply()
                publishTapState(
                    true,
                    t(
                        "Reward claim gesture completed · verifying return to event menu",
                        "Жест получения награды выполнен · проверяю возврат в меню события"
                    )
                )
                awaitEventMenuAndContinue()
            }
        }
    }

    private fun finishClicker(
        success: Boolean,
        message: String,
        restorePanel: Boolean = true
    ) {
        if (!clickerRunning && clickerState == ClickerState.IDLE) return
        clickerRunning = false
        clickerState = ClickerState.IDLE
        clickerGeneration += 1
        clickerAwaitingOcr = false
        clickerScanTimeout?.let { clickerHandler.removeCallbacks(it) }
        clickerScanTimeout = null
        clickerLastConfirmed = null
        clickerBaselineCandidate = null
        clickerNoProgressHammerRetries = 0
        clickerConsecutiveOcrTimeouts = 0
        clickerConsecutiveInvalidOcrResults = 0
        prefs.edit().putBoolean("clicker_last_result_success", success).apply()
        TapAccessibilityService.stopPoints()
        publishTapState(false, message)
        if (restorePanel) restorePanelAfterTap(message)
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
        pointsButton = null
        testEndpointButton = null
        clickerButton = null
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
                // HHT palette: graphite base with teal/cyan accents.
                paint.style = Paint.Style.FILL
                paint.color = Color.argb(190, 15, 22, 32)
                canvas.drawCircle(cx, cy, dp(23).toFloat(), paint)

                paint.style = Paint.Style.STROKE
                paint.strokeCap = Paint.Cap.ROUND
                paint.strokeWidth = dp(5).toFloat()
                paint.color = Color.rgb(15, 22, 32)
                canvas.drawCircle(cx, cy, dp(17).toFloat(), paint)
                canvas.drawLine(cx - dp(22), cy, cx + dp(22), cy, paint)
                canvas.drawLine(cx, cy - dp(22), cx, cy + dp(22), paint)

                paint.strokeWidth = dp(2).toFloat() + 0.5f
                paint.color = Color.rgb(28, 166, 164)
                canvas.drawCircle(cx, cy, dp(17).toFloat(), paint)
                canvas.drawLine(cx - dp(22), cy, cx + dp(22), cy, paint)
                canvas.drawLine(cx, cy - dp(22), cx, cy + dp(22), paint)

                paint.style = Paint.Style.FILL
                paint.color = Color.WHITE
                canvas.drawCircle(cx, cy, dp(5).toFloat(), paint)
                paint.color = Color.rgb(108, 216, 213)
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
        pointsButton = null
        testEndpointButton = null
        clickerButton = null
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

    private fun exitApplication() {
        // Full HHT exit: stop input/capture, remove every HHT window and close
        // the dashboard task. Collapse remains a separate, non-destructive action.
        if (clickerRunning) {
            finishClicker(false, t("HHT closed", "HHT закрыт"), restorePanel = false)
        } else {
            TapAccessibilityService.stopPoints()
        }
        prefs.edit()
            .putBoolean("assistant_enabled", false)
            .putBoolean("capture_active", false)
            .apply()
        sendCapture(AppActions.ACTION_STOP_CAPTURE)
        stopService(Intent(this, ScreenCaptureService::class.java))
        tapDebugMarkerView?.let { try { wm.removeView(it) } catch (_: Exception) { } }
        tapDebugMarkerView = null
        finishPointEditorIfOpen()
        view?.let { try { wm.removeView(it) } catch (_: Exception) { } }
        view = null
        stopSelf()

        runCatching {
            val manager = getSystemService(ACTIVITY_SERVICE) as ActivityManager
            manager.appTasks.forEach { task -> task.finishAndRemoveTask() }
        }
    }

    private fun quitAssistant() {
        if (clickerRunning) {
            finishClicker(false, t("HHT disabled", "HHT выключен"), restorePanel = false)
        } else {
            TapAccessibilityService.stopPoints()
        }
        prefs.edit()
            .putBoolean("assistant_enabled", false)
            .putBoolean("capture_active", false)
            .apply()
        sendCapture(AppActions.ACTION_STOP_CAPTURE)
        stopService(Intent(this, ScreenCaptureService::class.java))
        stopSelf()
    }

    private fun sendCapture(action: String) {
        sendBroadcast(Intent(action).setPackage(packageName))
    }

    override fun onDestroy() {
        if (clickerRunning) {
            clickerRunning = false
            clickerGeneration += 1
            clickerScanTimeout?.let { clickerHandler.removeCallbacks(it) }
            TapAccessibilityService.stopPoints()
        }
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
