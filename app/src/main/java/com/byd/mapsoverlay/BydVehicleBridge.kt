package com.byd.mapsoverlay

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/**
 * BydVehicleBridge V2.2 (Pure Telemetry Bridge)
 * - Auto-starts BydTelemetryDaemon (UID 2000) via AutoPermissionHelper
 * - Reads HV Battery Temp (Max/Min/Avg °C), Cell Voltage (Max/Min V), 12V Aux,
 *   SoC %, Remain kWh, Dashboard Range, Real Range, 50km Avg Consumption, Instant Power,
 *   Cabin Temp, Outside Temp, Speed, Gear, Odometer, and TPMS 4-wheel pressures.
 */
class BydVehicleBridge(
    private val context: Context,
    private val onTelemetryUpdate: (soc: Double, consumptionKwh: Double) -> Unit
) {
    private val tag = "BydVehicleBridge"
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile var currentSoc: Double = 0.0
        private set
    @Volatile var currentConsumption: Double = 0.0 // Live CAN bus 50km (kWh/100km)
        private set
    @Volatile var smoothedConsumption: Double = 0.0 // Low-pass EMA smoothed
        private set
    @Volatile var remainEnergyKwh: Double = 0.0 // พลังงานแบตเตอรี่คงเหลือจริง (kWh)
        private set
    @Volatile var elecRangeKm: Int = 0 // ระยะทางบนหน้าปัดรถ (km)
        private set
    @Volatile var sohPercent: Int = 0 // สุขภาพแบตเตอรี่จริงจาก CAN bus (0 = ยังไม่มีข้อมูลสด)
        private set
    @Volatile var nominalCapacityKwh: Double = 0.0
        private set
    @Volatile var estimatedCapacityKwh: Double = 0.0
        private set
    @Volatile var realRangeKm: Double = 0.0
        private set

    // HV Main Battery Temperature & Cell Voltage (Initializes to 0.0 until live CAN bus data arrives)
    @Volatile var hvBattTempAvgC: Double = 0.0
        private set
    @Volatile var hvBattTempMaxC: Double = 0.0
        private set
    @Volatile var hvBattTempMinC: Double = 0.0
        private set
    @Volatile var cellVoltMaxV: Double = 0.0
        private set
    @Volatile var cellVoltMinV: Double = 0.0
        private set

    // Temperatures, 12V, Driving, TPMS (Initializes to waiting state until live CAN bus data arrives)
    @Volatile var cabinTemperatureC: Int = 0 // อุณหภูมิจริงในห้องโดยสาร (Real Indoor Sensor °C)
        private set
    @Volatile var acSetpointTemperatureC: Int = 0 // อุณหภูมิแอร์ที่ตั้งไว้ (AC Setpoint °C)
        private set
    @Volatile var outsideTemperatureC: Int = 0
        private set
    @Volatile var aux12vVoltage: Double = 0.0
        private set
    @Volatile var aux12vMinDipV: Double = 0.0
        private set
    @Volatile var currentGear: String = "--"
        private set
    @Volatile var vehicleSpeedKmH: Int = 0
        private set
    @Volatile var accelPct: Int = -1
        private set
    @Volatile var instantPowerKw: Double = 0.0
        private set
    @Volatile var totalMileageKm: Double = 0.0
    @Volatile var daemonMobBytes: Long = -1L
    @Volatile var daemonWifiBytes: Long = -1L
    @Volatile var daemonCpuPct: Int = -1
    @Volatile var isLeftTurnOn: Boolean = false
    @Volatile var isRightTurnOn: Boolean = false
    @Volatile var headLightState: Int = 0
    @Volatile var autoLightState: Int = 0
        private set
    @Volatile var tpmsFlKpa: Int = 0
        private set
    @Volatile var tpmsFrKpa: Int = 0
        private set
    @Volatile var tpmsRlKpa: Int = 0
        private set
    @Volatile var tpmsRrKpa: Int = 0
        private set
    @Volatile var isDashcamRecording: Boolean = false
        private set
    @Volatile var tpmsSummary: String = "-- kPa"
        private set

    // Charging Telemetry
    @Volatile var isCharging: Boolean = false
        private set
    @Volatile var chargingPowerKw: Double = 0.0
        private set
    @Volatile var chargingRestMin: Int = 0
        private set

    // Proximity Radar distances (cm, 0 = no obstacle / inactive)
    @Volatile var radarFlCm: Int = 0
        private set
    @Volatile var radarFrCm: Int = 0
        private set
    @Volatile var radarRlCm: Int = 0
        private set
    @Volatile var radarRrCm: Int = 0
        private set
    @Volatile var radarFlRed: Boolean = false
        private set
    @Volatile var radarFrRed: Boolean = false
        private set
    @Volatile var radarRlRed: Boolean = false
        private set
    @Volatile var radarRrRed: Boolean = false
        private set
    @Volatile var radarPFl: Int = 0
        private set
    @Volatile var radarPFr: Int = 0
        private set
    @Volatile var radarPRl: Int = 0
        private set
    @Volatile var radarPRr: Int = 0
        private set

    fun getFormattedTpms(unit: String): String {
        val isPsi = unit.lowercase() == "psi"
        fun fmt(kpa: Int): String {
            if (kpa <= 0) return "--"
            return if (isPsi) "${(kpa * 0.1450377).roundToInt()}" else "$kpa"
        }
        return "↖${fmt(tpmsFlKpa)} ↗${fmt(tpmsFrKpa)} | ↙${fmt(tpmsRlKpa)} ↘${fmt(tpmsRrKpa)}"
    }

    fun getDisplayAcTemp(): Int {
        return if (acSetpointTemperatureC in 14..35) {
            acSetpointTemperatureC
        } else if (cabinTemperatureC in 10..50) {
            cabinTemperatureC
        } else {
            24
        }
    }

    fun getFormattedHvBattTemp(mode: String): String {
        if (hvBattTempMaxC <= 0.0 && hvBattTempAvgC <= 0.0) return "--°C"
        return when (mode.lowercase()) {
            "max" -> String.format("%.0f°C", hvBattTempMaxC)
            "min" -> String.format("%.0f°C", hvBattTempMinC)
            "avg" -> String.format("%.0f°C", hvBattTempAvgC)
            else -> if (hvBattTempMaxC <= 0.0) "--/--°C" else String.format("%.0f/%.0f°C", hvBattTempMaxC, hvBattTempMinC)
        }
    }

    var detectedVehicleModel: String = "BYD Dolphin (Live Connected)"
        private set
    @Volatile var diagnosticStatus: String = "กำลังเชื่อมต่อ BYD Daemon..."
        private set
    @Volatile var isDaemonConnected: Boolean = false
        private set

    private var executor: ScheduledExecutorService? = null
    private val deviceCache = java.util.concurrent.ConcurrentHashMap<String, Pair<Any, Long>>()
    private val cacheTtlMs = 60_000L

    fun resetDipVoltage() {
        aux12vMinDipV = 0.0
    }

    @Synchronized
    fun startListening() {
        val existing = executor
        if (existing != null && !existing.isShutdown) return

        HiddenApiBypass.exemptAll()
        AutoPermissionHelper.ensureTelemetryDaemon(context)
        applyUserVehicleProfile()

        val exec = Executors.newSingleThreadScheduledExecutor { r ->
            Thread(r, "BydBridgePoller").apply { isDaemon = true }
        }
        executor = exec
        var tickCount = 0
        val pollTask = object : Runnable {
            override fun run() {
                if (executor !== exec || exec.isShutdown) return
                try {
                    tickCount++
                    if (tickCount % 15 == 1) {
                        if (!isDaemonConnected) {
                            applyUserVehicleProfile()
                            AutoPermissionHelper.ensureTelemetryDaemon(context)
                            pollDirectBydHardwareApi()
                            pollCabinTemperature()
                        }
                    }
                    fetchTelemetryDaemonStatus(tickCount % 10 == 0)
                } catch (t: Throwable) {
                    Log.w(tag, "Telemetry cycle catch: ${t.message}")
                }
                if (executor !== exec || exec.isShutdown) return
                val fast = vehicleSpeedKmH > 0 || currentGear == "R" || isLeftTurnOn || isRightTurnOn
                val nextDelay = if (fast) 350L else 600L
                try {
                    exec.schedule(this, nextDelay, TimeUnit.MILLISECONDS)
                } catch (_: Throwable) {}
            }
        }
        exec.schedule(pollTask, 0, TimeUnit.MILLISECONDS)
    }

    @Synchronized
    fun stopListening() {
        executor?.shutdownNow()
        executor = null
        mainHandler.removeCallbacksAndMessages(null)
        deviceCache.clear()
    }

    fun applyUserVehicleProfile() {
        try {
            val (userModelName, userNominalKwh, userSoh) = VehicleProfileManager.getConfiguredVehicleSpec(context)
            if (userNominalKwh > 0.0) {
                detectedVehicleModel = userModelName
                nominalCapacityKwh = userNominalKwh
                sohPercent = userSoh
                estimatedCapacityKwh = ((nominalCapacityKwh * (sohPercent / 100.0)) * 10.0).roundToInt() / 10.0
                EnergyCalculator.updateActualCapacity(estimatedCapacityKwh)
                recalculateRealTelemetry()
            }
        } catch (t: Throwable) {
            Log.w(tag, "applyUserVehicleProfile fallback: ${t.message}")
        }
    }

    private var rawEmaConsumption: Double = 0.0

    fun applyConsumptionUpdate(raw: Double): Boolean {
        if (raw !in 5.0..50.0) return false
        val newRaw = (raw * 10.0).roundToInt() / 10.0
        val changed = newRaw != currentConsumption
        currentConsumption = newRaw
        rawEmaConsumption = if (rawEmaConsumption <= 0.0) {
            currentConsumption
        } else {
            (0.15 * currentConsumption) + (0.85 * rawEmaConsumption)
        }
        smoothedConsumption = (rawEmaConsumption * 10.0).roundToInt() / 10.0
        return changed
    }

    private fun pollDirectBydHardwareApi() {
        var updated = false
        val candidates = listOf(
            ApiCandidate("android.hardware.bydauto.statistic.BYDAutoStatisticDevice", listOf("getElecPercentageValue", "getLastElecConPHMValue", "getElecDrivingRangeValue", "getTotalMileageValue", "getInstantElecConValue")),
            ApiCandidate("android.hardware.bydauto.instrument.BYDAutoInstrumentDevice", listOf("getLast50KmPowerConsume", "getOutCarTemperature")),
            ApiCandidate("android.hardware.bydauto.power.BYDAutoPowerDevice", listOf("getBatteryRemainPowerEV", "getRemainingBatteryPower")),
            ApiCandidate("android.hardware.bydauto.speed.BYDAutoSpeedDevice", listOf("getCurrentSpeed")),
            ApiCandidate("android.hardware.bydauto.gearbox.BYDAutoGearboxDevice", listOf("getGearboxAutoModeType"))
        )

        for (candidate in candidates) {
            val clazz = try { Class.forName(candidate.className) } catch (_: Throwable) { continue }
            val device = obtainDeviceInstance(clazz) ?: continue
            for (methodName in candidate.getters) {
                try {
                    val method = clazz.methods.firstOrNull { it.name == methodName && it.parameterCount == 0 } ?: continue
                    method.isAccessible = true
                    val value = method.invoke(device)
                    val raw = (value as? Number)?.toDouble() ?: continue

                    when (methodName) {
                        "getElecPercentageValue" -> if (raw in 0.0..1000.0) {
                            val soc = if (raw > 100.0) raw / 10.0 else raw
                            if (soc in 0.0..100.0 && soc != currentSoc) {
                                currentSoc = soc
                                updated = true
                            }
                        }
                        "getLast50KmPowerConsume", "getLastElecConPHMValue" -> if (raw in 5.0..40.0) {
                            if (applyConsumptionUpdate(raw)) updated = true
                        }
                        "getElecDrivingRangeValue" -> if (raw in 1.0..1200.0) {
                            val range = raw.toInt()
                            if (range != elecRangeKm) {
                                elecRangeKm = range
                                updated = true
                            }
                        }
                        "getBatteryRemainPowerEV", "getRemainingBatteryPower" -> if (raw in 0.1..200.0) {
                            if (raw != remainEnergyKwh) {
                                remainEnergyKwh = raw
                                updated = true
                            }
                        }
                        "getOutCarTemperature" -> if (raw in -30.0..65.0) {
                            outsideTemperatureC = raw.toInt()
                            updated = true
                        }
                        "getCurrentSpeed" -> if (raw in 0.0..250.0) {
                            vehicleSpeedKmH = raw.toInt()
                            updated = true
                        }
                        "getGearboxAutoModeType" -> {
                            currentGear = mapGearCode(raw.toInt())
                            updated = true
                        }
                        "getTotalMileageValue" -> if (raw > 0.0) {
                            totalMileageKm = raw
                            updated = true
                        }
                        "getInstantElecConValue" -> if (raw in -100.0..250.0) {
                            instantPowerKw = raw
                            updated = true
                        }
                    }
                } catch (_: Throwable) {}
            }
        }

        if (updated) {
            recalculateRealTelemetry()
            notifyUpdate()
        }
    }

    private fun pollCabinTemperature() {
        // 1. Try real indoor temperature sensor first (BYDAutoSensorDevice.getTemperatureSensorValue)
        try {
            val sensorCls = Class.forName("android.hardware.bydauto.sensor.BYDAutoSensorDevice")
            val sensorDev = obtainDeviceInstance(sensorCls)
            if (sensorDev != null) {
                val m = sensorCls.getMethod("getTemperatureSensorValue")
                m.isAccessible = true
                val realT = (m.invoke(sensorDev) as? Number)?.toDouble()
                if (realT != null && realT in 1.0..70.0) {
                    cabinTemperatureC = realT.roundToInt()
                }
            }
        } catch (_: Throwable) {}

        // 2. Also read AC setpoint temperature and indoor cabin temperature
        try {
            val acCls = Class.forName("android.hardware.bydauto.ac.BYDAutoAcDevice")
            val wrappedCtx = BydPermissionContext.wrap(context)
            var dev = obtainDeviceInstance(acCls)
            if (dev == null) {
                try {
                    val ctor = acCls.getDeclaredConstructor(Context::class.java)
                    ctor.isAccessible = true
                    dev = ctor.newInstance(wrappedCtx)
                } catch (_: Throwable) {}
            }
            if (dev != null) {
                val method = acCls.getMethod("getTemprature", Int::class.javaPrimitiveType)
                method.isAccessible = true
                val tSet = (method.invoke(dev, 1) as? Number)?.toInt()
                if (tSet != null && tSet in 15..35) {
                    acSetpointTemperatureC = tSet
                }
                val tCabin = (method.invoke(dev, 3) as? Number)?.toInt()
                if (tCabin != null && tCabin in 10..55) {
                    cabinTemperatureC = tCabin
                } else if (cabinTemperatureC <= 0 && tSet != null && tSet in 15..35) {
                    cabinTemperatureC = tSet
                }
            }
        } catch (_: Throwable) {}
    }

    private data class ApiCandidate(val className: String, val getters: List<String>)

    private fun obtainDeviceInstance(clazz: Class<*>): Any? {
        val cached = deviceCache[clazz.name]
        val now = System.currentTimeMillis()
        if (cached != null && (now - cached.second) < cacheTtlMs) return cached.first

        val wrappedContext = BydPermissionContext.wrap(context)
        try {
            val m = clazz.getMethod("getInstance", Context::class.java)
            val inst = m.invoke(null, wrappedContext)
            if (inst != null) {
                deviceCache[clazz.name] = Pair(inst, now)
                return inst
            }
        } catch (_: Throwable) {}

        try {
            val m = clazz.getMethod("self")
            val inst = m.invoke(null)
            if (inst != null) {
                deviceCache[clazz.name] = Pair(inst, now)
                return inst
            }
        } catch (_: Throwable) {}

        return null
    }

    private var lastDaemonEtag: String? = null

    private fun fetchTelemetryDaemonStatus(sysTick: Boolean = false) {
        try {
            val url = URL("http://127.0.0.1:19890/telemetry")
            val conn = url.openConnection() as HttpURLConnection
            conn.connectTimeout = 500
            conn.readTimeout = 500
            conn.requestMethod = "GET"
            conn.setRequestProperty("Cache-Control", "no-cache")
            lastDaemonEtag?.let { conn.setRequestProperty("If-None-Match", it) }
            try {
                val code = conn.responseCode
                if (code == 304) {
                    isDaemonConnected = true
                    if (sysTick) notifyUpdate()
                    return
                }
                if (code != 200) {
                    isDaemonConnected = false
                    return
                }
                lastDaemonEtag = conn.getHeaderField("ETag")
                val json = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
                isDaemonConnected = true
                diagnosticStatus = "เชื่อมต่อสำเร็จ (UID ${json.optInt("uid", 2000)})"

                val socObj = json.optJSONObject("soc")
                val soc = socObj?.optDouble("percent", -1.0) ?: -1.0
                val rangeObj = json.optJSONObject("range")
                val range = rangeObj?.optInt("elecRangeKm", 0) ?: 0
                val remain = json.optDouble("remainEnergyKwh", -1.0)
                val consumptionObj = json.optJSONObject("consumption")
                val consumption = consumptionObj?.optDouble("kwhPer100km", -1.0) ?: -1.0

                // HV Battery Temp & Cell Voltage & 12V from BMS/Daemon
                val hvAvg = json.optDouble("hvBattTempAvgC", -100.0)
                val hvMax = json.optDouble("hvBattTempMaxC", -100.0)
                val hvMin = json.optDouble("hvBattTempMinC", -100.0)
                val cMax = json.optDouble("cellVoltMaxV", -1.0)
                val cMin = json.optDouble("cellVoltMinV", -1.0)
                val aux12 = json.optDouble("aux12v", -1.0)
                val aux12MinDip = json.optDouble("aux12vMinDip", -1.0)

                val cabinT = json.optInt("cabinTempC", -100)
                val realCabinT = json.optDouble("realCabinSensorTempC", -100.0)
                val acSetT = json.optInt("acSetpointTempC", -100)
                val outT = json.optInt("outsideTempC", -100)
                val spd = json.optInt("speedKmh", -1)
                val newAccel = json.optInt("accelPct", -1)
                val daemonSoh = json.optInt("sohPercent", 0)
                val gearC = json.optInt("gearCode", -1)
                val odo = json.optDouble("totalMileageKm", -1.0)
                val mobB = json.optLong("mobBytes", -1L)
                val wifiB = json.optLong("wifiBytes", -1L)
                if (mobB >= 0L) daemonMobBytes = mobB
                if (wifiB >= 0L) daemonWifiBytes = wifiB
                val cpuP = json.optInt("cpuPct", -1)
                if (cpuP >= 0) daemonCpuPct = cpuP
                val newLeftTurn = json.optBoolean("leftTurn", false)
                val newRightTurn = json.optBoolean("rightTurn", false)
                val newHeadLight = json.optInt("headLightState", 0)
                val newAutoLight = json.optInt("autoLightState", 0)
                val instKw = json.optDouble("instantElecConKw", -999.0)

                var changed = false
                if (newLeftTurn != isLeftTurnOn) {
                    isLeftTurnOn = newLeftTurn
                    changed = true
                }
                if (newRightTurn != isRightTurnOn) {
                    isRightTurnOn = newRightTurn
                    changed = true
                }
                if (newHeadLight != headLightState) {
                    headLightState = newHeadLight
                    changed = true
                }
                if (newAutoLight != autoLightState) {
                    autoLightState = newAutoLight
                    changed = true
                }
                if (soc in 0.0..100.0 && soc != currentSoc) {
                    currentSoc = soc
                    changed = true
                }
                if (range in 1..1500 && range != elecRangeKm) {
                    elecRangeKm = range
                    changed = true
                }
                if (remain in 0.1..150.0 && remain != remainEnergyKwh) {
                    remainEnergyKwh = remain
                    changed = true
                }
                if (daemonSoh in 1..100) {
                    if (daemonSoh != sohPercent) {
                        sohPercent = daemonSoh
                        changed = true
                    }
                } else if (sohPercent <= 0 && currentSoc >= 10.0 && remainEnergyKwh > 0.0) {
                    val nominalKwh = if (nominalCapacityKwh > 0.0) nominalCapacityKwh else 44.9
                    val estSoh = ((remainEnergyKwh / (currentSoc / 100.0)) / nominalKwh * 100.0).roundToInt().coerceIn(1, 100)
                    if (estSoh != sohPercent) {
                        sohPercent = estSoh
                        changed = true
                    }
                }
                if (consumption in 1.0..60.0) {
                    if (applyConsumptionUpdate(consumption)) changed = true
                }
                if (hvAvg > -40.0) {
                    if (hvAvg != hvBattTempAvgC) { hvBattTempAvgC = hvAvg; changed = true }
                    if (hvMax > -40.0 && hvMax != hvBattTempMaxC) { hvBattTempMaxC = hvMax; changed = true }
                    if (hvMin > -40.0 && hvMin != hvBattTempMinC) { hvBattTempMinC = hvMin; changed = true }
                }
                if (cMax in 2.0..4.5) {
                    val rMax = (cMax * 1000.0).roundToInt() / 1000.0
                    if (rMax != cellVoltMaxV) { cellVoltMaxV = rMax; changed = true }
                    if (cMin in 2.0..4.5) {
                        val rMin = (cMin * 1000.0).roundToInt() / 1000.0
                        if (rMin != cellVoltMinV) { cellVoltMinV = rMin; changed = true }
                    }
                }
                if (aux12 in 6.0..18.0) {
                    val rounded12v = (aux12 * 10.0).roundToInt() / 10.0
                    if (rounded12v != aux12vVoltage) {
                        aux12vVoltage = rounded12v
                        changed = true
                    }
                    if (aux12MinDip in 5.0..13.39) {
                        val daemonDip = (aux12MinDip * 10.0).roundToInt() / 10.0
                        if (daemonDip != aux12vMinDipV) { aux12vMinDipV = daemonDip; changed = true }
                    } else if (rounded12v < 13.35 && (aux12vMinDipV <= 0.0 || rounded12v < aux12vMinDipV)) {
                        aux12vMinDipV = rounded12v
                        changed = true
                    }
                }
                if (realCabinT in 1.0..70.0) {
                    val rc = realCabinT.roundToInt()
                    if (rc != cabinTemperatureC) { cabinTemperatureC = rc; changed = true }
                } else if (cabinT in 1..70 && cabinT != cabinTemperatureC) {
                    cabinTemperatureC = cabinT
                    changed = true
                }
                if (acSetT in 14..45 && acSetT != acSetpointTemperatureC) {
                    acSetpointTemperatureC = acSetT
                    changed = true
                }
                if (outT in -30..65 && outT != outsideTemperatureC) {
                    outsideTemperatureC = outT
                    changed = true
                }
                if (spd in 0..260 && spd != vehicleSpeedKmH) {
                    vehicleSpeedKmH = spd
                    changed = true
                }
                if (newAccel in -1..100 && newAccel != accelPct) {
                    accelPct = newAccel
                    changed = true
                }
                if (gearC >= 0) {
                    val mappedGear = mapGearCode(gearC)
                    if (mappedGear != currentGear) { currentGear = mappedGear; changed = true }
                }
                if (odo > 0.0 && odo != totalMileageKm) {
                    totalMileageKm = odo
                    changed = true
                }
                if (instKw > -200.0) {
                    val rKw = (instKw * 10.0).roundToInt() / 10.0
                    if (rKw != instantPowerKw) { instantPowerKw = rKw; changed = true }
                }
                val rec = json.optBoolean("isDashcamRecording", false)
                if (rec != isDashcamRecording) {
                    isDashcamRecording = rec
                    changed = true
                }

                val tpmsObj = json.optJSONObject("tpms")
                if (tpmsObj != null) {
                    val fl = tpmsObj.optInt("fl", 0)
                    val fr = tpmsObj.optInt("fr", 0)
                    val rl = tpmsObj.optInt("rl", 0)
                    val rr = tpmsObj.optInt("rr", 0)
                    if ((fl > 0 && fl != tpmsFlKpa) || (fr > 0 && fr != tpmsFrKpa) ||
                        (rl > 0 && rl != tpmsRlKpa) || (rr > 0 && rr != tpmsRrKpa)) {
                        if (fl > 0) tpmsFlKpa = fl
                        if (fr > 0) tpmsFrKpa = fr
                        if (rl > 0) tpmsRlKpa = rl
                        if (rr > 0) tpmsRrKpa = rr
                        tpmsSummary = getFormattedTpms(VehicleOverlayConfig.getTpmsUnit(context))
                        changed = true
                    }
                }

                // Charging Telemetry
                val chg = json.optBoolean("isCharging", false)
                val chgKwRaw = json.optDouble("chargingPowerKw", 0.0)
                val chgKw = if (chgKwRaw > 0.0) (chgKwRaw * 10.0).roundToInt() / 10.0 else 0.0
                val chgMin = json.optInt("chargingRestMin", 0)
                if (chg != isCharging || chgKw != chargingPowerKw || chgMin != chargingRestMin) {
                    isCharging = chg
                    chargingPowerKw = chgKw
                    chargingRestMin = chgMin
                    changed = true
                }

                // Proximity Radar (cm & red-zone alerts)
                val radarObj = json.optJSONObject("radar")
                val rFl = radarObj?.optInt("fl", 0) ?: 0
                val rFr = radarObj?.optInt("fr", 0) ?: 0
                val rRlRaw = radarObj?.optInt("rl", 0) ?: 0
                val rRrRaw = radarObj?.optInt("rr", 0) ?: 0
                val rRcl = radarObj?.optInt("rcl", 0) ?: 0
                val rRcr = radarObj?.optInt("rcr", 0) ?: 0
                val rRl = listOf(rRlRaw, rRcl).filter { it > 0 }.minOrNull() ?: 0
                val rRr = listOf(rRrRaw, rRcr).filter { it > 0 }.minOrNull() ?: 0
                val flRed = radarObj?.optBoolean("flRed", false) ?: false
                val frRed = radarObj?.optBoolean("frRed", false) ?: false
                val rlRed = radarObj?.optBoolean("rlRed", false) ?: false
                val rrRed = radarObj?.optBoolean("rrRed", false) ?: false
                val pFl = radarObj?.optInt("pFl", 0) ?: 0
                val pFr = radarObj?.optInt("pFr", 0) ?: 0
                val pRl = radarObj?.optInt("pRl", 0) ?: 0
                val pRr = radarObj?.optInt("pRr", 0) ?: 0
                if (rFl != radarFlCm || rFr != radarFrCm || rRl != radarRlCm || rRr != radarRrCm ||
                    flRed != radarFlRed || frRed != radarFrRed || rlRed != radarRlRed || rrRed != radarRrRed ||
                    pFl != radarPFl || pFr != radarPFr || pRl != radarPRl || pRr != radarPRr) {
                    radarFlCm = rFl
                    radarFrCm = rFr
                    radarRlCm = rRl
                    radarRrCm = rRr
                    radarFlRed = flRed
                    radarFrRed = frRed
                    radarRlRed = rlRed
                    radarRrRed = rrRed
                    radarPFl = pFl
                    radarPFr = pFr
                    radarPRl = pRl
                    radarPRr = pRr
                    changed = true
                }

                if (changed) {
                    recalculateRealTelemetry()
                    notifyUpdate()
                } else if (sysTick) {
                    notifyUpdate()
                }
            } finally {
                conn.disconnect()
            }
        } catch (_: Exception) {
            isDaemonConnected = false
        }
    }

    private fun mapGearCode(code: Int): String {
        return when (code) {
            1 -> "P"
            2 -> "R"
            3 -> "N"
            4 -> "D"
            5 -> "S"
            else -> "--"
        }
    }

    private fun recalculateRealTelemetry() {
        try {
            // Strictly real data: if remainEnergyKwh and currentConsumption are available from CAN bus, calculate.
            // Otherwise use vehicle's real cluster electric range directly without any fabricated constants.
            if (remainEnergyKwh > 0.0 && currentConsumption > 0.0) {
                realRangeKm = ((remainEnergyKwh / currentConsumption) * 100.0 * 10.0).roundToInt() / 10.0
            } else if (elecRangeKm > 0) {
                realRangeKm = elecRangeKm.toDouble()
            }
        } catch (_: Throwable) {}
    }

    private fun notifyUpdate() {
        mainHandler.post {
            onTelemetryUpdate(currentSoc, currentConsumption)
        }
    }
}
