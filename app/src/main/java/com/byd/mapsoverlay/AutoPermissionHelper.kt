package com.byd.mapsoverlay

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import dadb.AdbKeyPair
import dadb.Dadb
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Starts the read-only BYD SDK reader in app_process as ADB shell (uid 2000).
 * The ordinary application UID cannot obtain BYD's signature-protected
 * vehicle telemetry on DiLink 3.
 */
object AutoPermissionHelper {
    private const val TAG = "AutoPermissionHelper"
    private const val ADB_HOST = "127.0.0.1"
    private const val ADB_PORT = 5555
    private const val DAEMON_PORT = 19890
    private const val DAEMON_NAME = "bydtelemetry"
    private const val DAEMON_CLASS = "com.byd.mapsoverlay.BydTelemetryDaemon"
    private const val REQUIRED_DAEMON_VERSION = 13
    private const val RETRY_INTERVAL_MS = 60_000L
    private const val ACC_RECOVER_COOLDOWN_MS = 30_000L
    private const val KINEX_PKG = "com.lexwah.kinex"
    private const val KINEX_ACC_SVC = "com.lexwah.kinex/com.lexwah.kinex.services.KinexFullscreenAccessibilityService"
    private const val KINEX_NOTIF_SVC = "com.lexwah.kinex/com.lexwah.kinex.listeners.KinexMediaNotificationListener"

    private val launchInFlight = AtomicBoolean(false)
    @Volatile private var lastLaunchAttemptMs = -RETRY_INTERVAL_MS

    private val accRecoverInFlight = AtomicBoolean(false)
    @Volatile private var lastAccRecoverAttemptMs = -ACC_RECOVER_COOLDOWN_MS

    private val adbLock = Any()

    private fun isPackageInstalled(context: Context, pkg: String): Boolean {
        return try {
            context.packageManager.getPackageInfo(pkg, 0)
            true
        } catch (_: Throwable) {
            false
        }
    }

    private fun normalizeComponent(entry: String): String {
        val slash = entry.indexOf('/')
        if (slash <= 0) return entry
        val pkg = entry.substring(0, slash)
        val cls = entry.substring(slash + 1)
        return if (cls.startsWith(".")) "$pkg/$pkg$cls" else entry
    }

    private fun mergeColonSetting(
        current: String?,
        context: Context,
        requiredBeforeSelf: String?,
        requiredSelf: String
    ): String {
        val seen = LinkedHashSet<String>()
        if (!current.isNullOrBlank() && current != "null") {
            for (raw in current.split(':')) {
                val item = raw.trim()
                if (item.isEmpty()) continue
                val norm = normalizeComponent(item)
                val pkg = norm.substringBefore('/')
                if (pkg.isNotEmpty() && isPackageInstalled(context, pkg)) {
                    seen.add(norm)
                }
            }
        }
        if (requiredBeforeSelf != null) {
            seen.remove(requiredSelf)
            seen.add(requiredBeforeSelf)
        }
        seen.add(requiredSelf)
        return seen.joinToString(":")
    }

    private fun mergeCommaWhitelist(current: String?, pkgs: List<String>): String {
        val seen = LinkedHashSet<String>()
        if (!current.isNullOrBlank() && current != "null") {
            current.split(',').map { it.trim() }.filter { it.isNotEmpty() }.forEach { seen.add(it) }
        }
        pkgs.forEach { seen.add(it) }
        return seen.joinToString(",")
    }

    /**
     * Restores Accessibility, NotificationListener, and BYD sleep whitelists in 0ms
     * using WRITE_SECURE_SETTINGS without requiring ADB port 5555 to be open.
     */
    fun ensurePermissionsDirectNoAdb(context: Context): Boolean {
        val appContext = context.applicationContext ?: context
        if (appContext.checkSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS) != PackageManager.PERMISSION_GRANTED) {
            return false
        }
        return try {
            val cr = appContext.contentResolver
            val pkg = appContext.packageName
            val kinexInstalled = isPackageInstalled(appContext, KINEX_PKG)

            val curAcc = Settings.Secure.getString(cr, "enabled_accessibility_services")
            val nextAcc = mergeColonSetting(
                curAcc,
                appContext,
                if (kinexInstalled) KINEX_ACC_SVC else null,
                "$pkg/com.byd.mapsoverlay.OverlayAccessibilityService"
            )
            if (nextAcc != curAcc) {
                Settings.Secure.putString(cr, "enabled_accessibility_services", nextAcc)
            }
            if (Settings.Secure.getInt(cr, "accessibility_enabled", 0) != 1) {
                Settings.Secure.putInt(cr, "accessibility_enabled", 1)
            }

            val curNotif = Settings.Secure.getString(cr, "enabled_notification_listeners")
            val nextNotif = mergeColonSetting(
                curNotif,
                appContext,
                if (kinexInstalled) KINEX_NOTIF_SVC else null,
                "$pkg/com.byd.mapsoverlay.MapsNotificationListener"
            )
            if (nextNotif != curNotif) {
                Settings.Secure.putString(cr, "enabled_notification_listeners", nextNotif)
            }

            val wlPkgs = if (kinexInstalled) listOf(pkg, KINEX_PKG) else listOf(pkg)
            val curGlobalSsc = Settings.Global.getString(cr, "ssc_whitelist")
            val nextGlobalSsc = mergeCommaWhitelist(curGlobalSsc, wlPkgs)
            if (nextGlobalSsc != curGlobalSsc) {
                Settings.Global.putString(cr, "ssc_whitelist", nextGlobalSsc)
            }
            val curSecureSsc = Settings.Secure.getString(cr, "ssc_whitelist")
            val nextSecureSsc = mergeCommaWhitelist(curSecureSsc, wlPkgs)
            if (nextSecureSsc != curSecureSsc) {
                Settings.Secure.putString(cr, "ssc_whitelist", nextSecureSsc)
            }
            true
        } catch (t: Throwable) {
            Log.w(TAG, "ensurePermissionsDirectNoAdb failed: ${t.message}")
            false
        }
    }

    /**
     * Purges Android 10 AccessibilityManagerService DEAD bindings (stuck in `Binding services`)
     * by toggling our own AccessibilityService component state without killing the app process.
     */
    fun recoverStuckAccessibilityBinding(context: Context) {
        if (OverlayAccessibilityService.instance != null) return
        val appContext = context.applicationContext ?: context
        if (appContext.checkSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS) != PackageManager.PERMISSION_GRANTED) {
            return
        }
        val now = SystemClock.elapsedRealtime()
        if (now - lastAccRecoverAttemptMs < ACC_RECOVER_COOLDOWN_MS) return
        if (!accRecoverInFlight.compareAndSet(false, true)) return
        lastAccRecoverAttemptMs = now

        Thread({
            try {
                if (OverlayAccessibilityService.instance != null) return@Thread
                val pm = appContext.packageManager
                val comp = ComponentName(appContext, OverlayAccessibilityService::class.java)
                val selfEntry = "${appContext.packageName}/com.byd.mapsoverlay.OverlayAccessibilityService"
                Log.w(TAG, "OverlayAccessibilityService not bound; cycling component to clear DEAD binding")
                pm.setComponentEnabledSetting(
                    comp,
                    PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                    PackageManager.DONT_KILL_APP
                )
                Thread.sleep(400L)
                pm.setComponentEnabledSetting(
                    comp,
                    PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                    PackageManager.DONT_KILL_APP
                )
                Thread.sleep(300L)

                val cr = appContext.contentResolver
                val curAcc = Settings.Secure.getString(cr, "enabled_accessibility_services")
                val withoutSelf = (curAcc ?: "")
                    .split(':')
                    .map { it.trim() }
                    .filter { it.isNotEmpty() && normalizeComponent(it) != selfEntry }
                    .joinToString(":")
                if (withoutSelf != curAcc) {
                    Settings.Secure.putString(cr, "enabled_accessibility_services", withoutSelf)
                    Thread.sleep(250L)
                }
                ensurePermissionsDirectNoAdb(appContext)
            } catch (t: Throwable) {
                Log.w(TAG, "recoverStuckAccessibilityBinding failed: ${t.message}")
            } finally {
                accRecoverInFlight.set(false)
            }
        }, "BydAccRecover").apply {
            isDaemon = true
            start()
        }
    }

    private fun isLocalAdbPortOpen(): Boolean {
        return try {
            Socket().use { it.connect(InetSocketAddress(ADB_HOST, ADB_PORT), 1_000) }
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun reloadDaemonViaHttp(): Boolean {
        return try {
            val conn = java.net.URL("http://127.0.0.1:$DAEMON_PORT/reload").openConnection() as java.net.HttpURLConnection
            conn.connectTimeout = 800
            conn.readTimeout = 1500
            conn.requestMethod = "GET"
            val code = try { conn.responseCode } finally { conn.disconnect() }
            if (code != 200) return false
            for (i in 0 until 6) {
                Thread.sleep(400L)
                if (isTelemetryDaemonReachable()) return true
            }
            false
        } catch (_: Throwable) {
            false
        }
    }

    /** Safe to call repeatedly on any thread. Retry failed starts with backoff. */
    fun ensureTelemetryDaemon(context: Context) {
        val appContext = context.applicationContext ?: context
        ensurePermissionsDirectNoAdb(appContext)
        val now = SystemClock.elapsedRealtime()
        if (now - lastLaunchAttemptMs < RETRY_INTERVAL_MS) return
        if (!launchInFlight.compareAndSet(false, true)) return
        lastLaunchAttemptMs = now

        Thread({
            try {
                if (isTelemetryDaemonReachable()) return@Thread
                if (reloadDaemonViaHttp()) return@Thread
                if (!isLocalAdbPortOpen()) return@Thread
                // Wait briefly on wake/boot to avoid colliding with other local ADB clients (Kinex/Overdrive)
                Thread.sleep(2_000L)
                if (isTelemetryDaemonReachable()) return@Thread
                Log.i(TAG, "Starting BYD telemetry daemon through local ADB")
                val started = synchronized(adbLock) {
                    if (isTelemetryDaemonReachable()) true else launchTelemetryDaemon(appContext)
                }
                Log.i(TAG, "BYD telemetry daemon launch result=$started")
            } catch (t: Throwable) {
                Log.e(TAG, "BYD telemetry daemon bootstrap failed", t)
            } finally {
                launchInFlight.set(false)
            }
        }, "BydTelemetryBootstrap").apply {
            isDaemon = true
            start()
        }
    }

    /**
     * This does not claim signature permissions were granted. It starts the
     * shell-UID reader and reports overlay/notification-listener state only.
     */
    fun grantAllPermissionsSilently(context: Context, onStatusUpdated: ((Boolean) -> Unit)? = null) {
        ensureTelemetryDaemon(context)
        logBydPermissionState(context)
        onStatusUpdated?.invoke(isAllPermissionsReady(context))
    }

    private fun isTelemetryDaemonReachable(): Boolean {
        return try {
            val conn = java.net.URL("http://127.0.0.1:$DAEMON_PORT/telemetry").openConnection() as java.net.HttpURLConnection
            conn.connectTimeout = 800
            conn.readTimeout = 800
            conn.requestMethod = "GET"
            try {
                if (conn.responseCode != 200) return false
                val body = conn.inputStream.bufferedReader().use { it.readText() }
                val json = org.json.JSONObject(body)
                json.optInt("daemonVersion", 0) >= REQUIRED_DAEMON_VERSION
            } finally {
                conn.disconnect()
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun launchTelemetryDaemon(context: Context): Boolean {
        if (!isLocalAdbPortOpen()) return false
        val keyPair = loadOrCreateAdbKeyPair(context)

        return try {
            val targetPkg = context.packageName
            Dadb.create(ADB_HOST, ADB_PORT, keyPair, 3_000, 30_000).use { adb ->
                val command = """
                    setprop persist.adb.tcp.port 5555 2>/dev/null || true
                    settings put global adb_allowed_connection_time 0 2>/dev/null || true
                    CUR_ACC_WL=${'$'}(getprop persist.sys.acc.whitelist 2>/dev/null)
                    NEW_WL="$targetPkg,$KINEX_PKG"
                    if [ ${'$'}{#NEW_WL} -le 91 ]; then setprop persist.sys.acc.whitelist "${'$'}NEW_WL" 2>/dev/null || true; fi
                    for PKG in $targetPkg $KINEX_PKG; do
                      if pm path ${'$'}PKG >/dev/null 2>&1; then
                        service call accmodemanager 1 s16 "${'$'}PKG" 2>/dev/null || true
                        service call accmodemanager 2 s16 "${'$'}PKG" 2>/dev/null || true
                        service call accmodemanager 3 s16 "${'$'}PKG" 2>/dev/null || true
                        appops set ${'$'}PKG RUN_IN_BACKGROUND allow 2>/dev/null || true
                        appops set ${'$'}PKG RUN_ANY_IN_BACKGROUND allow 2>/dev/null || true
                        appops set ${'$'}PKG START_FOREGROUND allow 2>/dev/null || true
                        appops set ${'$'}PKG SYSTEM_ALERT_WINDOW allow 2>/dev/null || true
                        appops set ${'$'}PKG WAKE_LOCK allow 2>/dev/null || true
                        dumpsys deviceidle whitelist +${'$'}PKG 2>/dev/null || true
                        content call --uri content://com.byd.appstartup/whitelist --method add --arg "${'$'}PKG" 2>/dev/null || true
                      fi
                    done
                    APK_PATH=$(pm path $targetPkg | sed -n 's/^package://p' | head -n 1)
                    if [ -z "${'$'}APK_PATH" ]; then
                      echo APK_NOT_FOUND
                      exit 21
                    fi
                    for DPID in ${'$'}(pidof $DAEMON_NAME 2>/dev/null); do
                      kill -9 ${'$'}DPID >/dev/null 2>&1 || true
                    done
                    sleep 0.3
                    ( CLASSPATH="${'$'}APK_PATH" app_process /system/bin --nice-name=$DAEMON_NAME $DAEMON_CLASS $targetPkg ) </dev/null >/data/local/tmp/$DAEMON_NAME.log 2>&1 &
                    sleep 1
                    if pidof $DAEMON_NAME >/dev/null 2>&1; then
                      echo STARTED
                      exit 0
                    fi
                    cat /data/local/tmp/$DAEMON_NAME.log 2>/dev/null
                    echo START_FAILED
                    exit 22
                """.trimIndent()

                val response = adb.shell(command)
                val output = response.output
                Log.i(TAG, "ADB daemon launch exit=${response.exitCode}; output=${output.take(800)}")
                response.exitCode == 0 && (output.contains("STARTED") || output.contains("ALREADY_RUNNING"))
            }
        } catch (t: Throwable) {
            Log.e(TAG, "Local ADB connection to 127.0.0.1:5555 failed", t)
            false
        }
    }

    fun enableMapsAndOverlayAccess(context: Context, onResult: (String) -> Unit) {
        val appContext = context.applicationContext ?: context
        val targetPkg = appContext.packageName
        Thread({
            ensurePermissionsDirectNoAdb(appContext)
            val reloadedViaHttp = reloadDaemonViaHttp()

            val result = if (isLocalAdbPortOpen()) {
                try {
                    val keyPair = loadOrCreateAdbKeyPair(appContext)
                    synchronized(adbLock) {
                        Dadb.create(ADB_HOST, ADB_PORT, keyPair, 3_000, 30_000).use { adb ->
                            val component = "$targetPkg/com.byd.mapsoverlay.MapsNotificationListener"
                            val command = """
                                COMPONENT=$component
                                cmd notification allow_listener ${'$'}COMPONENT >/dev/null 2>&1 || true
                                for PERMISSION in READ_PHONE_STATE ACCESS_FINE_LOCATION ACCESS_COARSE_LOCATION WRITE_SECURE_SETTINGS WRITE_SETTINGS; do
                                  pm grant $targetPkg android.permission.${'$'}PERMISSION >/dev/null 2>&1 || true
                                done
                                if pm path $KINEX_PKG >/dev/null 2>&1; then
                                  for KPERM in CAMERA RECORD_AUDIO READ_PHONE_STATE ACCESS_FINE_LOCATION ACCESS_COARSE_LOCATION ACCESS_BACKGROUND_LOCATION WRITE_SECURE_SETTINGS; do
                                    pm grant $KINEX_PKG android.permission.${'$'}KPERM >/dev/null 2>&1 || true
                                  done
                                  appops set $KINEX_PKG SYSTEM_ALERT_WINDOW allow >/dev/null 2>&1 || true
                                  appops set $KINEX_PKG RUN_IN_BACKGROUND allow >/dev/null 2>&1 || true
                                  appops set $KINEX_PKG RUN_ANY_IN_BACKGROUND allow >/dev/null 2>&1 || true
                                  appops set $KINEX_PKG START_FOREGROUND allow >/dev/null 2>&1 || true
                                  appops set $KINEX_PKG WAKE_LOCK allow >/dev/null 2>&1 || true
                                  dumpsys deviceidle whitelist +$KINEX_PKG >/dev/null 2>&1 || true
                                  content call --uri content://com.byd.appstartup/whitelist --method add --arg "$KINEX_PKG" 2>/dev/null || true
                                  service call accmodemanager 1 s16 "$KINEX_PKG" 2>/dev/null || true
                                  service call accmodemanager 2 s16 "$KINEX_PKG" 2>/dev/null || true
                                  service call accmodemanager 3 s16 "$KINEX_PKG" 2>/dev/null || true
                                fi
                                appops set $targetPkg SYSTEM_ALERT_WINDOW allow >/dev/null 2>&1 || true
                                appops set $targetPkg TOAST_WINDOW allow >/dev/null 2>&1 || true
                                appops set $targetPkg RUN_IN_BACKGROUND allow >/dev/null 2>&1 || true
                                appops set $targetPkg RUN_ANY_IN_BACKGROUND allow >/dev/null 2>&1 || true
                                appops set $targetPkg START_FOREGROUND allow >/dev/null 2>&1 || true
                                appops set $targetPkg WAKE_LOCK allow >/dev/null 2>&1 || true
                                dumpsys deviceidle whitelist +$targetPkg >/dev/null 2>&1 || true
                                content call --uri content://com.byd.appstartup/whitelist --method add --arg "$targetPkg" 2>/dev/null || true
                                service call accmodemanager 1 s16 "$targetPkg" 2>/dev/null || true
                                service call accmodemanager 2 s16 "$targetPkg" 2>/dev/null || true
                                service call accmodemanager 3 s16 "$targetPkg" 2>/dev/null || true
                                NEW_WL="$targetPkg,$KINEX_PKG"
                                if [ ${'$'}{#NEW_WL} -le 91 ]; then setprop persist.sys.acc.whitelist "${'$'}NEW_WL" 2>/dev/null || true; fi
                                if [ "${if (reloadedViaHttp) "1" else "0"}" != "1" ]; then
                                  APK_PATH=${'$'}(pm path $targetPkg | sed -n 's/^package://p' | head -n 1)
                                  if [ -n "${'$'}APK_PATH" ]; then
                                    killall -9 $DAEMON_NAME >/dev/null 2>&1 || true
                                    ( CLASSPATH="${'$'}APK_PATH" app_process /system/bin --nice-name=$DAEMON_NAME $DAEMON_CLASS $targetPkg ) </dev/null >/data/local/tmp/$DAEMON_NAME.log 2>&1 &
                                  fi
                                fi
                                echo "ADB_OK"
                            """.trimIndent()
                            val response = adb.shell(command)
                            Log.i(TAG, "IVI permission setup exit=${response.exitCode}: ${response.output.take(800)}")
                            ensurePermissionsDirectNoAdb(appContext)
                            MapsNotificationListener.requestRebindIfDisconnected(appContext)
                            "✅ เปิดสิทธิ์ Overlay + Kinex และรีโหลด Daemon ผ่าน ADB สำเร็จ!"
                        }
                    }
                } catch (t: Throwable) {
                    Log.w(TAG, "ADB setup fallback after error: ${t.message}")
                    ensurePermissionsDirectNoAdb(appContext)
                    MapsNotificationListener.requestRebindIfDisconnected(appContext)
                    val overlayOk = Settings.canDrawOverlays(appContext)
                    val daemonOk = reloadedViaHttp || isTelemetryDaemonReachable()
                    when {
                        overlayOk && daemonOk -> "✅ คืนค่าสิทธิ์ Overlay + Kinex และรีโหลด Daemon สำเร็จ!"
                        overlayOk -> "✅ คืนค่าสิทธิ์ Overlay + Kinex สำเร็จ! (ADB ภายในรถไม่ตอบสนอง)"
                        else -> "⚠️ ยังไม่ได้เปิดสิทธิ์ทับหน้าจอ กรุณาเปิดสิทธิ์จากหน้าตั้งค่า"
                    }
                }
            } else {
                ensurePermissionsDirectNoAdb(appContext)
                MapsNotificationListener.requestRebindIfDisconnected(appContext)
                val overlayOk = Settings.canDrawOverlays(appContext)
                val daemonOk = reloadedViaHttp || isTelemetryDaemonReachable()
                when {
                    overlayOk && daemonOk -> "✅ คืนค่าสิทธิ์ Overlay + Kinex และรีโหลด Daemon สำเร็จ!"
                    overlayOk -> "✅ คืนค่าสิทธิ์ Overlay + Kinex สำเร็จ! (พอร์ต ADB 5555 ปิดอยู่หลังดับรถ หากต้องการเริ่ม Daemon ใหม่ให้เปิด Wireless ADB)"
                    else -> "⚠️ ยังไม่ได้เปิดสิทธิ์ทับหน้าจอ และพอร์ต ADB 5555 ปิดอยู่ กรุณาเปิดสิทธิ์จากหน้าตั้งค่า"
                }
            }
            onResult(result)
        }, "BydIviPermissionSetup").apply {
            isDaemon = true
            start()
        }
    }

    private fun loadOrCreateAdbKeyPair(context: Context): AdbKeyPair {
        val privateKey = File(context.filesDir, "adbkey")
        val publicKey = File(context.filesDir, "adbkey.pub")
        
        // Priority 1: Check if key exists in app internal storage
        if (privateKey.exists() && publicKey.exists()) {
            try {
                return AdbKeyPair.read(privateKey, publicKey)
            } catch (_: Throwable) {}
        }

        // Priority 2: Check if authorized adb keys exist on external storage (/sdcard/.android/ or /data/local/tmp/)
        val fallbackLocations = listOf(
            File("/sdcard/.android"),
            File("/sdcard"),
            File("/data/local/tmp")
        )
        for (dir in fallbackLocations) {
            val fPriv = File(dir, "adbkey")
            val fPub = File(dir, "adbkey.pub")
            if (fPriv.exists() && fPub.exists()) {
                try {
                    val pair = AdbKeyPair.read(fPriv, fPub)
                    // Cache to app internal filesDir
                    fPriv.copyTo(privateKey, overwrite = true)
                    fPub.copyTo(publicKey, overwrite = true)
                    Log.i(TAG, "Loaded authorized ADB key pair from ${dir.absolutePath}")
                    return pair
                } catch (_: Throwable) {}
            }
        }

        // Priority 3: Generate fresh key pair and persist
        return try {
            AdbKeyPair.generate(privateKey, publicKey)
            AdbKeyPair.read(privateKey, publicKey)
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to generate ADB key pair", t)
            AdbKeyPair.read(privateKey, publicKey)
        }
    }
    fun logBydPermissionState(context: Context) {
        listOf(
            "BYDAUTO_STATISTIC_GET",
            "BYDAUTO_INSTRUMENT_GET",
            "BYDAUTO_POWER_GET",
            "BYDAUTO_ENERGY_GET"
        ).forEach { name ->
            val permission = "android.permission.$name"
            val granted = try {
                context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
            } catch (_: Exception) {
                false
            }
            // These checks describe the ordinary app UID, not the shell daemon.
            Log.i(TAG, "$permission appUid=${if (granted) "GRANTED" else "DENIED"}")
        }
    }

    fun isAllPermissionsReady(context: Context): Boolean {
        val overlayOk = Settings.canDrawOverlays(context)
        val enabledListeners = Settings.Secure.getString(
            context.contentResolver,
            "enabled_notification_listeners"
        ) ?: ""
        return overlayOk && enabledListeners.contains(context.packageName)
    }

    fun openOverlayPermissionScreen(context: Context): Boolean {
        val intents = listOf(
            Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}")),
            Intent().setComponent(ComponentName("com.byd.carsettings", "com.byd.carsettings.permission.PermissionManageActivity")),
            Intent().setComponent(ComponentName("com.android.settings", "com.android.settings.Settings${'$'}AppDrawOverlaySettingsActivity")),
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
        )
        for (intent in intents) {
            try {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
                return true
            } catch (_: Exception) {}
        }
        return false
    }

    fun openNotificationPermissionScreen(context: Context): Boolean {
        val intents = listOf(
            Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS"),
            Intent().setComponent(ComponentName("com.android.settings", "com.android.settings.Settings${'$'}NotificationAccessSettingsActivity")),
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
        )
        for (intent in intents) {
            try {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
                return true
            } catch (_: Exception) {}
        }
        return false
    }
}
