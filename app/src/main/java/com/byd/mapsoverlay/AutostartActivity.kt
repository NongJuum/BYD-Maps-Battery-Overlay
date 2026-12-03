package com.byd.mapsoverlay

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.Settings

/**
 * Invisible zero-UI trampoline activity (Theme.NoDisplay) used by BydTelemetryDaemon
 * to wake OverlayService after BYD DiLink S3 sleep without stealing focus or flashing over Kinex.
 */
class AutostartActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            val prefs = getSharedPreferences("byd_overlay_prefs", Context.MODE_PRIVATE)
            if (prefs.getBoolean("service_running", true) && Settings.canDrawOverlays(this)) {
                val svc = Intent(this, OverlayService::class.java).apply {
                    action = OverlayService.ACTION_CAR_WAKE
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    startForegroundService(svc)
                } else {
                    startService(svc)
                }
            }
        } catch (_: Throwable) {}
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }
}
