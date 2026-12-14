package com.byd.mapsoverlay

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat

/**
 * OverlayService V2.1:
 * - Standalone Floating Vehicle HUD
 * - Displays all selectable BYD Telemetry metrics (including HV Battery Temp & Cell Voltage)
 * - Preserves background-only opacity while keeping text 100% crisp
 */
class OverlayService : Service() {
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())

    private var windowManager: WindowManager? = null
    private var overlayView: View? = null
    private var windowParams: WindowManager.LayoutParams? = null
    private var lastZOrderReassertMs: Long = 0L
    private var lastGearStr: String? = null
    private var lastDashcamActive: Boolean? = null

    // V2 UI Views
    private var tvSoc: TextView? = null
    private var tvKwh: TextView? = null
    private var tvRealRange: TextView? = null
    private var tvDashRange: TextView? = null
    private var tvHvTemp: TextView? = null
    private var tvCellVolt: TextView? = null
    private var tvConsumption: TextView? = null
    private var tvInstPower: TextView? = null
    private var tvOutTemp: TextView? = null
    private var tvSoh: TextView? = null
    private var tv12v: TextView? = null
    private var tvTpms: TextView? = null
    private var tvOdo: TextView? = null
    private var tvAccel: TextView? = null
    private var tvCpuRam: TextView? = null
    private var tvTurnLeft: TextView? = null
    private var tvTurnRight: TextView? = null
    private var tvHeadlight: TextView? = null
    private var tvGear: TextView? = null
    private var tvSpeed: TextView? = null
    private var viewSocBar: MiniBatteryView? = null
    private var viewRangeBar: MiniRangeBarView? = null
    private var viewPowerBar: MiniPowerBarView? = null
    private var view12vDot: MiniStatusDotView? = null
    private var tvSmartBanner: TextView? = null
    private var lastSmartBannerMode: Int = 0 // 0=normal, 1=charging, 2=radar

    // Containers
    private var containerSoc: View? = null
    private var containerKwh: View? = null
    private var containerRealRange: View? = null
    private var containerDashRange: View? = null
    private var containerHvTemp: View? = null
    private var containerCellVolt: View? = null
    private var containerConsumption: View? = null
    private var containerInstPower: View? = null
    private var containerOutTemp: View? = null
    private var containerSoh: View? = null
    private var container12v: View? = null
    private var containerTpms: View? = null
    private var containerOdo: View? = null
    private var containerAccel: View? = null
    private var containerCpuRam: View? = null
    private var lastCpuTotal: Long = 0L
    private var lastCpuIdle: Long = 0L
    @Volatile private var cachedCpuPct: Int = 0
    @Volatile private var lastCpuReadMs: Long = 0L
    private val sysStatsExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "OverlaySysStats").apply { isDaemon = true }
    }
    private var containerGearSpeed: View? = null

    // System Status Views (Stock Bar Right Section)
    private var spacerStockLeft: View? = null
    private var spacerStockRight: View? = null
    private var containerStatusCamera: View? = null
    private var tvStatusCamera: TextView? = null
    private var containerStatusGps: View? = null
    private var tvStatusGps: TextView? = null
    private var containerStatusBt: View? = null
    private var tvStatusBt: TextView? = null
    private var containerStatusWifi: View? = null
    private var tvStatusWifi: TextView? = null
    private var containerStatusSim: View? = null
    private var tvStatusSim: TextView? = null

    private var systemStatusManager: SystemStatusManager? = null
    private var currentThemeTextColor: Int = android.graphics.Color.parseColor("#ECEFF1")

    // Dividers
    private var allDividers: List<View?> = emptyList()

    private lateinit var bydBridge: BydVehicleBridge
    private lateinit var sharedPreferences: SharedPreferences

    private val carStateReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val act = intent?.action ?: return
            when (act) {
                "com.byd.action.ACC_OFF",
                Intent.ACTION_SCREEN_OFF -> {
                    android.util.Log.i("OverlayService", "Car sleep event received: $act -> Entering dormant mode to protect 12V battery")
                    mainHandler.post { enterDormant() }
                }
                Intent.ACTION_SCREEN_ON,
                Intent.ACTION_USER_PRESENT,
                Intent.ACTION_USER_UNLOCKED,
                "android.intent.action.QUICKBOOT_POWERON",
                "com.htc.intent.action.QUICKBOOT_POWERON",
                "com.byd.action.ACC_ON",
                "com.byd.action.IGN_ON",
                "com.byd.intent.action.POWER_ON",
                "com.byd.intent.action.ACC_ON" -> {
                    android.util.Log.i("OverlayService", "Car wake event received: $act -> Restoring telemetry and overlay")
                    mainHandler.post { exitDormant() }
                }
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        // Start foreground immediately to comply with 5-second timeout on Android 8.0+
        startForeground(NOTIFICATION_ID, createNotification())

        HiddenApiBypass.exemptAll()
        AutoPermissionHelper.ensureTelemetryDaemon(this)

        sharedPreferences = getSharedPreferences("byd_overlay_prefs", Context.MODE_PRIVATE)

        bydBridge = BydVehicleBridge(this) { soc, consumption ->
            mainHandler.post {
                updateTelemetryDisplay(soc, consumption)
            }
        }
        bydBridge.startListening()

        createOverlayView()

        systemStatusManager = SystemStatusManager(this) { status ->
            mainHandler.post {
                updateSystemStatusUi(status)
            }
        }
        systemStatusManager?.startMonitoring()

        val filter = android.content.IntentFilter().apply {
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(Intent.ACTION_USER_UNLOCKED)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction("android.intent.action.QUICKBOOT_POWERON")
            addAction("com.htc.intent.action.QUICKBOOT_POWERON")
            addAction("com.byd.action.ACC_ON")
            addAction("com.byd.action.IGN_ON")
            addAction("com.byd.action.ACC_OFF")
            addAction("com.byd.intent.action.POWER_ON")
            addAction("com.byd.intent.action.ACC_ON")
        }
        try {
            registerReceiver(carStateReceiver, filter)
        } catch (_: Throwable) {}
        mainHandler.postDelayed(reconcileTick, RECONCILE_MS)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_UPDATE_DISTANCE -> Unit
            ACTION_RESET_POSITION -> resetPosition()
            ACTION_UPDATE_CONFIG -> {
                ensureOverlayAttachedAndVisible()
            }
            ACTION_CAR_SLEEP, ACTION_HIDE_OVERLAY -> enterDormant()
            ACTION_CAR_WAKE, ACTION_SHOW_OVERLAY -> exitDormant()
            else -> ensureOverlayAttachedAndVisible()
        }
        return START_STICKY
    }

    // ---- Overlay lifecycle: ONE owner. Every trigger (events, accessibility connect, timer) funnels here. ----
    private var attachedAccService: OverlayAccessibilityService? = null
    private var overlayCreatedAtMs = 0L
    private var lastWakeMs = SystemClock.elapsedRealtime()
    @Volatile private var dormant = false
    private var turnBlinkOn = false
    private var turnBlinkActive = false

    private val turnBlinkRunnable = object : Runnable {
        override fun run() {
            if (dormant || (!bydBridge.isLeftTurnOn && !bydBridge.isRightTurnOn) || !VehicleOverlayConfig.isShowTurnSignals(this@OverlayService)) {
                turnBlinkActive = false
                turnBlinkOn = false
                tvTurnLeft.setColorIfChanged(TURN_DIM_COLOR)
                tvTurnRight.setColorIfChanged(TURN_DIM_COLOR)
                return
            }
            turnBlinkOn = !turnBlinkOn
            val onCol = if (turnBlinkOn) TURN_YELLOW_COLOR else TURN_DIM_COLOR
            tvTurnLeft.setColorIfChanged(if (bydBridge.isLeftTurnOn) onCol else TURN_DIM_COLOR)
            tvTurnRight.setColorIfChanged(if (bydBridge.isRightTurnOn) onCol else TURN_DIM_COLOR)
            mainHandler.postDelayed(this, 380L)
        }
    }

    private fun enterDormant() {
        dormant = true
        turnBlinkActive = false
        mainHandler.removeCallbacks(turnBlinkRunnable)
        mainHandler.removeCallbacks(reconcileTick)
        flushDataUsageIfDirty()
        clearAllPulseAlerts()
        systemStatusManager?.stopMonitoring()
        bydBridge.stopListening()
        overlayView?.visibility = View.GONE
    }

    private fun exitDormant() {
        dormant = false
        lastWakeMs = SystemClock.elapsedRealtime()
        bydBridge.startListening()
        systemStatusManager?.startMonitoring()
        ensureOverlayAttachedAndVisible()
        mainHandler.removeCallbacks(reconcileTick)
        mainHandler.postDelayed(reconcileTick, RECONCILE_MS)
    }

    /** True when the window is missing, dead, or built on a stale/absent accessibility token. */
    private fun overlayNeedsRecreate(): Boolean {
        val v = overlayView ?: return true
        // addView attaches on the next frame; don't misread that as a dead window.
        if (!v.isAttachedToWindow && SystemClock.elapsedRealtime() - overlayCreatedAtMs > 1_500L) return true
        val acc = OverlayAccessibilityService.instance
        val onAccToken = windowParams?.type == WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        return if (acc != null) !onAccToken || attachedAccService !== acc else onAccToken
    }

    private val reconcileTick = object : Runnable {
        override fun run() {
            val pm = getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
            if (pm != null && !pm.isInteractive && SystemClock.elapsedRealtime() - lastWakeMs > 12_000L) {
                enterDormant()
                return
            }
            if (dormant) return
            try {
                if (overlayNeedsRecreate()) {
                    ensureOverlayAttachedAndVisible()
                } else {
                    applyHomeVisibility()
                }
                if (OverlayAccessibilityService.instance == null) {
                    AutoPermissionHelper.recoverStuckAccessibilityBinding(this@OverlayService)
                }
            } catch (t: Throwable) {
                android.util.Log.w("OverlayService", "reconcile failed: ${t.message}")
            }
            if (!dormant) {
                mainHandler.postDelayed(this, RECONCILE_MS)
            }
        }
    }

    private fun ensureOverlayAttachedAndVisible() {
        if (overlayNeedsRecreate()) {
            if (overlayView != null) {
                try { windowManager?.removeView(overlayView) } catch (_: Throwable) {}
            }
            overlayView = null
            windowParams = null
            attachedAccService = null
            lastHeadlightKey = Int.MIN_VALUE
            lastGearStr = null
            lastDashcamActive = null
            createOverlayView()
        } else {
            applyHomeVisibility()
            clampOverlayToScreenBounds()
            windowParams?.let { lp ->
                try {
                    windowManager?.updateViewLayout(overlayView, lp)
                } catch (_: Throwable) {
                    try { windowManager?.removeView(overlayView) } catch (_: Throwable) {}
                    overlayView = null
                    windowParams = null
                    attachedAccService = null
                    lastHeadlightKey = Int.MIN_VALUE
                    lastGearStr = null
                    lastDashcamActive = null
                    createOverlayView()
                }
            }
        }
        applyUserFieldPreferences()
        if (::bydBridge.isInitialized) {
            updateTelemetryDisplay(bydBridge.currentSoc, bydBridge.currentConsumption)
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        mainHandler.post {
            applyUserFieldPreferences()
            clampOverlayToScreenBounds()
        }
    }

    private fun clampOverlayToScreenBounds() {
        val params = windowParams ?: return
        val isStockBar = VehicleOverlayConfig.isStockBarMode(this)
        if (isStockBar && !sharedPreferences.contains(KEY_STOCK_OVERLAY_X)) {
            params.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            params.x = 0
            params.y = 6
            try {
                windowManager?.updateViewLayout(overlayView, params)
            } catch (_: Throwable) {}
            return
        }
        val view = overlayView ?: return
        val dm = resources.displayMetrics
        val screenW = dm.widthPixels
        val screenH = dm.heightPixels

        if (screenW < 500 || screenH < 300) return

        val viewW = if (view.width > 0) view.width else (300 * dm.density).toInt()
        val viewH = if (view.height > 0) view.height else (40 * dm.density).toInt()

        val maxX = (screenW - viewW).coerceAtLeast(0)
        val maxY = (screenH - viewH).coerceAtLeast(0)

        var changed = false
        if (params.x > maxX) {
            params.x = maxX
            changed = true
        }
        if (params.y > maxY) {
            params.y = maxY
            changed = true
        }
        if (changed) {
            val xKey = if (isStockBar) KEY_STOCK_OVERLAY_X else "overlay_x"
            val yKey = if (isStockBar) KEY_STOCK_OVERLAY_Y else "overlay_y"
            sharedPreferences.edit()
                .putInt(xKey, params.x)
                .putInt(yKey, params.y)
                .apply()
            try {
                windowManager?.updateViewLayout(overlayView, params)
            } catch (_: Exception) {}
        }
    }

    @SuppressLint("InflateParams", "ClickableViewAccessibility")
    private fun createOverlayView() {
        if (overlayView != null) return

        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val inflater = LayoutInflater.from(this)
        overlayView = inflater.inflate(R.layout.layout_vehicle_overlay_v2, null)

        val v = overlayView ?: return

        // Bind Text Views
        tvSoc = v.findViewById(R.id.tv_v2_soc)
        tvKwh = v.findViewById(R.id.tv_v2_kwh)
        tvRealRange = v.findViewById(R.id.tv_v2_real_range)
        tvDashRange = v.findViewById(R.id.tv_v2_dash_range)
        tvHvTemp = v.findViewById(R.id.tv_v2_hv_temp)
        tvCellVolt = v.findViewById(R.id.tv_v2_cell_volt)
        tvConsumption = v.findViewById(R.id.tv_v2_consumption)
        tvInstPower = v.findViewById(R.id.tv_v2_inst_power)
        tvOutTemp = v.findViewById(R.id.tv_v2_out_temp)
        tvSoh = v.findViewById(R.id.tv_v2_soh)
        tv12v = v.findViewById(R.id.tv_v2_12v)
        tvTpms = v.findViewById(R.id.tv_v2_tpms)
        tvOdo = v.findViewById(R.id.tv_v2_odo)
        tvAccel = v.findViewById(R.id.tv_v2_accel)
        tvCpuRam = v.findViewById(R.id.tv_v2_cpu_ram)
        tvTurnLeft = v.findViewById(R.id.tv_v2_turn_left)
        tvTurnRight = v.findViewById(R.id.tv_v2_turn_right)
        tvHeadlight = v.findViewById(R.id.tv_v2_headlight)
        tvGear = v.findViewById(R.id.tv_v2_gear)
        tvSpeed = v.findViewById(R.id.tv_v2_speed)
        viewSocBar = v.findViewById(R.id.view_v2_soc_bar)
        viewRangeBar = v.findViewById(R.id.view_v2_range_bar)
        viewPowerBar = v.findViewById(R.id.view_v2_power_bar)
        view12vDot = v.findViewById(R.id.view_v2_12v_dot)

        // Bind Containers
        containerSoc = v.findViewById(R.id.container_v2_soc)
        containerKwh = v.findViewById(R.id.container_v2_kwh)
        containerRealRange = v.findViewById(R.id.container_v2_real_range)
        containerDashRange = v.findViewById(R.id.container_v2_dash_range)
        containerHvTemp = v.findViewById(R.id.container_v2_hv_temp)
        containerCellVolt = v.findViewById(R.id.container_v2_cell_volt)
        containerConsumption = v.findViewById(R.id.container_v2_consumption)
        containerInstPower = v.findViewById(R.id.container_v2_inst_power)
        containerOutTemp = v.findViewById(R.id.container_v2_out_temp)
        containerSoh = v.findViewById(R.id.container_v2_soh)
        container12v = v.findViewById(R.id.container_v2_12v)
        containerTpms = v.findViewById(R.id.container_v2_tpms)
        containerOdo = v.findViewById(R.id.container_v2_odo)
        containerAccel = v.findViewById(R.id.container_v2_accel)
        containerCpuRam = v.findViewById(R.id.container_v2_cpu_ram)
        containerGearSpeed = v.findViewById(R.id.container_v2_gear_speed)

        // Bind System Status Views
        spacerStockLeft = v.findViewById(R.id.spacer_stock_left)
        spacerStockRight = v.findViewById(R.id.spacer_stock_right)
        containerStatusCamera = v.findViewById(R.id.container_status_camera)
        tvStatusCamera = v.findViewById(R.id.tv_status_camera)
        containerStatusCamera?.setOnClickListener {
            try {
                val launchIntent = packageManager.getLaunchIntentForPackage("com.byd.avc")
                    ?: packageManager.getLaunchIntentForPackage("com.byd.panoramiccamera")
                if (launchIntent != null) {
                    launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    startActivity(launchIntent)
                }
            } catch (_: Throwable) {}
        }
        containerStatusGps = v.findViewById(R.id.container_status_gps)
        tvStatusGps = v.findViewById(R.id.tv_status_gps)
        containerStatusBt = v.findViewById(R.id.container_status_bt)
        tvStatusBt = v.findViewById(R.id.tv_status_bt)
        containerStatusWifi = v.findViewById(R.id.container_status_wifi)
        tvStatusWifi = v.findViewById(R.id.tv_status_wifi)
        containerStatusSim = v.findViewById(R.id.container_status_sim)
        tvStatusSim = v.findViewById(R.id.tv_status_sim)

        // Bind Dividers
        allDividers = listOf(
            v.findViewById(R.id.divider_v2_1),
            v.findViewById(R.id.divider_v2_2),
            v.findViewById(R.id.divider_v2_dash_range),
            v.findViewById(R.id.divider_v2_hv_temp),
            v.findViewById(R.id.divider_v2_soh),
            v.findViewById(R.id.divider_v2_consumption),
            v.findViewById(R.id.divider_v2_cell_volt),
            v.findViewById(R.id.divider_v2_inst_power),
            v.findViewById(R.id.divider_v2_tpms),
            v.findViewById(R.id.divider_v2_12v),
            v.findViewById(R.id.divider_v2_out_temp),
            v.findViewById(R.id.divider_v2_odo),
            v.findViewById(R.id.divider_v2_7),
            v.findViewById(R.id.divider_v2_accel)
        )

        applyUserFieldPreferences()

        val accService = OverlayAccessibilityService.instance
        if (accService != null) {
            windowManager = accService.getSystemService(WINDOW_SERVICE) as WindowManager
        } else if (windowManager == null) {
            windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        }

        val candidateTypes = mutableListOf<Int>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            if (accService != null) {
                candidateTypes.add(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY)
            }
            candidateTypes.add(@Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_SYSTEM_ERROR)
            candidateTypes.add(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
        } else {
            candidateTypes.add(@Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_SYSTEM_ERROR)
            candidateTypes.add(@Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_SYSTEM_ALERT)
            candidateTypes.add(@Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE)
        }

        val isStockBar = VehicleOverlayConfig.isStockBarMode(this)
        val dm = resources.displayMetrics
        val realDm = android.util.DisplayMetrics()
        windowManager?.defaultDisplay?.getRealMetrics(realDm)
        val scale = (VehicleOverlayConfig.getScale(this) / 100f).coerceIn(0.7f, 2.0f)
        val statusBarHeightPx = if (isStockBar) 84 else ((42 * scale) * dm.density).toInt().coerceAtLeast(60)
        val hasOverscan = false
        val initialW = WindowManager.LayoutParams.WRAP_CONTENT
        val initialH = if (isStockBar) statusBarHeightPx else WindowManager.LayoutParams.WRAP_CONTENT
        val hasStockCustomPos = isStockBar && sharedPreferences.contains(KEY_STOCK_OVERLAY_X)
        val savedX = when {
            hasStockCustomPos -> sharedPreferences.getInt(KEY_STOCK_OVERLAY_X, 0)
            isStockBar -> 0
            else -> sharedPreferences.getInt("overlay_x", 245)
        }
        val savedY = when {
            hasStockCustomPos -> sharedPreferences.getInt(KEY_STOCK_OVERLAY_Y, 6)
            isStockBar -> if (hasOverscan) -statusBarHeightPx else 6
            else -> sharedPreferences.getInt("overlay_y", 32)
        }
        val initialGravity = if (isStockBar && !hasStockCustomPos) {
            Gravity.TOP or Gravity.CENTER_HORIZONTAL
        } else {
            Gravity.TOP or Gravity.START
        }

        windowParams = null
        attachedAccService = null
        val baseFlags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS

        for (layoutType in candidateTypes) {
            val params = WindowManager.LayoutParams(
                initialW,
                initialH,
                layoutType,
                baseFlags,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = initialGravity
                x = savedX
                y = savedY
            }

            try {
                windowManager?.addView(overlayView, params)
                windowParams = params
                overlayCreatedAtMs = SystemClock.elapsedRealtime()
                if (layoutType == WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY) {
                    attachedAccService = accService
                }
                break
            } catch (e: Exception) {
                android.util.Log.w("OverlayService", "Layout type $layoutType rejected: ${e.message}")
            }
        }
        if (windowParams == null) {
            overlayView = null
            return
        }

        // Show the overlay only while the launcher (HOME) is in front.
        OverlayAccessibilityService.foregroundListener = { pkg ->
            mainHandler.post { applyHomeVisibility(pkg) }
        }
        applyHomeVisibility()

        // Allow dragging from anywhere on the pill or stock bar.
        v.setOnTouchListener(object : View.OnTouchListener {
            private var initialX = 0
            private var initialY = 0
            private var initialTouchX = 0f
            private var initialTouchY = 0f
            private var isDragging = false

            override fun onTouch(view: View?, event: MotionEvent): Boolean {
                if (dormant || VehicleOverlayConfig.isPositionLocked(this@OverlayService)) return false
                val currentParams = windowParams ?: return false
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        if ((currentParams.gravity and Gravity.CENTER_HORIZONTAL) == Gravity.CENTER_HORIZONTAL) {
                            val loc = IntArray(2)
                            overlayView?.getLocationOnScreen(loc)
                            val screenWidth = resources.displayMetrics.widthPixels
                            val viewWidth = overlayView?.width ?: 300
                            val maxX = (screenWidth - viewWidth).coerceAtLeast(0)
                            initialX = loc[0].coerceIn(0, maxX)
                        } else {
                            initialX = currentParams.x
                        }
                        initialY = currentParams.y
                        initialTouchX = event.rawX
                        initialTouchY = event.rawY
                        isDragging = false
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = (event.rawX - initialTouchX).toInt()
                        val dy = (event.rawY - initialTouchY).toInt()
                        if (kotlin.math.abs(dx) > 8 || kotlin.math.abs(dy) > 8) {
                            isDragging = true
                        }
                        if (isDragging) {
                            val screenWidth = resources.displayMetrics.widthPixels
                            val screenHeight = resources.displayMetrics.heightPixels
                            val viewWidth = overlayView?.width ?: 300
                            val maxX = (screenWidth - viewWidth).coerceAtLeast(0)
                            val maxY = (screenHeight - (overlayView?.height ?: 60)).coerceAtLeast(0)
                            currentParams.gravity = Gravity.TOP or Gravity.START
                            currentParams.x = (initialX + dx).coerceIn(0, maxX)
                            currentParams.y = (initialY + dy).coerceIn(0, maxY)
                            try {
                                windowManager?.updateViewLayout(overlayView, currentParams)
                            } catch (_: Throwable) {}
                        }
                        return true
                    }
                    MotionEvent.ACTION_UP -> {
                        if (isDragging) {
                            val isStock = VehicleOverlayConfig.isStockBarMode(this@OverlayService)
                            val xKey = if (isStock) KEY_STOCK_OVERLAY_X else "overlay_x"
                            val yKey = if (isStock) KEY_STOCK_OVERLAY_Y else "overlay_y"
                            sharedPreferences.edit()
                                .putInt(xKey, currentParams.x)
                                .putInt(yKey, currentParams.y)
                                .apply()
                        }
                        return true
                    }
                }
                return false
            }
        })

        // Auto Boundary Enforcer: if the overlay expands or is near the right screen edge,
        // automatically shift it so that the tail end is NEVER cut off! (only for floating mode)
        v.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            val isStock = VehicleOverlayConfig.isStockBarMode(this)
            if (isStock && !sharedPreferences.contains(KEY_STOCK_OVERLAY_X)) return@addOnLayoutChangeListener
            val cp = windowParams ?: return@addOnLayoutChangeListener
            val w = v.width
            if (w <= 0) return@addOnLayoutChangeListener
            val sw = resources.displayMetrics.widthPixels
            val maxX = (sw - w).coerceAtLeast(0)
            if (cp.x > maxX) {
                cp.x = maxX
                val xKey = if (isStock) KEY_STOCK_OVERLAY_X else "overlay_x"
                try {
                    windowManager?.updateViewLayout(v, cp)
                    sharedPreferences.edit().putInt(xKey, maxX).apply()
                } catch (_: Throwable) {}
            }
        }
    }

    /** HOME + Reverse (R) display: show on Launcher HOME Activity or while reversing, fail open when accessibility is unavailable. */
    private fun applyHomeVisibility(pkg: String? = OverlayAccessibilityService.foregroundPackage) {
        val v = overlayView ?: return
        if (dormant) return
        val accReady = OverlayAccessibilityService.instance != null
        val isReversing = ::bydBridge.isInitialized && bydBridge.currentGear.equals("R", ignoreCase = true)
        val show = !accReady || pkg == null || OverlayAccessibilityService.isOnLauncherHome(pkg) || isReversing
        val target = if (show) View.VISIBLE else View.GONE
        if (v.visibility != target) v.visibility = target
    }

    private fun resetPosition() {
        val params = windowParams ?: return
        if (VehicleOverlayConfig.isStockBarMode(this)) {
            params.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            params.x = 0
            params.y = 6
            sharedPreferences.edit()
                .remove(KEY_STOCK_OVERLAY_X)
                .remove(KEY_STOCK_OVERLAY_Y)
                .apply()
            try {
                windowManager?.updateViewLayout(overlayView, params)
            } catch (_: Exception) {}
            return
        }
        val view = overlayView ?: return
        val dm = resources.displayMetrics
        val screenW = dm.widthPixels
        val screenH = dm.heightPixels

        val viewW = if (view.width > 0) view.width else (400 * dm.density).toInt()
        val viewH = if (view.height > 0) view.height else (40 * dm.density).toInt()

        val centerX = ((screenW - viewW) / 2).coerceAtLeast(20)
        val centerY = ((screenH - viewH) / 2).coerceAtLeast(20)

        params.x = centerX
        params.y = centerY
        sharedPreferences.edit().putInt("overlay_x", centerX).putInt("overlay_y", centerY).apply()
        try {
            windowManager?.updateViewLayout(overlayView, params)
        } catch (_: Exception) {}
    }

    private fun applyUserFieldPreferences() {
        lastSmartBannerMode = 0
        val isStockBar = VehicleOverlayConfig.isStockBarMode(this)
        val showSoc = VehicleOverlayConfig.isShowSoc(this)
        val showKwh = VehicleOverlayConfig.isShowRemainKwh(this)
        val showRealRange = VehicleOverlayConfig.isShowRealRange(this)
        val showDashRange = VehicleOverlayConfig.isShowDashboardRange(this)
        val showHvTemp = VehicleOverlayConfig.isShowHvBattTemp(this)
        val showCellVolt = VehicleOverlayConfig.isShowCellVoltage(this)
        val showConsumption = VehicleOverlayConfig.isShowConsumption50km(this)
        val showInstPower = VehicleOverlayConfig.isShowInstantPower(this)
        val showOutTemp = VehicleOverlayConfig.isShowOutsideTemp(this)
        val showSoh = VehicleOverlayConfig.isShowBatterySoh(this)
        val show12v = VehicleOverlayConfig.isShow12v(this)
        val showTpms = VehicleOverlayConfig.isShowTpmsPressure(this)
        val showOdo = VehicleOverlayConfig.isShowOdo(this)
        val showAccel = VehicleOverlayConfig.isShowAccel(this)
        val showGear = VehicleOverlayConfig.isShowGear(this)
        val showSpeed = VehicleOverlayConfig.isShowSpeed(this)
        val showGearSpeed = showGear || showSpeed

        containerSoc?.visibility = if (showSoc) View.VISIBLE else View.GONE
        containerKwh?.visibility = if (showKwh) View.VISIBLE else View.GONE
        containerRealRange?.visibility = if (showRealRange) View.VISIBLE else View.GONE
        containerDashRange?.visibility = if (showDashRange) View.VISIBLE else View.GONE
        containerHvTemp?.visibility = if (showHvTemp) View.VISIBLE else View.GONE
        containerCellVolt?.visibility = if (showCellVolt) View.VISIBLE else View.GONE
        containerConsumption?.visibility = if (showConsumption) View.VISIBLE else View.GONE
        containerInstPower?.visibility = if (showInstPower) View.VISIBLE else View.GONE
        containerOutTemp?.visibility = if (showOutTemp) View.VISIBLE else View.GONE
        containerSoh?.visibility = if (showSoh) View.VISIBLE else View.GONE
        container12v?.visibility = if (show12v) View.VISIBLE else View.GONE
        containerTpms?.visibility = if (showTpms) View.VISIBLE else View.GONE
        containerOdo?.visibility = if (showOdo) View.VISIBLE else View.GONE
        containerAccel?.visibility = if (showAccel) View.VISIBLE else View.GONE
        val anySys = VehicleOverlayConfig.isShowCpu(this) || VehicleOverlayConfig.isShowRam(this) || VehicleOverlayConfig.isShowNet(this)
        containerCpuRam?.visibility = if (anySys) View.VISIBLE else View.GONE
        containerGearSpeed?.visibility = if (showGearSpeed) View.VISIBLE else View.GONE
        tvGear?.visibility = if (showGear) View.VISIBLE else View.GONE
        tvSpeed?.visibility = if (showSpeed) View.VISIBLE else View.GONE

        // System status visibility
        val showSim = VehicleOverlayConfig.isShowSim(this)
        val showWifi = VehicleOverlayConfig.isShowWifi(this)
        val showGps = VehicleOverlayConfig.isShowGps(this)
        val showCamera = VehicleOverlayConfig.isShowCameraDvr(this)
        val showBt = VehicleOverlayConfig.isShowBluetooth(this)

        containerStatusSim?.visibility = if (showSim) View.VISIBLE else View.GONE
        containerStatusWifi?.visibility = if (showWifi) View.VISIBLE else View.GONE
        containerStatusGps?.visibility = if (showGps) View.VISIBLE else View.GONE
        containerStatusCamera?.visibility = if (showCamera) View.VISIBLE else View.GONE
        containerStatusBt?.visibility = if (showBt) View.VISIBLE else View.GONE

        // Portrait mode adaptive layout (1080px width: hide secondary metrics to prevent overflow)
        val isPortrait = resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT ||
                resources.displayMetrics.widthPixels < resources.displayMetrics.heightPixels
        if (isPortrait && isStockBar) {
            containerTpms?.visibility = View.GONE
            container12v?.visibility = View.GONE
            containerOutTemp?.visibility = View.GONE
            containerInstPower?.visibility = View.GONE
            containerCellVolt?.visibility = View.GONE
        }

        // Smart Divider Visibility: show divider only if the container before it is visible AND at least one container after it is visible
        val rootLayout = overlayView as? LinearLayout
        if (rootLayout != null) {
            val isVertical = VehicleOverlayConfig.isVerticalLayout(this)
            rootLayout.orientation = if (isVertical) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL

            for (div in allDividers) {
                if (div == null) continue
                val lp = div.layoutParams as? LinearLayout.LayoutParams ?: continue
                if (isVertical) {
                    lp.width = LinearLayout.LayoutParams.MATCH_PARENT
                    lp.height = (1 * resources.displayMetrics.density).toInt().coerceAtLeast(1)
                    lp.setMargins(0, (4 * resources.displayMetrics.density).toInt(), 0, (4 * resources.displayMetrics.density).toInt())
                } else {
                    lp.width = (1 * resources.displayMetrics.density).toInt().coerceAtLeast(1)
                    lp.height = (11 * resources.displayMetrics.density).toInt()
                    lp.setMargins((3 * resources.displayMetrics.density).toInt(), 0, (3 * resources.displayMetrics.density).toInt(), 0)
                }
                div.layoutParams = lp
            }

            // เรียงลำดับข้อมูลและเส้นคั่นตามที่ผู้ใช้ตั้งค่า (Field Order)
            val fieldPairMap = mapOf(
                "soc" to Pair(containerSoc, allDividers.getOrNull(0)),
                "kwh" to Pair(containerKwh, allDividers.getOrNull(1)),
                "real_range" to Pair(containerRealRange, allDividers.getOrNull(2)),
                "dash_range" to Pair(containerDashRange, allDividers.getOrNull(3)),
                "hv_temp" to Pair(containerHvTemp, allDividers.getOrNull(4)),
                "soh" to Pair(containerSoh, allDividers.getOrNull(5)),
                "consumption" to Pair(containerConsumption, allDividers.getOrNull(6)),
                "cell_volt" to Pair(containerCellVolt, allDividers.getOrNull(7)),
                "inst_power" to Pair(containerInstPower, allDividers.getOrNull(8)),
                "tpms" to Pair(containerTpms, allDividers.getOrNull(9)),
                "12v" to Pair(container12v, allDividers.getOrNull(10)),
                "out_temp" to Pair(containerOutTemp, allDividers.getOrNull(11)),
                "odo" to Pair(containerOdo, allDividers.getOrNull(12)),
                "accel" to Pair(containerAccel, allDividers.getOrNull(13)),
                "speed" to Pair(containerGearSpeed, null),
                "gear" to Pair(containerGearSpeed, null)
            )
            val orderedPairs = mutableListOf<Pair<View?, View?>>()
            val seenContainers = mutableSetOf<View?>()
            for (key in VehicleOverlayConfig.getFieldOrder(this)) {
                val pair = fieldPairMap[key] ?: continue
                if (pair.first != null && seenContainers.add(pair.first)) {
                    orderedPairs.add(pair)
                }
            }
            val viewsToReorder = orderedPairs.flatMap { listOfNotNull(it.first, it.second) }
            val firstIdx = viewsToReorder.mapNotNull { v ->
                val idx = rootLayout.indexOfChild(v)
                if (idx >= 0) idx else null
            }.minOrNull() ?: 0
            var removedBefore = 0
            for (v in viewsToReorder) {
                val idx = rootLayout.indexOfChild(v)
                if (idx >= 0) {
                    if (idx < firstIdx) removedBefore++
                    rootLayout.removeView(v)
                }
            }
            var insertIdx = (firstIdx - removedBefore).coerceIn(0, rootLayout.childCount)
            for (v in viewsToReorder) {
                rootLayout.addView(v, insertIdx++)
            }

            // Compute clean divider visibility dynamically in the reordered sequence (including divider before CPU/RAM)
            val tailVisible = containerCpuRam?.visibility == View.VISIBLE
            val allContainersAfter = orderedPairs.map { it.first }
            for (idx in orderedPairs.indices) {
                val (cont, div) = orderedPairs[idx]
                val contVis = cont?.visibility == View.VISIBLE
                val anyLaterVis = allContainersAfter.drop(idx + 1).any { it?.visibility == View.VISIBLE } || tailVisible
                val showDiv = contVis && anyLaterVis
                div?.visibility = if (showDiv) View.VISIBLE else View.GONE
                if (showDiv && div != null) {
                    div.setBackgroundColor(android.graphics.Color.parseColor("#45FFFFFF"))
                    val dLp = div.layoutParams as? LinearLayout.LayoutParams
                    if (dLp != null) {
                        val m = ((if (isStockBar) 8 else 6) * resources.displayMetrics.density).toInt()
                        dLp.setMargins(m, 0, m, 0)
                        div.layoutParams = dLp
                    }
                }
                val contLp = cont?.layoutParams as? LinearLayout.LayoutParams
                if (contLp != null) {
                    contLp.setMargins(0, 0, 0, 0)
                    cont.layoutParams = contLp
                }
            }
        }

        // จัดการโหมดการแสดงผล (Stock Bar Mode vs Floating Pill)
        val dragHandle = overlayView?.findViewById<View>(R.id.tv_drag_handle)
        val containerStockClock = overlayView?.findViewById<View>(R.id.container_stock_clock)

        val dm = resources.displayMetrics
        val statusBarHeightPx = if (isStockBar) 84 else (56 * dm.density).toInt().coerceAtLeast(84)

        // Custom Theme Colors (Text Color and Background Color)
        val textColorTheme = VehicleOverlayConfig.getTextColorTheme(this)
        val bgColorTheme = VehicleOverlayConfig.getBgColorTheme(this)

        val primaryTextColor = when (textColorTheme) {
            "cyan" -> android.graphics.Color.parseColor("#40C4FF")
            "emerald" -> android.graphics.Color.parseColor("#69F0AE")
            "amber" -> android.graphics.Color.parseColor("#FFB74D")
            "violet" -> android.graphics.Color.parseColor("#E1BEE7")
            else -> android.graphics.Color.parseColor("#ECEFF1") // "white"
        }
        currentThemeTextColor = primaryTextColor

        val textValueViews = listOf(
            tvSoc, tvKwh, tvDashRange, tvRealRange, tvHvTemp, tvCellVolt,
            tvConsumption, tvInstPower, tvOutTemp, tvSoh, tv12v, tvTpms,
            tvOdo, tvAccel, tvCpuRam, tvSpeed, tvGear
        )
        for (tv in textValueViews) {
            tv?.setTextColor(primaryTextColor)
        }
        lastGearStr = null

        val (bgColorInt, hairlineColorInt) = when (bgColorTheme) {
            "glass" -> Pair(android.graphics.Color.parseColor("#E6181E26"), android.graphics.Color.parseColor("#33FFFFFF"))
            "carbon" -> Pair(android.graphics.Color.parseColor("#F2121212"), android.graphics.Color.parseColor("#26FFFFFF"))
            "midnight" -> Pair(android.graphics.Color.parseColor("#F20D1B2A"), android.graphics.Color.parseColor("#2640C4FF"))
            "transparent" -> Pair(android.graphics.Color.parseColor("#00000000"), android.graphics.Color.parseColor("#14FFFFFF"))
            else -> Pair(android.graphics.Color.parseColor("#FF0B0E14"), android.graphics.Color.parseColor("#FF1A2433")) // "black"
        }

        if (isStockBar) {
            dragHandle?.visibility = View.GONE
            containerStockClock?.visibility = View.GONE
            spacerStockLeft?.visibility = View.GONE
            spacerStockRight?.visibility = View.GONE

            // Clean borderless OEM spacing for DVR & GPS
            val statusMargin = (12 * resources.displayMetrics.density).toInt()
            listOf(containerStatusCamera, containerStatusGps).forEach { c ->
                if (c != containerStatusCamera) c?.background = null
                val lp = c?.layoutParams as? LinearLayout.LayoutParams
                lp?.setMargins(0, 0, statusMargin, 0)
                c?.layoutParams = lp
            }

            overlayView?.background = null
            overlayView?.elevation = 0f
            windowParams?.let { lp ->
                val hasStockPos = sharedPreferences.contains(KEY_STOCK_OVERLAY_X)
                lp.width = WindowManager.LayoutParams.WRAP_CONTENT
                lp.height = statusBarHeightPx
                lp.flags = lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
                if (hasStockPos) {
                    lp.gravity = Gravity.TOP or Gravity.START
                    lp.x = sharedPreferences.getInt(KEY_STOCK_OVERLAY_X, 0)
                    lp.y = sharedPreferences.getInt(KEY_STOCK_OVERLAY_Y, 6)
                } else {
                    lp.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                    lp.x = 0
                    lp.y = 6
                }
                try {
                    windowManager?.updateViewLayout(overlayView, lp)
                } catch (_: Throwable) {}
            }
        } else {
            dragHandle?.visibility = View.VISIBLE
            containerStockClock?.visibility = View.GONE
            spacerStockLeft?.visibility = View.GONE
            spacerStockRight?.visibility = View.GONE

            if (bgColorTheme == "black") {
                overlayView?.setBackgroundResource(R.drawable.bg_kinex_dock_bar)
            } else if (bgColorTheme == "glass") {
                overlayView?.setBackgroundResource(R.drawable.bg_pill_liquid_glass)
            } else if (bgColorTheme == "transparent") {
                overlayView?.background = null
            } else {
                val pillDrawable = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                    cornerRadius = 16 * resources.displayMetrics.density
                    setColor(bgColorInt or 0xFF000000.toInt())
                    setStroke((1 * resources.displayMetrics.density).toInt().coerceAtLeast(1), hairlineColorInt)
                }
                overlayView?.background = pillDrawable
            }
            overlayView?.elevation = 8 * resources.displayMetrics.density
            val opacityPercent = VehicleOverlayConfig.getOpacity(this).coerceIn(0, 100)
            val bgAlpha255 = (opacityPercent * 255 / 100).coerceIn(0, 255)
            overlayView?.background?.mutate()?.alpha = bgAlpha255
            windowParams?.let { lp ->
                lp.width = WindowManager.LayoutParams.WRAP_CONTENT
                lp.height = WindowManager.LayoutParams.WRAP_CONTENT
                lp.gravity = Gravity.TOP or Gravity.START
                lp.flags = lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
                lp.x = sharedPreferences.getInt("overlay_x", 245)
                lp.y = sharedPreferences.getInt("overlay_y", 32)
                try {
                    windowManager?.updateViewLayout(overlayView, lp)
                } catch (_: Throwable) {}
            }
        }
        overlayView?.alpha = 1.0f

        // Native typography & padding scale (NEVER clips Surface boundary!)
        val userScale = (VehicleOverlayConfig.getScale(this) / 100f).coerceIn(0.7f, 2.0f)
        overlayView?.scaleX = 1.0f
        overlayView?.scaleY = 1.0f

        val allTv = listOf(
            tvSoc, tvKwh, tvRealRange, tvDashRange, tvHvTemp, tvCellVolt,
            tvConsumption, tvInstPower, tvOutTemp, tvSoh,
            tv12v, tvTpms, tvOdo, tvAccel, tvCpuRam, tvGear, tvSpeed
        )
        val statusTv = listOf(
            tvStatusCamera, tvStatusGps, tvStatusBt, tvStatusWifi, tvStatusSim
        )

        fun applyFontSizes(effectiveScale: Float) {
            val baseSp = (if (isStockBar) 14.0f else 12.0f) * effectiveScale
            val labelSp = (if (isStockBar) 11.0f else 9.5f) * effectiveScale
            val statusSp = (if (isStockBar) 12.5f else 11.0f) * effectiveScale
            val clockSp = (if (isStockBar) 15.0f else 13.0f) * effectiveScale
            val dateSp = (if (isStockBar) 11.5f else 10.0f) * effectiveScale
            val turnSp = (if (isStockBar) 24.0f else 20.0f) * effectiveScale

            fun scaleViewsRecursively(v: View) {
                when (v) {
                    is TextView -> {
                        when {
                            allTv.contains(v) || v.tag == "sys_val" -> v.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, baseSp)
                            statusTv.contains(v) -> v.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, statusSp)
                            v.id == R.id.tv_v2_turn_left || v.id == R.id.tv_v2_turn_right -> v.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, turnSp)
                            v.id == R.id.tc_stock_clock -> v.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, clockSp)
                            v.id == R.id.tc_stock_date -> v.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, dateSp)
                            else -> v.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, labelSp)
                        }
                    }
                    is ViewGroup -> {
                        for (i in 0 until v.childCount) {
                            scaleViewsRecursively(v.getChildAt(i))
                        }
                    }
                }
            }
            rootLayout?.let { scaleViewsRecursively(it) }

            val d = resources.displayMetrics.density
            val widgetScale = effectiveScale * (if (isStockBar) 1.15f else 1.0f)
            fun resizeWidget(v: View?, wDp: Float, hDp: Float) {
                v?.layoutParams?.let { lp ->
                    lp.width = (wDp * d * widgetScale).toInt().coerceAtLeast(4)
                    lp.height = (hDp * d * widgetScale).toInt().coerceAtLeast(4)
                    v.layoutParams = lp
                }
            }
            resizeWidget(viewSocBar, 22f, 11f)
            resizeWidget(viewRangeBar, 28f, 5f)
            resizeWidget(viewPowerBar, 5f, 16f)
            resizeWidget(view12vDot, 7f, 7f)

            val padH = if (isStockBar) (20 * d).toInt() else (8 * d * effectiveScale).toInt()
            val padV = if (isStockBar) 0 else (3 * d * effectiveScale).toInt()
            rootLayout?.setPadding(padH, padV, padH, padV)
        }

        // Initial application with user's requested scale
        applyFontSizes(userScale)

        // Adaptive Font Clamping & Auto-Fit:
        // Measure total width of all visible children inside the horizontal bar.
        // In Stock Bar mode, reserve ~280px for BYD's left clock and right OEM status icons.
        if (rootLayout != null && rootLayout.orientation == LinearLayout.HORIZONTAL) {
            rootLayout.post {
                val reservePx = if (isStockBar) 48 else 24
                val availableWidth = (resources.displayMetrics.widthPixels - reservePx).coerceAtLeast(900)
                var measuredContentWidth = rootLayout.paddingLeft + rootLayout.paddingRight
                for (i in 0 until rootLayout.childCount) {
                    val child = rootLayout.getChildAt(i)
                    if (child.visibility == View.VISIBLE && child.id != R.id.spacer_stock_left && child.id != R.id.spacer_stock_right) {
                        val lp = child.layoutParams as? ViewGroup.MarginLayoutParams
                        measuredContentWidth += child.width + (lp?.leftMargin ?: 0) + (lp?.rightMargin ?: 0)
                    }
                }
                if (measuredContentWidth > availableWidth && measuredContentWidth > 0) {
                    val fitRatio = (availableWidth.toFloat() / measuredContentWidth.toFloat()).coerceIn(0.45f, 1.0f)
                    val clampedScale = (userScale * fitRatio).coerceAtLeast(0.55f)
                    android.util.Log.d("OverlayService", "Overlay auto-fit scale $userScale -> $clampedScale (measured: ${measuredContentWidth}px > max: ${availableWidth}px)")
                    applyFontSizes(clampedScale)
                }
            }
        }
    }

    private fun TextView?.setTextIfChanged(value: String) {
        if (this != null && this.text?.toString() != value) this.text = value
    }

    private fun TextView?.setColorIfChanged(color: Int) {
        if (this != null && this.currentTextColor != color) this.setTextColor(color)
    }

    private var cachedHeadlightIcon: android.graphics.drawable.Drawable? = null
    private var lastHeadlightKey: Int = Int.MIN_VALUE

    private fun updateTelemetryDisplay(soc: Double, consumption: Double) {
        tvSoc.setTextIfChanged(if (soc > 0.0) "${soc.toInt()}%" else "--%")

        val kwh = bydBridge.remainEnergyKwh
        tvKwh.setTextIfChanged(if (kwh > 0.0) String.format("%.1f kWh", kwh) else "-- kWh")

        // Real range from live consumption or cluster driving range (Strictly real data only)
        val realRange = bydBridge.realRangeKm
        tvRealRange.setTextIfChanged(
            when {
                realRange > 0.0 -> "${realRange.toInt()} km"
                bydBridge.elecRangeKm > 0 -> "${bydBridge.elecRangeKm} km"
                else -> "-- km"
            }
        )

        tvDashRange.setTextIfChanged(if (bydBridge.elecRangeKm > 0) "${bydBridge.elecRangeKm} km" else "-- km")

        // HV Main Battery Temperature (Configurable: Max/Min, Avg, Max, Min) & Cell Voltage
        val hvTempMode = VehicleOverlayConfig.getHvBattTempMode(this)
        val hasHvTemp = bydBridge.isDaemonConnected || bydBridge.hvBattTempMaxC != 0.0 || bydBridge.hvBattTempAvgC != 0.0
        val hvTempVal = if (bydBridge.hvBattTempMaxC != 0.0 || bydBridge.isDaemonConnected) bydBridge.hvBattTempMaxC else bydBridge.hvBattTempAvgC
        val hvIcon = when {
            !hasHvTemp -> "🌡️ "
            hvTempVal >= 45.0 -> "🔥 "
            hvTempVal < 15.0 -> "❄️ "
            else -> ""
        }
        val hvDeltaT = if (VehicleOverlayConfig.isShowHvDeltaT(this) && hasHvTemp && bydBridge.hvBattTempMaxC >= bydBridge.hvBattTempMinC) {
            Math.round(bydBridge.hvBattTempMaxC - bydBridge.hvBattTempMinC).toInt().coerceAtLeast(0)
        } else 0
        val hvDeltaSuffix = if (hvDeltaT >= 2) " (Δ${hvDeltaT}°)" else ""
        tvHvTemp.setTextIfChanged("$hvIcon${bydBridge.getFormattedHvBattTemp(hvTempMode)}$hvDeltaSuffix")
        val hvTempColor = when {
            !hasHvTemp -> currentThemeTextColor
            hvTempVal >= 55.0 -> android.graphics.Color.parseColor("#FF5252") // Critical LFP
            hvTempVal >= 45.0 -> android.graphics.Color.parseColor("#FF9100") // High / Derating
            hvTempVal >= 40.0 || hvDeltaT >= 8 -> android.graphics.Color.parseColor("#FFD54F") // Warm / Uneven Cooling
            hvTempVal < 15.0 -> android.graphics.Color.parseColor("#40C4FF") // Cold LFP
            else -> currentThemeTextColor // Optimal (15-39°C)
        }
        tvHvTemp.setColorIfChanged(hvTempColor)
        viewSocBar?.setPercent(soc.toInt())
        viewRangeBar?.setPercent(soc.toInt())

        if (bydBridge.cellVoltMaxV > 0.0 && bydBridge.cellVoltMinV > 0.0) {
            val deltaMv = Math.round((bydBridge.cellVoltMaxV - bydBridge.cellVoltMinV) * 1000.0).toInt().coerceAtLeast(0)
            tvCellVolt.setTextIfChanged(String.format("%.3f/%.3fV Δ%dmV", bydBridge.cellVoltMaxV, bydBridge.cellVoltMinV, deltaMv))
            tvCellVolt.setColorIfChanged(
                when {
                    deltaMv >= 50 -> android.graphics.Color.parseColor("#FF5252")
                    deltaMv >= 30 -> android.graphics.Color.parseColor("#FFB74D")
                    else -> currentThemeTextColor
                }
            )
        } else {
            tvCellVolt.setTextIfChanged("--/--V")
            tvCellVolt.setColorIfChanged(currentThemeTextColor)
        }

        if (consumption > 0.0) {
            tvConsumption.setTextIfChanged(String.format("%.1f", consumption))
            tvConsumption.setColorIfChanged(
                when {
                    consumption < 12.0 -> android.graphics.Color.parseColor("#69F0AE") // Eco
                    consumption > 16.0 -> android.graphics.Color.parseColor("#FFB74D") // Heavy
                    else -> currentThemeTextColor
                }
            )
        } else {
            tvConsumption.setTextIfChanged("--")
            tvConsumption.setColorIfChanged(currentThemeTextColor)
        }

        if (bydBridge.instantPowerKw in -200.0..300.0 && bydBridge.instantPowerKw != 0.0) {
            val kw = bydBridge.instantPowerKw
            tvInstPower.setTextIfChanged(String.format("%.1f kW", kw))
            viewPowerBar?.setPowerKw(kw)
            tvInstPower.setColorIfChanged(
                when {
                    kw < -0.5 -> android.graphics.Color.parseColor("#69F0AE") // Regen
                    kw > 30.0 -> android.graphics.Color.parseColor("#FFB74D") // High Power
                    else -> currentThemeTextColor
                }
            )
        } else {
            tvInstPower.setTextIfChanged("-- kW")
            viewPowerBar?.setPowerKw(0.0)
            tvInstPower.setColorIfChanged(currentThemeTextColor)
        }

        tvOutTemp.setTextIfChanged(if (bydBridge.isDaemonConnected || bydBridge.outsideTemperatureC != 0) "${bydBridge.outsideTemperatureC}°C" else "--°C")
        tvSoh.setTextIfChanged(if (bydBridge.sohPercent in 1..100) "${bydBridge.sohPercent}%" else "--%")
        val v12 = bydBridge.aux12vVoltage
        val minDip = bydBridge.aux12vMinDipV
        val dipStr = if (minDip > 0.0) String.format(" [%.1fV]", minDip) else ""
        val activeDriveGear = bydBridge.currentGear.uppercase() in listOf("D", "R", "N", "S")
        val is12vCritical = (v12 >= 5.0 && v12 < 11.20) || (activeDriveGear && v12 >= 5.0 && v12 < 13.10)
        val is12vFair = !is12vCritical && (!activeDriveGear && v12 >= 11.20 && v12 < 11.80)
        view12vDot?.setHealthy(!is12vCritical)
        when {
            is12vCritical -> {
                tv12v.setTextIfChanged(if (v12 > 0.0) String.format("⚠️ %.1fV%s", v12, dipStr) else "⚠️ --V$dipStr")
                tv12v.setColorIfChanged(android.graphics.Color.parseColor("#FF5252"))
            }
            is12vFair -> {
                tv12v.setTextIfChanged(if (v12 > 0.0) String.format("%.1fV%s", v12, dipStr) else "--V")
                tv12v.setColorIfChanged(android.graphics.Color.parseColor("#FFD54F"))
            }
            else -> {
                tv12v.setTextIfChanged(if (v12 > 0.0) String.format("%.1fV%s", v12, dipStr) else "--V")
                tv12v.setColorIfChanged(currentThemeTextColor)
            }
        }
        updatePulseAlert(tv12v, is12vCritical)
        updatePulseAlert(tvHvTemp, hvTempVal >= 55.0)

        val tpmsUnit = VehicleOverlayConfig.getTpmsUnit(this)
        val tpmsListKpa = listOf(bydBridge.tpmsFlKpa, bydBridge.tpmsFrKpa, bydBridge.tpmsRlKpa, bydBridge.tpmsRrKpa)
        val hasLowTire = tpmsListKpa.any { it > 0 && (it * 0.145038) < 35.0 }
        val flFrDelta = if (bydBridge.tpmsFlKpa > 0 && bydBridge.tpmsFrKpa > 0) kotlin.math.abs(bydBridge.tpmsFlKpa - bydBridge.tpmsFrKpa) else 0
        val rlRrDelta = if (bydBridge.tpmsRlKpa > 0 && bydBridge.tpmsRrKpa > 0) kotlin.math.abs(bydBridge.tpmsRlKpa - bydBridge.tpmsRrKpa) else 0
        val maxAxleDelta = if (VehicleOverlayConfig.isShowTpmsDeltaAlert(this)) maxOf(flFrDelta, rlRrDelta) else 0
        val hasTpmsAlert = hasLowTire || maxAxleDelta >= 25
        val tpmsBaseText = bydBridge.getFormattedTpms(tpmsUnit)
        val deltaFormatted = when (tpmsUnit.lowercase()) {
            "psi" -> "${Math.round(maxAxleDelta * 0.1450377)}"
            "bar" -> String.format("%.1f", maxAxleDelta / 100.0)
            else -> "$maxAxleDelta"
        }
        tvTpms.setTextIfChanged(
            when {
                maxAxleDelta >= 25 -> "⚠️ $tpmsBaseText (Δ${deltaFormatted})"
                hasLowTire -> "⚠️ $tpmsBaseText"
                else -> tpmsBaseText
            }
        )
        tvTpms.setColorIfChanged(if (hasTpmsAlert) android.graphics.Color.parseColor("#FF5252") else currentThemeTextColor)
        updatePulseAlert(tvTpms, hasTpmsAlert)
        tvOdo.setTextIfChanged(if (bydBridge.totalMileageKm > 0) String.format("%.0f km", bydBridge.totalMileageKm) else "-- km")
        tvAccel.setTextIfChanged(if (bydBridge.accelPct in 0..100) "ACC ${bydBridge.accelPct}%" else "ACC --%")
        val sysItems = mutableListOf<Pair<String, String>>()
        if (VehicleOverlayConfig.isShowCpu(this)) {
            sysItems.add("CPU" to "${getCpuUsagePercent()}%")
            val socTempC = getSocTempC()
            if (socTempC > 0) sysItems.add("SoC" to "${socTempC}°")
        }
        if (VehicleOverlayConfig.isShowRam(this)) {
            sysItems.add("RAM" to "${getRamUsagePercent()}%")
        }
        if (VehicleOverlayConfig.isShowNet(this)) {
            val (cellDataStr, wifiDataStr) = getDataUsageStrings()
            sysItems.add("CELL" to cellDataStr.replace(" ", ""))
            sysItems.add("WIFI" to wifiDataStr.replace(" ", ""))
        }
        renderSysStacks(sysItems)

        // Turn signals (◀ Left / ▶ Right — blinking amber-yellow #FFC107)
        val showTurns = VehicleOverlayConfig.isShowTurnSignals(this)
        if (showTurns) {
            if (tvTurnLeft?.visibility != View.VISIBLE) tvTurnLeft?.visibility = View.VISIBLE
            if (tvTurnRight?.visibility != View.VISIBLE) tvTurnRight?.visibility = View.VISIBLE
            val anyTurnOn = bydBridge.isLeftTurnOn || bydBridge.isRightTurnOn
            if (anyTurnOn) {
                if (!turnBlinkActive) {
                    turnBlinkActive = true
                    turnBlinkOn = false
                    mainHandler.removeCallbacks(turnBlinkRunnable)
                    mainHandler.post(turnBlinkRunnable)
                }
            } else {
                if (turnBlinkActive) {
                    turnBlinkActive = false
                    turnBlinkOn = false
                    mainHandler.removeCallbacks(turnBlinkRunnable)
                }
                tvTurnLeft.setColorIfChanged(TURN_DIM_COLOR)
                tvTurnRight.setColorIfChanged(TURN_DIM_COLOR)
            }
        } else {
            if (turnBlinkActive) {
                turnBlinkActive = false
                mainHandler.removeCallbacks(turnBlinkRunnable)
            }
            if (tvTurnLeft?.visibility != View.GONE) tvTurnLeft?.visibility = View.GONE
            if (tvTurnRight?.visibility != View.GONE) tvTurnRight?.visibility = View.GONE
        }

        // Headlight / AUTO indicator (cached VectorDrawable — zero XML re-inflation per tick)
        if (VehicleOverlayConfig.isShowHeadlight(this)) {
            val autoOn = bydBridge.autoLightState == 1 || bydBridge.autoLightState == 2
            val headOn = bydBridge.headLightState > 0
            if (tvHeadlight?.visibility != View.VISIBLE) tvHeadlight?.visibility = View.VISIBLE
            val headKey = (if (autoOn) 0x10 else 0) or bydBridge.headLightState
            if (headKey != lastHeadlightKey || cachedHeadlightIcon == null) {
                lastHeadlightKey = headKey
                val tint = when {
                    autoOn && headOn -> android.graphics.Color.parseColor("#69F0AE")
                    autoOn -> android.graphics.Color.parseColor("#80CBC4")
                    headOn -> android.graphics.Color.parseColor("#FFD54F")
                    else -> android.graphics.Color.parseColor("#4DFFFFFF")
                }
                val icon = cachedHeadlightIcon ?: androidx.core.content.ContextCompat.getDrawable(this, R.drawable.ic_headlight_low)?.mutate()?.also {
                    cachedHeadlightIcon = it
                }
                if (icon != null) {
                    androidx.core.graphics.drawable.DrawableCompat.setTint(icon, tint)
                    val sz = ((if (autoOn) 16 else 20) * resources.displayMetrics.density).toInt()
                    icon.setBounds(0, 0, sz, sz)
                    if (autoOn) tvHeadlight?.setCompoundDrawables(null, icon, null, null)
                    else tvHeadlight?.setCompoundDrawables(icon, null, null, null)
                }
                tvHeadlight.setTextIfChanged(if (autoOn) "AUTO" else "")
                tvHeadlight.setColorIfChanged(tint)
            }
        } else {
            if (tvHeadlight?.visibility != View.GONE) tvHeadlight?.visibility = View.GONE
        }
        val gearStr = bydBridge.currentGear
        if (gearStr != lastGearStr) {
            lastGearStr = gearStr
            applyHomeVisibility()
            tvGear?.text = gearStr
            val gearColor = when (gearStr.uppercase()) {
                "P" -> android.graphics.Color.parseColor("#40C4FF")
                "D" -> android.graphics.Color.parseColor("#69F0AE")
                "R" -> android.graphics.Color.parseColor("#FF5252")
                "N" -> android.graphics.Color.parseColor("#FFB74D")
                else -> currentThemeTextColor
            }
            tvGear?.setTextColor(gearColor)
            tvGear?.let { g ->
                val d = resources.displayMetrics.density
                val hp = (5f * d).toInt()
                val vp = (1f * d).toInt()
                g.setPadding(hp, vp, hp, vp)
                g.background = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = 5f * d
                    setColor(android.graphics.Color.argb(38, android.graphics.Color.red(gearColor), android.graphics.Color.green(gearColor), android.graphics.Color.blue(gearColor)))
                    setStroke((1f * d).toInt().coerceAtLeast(1), gearColor)
                }
            }
        }
        tvSpeed.setTextIfChanged("${bydBridge.vehicleSpeedKmH} km/h")

        val isDashcamActive = bydBridge.isDashcamRecording || (systemStatusManager?.currentData?.isCameraActive == true)
        if (isDashcamActive != lastDashcamActive) {
            lastDashcamActive = isDashcamActive
            tvStatusCamera?.text = if (isDashcamActive) "● REC" else "📷 DVR"
            if (isDashcamActive) {
                containerStatusCamera?.setBackgroundResource(R.drawable.bg_badge_rec)
                tvStatusCamera?.setTextColor(android.graphics.Color.parseColor("#FF5252"))
            } else {
                if (VehicleOverlayConfig.isStockBarMode(this)) {
                    containerStatusCamera?.background = null
                } else {
                    containerStatusCamera?.setBackgroundResource(R.drawable.bg_badge_dvr)
                }
                tvStatusCamera?.setTextColor(android.graphics.Color.parseColor("#90A4AE"))
            }
        }

        updateSmartBannerAndGlow(soc)
    }

    private fun ensureSmartBanner(): TextView? {
        val root = overlayView as? LinearLayout ?: return null
        val d = resources.displayMetrics.density
        if (tvSmartBanner == null) {
            tvSmartBanner = TextView(this).apply {
                textSize = 12.5f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setSingleLine(true)
                gravity = Gravity.CENTER_VERTICAL
                setPadding((8f * d).toInt(), (2f * d).toInt(), (8f * d).toInt(), (2f * d).toInt())
                visibility = View.GONE
            }
        }
        val banner = tvSmartBanner ?: return null
        val spacerIdx = spacerStockLeft?.let { root.indexOfChild(it) } ?: -1
        val desiredIdx = if (spacerIdx >= 0) spacerIdx + 1 else 0
        val currentIdx = root.indexOfChild(banner)
        if (currentIdx != desiredIdx) {
            (banner.parent as? ViewGroup)?.removeView(banner)
            val lp = android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = (8f * d).toInt()
            }
            root.addView(banner, desiredIdx.coerceIn(0, root.childCount), lp)
        }
        return banner
    }

    private fun updateSmartBannerAndGlow(soc: Double) {
        val root = overlayView as? LinearLayout ?: return
        val banner = ensureSmartBanner() ?: return
        val d = resources.displayMetrics.density
        val isStockBar = VehicleOverlayConfig.isStockBarMode(this)
        val rootRadius = if (isStockBar) 12f * d else 16f * d

        val gear = bydBridge.currentGear.uppercase()
        val spd = bydBridge.vehicleSpeedKmH
        val fl = bydBridge.radarFlCm
        val fr = bydBridge.radarFrCm
        val rl = bydBridge.radarRlCm
        val rr = bydBridge.radarRrCm
        val pFl = bydBridge.radarPFl
        val pFr = bydBridge.radarPFr
        val pRl = bydBridge.radarPRl
        val pRr = bydBridge.radarPRr

        fun fmtSide(cm: Int, probe: Int, isRed: Boolean): String = when {
            cm in 1..149 -> "${cm}cm"
            isRed || probe >= 3 -> "ใกล้มาก"
            probe == 2 -> "ระวัง"
            else -> "ปกติ"
        }

        val radarEnabled = VehicleOverlayConfig.isShowRadarAlert(this)
        val chargingEnabled = VehicleOverlayConfig.isShowChargingMode(this)
        val isRearClose = radarEnabled && gear == "R" &&
                (bydBridge.radarRlRed || bydBridge.radarRrRed || rl in 1..35 || rr in 1..35)
        val isFrontClose = radarEnabled && gear != "P" && gear != "R" && spd <= 15 &&
                (bydBridge.radarFlRed || bydBridge.radarFrRed || fl in 1..35 || fr in 1..35)

        when {
            isRearClose || isFrontClose -> {
                val radarText = if (isRearClose) {
                    "🔴 REAR L:${fmtSide(rl, pRl, bydBridge.radarRlRed)} / R:${fmtSide(rr, pRr, bydBridge.radarRrRed)}"
                } else {
                    "🔴 FRONT L:${fmtSide(fl, pFl, bydBridge.radarFlRed)} / R:${fmtSide(fr, pFr, bydBridge.radarFrRed)}"
                }
                if (banner.visibility != View.VISIBLE) banner.visibility = View.VISIBLE
                banner.setTextIfChanged(radarText)
                if (lastSmartBannerMode != 2) {
                    lastSmartBannerMode = 2
                    banner.setColorIfChanged(android.graphics.Color.parseColor("#FFFFFF"))
                    banner.background = android.graphics.drawable.GradientDrawable().apply {
                        cornerRadius = 6f * d
                        setColor(android.graphics.Color.parseColor("#D50000"))
                    }
                    root.background = android.graphics.drawable.GradientDrawable().apply {
                        cornerRadius = rootRadius
                        setColor(android.graphics.Color.argb(230, 36, 10, 14))
                        setStroke((2.5f * d).toInt().coerceAtLeast(2), android.graphics.Color.parseColor("#FF1744"))
                    }
                    root.requestLayout()
                }
                updatePulseAlert(banner, true)
            }
            chargingEnabled && bydBridge.isCharging -> {
                val kw = bydBridge.chargingPowerKw
                val capKwh = if (bydBridge.estimatedCapacityKwh > 10.0) bydBridge.estimatedCapacityKwh else 44.9
                val eta80 = if (soc < 80.0 && kw > 0.5) (((80.0 - soc) / 100.0) * capKwh / kw * 60.0).toInt().coerceAtLeast(1) else 0
                val eta100 = if (bydBridge.chargingRestMin > 0) {
                    bydBridge.chargingRestMin
                } else if (soc < 100.0 && kw > 0.5) {
                    (((100.0 - soc) / 100.0) * capKwh / kw * 60.0).toInt().coerceAtLeast(1)
                } else 0

                val sb = StringBuilder("⚡ ")
                sb.append(if (kw > 0.0) String.format("+%.1f kW", kw) else "CHARGING")
                if (eta80 > 0) sb.append(" • 80% ~${eta80}m")
                if (eta100 > 0) sb.append(" • 100% ~${eta100}m")

                if (banner.visibility != View.VISIBLE) banner.visibility = View.VISIBLE
                banner.setTextIfChanged(sb.toString())
                if (lastSmartBannerMode != 1) {
                    lastSmartBannerMode = 1
                    banner.setColorIfChanged(android.graphics.Color.parseColor("#69F0AE"))
                    banner.background = android.graphics.drawable.GradientDrawable().apply {
                        cornerRadius = 6f * d
                        setColor(android.graphics.Color.argb(65, 0, 230, 118))
                        setStroke((1f * d).toInt().coerceAtLeast(1), android.graphics.Color.parseColor("#00E676"))
                    }
                    root.background = android.graphics.drawable.GradientDrawable().apply {
                        cornerRadius = rootRadius
                        setColor(android.graphics.Color.argb(220, 8, 28, 22))
                        setStroke((2f * d).toInt().coerceAtLeast(1), android.graphics.Color.parseColor("#00E676"))
                    }
                    root.requestLayout()
                }
                updatePulseAlert(banner, false)
            }
            else -> {
                if (lastSmartBannerMode != 0) {
                    lastSmartBannerMode = 0
                    banner.visibility = View.GONE
                    updatePulseAlert(banner, false)
                    applyUserFieldPreferences()
                }
            }
        }
    }

    private var lastSysStackStyleKey: Int = 0

    private fun renderSysStacks(items: List<Pair<String, String>>) {
        val container = containerCpuRam as? LinearLayout ?: return
        container.setPadding(0, 0, 0, 0)
        val density = resources.displayMetrics.density
        val scalePct = VehicleOverlayConfig.getScale(this)
        val userScale = (scalePct / 100f).coerceIn(0.7f, 2.0f)
        val isStockBar = VehicleOverlayConfig.isStockBarMode(this)
        val styleKey = (scalePct shl 2) or (if (isStockBar) 1 else 0)
        val labelSp = (if (isStockBar) 11.0f else 9.5f) * userScale
        val valSp = (if (isStockBar) 14.0f else 12.0f) * userScale
        val gapPx = (14 * density).toInt()

        // Reuse existing stack views (index 0 is hidden tv_v2_cpu_ram)
        val existingCount = (container.childCount - 1).coerceAtLeast(0)
        var resizeNeeded = (styleKey != lastSysStackStyleKey)
        if (existingCount != items.size) {
            resizeNeeded = true
            while (container.childCount > 1) container.removeViewAt(container.childCount - 1)
            for (i in items.indices) {
                val col = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER_HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply {
                        if (i > 0) marginStart = gapPx
                    }
                }
                val lbl = TextView(this).apply {
                    tag = "sys_lbl"
                    includeFontPadding = false
                    gravity = Gravity.CENTER_HORIZONTAL
                    setTextColor(android.graphics.Color.parseColor("#90A4AE"))
                    setTypeface(null, android.graphics.Typeface.BOLD)
                }
                val v = TextView(this).apply {
                    tag = "sys_val"
                    includeFontPadding = false
                    gravity = Gravity.CENTER_HORIZONTAL
                    setTextColor(currentThemeTextColor)
                    setTypeface(null, android.graphics.Typeface.BOLD)
                }
                col.addView(lbl)
                col.addView(v)
                container.addView(col)
            }
        }
        lastSysStackStyleKey = styleKey
        for (i in items.indices) {
            val col = container.getChildAt(i + 1) as? LinearLayout ?: continue
            val lbl = col.getChildAt(0) as? TextView ?: continue
            val v = col.getChildAt(1) as? TextView ?: continue
            if (lbl.text?.toString() != items[i].first) {
                lbl.text = items[i].first
                resizeNeeded = true
            }
            v.setTextIfChanged(items[i].second)
            v.setColorIfChanged(currentThemeTextColor)
            if (resizeNeeded) {
                lbl.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, labelSp)
                v.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, valSp)
            }
        }
    }

    private fun buildSignalBarsDrawable(level: Int, active: Boolean, sizePx: Int): android.graphics.drawable.Drawable {
        return object : android.graphics.drawable.Drawable() {
            private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
            override fun draw(canvas: android.graphics.Canvas) {
                val w = bounds.width().toFloat()
                val h = bounds.height().toFloat()
                val barW = w * 0.17f
                val gap = (w - barW * 4f) / 3f
                val activeColor = android.graphics.Color.parseColor("#ECEFF1")
                val dimColor = android.graphics.Color.parseColor("#40FFFFFF")
                for (i in 0 until 4) {
                    val frac = 0.28f + i * 0.24f
                    val barH = h * frac
                    val left = bounds.left + i * (barW + gap)
                    val top = bounds.bottom - barH
                    paint.color = if (active && level >= i + 1) activeColor else dimColor
                    canvas.drawRoundRect(left, top, left + barW, bounds.bottom.toFloat(), barW * 0.35f, barW * 0.35f, paint)
                }
            }
            override fun setAlpha(alpha: Int) { paint.alpha = alpha }
            override fun setColorFilter(cf: android.graphics.ColorFilter?) { paint.colorFilter = cf }
            @Deprecated("Deprecated in Java")
            override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSLUCENT
            override fun getIntrinsicWidth(): Int = sizePx
            override fun getIntrinsicHeight(): Int = sizePx
        }.apply { setBounds(0, 0, sizePx, sizePx) }
    }

    private fun buildWifiArcsDrawable(level: Int, connected: Boolean, sizePx: Int): android.graphics.drawable.Drawable {
        return object : android.graphics.drawable.Drawable() {
            private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
            override fun draw(canvas: android.graphics.Canvas) {
                val cx = bounds.exactCenterX()
                val cy = bounds.bottom - bounds.height() * 0.14f
                val maxR = bounds.height() * 0.78f
                val activeColor = android.graphics.Color.parseColor("#ECEFF1")
                val dimColor = android.graphics.Color.parseColor("#40FFFFFF")

                // Bottom dot (level >= 1)
                paint.style = android.graphics.Paint.Style.FILL
                paint.color = if (connected && level >= 1) activeColor else dimColor
                canvas.drawCircle(cx, cy, bounds.height() * 0.10f, paint)

                // 3 signal arcs (levels 2, 3, 4)
                paint.style = android.graphics.Paint.Style.STROKE
                paint.strokeCap = android.graphics.Paint.Cap.ROUND
                paint.strokeWidth = bounds.height() * 0.12f
                val radii = floatArrayOf(maxR * 0.42f, maxR * 0.71f, maxR)
                for (i in radii.indices) {
                    val r = radii[i]
                    paint.color = if (connected && level >= i + 2) activeColor else dimColor
                    canvas.drawArc(cx - r, cy - r, cx + r, cy + r, 225f, 90f, false, paint)
                }
            }
            override fun setAlpha(alpha: Int) { paint.alpha = alpha }
            override fun setColorFilter(cf: android.graphics.ColorFilter?) { paint.colorFilter = cf }
            @Deprecated("Deprecated in Java")
            override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSLUCENT
            override fun getIntrinsicWidth(): Int = sizePx
            override fun getIntrinsicHeight(): Int = sizePx
        }.apply { setBounds(0, 0, sizePx, sizePx) }
    }

    private fun setStatusIcon(tv: TextView?, drawableRes: Int, tintColor: Int) {
        if (tv == null) return
        tv.text = ""
        val d = androidx.core.content.ContextCompat.getDrawable(this, drawableRes)?.mutate()
        if (d != null) {
            androidx.core.graphics.drawable.DrawableCompat.setTint(d, tintColor)
            val sizePx = (15 * resources.displayMetrics.density).toInt()
            d.setBounds(0, 0, sizePx, sizePx)
            tv.setCompoundDrawables(d, null, null, null)
        }
    }

    private var lastSimDrawKey: Int = Int.MIN_VALUE
    private var lastWifiDrawKey: Int = Int.MIN_VALUE
    private var lastBtTintKey: Int = Int.MIN_VALUE

    private fun updateSystemStatusUi(status: SystemStatusManager.StatusData) {
        val iconPx = (15 * resources.displayMetrics.density).toInt()
        val simKey = (status.simLevel shl 1) or (if (status.isSimActive) 1 else 0)
        if (simKey != lastSimDrawKey) {
            lastSimDrawKey = simKey
            tvStatusSim.setTextIfChanged("")
            tvStatusSim?.setCompoundDrawables(buildSignalBarsDrawable(status.simLevel, status.isSimActive, iconPx), null, null, null)
        }

        val wifiKey = (status.wifiLevel shl 1) or (if (status.isWifiConnected) 1 else 0)
        if (wifiKey != lastWifiDrawKey) {
            lastWifiDrawKey = wifiKey
            tvStatusWifi.setTextIfChanged("")
            tvStatusWifi?.setCompoundDrawables(buildWifiArcsDrawable(status.wifiLevel, status.isWifiConnected, iconPx), null, null, null)
        }

        tvStatusGps.setTextIfChanged(status.gpsText)
        tvStatusGps.setColorIfChanged(
            if (status.isGpsActive) android.graphics.Color.parseColor("#40C4FF")
            else android.graphics.Color.parseColor("#90A4AE")
        )

        val isDashcamActive = bydBridge.isDashcamRecording || status.isCameraActive
        if (isDashcamActive != lastDashcamActive) {
            lastDashcamActive = isDashcamActive
            tvStatusCamera.setTextIfChanged(if (isDashcamActive) "● REC" else "📷 DVR")
            if (isDashcamActive) {
                containerStatusCamera?.setBackgroundResource(R.drawable.bg_badge_rec)
                tvStatusCamera.setColorIfChanged(android.graphics.Color.parseColor("#FF5252"))
            } else {
                if (VehicleOverlayConfig.isStockBarMode(this)) {
                    containerStatusCamera?.background = null
                } else {
                    containerStatusCamera?.setBackgroundResource(R.drawable.bg_badge_dvr)
                }
                tvStatusCamera.setColorIfChanged(android.graphics.Color.parseColor("#90A4AE"))
            }
        }

        val showBt = VehicleOverlayConfig.isShowBluetooth(this)
        if (showBt) {
            if (containerStatusBt?.visibility != View.VISIBLE) containerStatusBt?.visibility = View.VISIBLE
            val btTint = when {
                status.isBluetoothConnected -> android.graphics.Color.parseColor("#ECEFF1")
                status.btText == "BT ✕" -> android.graphics.Color.parseColor("#546E7A")
                else -> android.graphics.Color.parseColor("#90A4AE")
            }
            if (btTint != lastBtTintKey) {
                lastBtTintKey = btTint
                setStatusIcon(tvStatusBt, R.drawable.ic_status_bt, btTint)
            }
        } else {
            if (containerStatusBt?.visibility != View.GONE) containerStatusBt?.visibility = View.GONE
        }
    }

    private fun createNotification(): Notification {
        val channelId = "byd_vehicle_overlay_v2"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId,
                "BYD Vehicle Data Overlay V2",
                NotificationManager.IMPORTANCE_LOW
            )
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(channel)
        }

        return NotificationCompat.Builder(this, channelId)
            .setContentTitle("BYD Vehicle Data Overlay V2.1")
            .setContentText("กำลังอ่านและแสดงผลข้อมูลรถ + อุณหภูมิแบตใหญ่แบบ Real-time")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    override fun onDestroy() {
        super.onDestroy()
        OverlayAccessibilityService.foregroundListener = null
        try { sysStatsExecutor.shutdownNow() } catch (_: Throwable) {}
        flushDataUsageIfDirty()
        clearAllPulseAlerts()
        mainHandler.removeCallbacksAndMessages(null)
        try {
            unregisterReceiver(carStateReceiver)
        } catch (_: Throwable) {}
        systemStatusManager?.stopMonitoring()
        systemStatusManager = null
        bydBridge.stopListening()
        if (overlayView != null) {
            try {
                windowManager?.removeView(overlayView)
            } catch (e: Exception) {
                android.util.Log.e("OverlayService", "Failed to remove overlay view: ${e.message}")
            }
            overlayView = null
        }
    }

    private fun clearAllPulseAlerts() {
        tv12v?.clearAnimation()
        tvHvTemp?.clearAnimation()
        tvTpms?.clearAnimation()
        tvSmartBanner?.clearAnimation()
    }

    private fun updatePulseAlert(view: View?, active: Boolean) {
        if (view == null) return
        if (active) {
            if (view.animation == null) {
                val anim = android.view.animation.AlphaAnimation(1.0f, 0.4f).apply {
                    duration = 900L
                    repeatMode = android.view.animation.Animation.REVERSE
                    repeatCount = android.view.animation.Animation.INFINITE
                }
                view.startAnimation(anim)
            }
        } else {
            if (view.animation != null) {
                view.clearAnimation()
            }
        }
    }

    private fun getCpuUsagePercent(): Int {
        val dCpu = bydBridge.daemonCpuPct
        if (dCpu >= 0) return dCpu
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastCpuReadMs >= 1500L) {
            lastCpuReadMs = now
            try {
                sysStatsExecutor.execute {
                    try {
                        val line = java.io.RandomAccessFile("/proc/stat", "r").use { it.readLine() } ?: return@execute
                        val toks = line.trim().split(Regex("\\s+"))
                        if (toks.size >= 5 && toks[0] == "cpu") {
                            val user = toks[1].toLongOrNull() ?: 0L
                            val nice = toks[2].toLongOrNull() ?: 0L
                            val sys = toks[3].toLongOrNull() ?: 0L
                            val idle = toks[4].toLongOrNull() ?: 0L
                            val iowait = if (toks.size > 5) toks[5].toLongOrNull() ?: 0L else 0L
                            val irq = if (toks.size > 6) toks[6].toLongOrNull() ?: 0L else 0L
                            val softirq = if (toks.size > 7) toks[7].toLongOrNull() ?: 0L else 0L
                            val total = user + nice + sys + idle + iowait + irq + softirq
                            val totalIdle = idle + iowait
                            if (lastCpuTotal > 0L && total > lastCpuTotal) {
                                val dTotal = total - lastCpuTotal
                                val dIdle = totalIdle - lastCpuIdle
                                cachedCpuPct = (((dTotal - dIdle) * 100L) / dTotal).toInt().coerceIn(0, 100)
                            }
                            lastCpuTotal = total
                            lastCpuIdle = totalIdle
                        }
                    } catch (_: Throwable) {
                        try {
                            val cur = java.io.RandomAccessFile("/sys/devices/system/cpu/cpu0/cpufreq/scaling_cur_freq", "r").use { it.readLine() }?.trim()?.toLongOrNull() ?: 0L
                            val max = java.io.RandomAccessFile("/sys/devices/system/cpu/cpu0/cpufreq/cpuinfo_max_freq", "r").use { it.readLine() }?.trim()?.toLongOrNull() ?: 0L
                            if (cur > 0L && max > 0L) {
                                cachedCpuPct = ((cur * 100L) / max).toInt().coerceIn(1, 100)
                            }
                        } catch (_: Throwable) {}
                    }
                }
            } catch (_: Throwable) {}
        }
        return cachedCpuPct
    }

    private var cachedRamPct: Int = 0
    private var lastRamReadMs: Long = 0L
    private val reusedMemInfo = android.app.ActivityManager.MemoryInfo()

    private fun getRamUsagePercent(): Int {
        val now = SystemClock.elapsedRealtime()
        if (now - lastRamReadMs < 5000L && cachedRamPct > 0) return cachedRamPct
        lastRamReadMs = now
        return try {
            val am = getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
            am.getMemoryInfo(reusedMemInfo)
            cachedRamPct = if (reusedMemInfo.totalMem > 0L) {
                (((reusedMemInfo.totalMem - reusedMemInfo.availMem) * 100L) / reusedMemInfo.totalMem).toInt().coerceIn(0, 100)
            } else 0
            cachedRamPct
        } catch (_: Throwable) {
            cachedRamPct
        }
    }

    @Volatile private var cachedSocTempC: Int = -1
    @Volatile private var lastSocTempReadMs: Long = 0L
    @Volatile private var resolvedThermalPath: String? = null

    private fun getSocTempC(): Int {
        val now = SystemClock.elapsedRealtime()
        if (now - lastSocTempReadMs >= 5000L || cachedSocTempC <= 0) {
            lastSocTempReadMs = now
            try {
                sysStatsExecutor.execute {
                    val known = resolvedThermalPath
                    if (known != null) {
                        try {
                            val raw = java.io.RandomAccessFile(known, "r").use { it.readLine() }?.trim()?.toIntOrNull()
                            if (raw != null) {
                                val deg = if (raw > 1000) raw / 1000 else raw
                                if (deg in 10..120) {
                                    cachedSocTempC = deg
                                    return@execute
                                }
                            }
                        } catch (_: Throwable) {
                            resolvedThermalPath = null
                        }
                    }
                    val paths = arrayOf(
                        "/sys/class/thermal/thermal_zone12/temp",
                        "/sys/class/thermal/thermal_zone15/temp",
                        "/sys/class/thermal/thermal_zone0/temp"
                    )
                    for (p in paths) {
                        try {
                            val raw = java.io.RandomAccessFile(p, "r").use { it.readLine() }?.trim()?.toIntOrNull() ?: continue
                            val deg = if (raw > 1000) raw / 1000 else raw
                            if (deg in 10..120) {
                                resolvedThermalPath = p
                                cachedSocTempC = deg
                                return@execute
                            }
                        } catch (_: Throwable) {}
                    }
                }
            } catch (_: Throwable) {}
        }
        return cachedSocTempC
    }

    private var lastDataSaveMs: Long = 0L
    private var dataTrackLoaded: Boolean = false
    private var dataDirty: Boolean = false
    private var trackedMonthKey: String = ""
    private var memMobMonthly: Long = 0L
    private var memMobLastBoot: Long = -1L
    private var memWifiMonthly: Long = 0L
    private var memWifiLastBoot: Long = -1L
    private var cachedNetPair: Pair<String, String> = Pair("--", "--")
    private var lastNetCalcMs: Long = 0L

    private fun flushDataUsageIfDirty() {
        if (!dataDirty || !dataTrackLoaded || trackedMonthKey.isEmpty()) return
        dataDirty = false
        try {
            getSharedPreferences("byd_mobile_data_prefs", Context.MODE_PRIVATE).edit()
                .putString("mob_v2_month_key", trackedMonthKey)
                .putLong("mob_v2_monthly_bytes", memMobMonthly)
                .putLong("mob_v2_last_boot_bytes", memMobLastBoot)
                .putString("wifi_v2_month_key", trackedMonthKey)
                .putLong("wifi_v2_monthly_bytes", memWifiMonthly)
                .putLong("wifi_v2_last_boot_bytes", memWifiLastBoot)
                .apply()
        } catch (_: Throwable) {}
    }

    private fun fmtBytes(bytes: Long): String {
        val mb = bytes / (1024.0 * 1024.0)
        return if (mb >= 1024.0) String.format("%.2fGB", mb / 1024.0) else String.format("%.0fMB", mb)
    }

    private fun getDataUsageStrings(): Pair<String, String> {
        return try {
            val curMobBytes = bydBridge.daemonMobBytes
            val curWifiBytes = bydBridge.daemonWifiBytes
            if (curMobBytes < 0L && curWifiBytes < 0L) return Pair("--", "--")
            val now = SystemClock.elapsedRealtime()
            if (now - lastNetCalcMs < 3000L && dataTrackLoaded) return cachedNetPair
            lastNetCalcMs = now

            val cal = java.util.Calendar.getInstance()
            val curMonth = "${cal.get(java.util.Calendar.YEAR)}-${cal.get(java.util.Calendar.MONTH) + 1}"
            if (!dataTrackLoaded) {
                val prefs = getSharedPreferences("byd_mobile_data_prefs", Context.MODE_PRIVATE)
                val savedMobM = prefs.getString("mob_v2_month_key", "") ?: ""
                memMobMonthly = if (savedMobM == curMonth) prefs.getLong("mob_v2_monthly_bytes", 0L) else 0L
                memMobLastBoot = if (savedMobM == curMonth) prefs.getLong("mob_v2_last_boot_bytes", -1L) else -1L
                val savedWifiM = prefs.getString("wifi_v2_month_key", "") ?: ""
                memWifiMonthly = if (savedWifiM == curMonth) prefs.getLong("wifi_v2_monthly_bytes", 0L) else 0L
                memWifiLastBoot = if (savedWifiM == curMonth) prefs.getLong("wifi_v2_last_boot_bytes", -1L) else -1L
                trackedMonthKey = curMonth
                dataTrackLoaded = true
            } else if (trackedMonthKey != curMonth) {
                trackedMonthKey = curMonth
                memMobMonthly = 0L; memMobLastBoot = -1L
                memWifiMonthly = 0L; memWifiLastBoot = -1L
                dataDirty = true
            }

            if (curMobBytes >= 0L) {
                if (memMobLastBoot >= 0L) {
                    val d = if (curMobBytes >= memMobLastBoot) curMobBytes - memMobLastBoot else curMobBytes
                    if (d > 0L) { memMobMonthly += d; dataDirty = true }
                }
                if (memMobLastBoot != curMobBytes) { memMobLastBoot = curMobBytes; dataDirty = true }
            }
            if (curWifiBytes >= 0L) {
                if (memWifiLastBoot >= 0L) {
                    val d = if (curWifiBytes >= memWifiLastBoot) curWifiBytes - memWifiLastBoot else curWifiBytes
                    if (d > 0L) { memWifiMonthly += d; dataDirty = true }
                }
                if (memWifiLastBoot != curWifiBytes) { memWifiLastBoot = curWifiBytes; dataDirty = true }
            }

            if (dataDirty && (now - lastDataSaveMs >= 60_000L)) {
                lastDataSaveMs = now
                flushDataUsageIfDirty()
            }

            cachedNetPair = Pair(
                if (curMobBytes >= 0L) fmtBytes(memMobMonthly) else "--",
                if (curWifiBytes >= 0L) fmtBytes(memWifiMonthly) else "--"
            )
            cachedNetPair
        } catch (_: Throwable) {
            Pair("--", "--")
        }
    }

    companion object {
        private const val NOTIFICATION_ID = 2026
        private const val KEY_STOCK_OVERLAY_X = "stock_overlay_x"
        private const val KEY_STOCK_OVERLAY_Y = "stock_overlay_y"
        private const val RECONCILE_MS = 3_000L
        private const val TURN_YELLOW_COLOR = 0xFFFFC107.toInt()
        private const val TURN_DIM_COLOR = 0x26FFFFFF
        const val ACTION_UPDATE_CONFIG = "com.byd.mapsoverlay.ACTION_UPDATE_CONFIG"
        const val ACTION_RESET_POSITION = "com.byd.mapsoverlay.ACTION_RESET_POSITION"
        const val ACTION_UPDATE_DISTANCE = "com.byd.mapsoverlay.ACTION_UPDATE_DISTANCE"
        const val ACTION_HIDE_OVERLAY = "com.byd.mapsoverlay.ACTION_HIDE_OVERLAY"
        const val ACTION_SHOW_OVERLAY = "com.byd.mapsoverlay.ACTION_SHOW_OVERLAY"
        const val ACTION_CAR_WAKE = "com.byd.mapsoverlay.ACTION_CAR_WAKE"
        const val ACTION_CAR_SLEEP = "com.byd.mapsoverlay.ACTION_CAR_SLEEP"
        const val EXTRA_DISTANCE_KM = "extra_distance_km"
    }
}
