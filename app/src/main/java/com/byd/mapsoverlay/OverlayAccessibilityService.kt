package com.byd.mapsoverlay

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.view.accessibility.AccessibilityEvent
import java.util.concurrent.ConcurrentHashMap

/**
 * Minimal zero-overhead AccessibilityService whose sole purpose is providing
 * a TYPE_ACCESSIBILITY_OVERLAY window token (mBaseLayer=211000) so the BYD Overlay
 * stays cleanly above the opaque BYD StatusBar even in fullscreen apps like YouTube.
 * It also tracks the current foreground package and Activity class so the overlay
 * shows strictly on the Launcher's HOME screen (not launcher settings/sub-screens or other apps).
 */
class OverlayAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        cachedHomeComponents = null
        try {
            serviceInfo = serviceInfo?.apply {
                eventTypes = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                feedbackType = android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_GENERIC
                notificationTimeout = 120
            }
        } catch (_: Throwable) {}
        try {
            val activePkg = rootInActiveWindow?.packageName?.toString()
            if (!activePkg.isNullOrEmpty() && activePkg !in IGNORED_PACKAGES) {
                foregroundPackage = activePkg
                foregroundClassName = null
                foregroundListener?.invoke(activePkg)
            }
        } catch (_: Throwable) {}
        try {
            AutoPermissionHelper.ensurePermissionsDirectNoAdb(this)
            AutoPermissionHelper.ensureTelemetryDaemon(this)
            val intent = Intent(this, OverlayService::class.java).apply {
                action = OverlayService.ACTION_CAR_WAKE
            }
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                startForegroundService(intent)
            } else {
                startService(intent)
            }
        } catch (_: Throwable) {}
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val pkg = event?.packageName?.toString()
        if (pkg.isNullOrEmpty() || pkg in IGNORED_PACKAGES) return
        val cls = event.className?.toString()

        val pkgChanged = pkg != foregroundPackage
        val isActivity = !cls.isNullOrEmpty() && isRegisteredActivity(this, pkg, cls)

        if (pkgChanged) {
            foregroundPackage = pkg
            foregroundClassName = if (isActivity) cls else null
            foregroundListener?.invoke(pkg)
        } else if (isActivity && cls != foregroundClassName) {
            // Same package (e.g., inside the Launcher), switched to a different Activity
            // such as Launcher Settings, App Drawer, Recents, or back to the main HOME Activity.
            foregroundClassName = cls
            foregroundListener?.invoke(pkg)
        }
    }

    override fun onInterrupt() {
        // No-op
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    companion object {
        @Volatile
        var instance: OverlayAccessibilityService? = null
            private set

        /** Last package that owns the focused window. Null until the first event. */
        @Volatile
        var foregroundPackage: String? = null
            private set

        /** Last verified Activity class name in the foreground package (null if unknown). */
        @Volatile
        var foregroundClassName: String? = null
            private set

        /** Called on the accessibility thread whenever the foreground package or Activity changes. */
        @Volatile
        var foregroundListener: ((String?) -> Unit)? = null

        private val activityCheckCache = ConcurrentHashMap<String, Boolean>()
        @Volatile
        private var cachedHomeComponents: Set<Pair<String, String>>? = null

        private val IGNORED_PACKAGES = setOf(
            "com.android.systemui",
            "com.byd.systemui",
            "android"
        )

        private val KNOWN_LAUNCHERS = setOf(
            "com.byd.launcher",
            "com.byd.launcher3",
            "com.android.launcher3",
            "com.android.launcher",
            "com.google.android.apps.nexuslauncher"
        )

        private fun isRegisteredActivity(svc: AccessibilityService, pkg: String, cls: String): Boolean {
            val key = "$pkg/$cls"
            activityCheckCache[key]?.let { return it }
            val result = try {
                svc.packageManager.getActivityInfo(ComponentName(pkg, cls), 0)
                true
            } catch (_: Throwable) {
                false
            }
            if (activityCheckCache.size < 256) {
                activityCheckCache[key] = result
            }
            return result
        }

        private fun getHomeComponents(svc: AccessibilityService): Set<Pair<String, String>> {
            cachedHomeComponents?.let { return it }
            return try {
                val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                val pm = svc.packageManager
                val resolved = pm.queryIntentActivities(home, PackageManager.MATCH_DEFAULT_ONLY)
                    .ifEmpty { pm.queryIntentActivities(home, 0) }
                val set = resolved.mapNotNull { ri ->
                    val ai = ri.activityInfo ?: return@mapNotNull null
                    if (ai.packageName.isNullOrEmpty() || ai.name.isNullOrEmpty() || ai.packageName == "android") {
                        null
                    } else {
                        ai.packageName to ai.name
                    }
                }.toSet()
                if (set.isNotEmpty()) cachedHomeComponents = set
                set
            } catch (_: Throwable) {
                emptySet()
            }
        }

        fun isHomePackage(pkg: String?): Boolean {
            if (pkg.isNullOrEmpty()) return false
            if (pkg in KNOWN_LAUNCHERS) return true
            val svc = instance ?: return false
            return getHomeComponents(svc).any { it.first == pkg }
        }

        /**
         * Returns true only when the user is on the Launcher's actual HOME screen Activity
         * (not another app, and not a sub-screen like Launcher Settings / App Drawer Activity).
         */
        fun isOnLauncherHome(
            pkg: String? = foregroundPackage,
            cls: String? = foregroundClassName
        ): Boolean {
            if (!isHomePackage(pkg)) return false
            if (cls.isNullOrEmpty()) return true
            val svc = instance ?: return true
            val homeComponents = getHomeComponents(svc)
            val pkgHomes = homeComponents.filter { it.first == pkg }
            if (pkgHomes.isNotEmpty()) {
                return pkgHomes.any { it.second == cls }
            }
            // Fallback for OEM launchers not advertising CATEGORY_HOME normally
            val lower = cls.lowercase()
            return lower.endsWith(".launcher") ||
                lower.endsWith("homeactivity") ||
                lower.endsWith("mainactivity") ||
                lower.endsWith("launcheractivity")
        }
    }
}
