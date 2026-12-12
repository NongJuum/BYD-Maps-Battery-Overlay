package com.byd.mapsoverlay

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.view.accessibility.AccessibilityEvent

/**
 * Minimal zero-overhead AccessibilityService whose sole purpose is providing
 * a TYPE_ACCESSIBILITY_OVERLAY window token (mBaseLayer=211000) so the BYD Overlay
 * stays cleanly above the opaque BYD StatusBar even in fullscreen apps like YouTube.
 * It also tracks the current foreground package so the overlay can show only on HOME.
 */
class OverlayAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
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
        if (pkg != foregroundPackage) {
            foregroundPackage = pkg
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

        /** Called on the accessibility thread whenever the foreground package changes. */
        @Volatile
        var foregroundListener: ((String?) -> Unit)? = null

        private val IGNORED_PACKAGES = setOf(
            "com.android.systemui",
            "android"
        )

        private val KNOWN_LAUNCHERS = setOf(
            "com.byd.launcher",
            "com.byd.launcher3",
            "com.android.launcher3",
            "com.android.launcher",
            "com.google.android.apps.nexuslauncher"
        )

        fun isHomePackage(pkg: String?): Boolean {
            if (pkg.isNullOrEmpty()) return false
            if (pkg in KNOWN_LAUNCHERS) return true
            val svc = instance ?: return false
            return try {
                val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                val pm = svc.packageManager
                val resolvedPkg = pm.resolveActivity(
                    home,
                    android.content.pm.PackageManager.MATCH_DEFAULT_ONLY
                )?.activityInfo?.packageName
                if (!resolvedPkg.isNullOrEmpty() && resolvedPkg != "android") {
                    resolvedPkg == pkg
                } else {
                    pm.queryIntentActivities(home, 0).any { it.activityInfo?.packageName == pkg }
                }
            } catch (_: Throwable) {
                false
            }
        }
    }
}
