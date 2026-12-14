package com.byd.mapsoverlay

import android.content.Context
import android.content.SharedPreferences

/**
 * จัดการตัวเลือกการแสดงผลข้อมูลรถใน Overlay V2.1
 * ให้ผู้ใช้สามารถเลือกเปิด-ปิดฟิลด์ข้อมูลที่เข้าถึงได้ทั้งหมดอย่างอิสระ
 */
object VehicleOverlayConfig {
    private const val PREFS_NAME = "byd_vehicle_overlay_v2_prefs"

    // หมวด 1: แบตเตอรี่แรงดันสูง (HV Battery) & ระยะทาง
    const val KEY_SHOW_SOC = "pref_show_soc"
    const val KEY_SHOW_REMAIN_KWH = "pref_show_remain_kwh"
    const val KEY_SHOW_REAL_RANGE = "pref_show_real_range"
    const val KEY_SHOW_DASHBOARD_RANGE = "pref_show_dashboard_range"
    const val KEY_SHOW_HV_BATT_TEMP = "pref_show_hv_batt_temp"
    const val KEY_HV_BATT_TEMP_MODE = "pref_hv_batt_temp_mode" // "avg", "max", "min", "max_min"
    const val KEY_SHOW_CELL_VOLTAGE = "pref_show_cell_voltage"
    const val KEY_SHOW_BATTERY_SOH = "pref_show_battery_soh"
    const val KEY_SHOW_12V = "pref_show_12v"

    // หมวด 2: การขับขี่ & พลังงาน
    const val KEY_SHOW_CONSUMPTION_50KM = "pref_show_consumption_50km"
    const val KEY_SHOW_INSTANT_POWER = "pref_show_instant_power"
    const val KEY_SHOW_SPEED = "pref_show_speed"
    const val KEY_SHOW_GEAR = "pref_show_gear"
    const val KEY_SHOW_ODO = "pref_show_odo"
    const val KEY_SHOW_ACCEL = "show_accel"

    // หมวด 3: สภาพแวดล้อม & ยาง TPMS
    const val KEY_SHOW_CABIN_TEMP = "pref_show_cabin_temp"
    const val KEY_SHOW_OUTSIDE_TEMP = "pref_show_outside_temp"
    const val KEY_SHOW_TPMS_PRESSURE = "pref_show_tpms_pressure"
    const val KEY_TPMS_UNIT = "pref_tpms_unit" // "kpa" or "psi"

    // หมวด 4: สถานะระบบและการเชื่อมต่อ (System Status Indicators)
    const val KEY_SHOW_SIM = "pref_show_sim"
    const val KEY_SHOW_WIFI = "pref_show_wifi"
    const val KEY_SHOW_GPS = "pref_show_gps"
    const val KEY_SHOW_CAMERA_DVR = "pref_show_camera_dvr"
    const val KEY_SHOW_BLUETOOTH = "pref_show_bluetooth"

    // การปรับแต่งหน้าต่าง Overlay
    const val KEY_DISPLAY_MODE = "pref_overlay_display_mode" // "floating" or "stock_bar"
    const val KEY_OVERLAY_OPACITY = "pref_overlay_opacity" // 0 - 100%
    const val KEY_OVERLAY_SCALE = "pref_overlay_scale" // 70 - 150% (Default 100)
    const val KEY_OVERLAY_ORIENTATION = "pref_overlay_orientation" // "horizontal" or "vertical"
    const val KEY_TEXT_COLOR_THEME = "pref_text_color_theme" // "white", "cyan", "emerald", "amber", "violet"
    const val KEY_BG_COLOR_THEME = "pref_bg_color_theme" // "black", "glass", "carbon", "midnight", "transparent"
    const val KEY_POSITION_LOCKED = "pref_position_locked"

    private fun prefs(context: Context): SharedPreferences {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    // หมวด 1: แบตเตอรี่และระยะทาง
    fun isShowSoc(context: Context): Boolean = prefs(context).getBoolean(KEY_SHOW_SOC, true)
    fun setShowSoc(context: Context, value: Boolean) = prefs(context).edit().putBoolean(KEY_SHOW_SOC, value).apply()

    fun isShowRemainKwh(context: Context): Boolean = prefs(context).getBoolean(KEY_SHOW_REMAIN_KWH, true)
    fun setShowRemainKwh(context: Context, value: Boolean) = prefs(context).edit().putBoolean(KEY_SHOW_REMAIN_KWH, value).apply()

    fun isShowRealRange(context: Context): Boolean = prefs(context).getBoolean(KEY_SHOW_REAL_RANGE, true)
    fun setShowRealRange(context: Context, value: Boolean) = prefs(context).edit().putBoolean(KEY_SHOW_REAL_RANGE, value).apply()

    fun isShowDashboardRange(context: Context): Boolean = prefs(context).getBoolean(KEY_SHOW_DASHBOARD_RANGE, false)
    fun setShowDashboardRange(context: Context, value: Boolean) = prefs(context).edit().putBoolean(KEY_SHOW_DASHBOARD_RANGE, value).apply()

    fun isShowHvBattTemp(context: Context): Boolean = prefs(context).getBoolean(KEY_SHOW_HV_BATT_TEMP, true)
    fun setShowHvBattTemp(context: Context, value: Boolean) = prefs(context).edit().putBoolean(KEY_SHOW_HV_BATT_TEMP, value).apply()

    fun getHvBattTempMode(context: Context): String = prefs(context).getString(KEY_HV_BATT_TEMP_MODE, "max_min") ?: "max_min"
    fun setHvBattTempMode(context: Context, mode: String) = prefs(context).edit().putString(KEY_HV_BATT_TEMP_MODE, mode).apply()

    fun isShowCellVoltage(context: Context): Boolean = prefs(context).getBoolean(KEY_SHOW_CELL_VOLTAGE, false)
    fun setShowCellVoltage(context: Context, value: Boolean) = prefs(context).edit().putBoolean(KEY_SHOW_CELL_VOLTAGE, value).apply()

    fun isShowBatterySoh(context: Context): Boolean = prefs(context).getBoolean(KEY_SHOW_BATTERY_SOH, false)
    fun setShowBatterySoh(context: Context, value: Boolean) = prefs(context).edit().putBoolean(KEY_SHOW_BATTERY_SOH, value).apply()

    fun isShow12v(context: Context): Boolean = prefs(context).getBoolean(KEY_SHOW_12V, false)
    fun setShow12v(context: Context, value: Boolean) = prefs(context).edit().putBoolean(KEY_SHOW_12V, value).apply()

    // หมวด 2: การขับขี่
    fun isShowConsumption50km(context: Context): Boolean = prefs(context).getBoolean(KEY_SHOW_CONSUMPTION_50KM, true)
    fun setShowConsumption50km(context: Context, value: Boolean) = prefs(context).edit().putBoolean(KEY_SHOW_CONSUMPTION_50KM, value).apply()

    fun isShowInstantPower(context: Context): Boolean = prefs(context).getBoolean(KEY_SHOW_INSTANT_POWER, false)
    fun setShowInstantPower(context: Context, value: Boolean) = prefs(context).edit().putBoolean(KEY_SHOW_INSTANT_POWER, value).apply()

    fun isShowSpeed(context: Context): Boolean = prefs(context).getBoolean(KEY_SHOW_SPEED, false)
    fun setShowSpeed(context: Context, value: Boolean) = prefs(context).edit().putBoolean(KEY_SHOW_SPEED, value).apply()

    fun isShowGear(context: Context): Boolean = prefs(context).getBoolean(KEY_SHOW_GEAR, false)
    fun setShowGear(context: Context, value: Boolean) = prefs(context).edit().putBoolean(KEY_SHOW_GEAR, value).apply()

    fun isShowOdo(context: Context): Boolean = prefs(context).getBoolean(KEY_SHOW_ODO, false)
    fun setShowOdo(context: Context, value: Boolean) = prefs(context).edit().putBoolean(KEY_SHOW_ODO, value).apply()

    fun isShowAccel(context: Context): Boolean = prefs(context).getBoolean(KEY_SHOW_ACCEL, true)
    fun setShowAccel(context: Context, enabled: Boolean) = prefs(context).edit().putBoolean(KEY_SHOW_ACCEL, enabled).apply()

    // หมวด 3: อุณหภูมิและยาง
    @Deprecated("Cabin temp is permanently removed from overlay")
    fun isShowCabinTemp(context: Context): Boolean = false
    @Deprecated("Cabin temp is permanently removed from overlay")
    fun setShowCabinTemp(context: Context, value: Boolean) = prefs(context).edit().putBoolean(KEY_SHOW_CABIN_TEMP, false).apply()

    fun isShowOutsideTemp(context: Context): Boolean = prefs(context).getBoolean(KEY_SHOW_OUTSIDE_TEMP, true)
    fun setShowOutsideTemp(context: Context, value: Boolean) = prefs(context).edit().putBoolean(KEY_SHOW_OUTSIDE_TEMP, value).apply()

    fun isShowTpmsPressure(context: Context): Boolean = prefs(context).getBoolean(KEY_SHOW_TPMS_PRESSURE, false)
    fun setShowTpmsPressure(context: Context, value: Boolean) = prefs(context).edit().putBoolean(KEY_SHOW_TPMS_PRESSURE, value).apply()

    fun getTpmsUnit(context: Context): String = prefs(context).getString(KEY_TPMS_UNIT, "psi") ?: "psi"
    fun setTpmsUnit(context: Context, unit: String) = prefs(context).edit().putString(KEY_TPMS_UNIT, unit).apply()

    // หมวด 4: สถานะระบบและการเชื่อมต่อ
    fun isShowSim(context: Context): Boolean = prefs(context).getBoolean(KEY_SHOW_SIM, true)
    fun setShowSim(context: Context, value: Boolean) = prefs(context).edit().putBoolean(KEY_SHOW_SIM, value).apply()

    fun isShowWifi(context: Context): Boolean = prefs(context).getBoolean(KEY_SHOW_WIFI, true)
    fun setShowWifi(context: Context, value: Boolean) = prefs(context).edit().putBoolean(KEY_SHOW_WIFI, value).apply()

    fun isShowGps(context: Context): Boolean = prefs(context).getBoolean(KEY_SHOW_GPS, true)
    fun setShowGps(context: Context, value: Boolean) = prefs(context).edit().putBoolean(KEY_SHOW_GPS, value).apply()

    fun isShowCameraDvr(context: Context): Boolean = prefs(context).getBoolean(KEY_SHOW_CAMERA_DVR, true)
    fun setShowCameraDvr(context: Context, value: Boolean) = prefs(context).edit().putBoolean(KEY_SHOW_CAMERA_DVR, value).apply()

    fun isShowBluetooth(context: Context): Boolean = prefs(context).getBoolean(KEY_SHOW_BLUETOOTH, true)
    fun setShowBluetooth(context: Context, value: Boolean) = prefs(context).edit().putBoolean(KEY_SHOW_BLUETOOTH, value).apply()

    // โหมดการแสดงผล (Stock Bar vs Floating Pill) - ค่าเริ่มต้นเป็น stock_bar ตามสเปกแทนที่แถบเดิม
    fun isStockBarMode(context: Context): Boolean = prefs(context).getString(KEY_DISPLAY_MODE, "stock_bar") == "stock_bar"
    fun setStockBarMode(context: Context, isStockBar: Boolean) = prefs(context).edit().putString(KEY_DISPLAY_MODE, if (isStockBar) "stock_bar" else "floating").apply()

    // การปรับแต่งทั่วไป
    fun getOpacity(context: Context): Int = prefs(context).getInt(KEY_OVERLAY_OPACITY, 85)
    fun setOpacity(context: Context, value: Int) = prefs(context).edit().putInt(KEY_OVERLAY_OPACITY, value.coerceIn(0, 100)).apply()

    fun getScale(context: Context): Int = prefs(context).getInt(KEY_OVERLAY_SCALE, 100)
    fun setScale(context: Context, value: Int) = prefs(context).edit().putInt(KEY_OVERLAY_SCALE, value.coerceIn(70, 200)).apply()

    fun isVerticalLayout(context: Context): Boolean = prefs(context).getString(KEY_OVERLAY_ORIENTATION, "horizontal") == "vertical"
    fun setVerticalLayout(context: Context, isVertical: Boolean) = prefs(context).edit().putString(KEY_OVERLAY_ORIENTATION, if (isVertical) "vertical" else "horizontal").apply()

    // ธีมสีตัวอักษรและสีพื้นหลัง (Custom Colors)
    fun getTextColorTheme(context: Context): String = prefs(context).getString(KEY_TEXT_COLOR_THEME, "white") ?: "white"
    fun setTextColorTheme(context: Context, value: String) = prefs(context).edit().putString(KEY_TEXT_COLOR_THEME, value).apply()

    fun getBgColorTheme(context: Context): String = prefs(context).getString(KEY_BG_COLOR_THEME, "black") ?: "black"
    fun setBgColorTheme(context: Context, value: String) = prefs(context).edit().putString(KEY_BG_COLOR_THEME, value).apply()

    private const val KEY_FIELD_ORDER = "field_order"

    val DEFAULT_FIELD_ORDER = listOf(
        "soc", "kwh", "real_range", "dash_range", "hv_temp", "cell_volt",
        "consumption", "inst_power", "out_temp", "soh", "12v", "tpms", "odo", "speed", "gear", "accel"
    )

    fun getFieldOrder(context: Context): List<String> {
        val raw = prefs(context).getString(KEY_FIELD_ORDER, null)
        if (raw.isNullOrBlank()) return DEFAULT_FIELD_ORDER
        val parsed = raw.split(",").map { it.trim() }.filter { it in DEFAULT_FIELD_ORDER }
        val missing = DEFAULT_FIELD_ORDER.filter { it !in parsed }
        return parsed + missing
    }

    fun setFieldOrder(context: Context, order: List<String>) {
        val valid = order.filter { it in DEFAULT_FIELD_ORDER }.distinct()
        val missing = DEFAULT_FIELD_ORDER.filter { it !in valid }
        prefs(context).edit().putString(KEY_FIELD_ORDER, (valid + missing).joinToString(",")).apply()
    }

    fun getFieldLabel(key: String): String = when (key) {
        "soc" -> "แบตเตอรี่ (%)"
        "kwh" -> "พลังงานคงเหลือ (kWh)"
        "real_range" -> "ระยะทางวิ่งจริง (km)"
        "dash_range" -> "ระยะทางหน้าปัด (km)"
        "hv_temp" -> "อุณหภูมิแบต (BATT °C)"
        "cell_volt" -> "แรงดันเซลล์ (V)"
        "consumption" -> "อัตราสิ้นเปลือง (50km)"
        "inst_power" -> "กำลังไฟขณะขับ (kW)"
        "out_temp" -> "อุณหภูมิภายนอก (OUT °C)"
        "soh" -> "สุขภาพแบต (SOH %)"
        "12v" -> "แบต 12V (V)"
        "tpms" -> "ลมยาง (TPMS)"
        "odo" -> "เลขไมล์ (ODO)"
        "speed" -> "ความเร็ว (km/h)"
        "gear" -> "ตำแหน่งเกียร์ (GEAR)"
        "accel" -> "คันเร่ง/เบรก (ACCEL)"
        else -> key
    }

    fun isShowChargingMode(context: Context): Boolean = prefs(context).getBoolean("show_charging_mode", true)
    fun setShowChargingMode(context: Context, value: Boolean) = prefs(context).edit().putBoolean("show_charging_mode", value).apply()

    fun isShowRadarAlert(context: Context): Boolean = prefs(context).getBoolean("show_radar_alert", true)

    fun isShowCpu(context: Context): Boolean = prefs(context).getBoolean("show_cpu", true)
    fun setShowCpu(context: Context, value: Boolean) = prefs(context).edit().putBoolean("show_cpu", value).apply()

    fun isShowRam(context: Context): Boolean = prefs(context).getBoolean("show_ram", true)
    fun setShowRam(context: Context, value: Boolean) = prefs(context).edit().putBoolean("show_ram", value).apply()

    fun isShowNet(context: Context): Boolean = prefs(context).getBoolean("show_net", true)
    fun setShowNet(context: Context, value: Boolean) = prefs(context).edit().putBoolean("show_net", value).apply()

    fun isShowTurnSignals(context: Context): Boolean = prefs(context).getBoolean("show_turn_signals", true)
    fun setShowTurnSignals(context: Context, value: Boolean) = prefs(context).edit().putBoolean("show_turn_signals", value).apply()

    fun isShowHeadlight(context: Context): Boolean = prefs(context).getBoolean("show_headlight", true)
    fun setShowHeadlight(context: Context, value: Boolean) = prefs(context).edit().putBoolean("show_headlight", value).apply()
    fun setShowRadarAlert(context: Context, value: Boolean) = prefs(context).edit().putBoolean("show_radar_alert", value).apply()

    fun isShowTpmsDeltaAlert(context: Context): Boolean = prefs(context).getBoolean("show_tpms_delta_alert", true)
    fun setShowTpmsDeltaAlert(context: Context, value: Boolean) = prefs(context).edit().putBoolean("show_tpms_delta_alert", value).apply()

    fun isShowHvDeltaT(context: Context): Boolean = prefs(context).getBoolean("show_hv_delta_t", true)
    fun setShowHvDeltaT(context: Context, value: Boolean) = prefs(context).edit().putBoolean("show_hv_delta_t", value).apply()

    fun isPositionLocked(context: Context): Boolean = prefs(context).getBoolean(KEY_POSITION_LOCKED, false)
    fun setPositionLocked(context: Context, locked: Boolean) = prefs(context).edit().putBoolean(KEY_POSITION_LOCKED, locked).apply()

    /**
     * ใช้ Preset แบบ 1-Tap: "clean_oem", "daily_ev", หรือ "bms_pro"
     */
    fun applyPreset(context: Context, presetId: String) {
        val ed = prefs(context).edit()
        when (presetId) {
            "clean_oem" -> {
                ed.putBoolean(KEY_SHOW_SOC, true)
                    .putBoolean(KEY_SHOW_REMAIN_KWH, false)
                    .putBoolean(KEY_SHOW_REAL_RANGE, true)
                    .putBoolean(KEY_SHOW_DASHBOARD_RANGE, false)
                    .putBoolean(KEY_SHOW_HV_BATT_TEMP, true)
                    .putBoolean(KEY_SHOW_CELL_VOLTAGE, false)
                    .putBoolean(KEY_SHOW_BATTERY_SOH, false)
                    .putBoolean(KEY_SHOW_12V, false)
                    .putBoolean(KEY_SHOW_CONSUMPTION_50KM, false)
                    .putBoolean(KEY_SHOW_INSTANT_POWER, false)
                    .putBoolean(KEY_SHOW_OUTSIDE_TEMP, true)
                    .putBoolean(KEY_SHOW_TPMS_PRESSURE, false)
                    .putBoolean(KEY_SHOW_ODO, false)
                    .putBoolean(KEY_SHOW_SPEED, false)
                    .putBoolean(KEY_SHOW_GEAR, false)
                    .putBoolean(KEY_SHOW_ACCEL, false)
                    .putBoolean(KEY_SHOW_SIM, true)
                    .putBoolean(KEY_SHOW_WIFI, true)
                    .putBoolean(KEY_SHOW_GPS, true)
                    .putBoolean(KEY_SHOW_CAMERA_DVR, true)
                    .putBoolean(KEY_SHOW_BLUETOOTH, true)
                    .putBoolean("show_charging_mode", true)
                    .putBoolean("show_radar_alert", true)
                    .putBoolean("show_tpms_delta_alert", false)
                    .putBoolean("show_hv_delta_t", false)
                    .putBoolean("show_cpu", false)
                    .putBoolean("show_ram", false)
                    .putBoolean("show_net", false)
                    .putBoolean("show_turn_signals", true)
                    .putBoolean("show_headlight", true)
            }
            "daily_ev" -> {
                ed.putBoolean(KEY_SHOW_SOC, true)
                    .putBoolean(KEY_SHOW_REMAIN_KWH, true)
                    .putBoolean(KEY_SHOW_REAL_RANGE, true)
                    .putBoolean(KEY_SHOW_DASHBOARD_RANGE, false)
                    .putBoolean(KEY_SHOW_HV_BATT_TEMP, true)
                    .putBoolean(KEY_SHOW_CELL_VOLTAGE, false)
                    .putBoolean(KEY_SHOW_BATTERY_SOH, false)
                    .putBoolean(KEY_SHOW_12V, true)
                    .putBoolean(KEY_SHOW_CONSUMPTION_50KM, true)
                    .putBoolean(KEY_SHOW_INSTANT_POWER, true)
                    .putBoolean(KEY_SHOW_OUTSIDE_TEMP, true)
                    .putBoolean(KEY_SHOW_TPMS_PRESSURE, true)
                    .putBoolean(KEY_SHOW_ODO, false)
                    .putBoolean(KEY_SHOW_SPEED, false)
                    .putBoolean(KEY_SHOW_GEAR, false)
                    .putBoolean(KEY_SHOW_ACCEL, false)
                    .putBoolean(KEY_SHOW_SIM, true)
                    .putBoolean(KEY_SHOW_WIFI, true)
                    .putBoolean(KEY_SHOW_GPS, true)
                    .putBoolean(KEY_SHOW_CAMERA_DVR, true)
                    .putBoolean(KEY_SHOW_BLUETOOTH, true)
                    .putBoolean("show_charging_mode", true)
                    .putBoolean("show_radar_alert", true)
                    .putBoolean("show_tpms_delta_alert", true)
                    .putBoolean("show_hv_delta_t", true)
                    .putBoolean("show_cpu", false)
                    .putBoolean("show_ram", false)
                    .putBoolean("show_net", false)
                    .putBoolean("show_turn_signals", true)
                    .putBoolean("show_headlight", true)
            }
            "bms_pro" -> {
                ed.putBoolean(KEY_SHOW_SOC, true)
                    .putBoolean(KEY_SHOW_REMAIN_KWH, true)
                    .putBoolean(KEY_SHOW_REAL_RANGE, true)
                    .putBoolean(KEY_SHOW_DASHBOARD_RANGE, true)
                    .putBoolean(KEY_SHOW_HV_BATT_TEMP, true)
                    .putBoolean(KEY_SHOW_CELL_VOLTAGE, true)
                    .putBoolean(KEY_SHOW_BATTERY_SOH, true)
                    .putBoolean(KEY_SHOW_12V, true)
                    .putBoolean(KEY_SHOW_CONSUMPTION_50KM, true)
                    .putBoolean(KEY_SHOW_INSTANT_POWER, true)
                    .putBoolean(KEY_SHOW_OUTSIDE_TEMP, true)
                    .putBoolean(KEY_SHOW_TPMS_PRESSURE, true)
                    .putBoolean(KEY_SHOW_ODO, true)
                    .putBoolean(KEY_SHOW_SPEED, true)
                    .putBoolean(KEY_SHOW_GEAR, true)
                    .putBoolean(KEY_SHOW_ACCEL, true)
                    .putBoolean(KEY_SHOW_SIM, true)
                    .putBoolean(KEY_SHOW_WIFI, true)
                    .putBoolean(KEY_SHOW_GPS, true)
                    .putBoolean(KEY_SHOW_CAMERA_DVR, true)
                    .putBoolean(KEY_SHOW_BLUETOOTH, true)
                    .putBoolean("show_charging_mode", true)
                    .putBoolean("show_radar_alert", true)
                    .putBoolean("show_tpms_delta_alert", true)
                    .putBoolean("show_hv_delta_t", true)
                    .putBoolean("show_cpu", true)
                    .putBoolean("show_ram", true)
                    .putBoolean("show_net", true)
                    .putBoolean("show_turn_signals", true)
                    .putBoolean("show_headlight", true)
            }
        }
        ed.apply()
    }
}
