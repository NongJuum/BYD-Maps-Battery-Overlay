package com.byd.mapsoverlay

import android.content.Context
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/**
 * Passive zero-CPU NotificationListenerService stub (kept for manifest compatibility).
 * Never polls NotificationManager or wakes the CPU during vehicle sleep.
 */
class MapsNotificationListener : NotificationListenerService() {
    override fun onListenerConnected() {
        super.onListenerConnected()
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {}

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {}

    companion object {
        @Suppress("UNUSED_PARAMETER")
        fun requestRebindIfDisconnected(context: Context) {}
    }
}
