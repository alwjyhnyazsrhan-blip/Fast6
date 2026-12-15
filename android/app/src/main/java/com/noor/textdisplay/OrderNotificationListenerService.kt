package com.noor.textdisplay

import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

class OrderNotificationListenerService : NotificationListenerService() {

    companion object {
        @Volatile
        var isListenerActive: Boolean = false
            private set

        fun isPermissionGranted(context: Context): Boolean {
            if (isListenerActive) return true
            return try {
                val enabled = Settings.Secure.getString(
                    context.contentResolver,
                    "enabled_notification_listeners"
                ) ?: return false
                val full = ComponentName(context, OrderNotificationListenerService::class.java).flattenToString()
                val short = ComponentName(context, OrderNotificationListenerService::class.java).flattenToShortString()
                enabled.contains(full, ignoreCase = true) ||
                    enabled.contains(short, ignoreCase = true) ||
                    (enabled.contains(context.packageName, ignoreCase = true) &&
                        enabled.contains(OrderNotificationListenerService::class.java.simpleName, ignoreCase = true))
            } catch (_: Exception) {
                false
            }
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        isListenerActive = true
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        isListenerActive = false
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        val prefs = getSharedPreferences(S.pPrefs, Context.MODE_PRIVATE)
        if (!prefs.getBoolean("is_vip_licensed", false) ||
            !prefs.getBoolean("helper_active", false) ||
            !prefs.getBoolean("notification_assist_enabled", true)
        ) {
            return
        }

        val pkg = sbn.packageName?.trim()?.lowercase() ?: ""
        if (DisplayClarityService.isTargetPackage(pkg)) {
            val extras = sbn.notification?.extras ?: return
            val title = extras.getCharSequence("android.title")?.toString() ?: ""
            val text = extras.getCharSequence("android.text")?.toString() ?: ""
            val bigText = extras.getCharSequence("android.bigText")?.toString() ?: ""
            if (title.isNotBlank() || text.isNotBlank() || bigText.isNotBlank()) {
                DisplayClarityService.onOrderNotificationReceived(applicationContext, pkg)
            }
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        super.onNotificationRemoved(sbn)
    }
}
