package com.noor.textdisplay

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.webkit.JavascriptInterface
import android.widget.Toast
import org.json.JSONObject

class WebAppBridge(private val activity: MainActivity) {

    companion object {
        @Volatile
        var lastWebSettingsSaveElapsedMs: Long = 0L
    }

    private val prefs = activity.getSharedPreferences(S.pPrefs, Context.MODE_PRIVATE)

    @JavascriptInterface
    fun getSettingsJson(): String {
        val json = JSONObject().apply {
            put("maxDistanceKm", prefs.getFloat("max_distance_km", 3.0f).toDouble())
            put("maxPickupDistanceKm", prefs.getFloat("max_pickup_distance_km", 1.5f).toDouble())
            put("autoAccept", prefs.getBoolean("auto_accept", true))
            put("autoReject", prefs.getBoolean("auto_reject", false))
            put("testMode", prefs.getBoolean("test_mode", false))
            put("distanceRuleEnabled", prefs.getBoolean("distance_rule_enabled", true))
            put("soundAlerts", prefs.getBoolean("sound_alerts", true))
            put("minPayoutSar", prefs.getFloat("min_payout_sar", 0.0f).toDouble())
            put("vibrationFeedback", prefs.getBoolean("vibration_feedback", false))
            val rawSpeed = prefs.getInt("swipe_speed_ms", 25)
            put("swipeSpeedMs", if (rawSpeed < 25) 25 else rawSpeed)
            put("tapIntervalMs", prefs.getInt("tap_interval_ms", 10))
            put("enableCustomInterval", prefs.getBoolean("enable_custom_interval", false))
            put("orderCardLanguage", prefs.getString("order_card_language", "ar") ?: "ar")
            put("notificationAssistEnabled", prefs.getBoolean("notification_assist_enabled", true))
            put("accessibilityMaskEnabled", prefs.getBoolean("accessibility_mask_enabled", true))
            put("shizukuEnabled", prefs.getBoolean("shizuku_enabled", false))
            put("rootModeEnabled", prefs.getBoolean("root_mode_enabled", false))
            put("renderUrl", prefs.getString("render_url", S.pRenderDefault))
        }
        return json.toString()
    }

    /**
     * حفظ تحديثات الإعدادات في SharedPreferences الخاصة بأندرويد وتحديث الذاكرة الحية فوراً
     */
    @JavascriptInterface
    fun saveSettings(settingsJsonStr: String): Boolean {
        return try {
            val json = JSONObject(settingsJsonStr)
            val editor = prefs.edit()
            if (json.has("maxDistanceKm") && !json.isNull("maxDistanceKm")) {
                editor.putFloat("max_distance_km", json.getDouble("maxDistanceKm").toFloat())
            }
            if (json.has("maxPickupDistanceKm") && !json.isNull("maxPickupDistanceKm")) {
                editor.putFloat("max_pickup_distance_km", json.getDouble("maxPickupDistanceKm").toFloat())
            }
            if (json.has("autoAccept") && !json.isNull("autoAccept")) {
                editor.putBoolean("auto_accept", json.getBoolean("autoAccept"))
            }
            if (json.has("autoReject") && !json.isNull("autoReject")) {
                editor.putBoolean("auto_reject", json.getBoolean("autoReject"))
            }
            if (json.has("testMode") && !json.isNull("testMode")) {
                editor.putBoolean("test_mode", json.getBoolean("testMode"))
            }
            if (json.has("distanceRuleEnabled") && !json.isNull("distanceRuleEnabled")) {
                editor.putBoolean("distance_rule_enabled", json.getBoolean("distanceRuleEnabled"))
            }
            if (json.has("soundAlerts") && !json.isNull("soundAlerts")) {
                editor.putBoolean("sound_alerts", json.getBoolean("soundAlerts"))
            }
            if (json.has("minPayoutSar") && !json.isNull("minPayoutSar")) {
                editor.putFloat("min_payout_sar", json.getDouble("minPayoutSar").toFloat())
            }
            if (json.has("vibrationFeedback") && !json.isNull("vibrationFeedback")) {
                editor.putBoolean("vibration_feedback", json.getBoolean("vibrationFeedback"))
            }
            if (json.has("swipeSpeedMs") && !json.isNull("swipeSpeedMs")) {
                editor.putInt("swipe_speed_ms", json.getInt("swipeSpeedMs").coerceIn(25, 500))
            }
            if (json.has("tapIntervalMs") && !json.isNull("tapIntervalMs")) {
                editor.putInt("tap_interval_ms", json.getInt("tapIntervalMs").coerceIn(5, 1000))
            }
            if (json.has("enableCustomInterval") && !json.isNull("enableCustomInterval")) {
                editor.putBoolean("enable_custom_interval", json.getBoolean("enableCustomInterval"))
            }
            if (json.has("orderCardLanguage") && !json.isNull("orderCardLanguage")) {
                editor.putString("order_card_language", json.getString("orderCardLanguage"))
            }
            if (json.has("notificationAssistEnabled") && !json.isNull("notificationAssistEnabled")) {
                editor.putBoolean("notification_assist_enabled", json.getBoolean("notificationAssistEnabled"))
            }
            if (json.has("accessibilityMaskEnabled") && !json.isNull("accessibilityMaskEnabled")) {
                editor.putBoolean("accessibility_mask_enabled", json.getBoolean("accessibilityMaskEnabled"))
            }
            if (json.has("shizukuEnabled") && !json.isNull("shizukuEnabled")) {
                val shizukuOn = json.getBoolean("shizukuEnabled")
                editor.putBoolean("shizuku_enabled", shizukuOn)
                if (shizukuOn) {
                    ShellInputController.ensureBound(activity)
                }
            }
            if (json.has("rootModeEnabled") && !json.isNull("rootModeEnabled")) {
                editor.putBoolean("root_mode_enabled", json.getBoolean("rootModeEnabled"))
            }
            if (json.has("renderUrl") && !json.isNull("renderUrl")) {
                val cleanUrl = json.getString("renderUrl").trim()
                editor.putString("render_url", cleanUrl)
            }
            lastWebSettingsSaveElapsedMs = android.os.SystemClock.elapsedRealtime()
            editor.commit()
            DisplayClarityService.syncFromPreferences(activity)
            true
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }

    @JavascriptInterface
    fun getLocalOrdersJson(): String {
        return DecisionLogStore.getDecisionsJson(activity)
    }

    @JavascriptInterface
    fun clearLocalOrders(): Boolean {
        DecisionLogStore.clearDecisions(activity)
        return true
    }

    /**
     * التحقق مما إذا كان التطبيق مرخصاً بكود VIP ساري
     */
    @JavascriptInterface
    fun isVipLicensed(): Boolean {
        return prefs.getBoolean("is_vip_licensed", false)
    }

    /**
     * تحديث حالة الترخيص يدوياً من واجهة الويب
     */
    @JavascriptInterface
    fun setVipLicensed(licensed: Boolean): Boolean {
        prefs.edit().putBoolean("is_vip_licensed", licensed).commit()
        DisplayClarityService.syncFromPreferences(activity)
        if (!licensed) {
            activity.runOnUiThread {
                activity.killAllBackgroundServicesAndNotifications()
            }
        }
        return true
    }

    /**
     * تشغيل أو إيقاف خدمة التتبع الجغرافي والاعتراض
     */
    @JavascriptInterface
    fun setTrackingActive(active: Boolean) {
        activity.runOnUiThread {
            val isLicensed = prefs.getBoolean("is_vip_licensed", false)
            if (active) {
                if (!isLicensed) {
                    Toast.makeText(activity, "⚠️ الأداة مقفلة: يرجى تفعيل كود VIP ساري لتشغيل الخدمات", Toast.LENGTH_SHORT).show()
                    activity.killAllBackgroundServicesAndNotifications()
                    return@runOnUiThread
                }
                val hasAnyMode = prefs.getBoolean("auto_accept", true) ||
                    prefs.getBoolean("auto_reject", false) ||
                    prefs.getBoolean("test_mode", false)
                val editor = prefs.edit().putBoolean("helper_active", true)
                if (!hasAnyMode) {
                    editor.putBoolean("auto_accept", true)
                }
                editor.commit()
                DisplayClarityService.syncFromPreferences(activity)
                activity.startLocationService()
                if (Settings.canDrawOverlays(activity) && !QuickControlService.isOverlayShowing) {
                    try {
                        activity.startService(Intent(activity, QuickControlService::class.java))
                    } catch (_: Exception) {}
                }
                Toast.makeText(activity, "⚡ تم بدء المراقبة النشطة بنجاح", Toast.LENGTH_SHORT).show()
            } else {
                prefs.edit()
                    .putBoolean("helper_active", false)
                    .commit()
                activity.stopLocationService()
                DisplayClarityService.syncFromPreferences(activity)
                Toast.makeText(activity, "🛑 تم إيقاف المراقبة مؤقتاً", Toast.LENGTH_SHORT).show()
            }
            activity.syncStateToWeb()
        }
    }

    /**
     * إنهاء وقتل كافة الخدمات الخلفية (Foreground Services / Notification) فوراً عند الخروج أو إلغاء الترخيص
     */
    @JavascriptInterface
    fun killAllServices(): Boolean {
        activity.runOnUiThread {
            prefs.edit()
                .putBoolean("helper_active", false)
                .commit()
            activity.killAllBackgroundServicesAndNotifications()
            DisplayClarityService.syncFromPreferences(activity)
            Toast.makeText(activity, "🛑 تم إنهاء وقتل كافة الخدمات وإزالة الإشعارات فوراً", Toast.LENGTH_SHORT).show()
        }
        return true
    }

    @JavascriptInterface
    fun stopAllServices(): Boolean {
        return killAllServices()
    }

    /**
     * حالة الخدمات والصلاحيات بالأندرويد
     */
    @JavascriptInterface
    fun isAccessibilityEnabled(): Boolean {
        return activity.isAccessibilityServiceEnabled()
    }

    @JavascriptInterface
    fun isNotificationListenerEnabled(): Boolean {
        return activity.isNotificationListenerEnabled()
    }

    @JavascriptInterface
    fun requestShizukuPermission(): Boolean {
        var result = false
        activity.runOnUiThread {
            result = ShellInputController.requestPermission(activity)
            activity.syncStateToWeb()
        }
        return result
    }

    @JavascriptInterface
    fun openShizukuSettings() {
        activity.runOnUiThread {
            ShellInputController.openShizukuOrAdbSettings(activity)
            Toast.makeText(activity, "افتح Shizuku وفعّل (التصحيح اللاسلكي ADB) بدون روت ثم ارجع لمنح الصلاحية", Toast.LENGTH_LONG).show()
        }
    }

    /**
     * حالة الخدمات والصلاحيات بالأندرويد
     */
    @JavascriptInterface
    fun getAndroidStatusJson(): String {
        val hasOverlay = Settings.canDrawOverlays(activity)
        val isLicensed = isVipLicensed()
        val helperActive = prefs.getBoolean("helper_active", prefs.getBoolean("auto_accept", false))
        val isTrackingRunning = isLicensed && (DisplaySyncService.isServiceRunning || helperActive)
        val isOverlayShowing = QuickControlService.isOverlayShowing && isLicensed
        val isAccessibility = activity.isAccessibilityServiceEnabled()
        val isNotificationListener = activity.isNotificationListenerEnabled()
        val shizukuInstalled = ShellInputController.isShizukuInstalled(activity)
        val shizukuRunning = ShellInputController.isShizukuRunning()
        val shizukuAuthorized = ShellInputController.isShizukuAuthorized()
        val shizukuReady = ShellInputController.isShizukuReady()
        val rootAvailable = ShellInputController.isRootBinaryPresent()
        val shizukuEnabled = prefs.getBoolean("shizuku_enabled", false)
        val rootEnabled = prefs.getBoolean("root_mode_enabled", false)
        val activeInputEngine = when {
            shizukuEnabled && shizukuAuthorized -> "shizuku"
            rootEnabled && rootAvailable -> "root"
            else -> "accessibility"
        }
        val lat = DisplaySyncService.currentLatitude
        val lng = DisplaySyncService.currentLongitude

        val json = JSONObject().apply {
            put("isVipLicensed", isLicensed)
            put("isTrackingRunning", isTrackingRunning)
            put("hasOverlayPermission", hasOverlay)
            put("isOverlayShowing", isOverlayShowing)
            put("isAccessibilityEnabled", isAccessibility)
            put("isNotificationListenerEnabled", isNotificationListener)
            put("isShizukuInstalled", shizukuInstalled)
            put("isShizukuRunning", shizukuRunning)
            put("isShizukuAuthorized", shizukuAuthorized)
            put("isShizukuReady", shizukuReady)
            put("isRootAvailable", rootAvailable)
            put("activeInputEngine", activeInputEngine)
            put("currentLatitude", lat ?: JSONObject.NULL)
            put("currentLongitude", lng ?: JSONObject.NULL)
            put("isNativeApp", true)
            put("androidVersion", Build.VERSION.RELEASE)
        }
        return json.toString()
    }

    /**
     * فتح إعدادات إمكانية الوصول في الهاتف لتفعيل Accessibility Service
     */
    @JavascriptInterface
    fun openAccessibilitySettings() {
        activity.runOnUiThread {
            try {
                val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                activity.startActivity(intent)
                Toast.makeText(activity, "يرجى تفعيل (تحسين وضوح النص) من الخدمات المثبتة (وعند ظهور 'إعداد مقيد' اسمح به من معلومات التطبيق)", Toast.LENGTH_LONG).show()
            } catch (e: Exception) {
                try {
                    val fallback = Intent(Settings.ACTION_SETTINGS).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    activity.startActivity(fallback)
                } catch (_: Exception) {
                    Toast.makeText(activity, "تعذر فتح إعدادات إمكانية الوصول: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    /**
     * فتح إعدادات الوصول للإشعارات في الهاتف لتفعيل مستمع الإشعارات الذكي
     */
    @JavascriptInterface
    fun openNotificationListenerSettings() {
        activity.runOnUiThread {
            try {
                val intent = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                activity.startActivity(intent)
                Toast.makeText(activity, "يرجى تفعيل السماح للإشعارات لـ (تحسين وضوح النص / عارض النصوص)", Toast.LENGTH_LONG).show()
            } catch (e: Exception) {
                try {
                    val fallback = Intent(Settings.ACTION_SETTINGS).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    activity.startActivity(fallback)
                } catch (_: Exception) {
                    Toast.makeText(activity, "تعذر فتح إعدادات الإشعارات: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    /**
     * تشغيل أو إيقاف النافذة العائمة فوق التطبيقات
     */
    @JavascriptInterface
    fun toggleFloatingOverlay() {
        activity.runOnUiThread {
            if (!isVipLicensed()) {
                Toast.makeText(activity, "⚠️ الأداة مقفلة: يرجى تفعيل كود VIP ساري أولاً", Toast.LENGTH_SHORT).show()
                return@runOnUiThread
            }
            if (Settings.canDrawOverlays(activity)) {
                if (QuickControlService.isOverlayShowing) {
                    val intent = Intent(activity, QuickControlService::class.java)
                    activity.stopService(intent)
                    Toast.makeText(activity, "تم إغلاق النافذة العائمة", Toast.LENGTH_SHORT).show()
                } else {
                    val intent = Intent(activity, QuickControlService::class.java)
                    activity.startService(intent)
                    Toast.makeText(activity, "تم تفعيل النافذة العائمة بنجاح", Toast.LENGTH_SHORT).show()
                }
                activity.syncStateToWeb()
            } else {
                val intent = Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:${activity.packageName}")
                ).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                activity.startActivity(intent)
                Toast.makeText(activity, "يرجى منح إذن الظهور فوق التطبيقات", Toast.LENGTH_LONG).show()
            }
        }
    }

    /**
     * طلب استثناء توفير الطاقة لضمان بقاء الأداة تعمل بالخلفية
     */
    @JavascriptInterface
    fun requestBatteryOptimization() {
        activity.runOnUiThread {
            activity.requestIgnoreBatteryOptimizations()
        }
    }

    /**
     * إظهار رسالة Toast سريعة في الهاتف
     */
    @JavascriptInterface
    fun showToast(message: String) {
        activity.runOnUiThread {
            Toast.makeText(activity, message, Toast.LENGTH_SHORT).show()
        }
    }

    /**
     * استرجاع معرف الجهاز الفريد لعزل بيانات المندوب
     */
    @JavascriptInterface
    fun getDeviceId(): String {
        return RenderApiClient(activity).deviceId
    }

    /**
     * تعيين أو تخصيص معرف الجهاز يدوياً
     */
    @JavascriptInterface
    fun setDeviceId(newId: String): Boolean {
        if (newId.isNotBlank()) {
            val cleaned = newId.trim().uppercase()
            prefs.edit().putString("device_id", cleaned).apply()
            return true
        }
        return false
    }

    /**
     * استعلام حالة الحماية ومكافحة الهندسة العكسية وProGuard/R8
     */
    @JavascriptInterface
    fun getSecurityStatusJson(): String {
        val isDebugger = AppSecurity.isDebuggerActive(activity)
        val isRooted = AppSecurity.isDeviceRooted()
        val isHooked = AppSecurity.isHookingDetected()
        val isPackageValid = AppSecurity.verifyPackageIntegrity(activity)

        val json = org.json.JSONObject().apply {
            put("r8ObfuscationEnabled", true)
            put("optimizationPasses", 5)
            put("stringObfuscationActive", true)
            put("hmacApiSigningActive", true)
            put("antiDebuggingActive", true)
            put("antiRootActive", true)
            put("antiHookingActive", true)
            put("isDebuggerDetected", isDebugger)
            put("isDeviceRooted", isRooted)
            put("isHookingDetected", isHooked)
            put("isPackageValid", isPackageValid)
            put("securityLevel", "MAXIMUM_R8_PROGUARD_SHIELD")
            put("tamperAlert", isDebugger || isRooted || isHooked || !isPackageValid)
        }
        return json.toString()
    }

    /**
     * فتح محادثة واتساب بشكل مباشر وآمن عبر Intent أندرويد لتفادي خطأ net::ERR_UNKNOWN_URL_SCHEME
     */
    @JavascriptInterface
    fun openWhatsApp(phone: String, message: String): Boolean {
        return try {
            val cleanPhone = phone.replace("+", "").replace(" ", "").trim()
            val encodedMsg = Uri.encode(message)
            val uri = Uri.parse("whatsapp://send?phone=$cleanPhone&text=$encodedMsg")
            val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            activity.startActivity(intent)
            true
        } catch (e: Exception) {
            try {
                val cleanPhone = phone.replace("+", "").replace(" ", "").trim()
                val webUri = Uri.parse("https://wa.me/$cleanPhone?text=${Uri.encode(message)}")
                val intent = Intent(Intent.ACTION_VIEW, webUri).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK
                }
                activity.startActivity(intent)
                true
            } catch (err: Exception) {
                activity.runOnUiThread {
                    Toast.makeText(activity, "يرجى التأكد من تثبيت تطبيق واتساب", Toast.LENGTH_SHORT).show()
                }
                false
            }
        }
    }

    /**
     * فتح أي رابط خارجي (تليجرام أو غيره) عبر Intent أندرويد خارجي
     */
    @JavascriptInterface
    fun openUrl(url: String): Boolean {
        return try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            activity.startActivity(intent)
            true
        } catch (e: Exception) {
            false
        }
    }
}
