package com.byd.mapsoverlay

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import android.text.InputType
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import com.google.android.material.button.MaterialButton

/**
 * MainActivity: Settings & Configuration for Vehicle Data Overlay V2.1
 */
class MainActivity : AppCompatActivity() {

    private lateinit var switchMaster: SwitchCompat
    private lateinit var ivStatusDot: ImageView
    private lateinit var tvStatusDesc: TextView

    // Permission Card Views
    private lateinit var tvPermissionStatus: TextView
    private lateinit var btnGrantAllPermissions: MaterialButton
    private lateinit var btnOpenOverlaySettings: MaterialButton

    // Live Telemetry Preview Views
    private lateinit var tvSoc: TextView
    private lateinit var tvKwh: TextView
    private lateinit var tvRealRange: TextView
    private lateinit var tvHvTemp: TextView
    private lateinit var tvCellVolt: TextView
    private lateinit var tvStdRange: TextView
    private lateinit var tvConsumption: TextView
    private lateinit var tvCabinTemp: TextView
    private lateinit var tv12v: TextView
    private lateinit var tvVehicleModelBadge: TextView

    // Selection Switches - Group 1 (HV Battery & Range)
    private lateinit var switchSoc: SwitchCompat
    private lateinit var switchKwh: SwitchCompat
    private lateinit var switchRealRange: SwitchCompat
    private lateinit var switchDashRange: SwitchCompat
    private lateinit var switchHvBattTemp: SwitchCompat
    private lateinit var switchCellVolt: SwitchCompat
    private lateinit var switchSoh: SwitchCompat
    private lateinit var switch12v: SwitchCompat

    // Selection Switches - Group 2 (Driving, Temps, TPMS)
    private lateinit var switchConsume50km: SwitchCompat
    private lateinit var switchInstPower: SwitchCompat
    private lateinit var switchOutTemp: SwitchCompat
    private lateinit var switchTpms: SwitchCompat
    private lateinit var switchOdo: SwitchCompat
    private lateinit var switchSpeed: SwitchCompat
    private lateinit var switchGear: SwitchCompat
    private lateinit var switchAccel: SwitchCompat

    // Selection Switches - Group 3 (System Status Indicators)
    private lateinit var switchSim: SwitchCompat
    private lateinit var switchWifi: SwitchCompat
    private lateinit var switchGps: SwitchCompat
    private lateinit var switchCameraDvr: SwitchCompat
    private lateinit var switchBluetooth: SwitchCompat

    private lateinit var rgDisplayMode: android.widget.RadioGroup
    private lateinit var rbModeFloating: android.widget.RadioButton
    private lateinit var rbModeStockBar: android.widget.RadioButton

    private lateinit var seekOpacity: android.widget.SeekBar
    private lateinit var tvOpacityValue: TextView
    private lateinit var seekScale: android.widget.SeekBar
    private lateinit var tvScaleValue: TextView
    private lateinit var rgOrientation: android.widget.RadioGroup
    private lateinit var rbHorizontal: android.widget.RadioButton
    private lateinit var rbVertical: android.widget.RadioButton
    private lateinit var rgHvTempMode: android.widget.RadioGroup
    private lateinit var rbHvTempMaxMin: android.widget.RadioButton
    private lateinit var rbHvTempAvg: android.widget.RadioButton
    private lateinit var rbHvTempMax: android.widget.RadioButton
    private lateinit var rbHvTempMin: android.widget.RadioButton
    private lateinit var rgTpmsUnit: android.widget.RadioGroup
    private lateinit var rbTpmsPsi: android.widget.RadioButton
    private lateinit var rbTpmsKpa: android.widget.RadioButton

    private lateinit var rgTextColorTheme: android.widget.RadioGroup
    private lateinit var rbTextColorWhite: android.widget.RadioButton
    private lateinit var rbTextColorCyan: android.widget.RadioButton
    private lateinit var rbTextColorEmerald: android.widget.RadioButton
    private lateinit var rbTextColorAmber: android.widget.RadioButton

    private lateinit var rgBgColorTheme: android.widget.RadioGroup
    private lateinit var rbBgColorBlack: android.widget.RadioButton
    private lateinit var rbBgColorGlass: android.widget.RadioButton
    private lateinit var rbBgColorMidnight: android.widget.RadioButton
    private lateinit var rbBgColorTransparent: android.widget.RadioButton

    private lateinit var btnResetPos: MaterialButton
    private lateinit var btnSaveConfig: MaterialButton
    private var switchLockPosition: SwitchCompat? = null
    private var btnCheckOta: MaterialButton? = null
    private val smartSwitchRefresher = mutableListOf<() -> Unit>()
    private var isUpdatingUi = false
    private var isOtaChecking = false

    private lateinit var bydBridge: BydVehicleBridge
    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        HiddenApiBypass.exemptAll()
        AutoPermissionHelper.ensureTelemetryDaemon(this)

        if (intent?.getBooleanExtra("extra_autostart_only", false) == true) {
            val prefs = getSharedPreferences("byd_overlay_prefs", Context.MODE_PRIVATE)
            if (prefs.getBoolean("service_running", true) && checkOverlayPermission()) {
                startOverlayService()
            }
            moveTaskToBack(true)
            finish()
            return
        }

        setContentView(R.layout.activity_main)

        initViews()
        loadPreferences()
        setupListeners()
        setupTelemetryPreview()
        updatePermissionStatusBadge()

        val prefs = getSharedPreferences("byd_overlay_prefs", Context.MODE_PRIVATE)
        if (prefs.getBoolean("service_running", true) && checkOverlayPermission()) {
            startOverlayService()
        }
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        if (intent?.getBooleanExtra("extra_autostart_only", false) == true) {
            val prefs = getSharedPreferences("byd_overlay_prefs", Context.MODE_PRIVATE)
            if (prefs.getBoolean("service_running", true) && checkOverlayPermission()) {
                startOverlayService()
            }
            moveTaskToBack(true)
            finish()
        }
    }

    override fun onResume() {
        super.onResume()
        if (::bydBridge.isInitialized) {
            bydBridge.startListening()
        }
        updatePermissionStatusBadge()
    }

    override fun onPause() {
        super.onPause()
        if (::bydBridge.isInitialized) {
            bydBridge.stopListening()
        }
    }

    private fun initViews() {
        switchMaster = findViewById(R.id.switch_overlay_master)
        ivStatusDot = findViewById(R.id.iv_overlay_status_dot)
        tvStatusDesc = findViewById(R.id.tv_master_status_desc)

        tvPermissionStatus = findViewById(R.id.tv_permission_status)
        btnGrantAllPermissions = findViewById(R.id.btn_grant_all_permissions)
        btnOpenOverlaySettings = findViewById(R.id.btn_open_overlay_settings)

        tvSoc = findViewById(R.id.tv_dash_soc)
        tvKwh = findViewById(R.id.tv_dash_kwh)
        tvRealRange = findViewById(R.id.tv_dash_real_range)
        tvHvTemp = findViewById(R.id.tv_dash_hv_temp)
        tvCellVolt = findViewById(R.id.tv_dash_cell_volt)
        tvStdRange = findViewById(R.id.tv_dash_std_range)
        tvConsumption = findViewById(R.id.tv_dash_consumption)
        tvCabinTemp = findViewById(R.id.tv_dash_cabin_temp)
        tv12v = findViewById(R.id.tv_dash_12v)
        tvVehicleModelBadge = findViewById(R.id.tv_vehicle_model_badge)
        tvVehicleModelBadge.setOnClickListener { showVehicleModelPickerDialog() }

        switchSoc = findViewById(R.id.switch_show_soc)
        switchKwh = findViewById(R.id.switch_show_remain_kwh)
        switchRealRange = findViewById(R.id.switch_show_real_range)
        switchDashRange = findViewById(R.id.switch_show_dash_range)
        switchHvBattTemp = findViewById(R.id.switch_show_hv_batt_temp)
        switchCellVolt = findViewById(R.id.switch_show_cell_volt)
        switchSoh = findViewById(R.id.switch_show_soh)
        switch12v = findViewById(R.id.switch_show_12v)

        switchConsume50km = findViewById(R.id.switch_show_consume_50km)
        switchInstPower = findViewById(R.id.switch_show_inst_power)
        switchOutTemp = findViewById(R.id.switch_show_out_temp)
        switchTpms = findViewById(R.id.switch_show_tpms)
        switchOdo = findViewById(R.id.switch_show_odo)
        switchSpeed = findViewById(R.id.switch_show_speed)
        switchGear = findViewById(R.id.switch_show_gear)
        switchAccel = findViewById(R.id.switch_show_accel)

        switchSim = findViewById(R.id.switch_show_sim)
        switchWifi = findViewById(R.id.switch_show_wifi)
        switchGps = findViewById(R.id.switch_show_gps)
        switchCameraDvr = findViewById(R.id.switch_show_camera_dvr)
        switchBluetooth = findViewById(R.id.switch_show_bluetooth)
        setupSmartFeatureSwitches()

        rgDisplayMode = findViewById(R.id.rg_display_mode)
        rbModeFloating = findViewById(R.id.rb_mode_floating)
        rbModeStockBar = findViewById(R.id.rb_mode_stock_bar)

        seekOpacity = findViewById(R.id.seek_overlay_opacity)
        tvOpacityValue = findViewById(R.id.tv_opacity_value)
        seekScale = findViewById(R.id.seek_overlay_scale)
        tvScaleValue = findViewById(R.id.tv_scale_value)

        rgOrientation = findViewById(R.id.rg_overlay_orientation)
        rbHorizontal = findViewById(R.id.rb_orientation_horizontal)
        rbVertical = findViewById(R.id.rb_orientation_vertical)
        rgHvTempMode = findViewById(R.id.rg_hv_temp_mode)
        rbHvTempMaxMin = findViewById(R.id.rb_hv_temp_max_min)
        rbHvTempAvg = findViewById(R.id.rb_hv_temp_avg)
        rbHvTempMax = findViewById(R.id.rb_hv_temp_max)
        rbHvTempMin = findViewById(R.id.rb_hv_temp_min)
        rgTpmsUnit = findViewById(R.id.rg_tpms_unit)
        rbTpmsPsi = findViewById(R.id.rb_tpms_psi)
        rbTpmsKpa = findViewById(R.id.rb_tpms_kpa)

        rgTextColorTheme = findViewById(R.id.rg_text_color_theme)
        rbTextColorWhite = findViewById(R.id.rb_text_color_white)
        rbTextColorCyan = findViewById(R.id.rb_text_color_cyan)
        rbTextColorEmerald = findViewById(R.id.rb_text_color_emerald)
        rbTextColorAmber = findViewById(R.id.rb_text_color_amber)

        rgBgColorTheme = findViewById(R.id.rg_bg_color_theme)
        rbBgColorBlack = findViewById(R.id.rb_bg_color_black)
        rbBgColorGlass = findViewById(R.id.rb_bg_color_glass)
        rbBgColorMidnight = findViewById(R.id.rb_bg_color_midnight)
        rbBgColorTransparent = findViewById(R.id.rb_bg_color_transparent)

        btnResetPos = findViewById(R.id.btn_reset_pos)
        btnSaveConfig = findViewById(R.id.btn_save_config)
        btnSaveConfig.visibility = View.GONE
        findViewById<View>(R.id.btn_field_order)?.setOnClickListener {
            showFieldOrderDialog()
        }
        setupQuickPresetsBar()
        setupLockPositionSwitch()
        setupSystemToolsSection()
        setupTabsAndLivePreview()
    }

    private fun setupTabsAndLivePreview() {
        val btnFields = findViewById<com.google.android.material.button.MaterialButton>(R.id.btn_tab_fields)
        val btnStyle = findViewById<com.google.android.material.button.MaterialButton>(R.id.btn_tab_style)
        val btnSystem = findViewById<com.google.android.material.button.MaterialButton>(R.id.btn_tab_system)
        val tabFields = findViewById<android.view.View>(R.id.tab_container_fields)
        val tabStyle = findViewById<android.view.View>(R.id.tab_container_style)
        val tabSystem = findViewById<android.view.View>(R.id.tab_container_system)
        val scroll = findViewById<androidx.core.widget.NestedScrollView>(R.id.main_scroll_view)

        fun selectTab(activeIdx: Int) {
            tabFields?.visibility = if (activeIdx == 0) android.view.View.VISIBLE else android.view.View.GONE
            tabStyle?.visibility = if (activeIdx == 1) android.view.View.VISIBLE else android.view.View.GONE
            tabSystem?.visibility = if (activeIdx == 2) android.view.View.VISIBLE else android.view.View.GONE

            val activeBg = android.content.res.ColorStateList.valueOf(Color.parseColor("#1E88E5"))
            val inactiveBg = android.content.res.ColorStateList.valueOf(Color.parseColor("#1C2433"))
            btnFields?.backgroundTintList = if (activeIdx == 0) activeBg else inactiveBg
            btnStyle?.backgroundTintList = if (activeIdx == 1) activeBg else inactiveBg
            btnSystem?.backgroundTintList = if (activeIdx == 2) activeBg else inactiveBg

            btnFields?.setTextColor(if (activeIdx == 0) Color.WHITE else Color.parseColor("#B0BEC5"))
            btnStyle?.setTextColor(if (activeIdx == 1) Color.WHITE else Color.parseColor("#B0BEC5"))
            btnSystem?.setTextColor(if (activeIdx == 2) Color.WHITE else Color.parseColor("#B0BEC5"))
            scroll?.smoothScrollTo(0, 0)
        }

        btnFields?.setOnClickListener { selectTab(0) }
        btnStyle?.setOnClickListener { selectTab(1) }
        btnSystem?.setOnClickListener { selectTab(2) }
        selectTab(0)
        updateLivePreviewBar()
    }

    private fun isFieldEnabled(key: String): Boolean = when (key) {
        "soc" -> switchSoc.isChecked
        "kwh" -> switchKwh.isChecked
        "real_range" -> switchRealRange.isChecked
        "dash_range" -> switchDashRange.isChecked
        "hv_temp" -> switchHvBattTemp.isChecked
        "cell_volt" -> switchCellVolt.isChecked
        "consumption" -> switchConsume50km.isChecked
        "inst_power" -> switchInstPower.isChecked
        "soh" -> switchSoh.isChecked
        "12v" -> switch12v.isChecked
        "out_temp" -> switchOutTemp.isChecked
        "tpms" -> switchTpms.isChecked
        "odo" -> switchOdo.isChecked
        "speed" -> switchSpeed.isChecked
        "gear" -> switchGear.isChecked
        "accel" -> switchAccel.isChecked
        else -> false
    }

    private fun updateLivePreviewBar() {
        val pill = findViewById<android.widget.LinearLayout>(R.id.ll_live_preview_pill) ?: return

        val textColor = when (VehicleOverlayConfig.getTextColorTheme(this)) {
            "cyan" -> Color.parseColor("#40C4FF")
            "emerald" -> Color.parseColor("#69F0AE")
            "amber" -> Color.parseColor("#FFB74D")
            "violet" -> Color.parseColor("#E1BEE7")
            else -> Color.parseColor("#ECEFF1")
        }
        val bgTheme = VehicleOverlayConfig.getBgColorTheme(this)
        val density = resources.displayMetrics.density
        if (bgTheme == "glass") {
            pill.setBackgroundResource(R.drawable.bg_pill_liquid_glass)
        } else if (bgTheme == "transparent") {
            pill.background = android.graphics.drawable.GradientDrawable().apply {
                setColor(Color.parseColor("#22000000"))
                cornerRadius = 18f * density
                setStroke((1f * density).toInt().coerceAtLeast(1), Color.parseColor("#33FFFFFF"))
            }
        } else {
            val bgColor = when (bgTheme) {
                "carbon" -> Color.parseColor("#F2121212")
                "midnight" -> Color.parseColor("#F20D1B2A")
                else -> Color.parseColor("#FF0B0E14")
            }
            pill.background = android.graphics.drawable.GradientDrawable().apply {
                setColor(bgColor)
                cornerRadius = (if (VehicleOverlayConfig.isStockBarMode(this@MainActivity)) 6f else 18f) * density
                setStroke((1f * density).toInt().coerceAtLeast(1), Color.parseColor("#33FFFFFF"))
            }
        }
        val opacityPct = VehicleOverlayConfig.getOpacity(this).coerceIn(0, 100)
        pill.background?.mutate()?.alpha = (opacityPct * 255 / 100).coerceIn(0, 255)

        val scale = (VehicleOverlayConfig.getScale(this) / 100f).coerceIn(0.7f, 1.8f)
        val labelSp = (10.0f * scale).coerceIn(8.5f, 15f)
        val valueSp = (12.0f * scale).coerceIn(10f, 18f)
        val labelColor = Color.parseColor("#90A4AE")
        val dividerColor = Color.parseColor("#33FFFFFF")

        val enabledOrder = VehicleOverlayConfig.getFieldOrder(this).filter { isFieldEnabled(it) }
        val hasBridge = ::bydBridge.isInitialized

        pill.removeAllViews()
        if (enabledOrder.isEmpty()) {
            pill.addView(TextView(this).apply {
                text = "กรุณาเปิดอย่างน้อย 1 ข้อมูลเพื่อแสดงตัวอย่าง"
                textSize = 12f
                setTextColor(labelColor)
            })
            return
        }

        fun addText(txt: String, sp: Float, col: Int, padEndDp: Float = 0f) {
            pill.addView(TextView(this).apply {
                text = txt
                textSize = sp
                setTextColor(col)
                setTypeface(null, android.graphics.Typeface.BOLD)
                setPadding(0, 0, (padEndDp * density).toInt(), 0)
            })
        }

        enabledOrder.forEachIndexed { idx, key ->
            if (idx > 0) {
                pill.addView(android.view.View(this).apply {
                    setBackgroundColor(dividerColor)
                    layoutParams = android.widget.LinearLayout.LayoutParams(
                        (1f * density).toInt().coerceAtLeast(1),
                        (14f * density * scale.coerceAtMost(1.3f)).toInt()
                    ).apply {
                        marginStart = (8f * density).toInt()
                        marginEnd = (8f * density).toInt()
                    }
                })
            }
            when (key) {
                "soc" -> {
                    val socVal = if (hasBridge && bydBridge.currentSoc > 0) bydBridge.currentSoc.toInt() else 80
                    val socCol = when {
                        socVal > 50 -> Color.parseColor("#69F0AE")
                        socVal >= 20 -> Color.parseColor("#FFB74D")
                        else -> Color.parseColor("#FF5252")
                    }
                    pill.addView(MiniBatteryView(this).apply {
                        setPercent(socVal)
                        layoutParams = android.widget.LinearLayout.LayoutParams(
                            (22f * density * scale).toInt(),
                            (11f * density * scale).toInt()
                        ).apply { marginEnd = (5f * density).toInt() }
                    })
                    addText("$socVal%", valueSp, socCol)
                }
                "kwh" -> {
                    val v = if (hasBridge && bydBridge.remainEnergyKwh > 0) String.format("%.1f kWh", bydBridge.remainEnergyKwh) else "38.7 kWh"
                    addText("KWH", labelSp, labelColor, 4f)
                    addText(v, valueSp, textColor)
                }
                "real_range" -> {
                    val socVal = if (hasBridge && bydBridge.currentSoc > 0) bydBridge.currentSoc.toInt() else 80
                    val v = if (hasBridge && bydBridge.realRangeKm > 0) "${bydBridge.realRangeKm} km" else "315 km"
                    pill.addView(MiniRangeBarView(this).apply {
                        setPercent(socVal)
                        layoutParams = android.widget.LinearLayout.LayoutParams(
                            (28f * density * scale).toInt(),
                            (5f * density * scale).toInt()
                        ).apply { marginEnd = (5f * density).toInt() }
                    })
                    addText(v, valueSp, textColor)
                }
                "dash_range" -> {
                    val v = if (hasBridge && bydBridge.elecRangeKm > 0) "${bydBridge.elecRangeKm} km" else "349 km"
                    addText("STD", labelSp, labelColor, 4f)
                    addText(v, valueSp, textColor)
                }
                "hv_temp" -> {
                    val mode = VehicleOverlayConfig.getHvBattTempMode(this)
                    val hasHv = hasBridge && bydBridge.hvBattTempMaxC > 0.0
                    val hvVal = if (hasHv) bydBridge.hvBattTempMaxC else 27.0
                    val v = if (hasHv) bydBridge.getFormattedHvBattTemp(mode) else "27/26°C"
                    val hvIcon = when {
                        hvVal >= 45.0 -> "🔥 "
                        hvVal < 15.0 -> "❄️ "
                        else -> "🌡️ "
                    }
                    val hvCol = when {
                        hvVal >= 55.0 -> Color.parseColor("#FF5252")
                        hvVal >= 45.0 -> Color.parseColor("#FF9100")
                        hvVal >= 40.0 -> Color.parseColor("#FFD54F")
                        hvVal < 15.0 -> Color.parseColor("#40C4FF")
                        else -> textColor
                    }
                    addText("$hvIcon$v", valueSp, hvCol)
                }
                "cell_volt" -> {
                    val hasC = hasBridge && bydBridge.cellVoltMaxV > 0.0 && bydBridge.cellVoltMinV > 0.0
                    val maxV = if (hasC) bydBridge.cellVoltMaxV else 3.330
                    val minV = if (hasC) bydBridge.cellVoltMinV else 3.325
                    val deltaMv = Math.round((maxV - minV) * 1000.0).toInt().coerceAtLeast(0)
                    val cCol = when {
                        deltaMv >= 50 -> Color.parseColor("#FF5252")
                        deltaMv >= 30 -> Color.parseColor("#FFB74D")
                        else -> textColor
                    }
                    addText("CELL", labelSp, labelColor, 4f)
                    addText(String.format("%.3f/%.3fV Δ%dmV", maxV, minV, deltaMv), valueSp, cCol)
                }
                "consumption" -> {
                    val c = if (hasBridge && bydBridge.currentConsumption > 0) bydBridge.currentConsumption else 10.5
                    val cCol = when {
                        c < 12.0 -> Color.parseColor("#69F0AE")
                        c > 16.0 -> Color.parseColor("#FFB74D")
                        else -> textColor
                    }
                    addText("AVG", labelSp, labelColor, 4f)
                    addText(String.format("%.1f", c), valueSp, cCol)
                }
                "inst_power" -> {
                    val kw = if (hasBridge && bydBridge.instantPowerKw != 0.0) bydBridge.instantPowerKw else -14.2
                    val pCol = when {
                        kw < -0.5 -> Color.parseColor("#69F0AE")
                        kw > 30.0 -> Color.parseColor("#FFB74D")
                        else -> textColor
                    }
                    pill.addView(MiniPowerBarView(this).apply {
                        setPowerKw(kw)
                        layoutParams = android.widget.LinearLayout.LayoutParams(
                            (5f * density * scale).toInt(),
                            (16f * density * scale).toInt()
                        ).apply { marginEnd = (5f * density).toInt() }
                    })
                    addText(String.format("%.1f kW", kw), valueSp, pCol)
                }
                "soh" -> {
                    val sohText = if (hasBridge && bydBridge.sohPercent in 1..100) "${bydBridge.sohPercent}%" else "99%"
                    addText("SOH", labelSp, labelColor, 4f)
                    addText(sohText, valueSp, textColor)
                }
                "12v" -> {
                    val v12 = if (hasBridge && bydBridge.aux12vVoltage > 0) bydBridge.aux12vVoltage else 13.8
                    val dip = if (hasBridge && bydBridge.aux12vMinDipV > 0) bydBridge.aux12vMinDipV else 12.0
                    val isLow = (dip > 0.0 && dip < 9.5) || (v12 in 1.0..9.0)
                    pill.addView(MiniStatusDotView(this).apply {
                        setHealthy(!isLow)
                        layoutParams = LinearLayout.LayoutParams(
                            (7f * density * scale).toInt(),
                            (7f * density * scale).toInt()
                        ).apply { marginEnd = (4f * density).toInt() }
                    })
                    addText("12V", labelSp, labelColor, 4f)
                    val str = if (isLow) String.format("⚠️ %.1fV [%.1fV]", v12, dip) else String.format("%.1fV [%.1fV]", v12, dip)
                    addText(str, valueSp, if (isLow) Color.parseColor("#FF5252") else textColor)
                }
                "out_temp" -> {
                    val outText = if (hasBridge && (bydBridge.isDaemonConnected || bydBridge.outsideTemperatureC != 0)) "${bydBridge.outsideTemperatureC}°C" else "29°C"
                    addText("OUT", labelSp, labelColor, 4f)
                    addText(outText, valueSp, textColor)
                }
                "tpms" -> {
                    val tpmsUnit = VehicleOverlayConfig.getTpmsUnit(this)
                    val hasTpms = hasBridge && (bydBridge.tpmsFlKpa > 0 || bydBridge.tpmsFrKpa > 0 || bydBridge.tpmsRlKpa > 0 || bydBridge.tpmsRrKpa > 0)
                    val tpmsText = if (hasTpms) bydBridge.getFormattedTpms(tpmsUnit) else "↖36 ↗36 | ↙36 ↘36"
                    addText("TPMS", labelSp, labelColor, 4f)
                    addText(tpmsText, valueSp, textColor)
                }
                "odo" -> {
                    val odoText = if (hasBridge && bydBridge.totalMileageKm > 0) String.format("%.0f km", bydBridge.totalMileageKm) else "39647 km"
                    addText("ODO", labelSp, labelColor, 4f)
                    addText(odoText, valueSp, textColor)
                }
                "speed" -> {
                    val spdText = if (hasBridge && bydBridge.isDaemonConnected) "${bydBridge.vehicleSpeedKmH} km/h" else "0 km/h"
                    addText(spdText, valueSp, textColor)
                }
                "gear" -> {
                    val gStr = if (hasBridge && bydBridge.currentGear != "--") bydBridge.currentGear else "D"
                    val gCol = when (gStr.uppercase()) {
                        "P" -> Color.parseColor("#40C4FF")
                        "D" -> Color.parseColor("#69F0AE")
                        "R" -> Color.parseColor("#FF5252")
                        "N" -> Color.parseColor("#FFB74D")
                        else -> textColor
                    }
                    pill.addView(TextView(this).apply {
                        text = gStr
                        textSize = valueSp
                        setTextColor(gCol)
                        setTypeface(null, android.graphics.Typeface.BOLD)
                        val hp = (5f * density).toInt()
                        val vp = (1f * density).toInt()
                        setPadding(hp, vp, hp, vp)
                        background = android.graphics.drawable.GradientDrawable().apply {
                            cornerRadius = 5f * density
                            setColor(Color.argb(38, Color.red(gCol), Color.green(gCol), Color.blue(gCol)))
                            setStroke((1f * density).toInt().coerceAtLeast(1), gCol)
                        }
                    })
                }
                "accel" -> {
                    val accText = if (hasBridge && bydBridge.accelPct in 0..100) "${bydBridge.accelPct}%" else "25%"
                    addText("ACC", labelSp, labelColor, 4f)
                    addText(accText, valueSp, textColor)
                }
            }
        }
    }

    private fun showFieldOrderDialog() {
        val fullOrder = VehicleOverlayConfig.getFieldOrder(this)
        val currentOrder = fullOrder.filter { isFieldEnabled(it) }.toMutableList()
        val disabledFields = fullOrder.filter { !isFieldEnabled(it) }
        if (currentOrder.isEmpty()) {
            Toast.makeText(this, "กรุณาเปิดข้อมูลอย่างน้อย 1 รายการก่อนจัดลำดับ", Toast.LENGTH_SHORT).show()
            return
        }
        val scrollView = android.widget.ScrollView(this)
        val listLayout = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            val pad = (16 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad / 2, pad, pad / 2)
        }
        scrollView.addView(listLayout)

        fun rebuildRows() {
            listLayout.removeAllViews()
            currentOrder.forEachIndexed { idx, key ->
                val row = android.widget.LinearLayout(this).apply {
                    orientation = android.widget.LinearLayout.HORIZONTAL
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    val vp = (6 * resources.displayMetrics.density).toInt()
                    setPadding(0, vp, 0, vp)
                }
                val tvLabel = android.widget.TextView(this).apply {
                    text = "${idx + 1}. ${VehicleOverlayConfig.getFieldLabel(key)}"
                    textSize = 15f
                    setTextColor(Color.WHITE)
                    layoutParams = android.widget.LinearLayout.LayoutParams(0, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                }
                val btnUp = android.widget.Button(this).apply {
                    text = "▲"
                    isEnabled = idx > 0
                    setOnClickListener {
                        if (idx > 0) {
                            val tmp = currentOrder[idx - 1]
                            currentOrder[idx - 1] = currentOrder[idx]
                            currentOrder[idx] = tmp
                            rebuildRows()
                        }
                    }
                }
                val btnDown = android.widget.Button(this).apply {
                    text = "▼"
                    isEnabled = idx < currentOrder.size - 1
                    setOnClickListener {
                        if (idx < currentOrder.size - 1) {
                            val tmp = currentOrder[idx + 1]
                            currentOrder[idx + 1] = currentOrder[idx]
                            currentOrder[idx] = tmp
                            rebuildRows()
                        }
                    }
                }
                row.addView(tvLabel)
                row.addView(btnUp)
                row.addView(btnDown)
                listLayout.addView(row)
            }
        }
        rebuildRows()

        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("เรียงลำดับข้อมูลบนแถบ (Field Order)")
            .setView(scrollView)
            .setPositiveButton("บันทึก") { _, _ ->
                VehicleOverlayConfig.setFieldOrder(this, currentOrder + disabledFields)
                notifyOverlayServiceConfigChanged()
                Toast.makeText(this, "บันทึกลำดับข้อมูลแล้ว", Toast.LENGTH_SHORT).show()
            }
            .setNeutralButton("รีเซ็ตค่าเริ่มต้น") { _, _ ->
                VehicleOverlayConfig.setFieldOrder(this, VehicleOverlayConfig.DEFAULT_FIELD_ORDER)
                notifyOverlayServiceConfigChanged()
                Toast.makeText(this, "รีเซ็ตลำดับข้อมูลแล้ว", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("ยกเลิก", null)
            .show()
    }

    private fun updatePermissionStatusBadge() {
        val overlayOk = checkOverlayPermission()
        val daemonOk = if (::bydBridge.isInitialized) bydBridge.isDaemonConnected else false
        when {
            overlayOk && daemonOk -> {
                tvPermissionStatus.text = "✅ สิทธิ์ครบ + เชื่อมต่อ BYD Daemon แล้ว"
                tvPermissionStatus.setTextColor(Color.parseColor("#00E676"))
            }
            overlayOk -> {
                tvPermissionStatus.text = "🟡 สิทธิ์ทับจอพร้อม (กำลังเชื่อม Daemon)"
                tvPermissionStatus.setTextColor(Color.parseColor("#FFD54F"))
            }
            else -> {
                tvPermissionStatus.text = "⚠️ ยังไม่ได้เปิดสิทธิ์ทับหน้าจอ"
                tvPermissionStatus.setTextColor(Color.parseColor("#FF8A80"))
            }
        }
    }

    private fun loadPreferences() {
        isUpdatingUi = true
        try {
        switchSoc.isChecked = VehicleOverlayConfig.isShowSoc(this)
        switchKwh.isChecked = VehicleOverlayConfig.isShowRemainKwh(this)
        switchRealRange.isChecked = VehicleOverlayConfig.isShowRealRange(this)
        switchDashRange.isChecked = VehicleOverlayConfig.isShowDashboardRange(this)
        switchHvBattTemp.isChecked = VehicleOverlayConfig.isShowHvBattTemp(this)
        switchCellVolt.isChecked = VehicleOverlayConfig.isShowCellVoltage(this)
        switchSoh.isChecked = VehicleOverlayConfig.isShowBatterySoh(this)
        switch12v.isChecked = VehicleOverlayConfig.isShow12v(this)

        switchConsume50km.isChecked = VehicleOverlayConfig.isShowConsumption50km(this)
        switchInstPower.isChecked = VehicleOverlayConfig.isShowInstantPower(this)
        switchOutTemp.isChecked = VehicleOverlayConfig.isShowOutsideTemp(this)
        switchTpms.isChecked = VehicleOverlayConfig.isShowTpmsPressure(this)
        switchOdo.isChecked = VehicleOverlayConfig.isShowOdo(this)
        switchSpeed.isChecked = VehicleOverlayConfig.isShowSpeed(this)
        switchGear.isChecked = VehicleOverlayConfig.isShowGear(this)
        switchAccel.isChecked = VehicleOverlayConfig.isShowAccel(this)

        switchSim.isChecked = VehicleOverlayConfig.isShowSim(this)
        switchWifi.isChecked = VehicleOverlayConfig.isShowWifi(this)
        switchGps.isChecked = VehicleOverlayConfig.isShowGps(this)
        switchCameraDvr.isChecked = VehicleOverlayConfig.isShowCameraDvr(this)
        switchBluetooth.isChecked = VehicleOverlayConfig.isShowBluetooth(this)
        smartSwitchRefresher.forEach { it() }
        switchLockPosition?.isChecked = VehicleOverlayConfig.isPositionLocked(this)

        if (VehicleOverlayConfig.isStockBarMode(this)) {
            rbModeStockBar.isChecked = true
        } else {
            rbModeFloating.isChecked = true
        }

        val currentOpacity = VehicleOverlayConfig.getOpacity(this)
        seekOpacity.progress = currentOpacity.coerceIn(0, 100)
        tvOpacityValue.text = "${currentOpacity}%"

        val currentScale = VehicleOverlayConfig.getScale(this)
        seekScale.progress = currentScale.coerceIn(70, 200)
        tvScaleValue.text = "${currentScale}%"

        val isVertical = VehicleOverlayConfig.isVerticalLayout(this)
        if (isVertical) {
            rbVertical.isChecked = true
        } else {
            rbHorizontal.isChecked = true
        }

        when (VehicleOverlayConfig.getHvBattTempMode(this)) {
            "avg" -> rbHvTempAvg.isChecked = true
            "max" -> rbHvTempMax.isChecked = true
            "min" -> rbHvTempMin.isChecked = true
            else -> rbHvTempMaxMin.isChecked = true
        }

        if (VehicleOverlayConfig.getTpmsUnit(this) == "kpa") {
            rbTpmsKpa.isChecked = true
        } else {
            rbTpmsPsi.isChecked = true
        }

        when (VehicleOverlayConfig.getTextColorTheme(this)) {
            "cyan" -> rbTextColorCyan.isChecked = true
            "emerald" -> rbTextColorEmerald.isChecked = true
            "amber" -> rbTextColorAmber.isChecked = true
            else -> rbTextColorWhite.isChecked = true
        }

        when (VehicleOverlayConfig.getBgColorTheme(this)) {
            "glass" -> rbBgColorGlass.isChecked = true
            "midnight" -> rbBgColorMidnight.isChecked = true
            "transparent" -> rbBgColorTransparent.isChecked = true
            else -> rbBgColorBlack.isChecked = true
        }

        val prefs = getSharedPreferences("byd_overlay_prefs", Context.MODE_PRIVATE)
        val isRunning = prefs.getBoolean("service_running", true)
        switchMaster.isChecked = isRunning
        updateMasterStatusUi(isRunning)
        refreshVehicleBadgeLabel()
        } finally {
            isUpdatingUi = false
        }
        updateLivePreviewBar()
    }

    private fun updateMasterStatusUi(isActive: Boolean) {
        if (isActive) {
            tvStatusDesc.text = "สถานะ: กำลังแสดงผลบนหน้าจอ (Active)"
            tvStatusDesc.setTextColor(Color.parseColor("#81C784"))
            ivStatusDot.setColorFilter(Color.parseColor("#00E676"))
        } else {
            tvStatusDesc.text = "สถานะ: ปิดการทำงาน (Disabled)"
            tvStatusDesc.setTextColor(Color.parseColor("#EF5350"))
            ivStatusDot.setColorFilter(Color.parseColor("#78909C"))
        }
    }

    private fun setupListeners() {
        switchMaster.setOnCheckedChangeListener { _, isChecked ->
            if (isUpdatingUi) return@setOnCheckedChangeListener
            updateMasterStatusUi(isChecked)
            if (isChecked) {
                if (checkOverlayPermission()) {
                    startOverlayService()
                } else {
                    switchMaster.isChecked = false
                    requestOverlayPermission()
                }
            } else {
                stopOverlayService()
            }
        }

        // Real Permission Grant Button via Local ADB + System Settings
        btnGrantAllPermissions.setOnClickListener {
            tvPermissionStatus.text = "⏳ กำลังปลดล็อกสิทธิ์ผ่าน ADB..."
            tvPermissionStatus.setTextColor(Color.parseColor("#FFD54F"))
            Toast.makeText(this, "กำลังขอสิทธิ์ระบบรถ + รัน BYD Telemetry Daemon...", Toast.LENGTH_SHORT).show()

            AutoPermissionHelper.enableMapsAndOverlayAccess(this) { resultMsg ->
                AutoPermissionHelper.grantAllPermissionsSilently(this) { _ ->
                    mainHandler.post {
                        Toast.makeText(this, resultMsg, Toast.LENGTH_LONG).show()
                        updatePermissionStatusBadge()
                        if (checkOverlayPermission()) {
                            switchMaster.isChecked = true
                            startOverlayService()
                        } else {
                            AutoPermissionHelper.openOverlayPermissionScreen(this)
                        }
                    }
                }
            }
        }

        btnOpenOverlaySettings.setOnClickListener {
            val opened = AutoPermissionHelper.openOverlayPermissionScreen(this)
            if (!opened) {
                requestOverlayPermission()
            }
        }

        // Instant toggle listeners for all vehicle telemetry and system status fields
        val allFieldSwitches = listOf(
            switchSoc, switchKwh, switchRealRange, switchDashRange,
            switchHvBattTemp, switchCellVolt, switchSoh, switch12v,
            switchConsume50km, switchInstPower, switchOutTemp,
            switchTpms, switchOdo, switchSpeed, switchGear, switchAccel,
            switchSim, switchWifi, switchGps, switchCameraDvr, switchBluetooth
        )
        for (sw in allFieldSwitches) {
            sw.setOnCheckedChangeListener { _, _ ->
                if (isUpdatingUi) return@setOnCheckedChangeListener
                saveFieldPreferences()
                notifyOverlayServiceConfigChanged()
            }
        }

        rgDisplayMode.setOnCheckedChangeListener { _, checkedId ->
            val isStockBar = checkedId == R.id.rb_mode_stock_bar
            VehicleOverlayConfig.setStockBarMode(this, isStockBar)
            notifyOverlayServiceConfigChanged()
        }

        seekOpacity.setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: android.widget.SeekBar?, progress: Int, fromUser: Boolean) {
                val clamped = progress.coerceIn(0, 100)
                tvOpacityValue.text = "${clamped}%"
                if (fromUser) {
                    VehicleOverlayConfig.setOpacity(this@MainActivity, clamped)
                    notifyOverlayServiceConfigChanged()
                }
            }
            override fun onStartTrackingTouch(seekBar: android.widget.SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: android.widget.SeekBar?) {}
        })

        seekScale.setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: android.widget.SeekBar?, progress: Int, fromUser: Boolean) {
                val clamped = progress.coerceIn(70, 200)
                tvScaleValue.text = "${clamped}%"
                if (fromUser) {
                    VehicleOverlayConfig.setScale(this@MainActivity, clamped)
                    notifyOverlayServiceConfigChanged()
                }
            }
            override fun onStartTrackingTouch(seekBar: android.widget.SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: android.widget.SeekBar?) {}
        })

        rgOrientation.setOnCheckedChangeListener { _, checkedId ->
            val isVert = checkedId == R.id.rb_orientation_vertical
            VehicleOverlayConfig.setVerticalLayout(this, isVert)
            notifyOverlayServiceConfigChanged()
        }

        rgHvTempMode.setOnCheckedChangeListener { _, checkedId ->
            val mode = when (checkedId) {
                R.id.rb_hv_temp_avg -> "avg"
                R.id.rb_hv_temp_max -> "max"
                R.id.rb_hv_temp_min -> "min"
                else -> "max_min"
            }
            VehicleOverlayConfig.setHvBattTempMode(this, mode)
            notifyOverlayServiceConfigChanged()
        }

        rgTpmsUnit.setOnCheckedChangeListener { _, checkedId ->
            val unit = if (checkedId == R.id.rb_tpms_kpa) "kpa" else "psi"
            VehicleOverlayConfig.setTpmsUnit(this, unit)
            notifyOverlayServiceConfigChanged()
        }

        rgTextColorTheme.setOnCheckedChangeListener { _, checkedId ->
            val theme = when (checkedId) {
                R.id.rb_text_color_cyan -> "cyan"
                R.id.rb_text_color_emerald -> "emerald"
                R.id.rb_text_color_amber -> "amber"
                else -> "white"
            }
            VehicleOverlayConfig.setTextColorTheme(this, theme)
            notifyOverlayServiceConfigChanged()
        }

        rgBgColorTheme.setOnCheckedChangeListener { _, checkedId ->
            val theme = when (checkedId) {
                R.id.rb_bg_color_glass -> "glass"
                R.id.rb_bg_color_midnight -> "midnight"
                R.id.rb_bg_color_transparent -> "transparent"
                else -> "black"
            }
            VehicleOverlayConfig.setBgColorTheme(this, theme)
            notifyOverlayServiceConfigChanged()
        }

        btnSaveConfig.setOnClickListener {
            saveFieldPreferences()
            Toast.makeText(this, "บันทึกการตั้งค่า Overlay เรียบร้อย!", Toast.LENGTH_SHORT).show()
            notifyOverlayServiceConfigChanged()
        }

        btnResetPos.setOnClickListener {
            val prefs = getSharedPreferences("byd_overlay_prefs", Context.MODE_PRIVATE)
            if (VehicleOverlayConfig.isStockBarMode(this)) {
                prefs.edit().remove("stock_overlay_x").remove("stock_overlay_y").apply()
                Toast.makeText(this, "🎯 รีเซ็ตแถบ Stock Bar กลับด้านบนกึ่งกลางแล้ว", Toast.LENGTH_SHORT).show()
            } else {
                val dm = resources.displayMetrics
                val centerX = (dm.widthPixels / 2) - 200
                val centerY = (dm.heightPixels / 2) - 30
                prefs.edit().putInt("overlay_x", centerX).putInt("overlay_y", centerY).apply()
                Toast.makeText(this, "🎯 รีเซ็ตตำแหน่งการ์ดลอยมาไว้ตรงกลางจอแล้ว", Toast.LENGTH_SHORT).show()
            }
            if (switchMaster.isChecked) {
                val serviceIntent = Intent(this, OverlayService::class.java).apply {
                    action = OverlayService.ACTION_RESET_POSITION
                }
                startService(serviceIntent)
            }
        }
    }

    private fun notifyOverlayServiceConfigChanged() {
        updateLivePreviewBar()
        if (switchMaster.isChecked && checkOverlayPermission()) {
            val serviceIntent = Intent(this, OverlayService::class.java).apply {
                action = OverlayService.ACTION_UPDATE_CONFIG
            }
            startService(serviceIntent)
        }
    }

    private fun saveFieldPreferences() {
        VehicleOverlayConfig.setShowSoc(this, switchSoc.isChecked)
        VehicleOverlayConfig.setShowRemainKwh(this, switchKwh.isChecked)
        VehicleOverlayConfig.setShowRealRange(this, switchRealRange.isChecked)
        VehicleOverlayConfig.setShowDashboardRange(this, switchDashRange.isChecked)
        VehicleOverlayConfig.setShowHvBattTemp(this, switchHvBattTemp.isChecked)
        VehicleOverlayConfig.setShowCellVoltage(this, switchCellVolt.isChecked)
        VehicleOverlayConfig.setShowBatterySoh(this, switchSoh.isChecked)
        VehicleOverlayConfig.setShow12v(this, switch12v.isChecked)

        VehicleOverlayConfig.setShowConsumption50km(this, switchConsume50km.isChecked)
        VehicleOverlayConfig.setShowInstantPower(this, switchInstPower.isChecked)
        VehicleOverlayConfig.setShowOutsideTemp(this, switchOutTemp.isChecked)
        VehicleOverlayConfig.setShowTpmsPressure(this, switchTpms.isChecked)
        VehicleOverlayConfig.setShowOdo(this, switchOdo.isChecked)
        VehicleOverlayConfig.setShowSpeed(this, switchSpeed.isChecked)
        VehicleOverlayConfig.setShowGear(this, switchGear.isChecked)
        VehicleOverlayConfig.setShowAccel(this, switchAccel.isChecked)

        VehicleOverlayConfig.setShowSim(this, switchSim.isChecked)
        VehicleOverlayConfig.setShowWifi(this, switchWifi.isChecked)
        VehicleOverlayConfig.setShowGps(this, switchGps.isChecked)
        VehicleOverlayConfig.setShowCameraDvr(this, switchCameraDvr.isChecked)
        VehicleOverlayConfig.setShowBluetooth(this, switchBluetooth.isChecked)

        VehicleOverlayConfig.setStockBarMode(this, rbModeStockBar.isChecked)
        VehicleOverlayConfig.setOpacity(this, seekOpacity.progress.coerceIn(0, 100))
        VehicleOverlayConfig.setScale(this, seekScale.progress.coerceIn(70, 200))
        VehicleOverlayConfig.setVerticalLayout(this, rbVertical.isChecked)
    }

    private fun setupTelemetryPreview() {
        bydBridge = BydVehicleBridge(this) { soc, consumption ->
            mainHandler.post {
                if (soc > 0.0) tvSoc.text = String.format("%.0f %%", soc)
                val kwh = bydBridge.remainEnergyKwh
                if (kwh > 0.0) tvKwh.text = String.format("%.1f kWh", kwh)
                if (consumption > 0.0) tvConsumption.text = String.format("%.1f kWh", consumption)
                val realRange = bydBridge.realRangeKm
                if (realRange > 0.0) {
                    tvRealRange.text = String.format("%.0f km", realRange)
                } else if (soc > 0.0 && consumption > 0.0) {
                    val effCap = if (bydBridge.estimatedCapacityKwh > 0.0) bydBridge.estimatedCapacityKwh else 48.7
                    val calcRange = ((soc / 100.0) * effCap / consumption) * 100.0
                    tvRealRange.text = String.format("%.0f km", calcRange)
                }
                if (bydBridge.elecRangeKm > 0) {
                    tvStdRange.text = "${bydBridge.elecRangeKm} km"
                }
                tvHvTemp.text = String.format("%.0f / %.0f °C", bydBridge.hvBattTempMaxC, bydBridge.hvBattTempMinC)
                tvCellVolt.text = String.format("%.3f / %.3f V", bydBridge.cellVoltMaxV, bydBridge.cellVoltMinV)
                tvCabinTemp.text = "${bydBridge.outsideTemperatureC}°C"
                val v12 = bydBridge.aux12vVoltage
                val minDip = bydBridge.aux12vMinDipV
                val dipStr = if (minDip > 0.0) String.format(" [%.1fV]", minDip) else ""
                tv12v.text = if (v12 > 0.0) String.format("%.1f V%s", v12, dipStr) else "-- V"
                refreshVehicleBadgeLabel()
                updatePermissionStatusBadge()
                updateLivePreviewBar()
            }
        }
        bydBridge.startListening()
    }

    private fun checkOverlayPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            Settings.canDrawOverlays(this)
        } else {
            true
        }
    }

    private fun requestOverlayPermission() {
        if (!AutoPermissionHelper.openOverlayPermissionScreen(this)) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                val intent = Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
                startActivity(intent)
            }
        }
    }

    private fun startOverlayService() {
        val serviceIntent = Intent(this, OverlayService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(serviceIntent)
        } else {
            startService(serviceIntent)
        }
        getSharedPreferences("byd_overlay_prefs", Context.MODE_PRIVATE)
            .edit().putBoolean("service_running", true).apply()
    }

    private fun stopOverlayService() {
        val serviceIntent = Intent(this, OverlayService::class.java)
        stopService(serviceIntent)
        getSharedPreferences("byd_overlay_prefs", Context.MODE_PRIVATE)
            .edit().putBoolean("service_running", false).apply()
    }

    private fun setupSmartFeatureSwitches() {
        val parent = switchBluetooth.parent as? LinearLayout ?: return
        val d = resources.displayMetrics.density
        val header = TextView(this).apply {
            text = "⚡ โหมดอัจฉริยะ & แจ้งเตือน (Smart Modes)"
            textSize = 14f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(Color.parseColor("#69F0AE"))
            setPadding(0, (14f * d).toInt(), 0, (6f * d).toInt())
        }
        parent.addView(header)

        fun addToggle(label: String, getter: () -> Boolean, onSave: (Boolean) -> Unit) {
            val sw = SwitchCompat(this).apply {
                text = label
                isChecked = getter()
                setTextColor(Color.parseColor("#ECEFF1"))
                textSize = 14f
                setPadding(0, (6f * d).toInt(), 0, (6f * d).toInt())
                setOnCheckedChangeListener { _, isChecked ->
                    if (isUpdatingUi) return@setOnCheckedChangeListener
                    onSave(isChecked)
                    if (switchMaster.isChecked && checkOverlayPermission()) {
                        val intent = Intent(this@MainActivity, OverlayService::class.java).apply {
                            action = OverlayService.ACTION_UPDATE_CONFIG
                        }
                        try { startService(intent) } catch (_: Throwable) {}
                    }
                }
            }
            smartSwitchRefresher.add { sw.isChecked = getter() }
            parent.addView(sw)
        }

        addToggle("⚡ โหมดชาร์จอัตโนมัติ (กำลังไฟ + เวลาถึง 80%/100%)", { VehicleOverlayConfig.isShowChargingMode(this) }) {
            VehicleOverlayConfig.setShowChargingMode(this, it)
        }
        addToggle("🔴 เตือนระยะกันชนหน้า/หลัง (<= 30cm)", { VehicleOverlayConfig.isShowRadarAlert(this) }) {
            VehicleOverlayConfig.setShowRadarAlert(this, it)
        }
        addToggle("🛞 เตือนลมยางต่างกันซ้าย-ขวา (TPMS Delta)", { VehicleOverlayConfig.isShowTpmsDeltaAlert(this) }) {
            VehicleOverlayConfig.setShowTpmsDeltaAlert(this, it)
        }
        addToggle("🌡️ แสดงผลต่างอุณหภูมิแบต (HV ΔT)", { VehicleOverlayConfig.isShowHvDeltaT(this) }) {
            VehicleOverlayConfig.setShowHvDeltaT(this, it)
        }
        addToggle("🖥️ แสดง CPU & อุณหภูมิ (CPU % / °C)", { VehicleOverlayConfig.isShowCpu(this) }) {
            VehicleOverlayConfig.setShowCpu(this, it)
        }
        addToggle("🧠 แสดงหน่วยความจำ (RAM %)", { VehicleOverlayConfig.isShowRam(this) }) {
            VehicleOverlayConfig.setShowRam(this, it)
        }
        addToggle("📶 แสดงปริมาณเน็ต (Cellular / Wi-Fi)", { VehicleOverlayConfig.isShowNet(this) }) {
            VehicleOverlayConfig.setShowNet(this, it)
        }
        addToggle("◀▶ แสดงไฟเลี้ยว ซ้าย-ขวา", { VehicleOverlayConfig.isShowTurnSignals(this) }) {
            VehicleOverlayConfig.setShowTurnSignals(this, it)
        }
        addToggle("💡 แสดงสถานะไฟหน้า / AUTO", { VehicleOverlayConfig.isShowHeadlight(this) }) {
            VehicleOverlayConfig.setShowHeadlight(this, it)
        }
    }

    private fun setupQuickPresetsBar() {
        val tabFields = findViewById<LinearLayout>(R.id.tab_container_fields) ?: return
        val d = resources.displayMetrics.density
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (12 * d).toInt()
            setPadding(pad, pad, pad, pad)
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(Color.parseColor("#141B26"))
                cornerRadius = 12f * d
                setStroke((1 * d).toInt().coerceAtLeast(1), Color.parseColor("#2640C4FF"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (12 * d).toInt()
            }
        }

        val title = TextView(this).apply {
            text = "⚡ เลือกชุดแสดงผลด่วน (1-Tap Presets)"
            textSize = 13.5f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(Color.parseColor("#40C4FF"))
            setPadding(0, 0, 0, (8 * d).toInt())
        }
        card.addView(title)

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        fun makePresetBtn(label: String, presetId: String, bgHex: String, toastName: String): MaterialButton {
            return MaterialButton(this).apply {
                text = label
                textSize = 12f
                isAllCaps = false
                setTextColor(Color.WHITE)
                backgroundTintList = android.content.res.ColorStateList.valueOf(Color.parseColor(bgHex))
                cornerRadius = (10 * d).toInt()
                insetTop = 0
                insetBottom = 0
                layoutParams = LinearLayout.LayoutParams(0, (40 * d).toInt(), 1f).apply {
                    marginEnd = (6 * d).toInt()
                }
                setOnClickListener {
                    VehicleOverlayConfig.applyPreset(this@MainActivity, presetId)
                    loadPreferences()
                    notifyOverlayServiceConfigChanged()
                    Toast.makeText(this@MainActivity, "ใช้ชุดแสดงผล $toastName แล้ว", Toast.LENGTH_SHORT).show()
                }
            }
        }

        row.addView(makePresetBtn("✨ Clean OEM", "clean_oem", "#1E3A5F", "Clean OEM"))
        row.addView(makePresetBtn("⚡ Daily EV", "daily_ev", "#1B5E20", "Daily EV"))
        val proBtn = makePresetBtn("🔬 BMS Pro", "bms_pro", "#4A148C", "BMS Pro").apply {
            (layoutParams as LinearLayout.LayoutParams).marginEnd = 0
        }
        row.addView(proBtn)

        card.addView(row)
        tabFields.addView(card, 0)
    }

    private fun setupLockPositionSwitch() {
        val parent = btnResetPos.parent as? LinearLayout ?: return
        val resetIdx = parent.indexOfChild(btnResetPos)
        if (resetIdx < 0) return
        val d = resources.displayMetrics.density
        val sw = SwitchCompat(this).apply {
            text = "🔒 ล็อกตำแหน่งแถบ (ป้องกันเผลอลากขณะขับ)"
            textSize = 14f
            setTextColor(Color.parseColor("#ECEFF1"))
            isChecked = VehicleOverlayConfig.isPositionLocked(this@MainActivity)
            setPadding(0, (8 * d).toInt(), 0, (10 * d).toInt())
            setOnCheckedChangeListener { _, isChecked ->
                if (isUpdatingUi) return@setOnCheckedChangeListener
                VehicleOverlayConfig.setPositionLocked(this@MainActivity, isChecked)
                notifyOverlayServiceConfigChanged()
                val msg = if (isChecked) "🔒 ล็อกตำแหน่งแถบแล้ว" else "🔓 ปลดล็อกแล้ว (ลากย้ายตำแหน่งได้)"
                Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show()
            }
        }
        switchLockPosition = sw
        parent.addView(sw, resetIdx)
    }

    private fun setupSystemToolsSection() {
        val tabSystem = findViewById<LinearLayout>(R.id.tab_container_system) ?: return
        val d = resources.displayMetrics.density

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (14 * d).toInt()
            setPadding(pad, pad, pad, pad)
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(Color.parseColor("#141B26"))
                cornerRadius = 12f * d
                setStroke((1 * d).toInt().coerceAtLeast(1), Color.parseColor("#26FFFFFF"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (12 * d).toInt()
                bottomMargin = (12 * d).toInt()
            }
        }

        val verName = try {
            packageManager.getPackageInfo(packageName, 0).versionName ?: "2.1.0-beta"
        } catch (_: Throwable) {
            "2.1.0-beta"
        }
        val verCode = getAppVersionCode()

        val tvHeader = TextView(this).apply {
            text = "🚗 รุ่นรถ BYD & อัปเดตแอป (OTA)"
            textSize = 14.5f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(Color.parseColor("#40C4FF"))
            setPadding(0, 0, 0, (4 * d).toInt())
        }
        val tvVersionInfo = TextView(this).apply {
            text = "เวอร์ชันปัจจุบัน: v$verName (Build $verCode)"
            textSize = 12.5f
            setTextColor(Color.parseColor("#90A4AE"))
            setPadding(0, 0, 0, (10 * d).toInt())
        }

        val btnModelPicker = MaterialButton(this).apply {
            text = "🚗 เลือกรุ่นรถ BYD / ความจุแบต (kWh)"
            isAllCaps = false
            setTextColor(Color.WHITE)
            backgroundTintList = android.content.res.ColorStateList.valueOf(Color.parseColor("#1E3A5F"))
            cornerRadius = (10 * d).toInt()
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (8 * d).toInt()
            }
            setOnClickListener { showVehicleModelPickerDialog() }
        }

        val btnOta = MaterialButton(this).apply {
            text = "🌐 เปิดหน้า GitHub เพื่ออัปเดตเวอร์ชันล่าสุด"
            isAllCaps = false
            setTextColor(Color.WHITE)
            backgroundTintList = android.content.res.ColorStateList.valueOf(Color.parseColor("#00695C"))
            cornerRadius = (10 * d).toInt()
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            setOnClickListener {
                try {
                    val uri = Uri.Builder()
                        .scheme("https")
                        .authority("github.com")
                        .appendPath("NongJuum")
                        .appendPath("BYD-Maps-Battery-Overlay")
                        .appendPath("releases")
                        .build()
                    val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    startActivity(intent)
                } catch (e: Throwable) {
                    Toast.makeText(this@MainActivity, "ไม่สามารถเปิดเบราว์เซอร์ได้: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            }
        }
        btnCheckOta = btnOta

        card.addView(tvHeader)
        card.addView(tvVersionInfo)
        card.addView(btnModelPicker)
        card.addView(btnOta)
        tabSystem.addView(card)
    }

    private fun getAppVersionCode(): Long {
        return try {
            val pi = packageManager.getPackageInfo(packageName, 0)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) pi.longVersionCode
            else @Suppress("DEPRECATION") pi.versionCode.toLong()
        } catch (_: Throwable) {
            0L
        }
    }

    private fun showVehicleModelPickerDialog() {
        val presets = VehicleProfileManager.getLocalizedPresets(this)
        val currentId = VehicleProfileManager.getSelectedPresetId(this)
        val labels = presets.map { p ->
            if (p.nominalBatteryKwh > 0.0) "${p.displayName} (${p.nominalBatteryKwh} kWh)"
            else p.displayName
        }.toTypedArray()
        val checkedIndex = presets.indexOfFirst { it.id == currentId }.coerceAtLeast(0)

        AlertDialog.Builder(this)
            .setTitle("🚗 เลือกรุ่นรถ BYD (Vehicle Profile)")
            .setSingleChoiceItems(labels, checkedIndex) { dialog, which ->
                val chosen = presets[which]
                dialog.dismiss()
                if (chosen.id == VehicleProfileManager.PRESET_CUSTOM) {
                    showCustomVehicleDialog()
                } else {
                    VehicleProfileManager.saveProfile(
                        this,
                        chosen.id,
                        VehicleProfileManager.getCustomModelName(this),
                        VehicleProfileManager.getCustomBatteryKwh(this),
                        VehicleProfileManager.getUserSohPercent(this)
                    )
                    refreshVehicleBadgeLabel()
                    notifyOverlayServiceConfigChanged()
                    Toast.makeText(this, "เลือกรุ่นรถ: ${chosen.displayName}", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("ยกเลิก", null)
            .show()
    }

    private fun showCustomVehicleDialog() {
        val d = resources.displayMetrics.density
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (18 * d).toInt()
            setPadding(pad, pad / 2, pad, pad / 2)
        }
        val etName = EditText(this).apply {
            hint = "ชื่อรุ่นรถ เช่น BYD Dolphin"
            setText(VehicleProfileManager.getCustomModelName(this@MainActivity))
        }
        val etKwh = EditText(this).apply {
            hint = "ความจุแบตเตอรี่ (kWh) เช่น 50.25"
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            setText(VehicleProfileManager.getCustomBatteryKwh(this@MainActivity).toString())
        }
        val etSoh = EditText(this).apply {
            hint = "สุขภาพแบต SOH (%) เช่น 100"
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            setText(VehicleProfileManager.getUserSohPercent(this@MainActivity).toString())
        }
        container.addView(etName)
        container.addView(etKwh)
        container.addView(etSoh)

        AlertDialog.Builder(this)
            .setTitle("กำหนดรุ่นรถและความจุแบตเอง")
            .setView(container)
            .setPositiveButton("บันทึก") { _, _ ->
                val name = etName.text.toString().trim().ifEmpty { "Custom BYD EV" }
                val kwh = etKwh.text.toString().toDoubleOrNull()?.coerceIn(10.0, 200.0) ?: 50.25
                val soh = etSoh.text.toString().toDoubleOrNull()?.coerceIn(50.0, 100.0)?.toInt() ?: 100
                VehicleProfileManager.saveProfile(this, VehicleProfileManager.PRESET_CUSTOM, name, kwh, soh)
                refreshVehicleBadgeLabel()
                notifyOverlayServiceConfigChanged()
                Toast.makeText(this, "บันทึกโปรไฟล์รถ $name ($kwh kWh) แล้ว", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("ยกเลิก", null)
            .show()
    }

    private fun refreshVehicleBadgeLabel() {
        val selectedId = VehicleProfileManager.getSelectedPresetId(this)
        val label = when (selectedId) {
            VehicleProfileManager.PRESET_AUTO -> {
                if (::bydBridge.isInitialized && bydBridge.detectedVehicleModel.isNotBlank()) {
                    bydBridge.detectedVehicleModel
                } else {
                    "Auto OBD"
                }
            }
            VehicleProfileManager.PRESET_CUSTOM -> {
                "${VehicleProfileManager.getCustomModelName(this)} (${VehicleProfileManager.getCustomBatteryKwh(this)} kWh)"
            }
            else -> {
                VehicleProfileManager.getLocalizedPresets(this)
                    .firstOrNull { it.id == selectedId }?.displayName ?: selectedId
            }
        }
        tvVehicleModelBadge.text = "$label ▾"
    }

    override fun onDestroy() {
        super.onDestroy()
        if (::bydBridge.isInitialized) {
            bydBridge.stopListening()
        }
    }
}
