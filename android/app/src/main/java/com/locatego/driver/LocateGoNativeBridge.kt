package com.locatego.driver

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.webkit.JavascriptInterface
import android.widget.Toast
import org.json.JSONObject

/**
 * LocateGoNativeBridge
 * جسر التواصل البرمجي التفاعلي ثنائي الاتجاه بين واجهة React/Web وميزات نظام أندرويد الأصيلة.
 * يمكن السائق من التحكم الكامل في إعدادات التطبيق، فحص الصلاحيات، تشغيل وإيقاف الخدمات،
 * واسترجاع الإعدادات وموقع الـ GPS وحالة الخدمة مباشرة من داخل واجهة الويب.
 */
class LocateGoNativeBridge(private val activity: MainActivity) {

    companion object {
        @Volatile
        var lastWebSettingsSaveElapsedMs: Long = 0L
    }

    private val prefs = activity.getSharedPreferences("locate_go_prefs", Context.MODE_PRIVATE)

    /**
     * استرجاع الإعدادات الحالية من الذاكرة المحلية لأندرويد إلى واجهة الويب
     */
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
            val rawSpeed = prefs.getInt("swipe_speed_ms", 350)
            put("swipeSpeedMs", if (rawSpeed < 60) 350 else rawSpeed.coerceIn(60, 850))
            put("tapIntervalMs", prefs.getInt("tap_interval_ms", 10))
            put("enableCustomInterval", prefs.getBoolean("enable_custom_interval", false))
            put("orderCardLanguage", prefs.getString("order_card_language", "ar") ?: "ar")
            put("renderUrl", prefs.getString("render_url", "https://fast-34v4.onrender.com"))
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
            if (json.has("maxDistanceKm")) {
                editor.putFloat("max_distance_km", json.getDouble("maxDistanceKm").toFloat())
            }
            if (json.has("maxPickupDistanceKm")) {
                editor.putFloat("max_pickup_distance_km", json.getDouble("maxPickupDistanceKm").toFloat())
            }
            if (json.has("autoAccept")) {
                editor.putBoolean("auto_accept", json.getBoolean("autoAccept"))
            }
            if (json.has("autoReject")) {
                editor.putBoolean("auto_reject", json.getBoolean("autoReject"))
            }
            if (json.has("testMode")) {
                editor.putBoolean("test_mode", json.getBoolean("testMode"))
            }
            if (json.has("distanceRuleEnabled")) {
                editor.putBoolean("distance_rule_enabled", json.getBoolean("distanceRuleEnabled"))
            }
            if (json.has("soundAlerts")) {
                editor.putBoolean("sound_alerts", json.getBoolean("soundAlerts"))
            }
            if (json.has("minPayoutSar")) {
                editor.putFloat("min_payout_sar", json.getDouble("minPayoutSar").toFloat())
            }
            if (json.has("vibrationFeedback")) {
                editor.putBoolean("vibration_feedback", json.getBoolean("vibrationFeedback"))
            }
            if (json.has("swipeSpeedMs")) {
                editor.putInt("swipe_speed_ms", json.getInt("swipeSpeedMs").coerceIn(60, 850))
            }
            if (json.has("tapIntervalMs")) {
                editor.putInt("tap_interval_ms", json.getInt("tapIntervalMs").coerceIn(5, 1000))
            }
            if (json.has("enableCustomInterval")) {
                editor.putBoolean("enable_custom_interval", json.getBoolean("enableCustomInterval"))
            }
            if (json.has("orderCardLanguage")) {
                editor.putString("order_card_language", json.getString("orderCardLanguage"))
            }
            if (json.has("renderUrl")) {
                val cleanUrl = json.getString("renderUrl").trim()
                editor.putString("render_url", cleanUrl)
            }
            lastWebSettingsSaveElapsedMs = android.os.SystemClock.elapsedRealtime()
            editor.commit()
            LocateGoAccessibilityService.syncFromPreferences(activity)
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
        LocateGoAccessibilityService.syncFromPreferences(activity)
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
                LocateGoAccessibilityService.syncFromPreferences(activity)
                activity.startLocationService()
                if (Settings.canDrawOverlays(activity) && !FloatingOverlayService.isOverlayShowing) {
                    try {
                        activity.startService(Intent(activity, FloatingOverlayService::class.java))
                    } catch (_: Exception) {}
                }
                Toast.makeText(activity, "⚡ تم بدء المراقبة النشطة بنجاح", Toast.LENGTH_SHORT).show()
            } else {
                prefs.edit()
                    .putBoolean("helper_active", false)
                    .commit()
                activity.stopLocationService()
                LocateGoAccessibilityService.syncFromPreferences(activity)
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
            LocateGoAccessibilityService.syncFromPreferences(activity)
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

    private fun detectInstalledVirtualContainer(): String? {
        return try {
            val pm = activity.packageManager
            val candidates = listOf(
                "com.vphonegaga.titan",
                "com.vphonegaga.app",
                "com.vphoneos.android",
                "com.vphoneos.app",
                "com.vmos.pro",
                "com.x8zs.sandbox",
                "com.f1player"
            )
            candidates.firstOrNull { pkg ->
                try {
                    pm.getPackageInfo(pkg, 0)
                    true
                } catch (_: Exception) {
                    false
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun isRunningInsideVirtualRom(): Boolean {
        return try {
            val combined = listOf(
                Build.FINGERPRINT,
                Build.MODEL,
                Build.MANUFACTURER,
                Build.BRAND,
                Build.PRODUCT,
                Build.DEVICE,
                Build.HARDWARE,
                Build.HOST,
                Build.DISPLAY
            ).joinToString(" ").lowercase()
            combined.contains("vphone") ||
                combined.contains("titan") ||
                combined.contains("vmos") ||
                combined.contains("x8sandbox") ||
                combined.contains("virtual") ||
                combined.contains("goldfish") ||
                combined.contains("ranchu")
        } catch (_: Exception) {
            false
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
        val isTrackingRunning = isLicensed && (LocationTrackingService.isServiceRunning || helperActive)
        val isOverlayShowing = FloatingOverlayService.isOverlayShowing && isLicensed
        val isAccessibility = activity.isAccessibilityServiceEnabled()
        val lat = LocationTrackingService.currentLatitude
        val lng = LocationTrackingService.currentLongitude

        val now = System.currentTimeMillis()
        val seenContainerPkg = LocateGoAccessibilityService.lastVirtualContainerPkg
        val containerRecentlySeen = seenContainerPkg.isNotBlank() &&
            (now - LocateGoAccessibilityService.lastVirtualContainerSeenMs) < 120_000L
        val containerReadable = containerRecentlySeen &&
            LocateGoAccessibilityService.lastVirtualContainerHasReadableNodes &&
            (now - LocateGoAccessibilityService.lastVirtualContainerReadableMs) < 120_000L
        val installedContainerPkg = detectInstalledVirtualContainer()
        val isInsideVirtual = isRunningInsideVirtualRom()

        val supportsAutoOcr = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
        val useAutoOcr = supportsAutoOcr && !ScreenOcrCaptureService.isCapturing
        val autoOcrEnabled = prefs.getBoolean("auto_ocr_enabled", true)
        val unifiedOcrRunning = if (useAutoOcr) {
            isLicensed && isAccessibility && autoOcrEnabled && LocateGoAccessibilityService.autoOcrActive
        } else {
            ScreenOcrCaptureService.isCapturing
        }
        val unifiedOcrStatus = if (useAutoOcr) {
            when {
                !isAccessibility -> "needs_accessibility"
                !autoOcrEnabled -> "stopped"
                else -> LocateGoAccessibilityService.autoOcrStatus
            }
        } else {
            ScreenOcrCaptureService.lastScanStatus
        }
        val unifiedOcrSummary = if (useAutoOcr) {
            LocateGoAccessibilityService.autoOcrLastSummary
        } else {
            ScreenOcrCaptureService.lastDetectedSummary
        }
        val unifiedOcrError = if (useAutoOcr) {
            LocateGoAccessibilityService.autoOcrLastError
        } else {
            ScreenOcrCaptureService.lastErrorMessage
        }

        val json = JSONObject().apply {
            put("isVipLicensed", isLicensed)
            put("isTrackingRunning", isTrackingRunning)
            put("hasOverlayPermission", hasOverlay)
            put("isOverlayShowing", isOverlayShowing)
            put("isAccessibilityEnabled", isAccessibility)
            put("currentLatitude", lat ?: JSONObject.NULL)
            put("currentLongitude", lng ?: JSONObject.NULL)
            put("isNativeApp", true)
            put("androidVersion", Build.VERSION.RELEASE)
            put("isRunningInsideVirtual", isInsideVirtual)
            put("virtualContainerInstalled", installedContainerPkg != null)
            put("virtualContainerPackage", seenContainerPkg.ifBlank { installedContainerPkg ?: "" })
            put("virtualContainerDetected", containerRecentlySeen)
            put("virtualContainerCanReadNodes", containerReadable)
            put("ocrMode", if (supportsAutoOcr) "accessibility_auto" else "media_projection")
            put("autoOcrEnabled", autoOcrEnabled)
            put("isScreenOcrRunning", unifiedOcrRunning)
            put("screenOcrStatus", unifiedOcrStatus)
            put("screenOcrLastSummary", unifiedOcrSummary)
            put("screenOcrLastError", unifiedOcrError)
        }
        return json.toString()
    }

    /**
     * تشغيل أو إيقاف قراءة الشاشة (OCR) لـ VPhoneOS:
     * على أندرويد 11+ يتم تفعيل/إيقاف المحرك التلقائي المدمج في إمكانية الوصول بدون أي نافذة إذن
     * ويستأنف وحده بعد قفل/فتح الشاشة دون أي تدخل يدوي.
     */
    @JavascriptInterface
    fun toggleScreenOcr() {
        activity.runOnUiThread {
            if (!isVipLicensed()) {
                Toast.makeText(activity, "⚠️ الأداة مقفلة: يرجى تفعيل كود VIP ساري أولاً", Toast.LENGTH_SHORT).show()
                return@runOnUiThread
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                if (ScreenOcrCaptureService.isCapturing) {
                    activity.stopScreenOcr()
                }
                if (!activity.isAccessibilityServiceEnabled()) {
                    Toast.makeText(activity, "فعّل خدمة إمكانية الوصول مرة واحدة وستعمل القراءة التلقائية بعد القفل بدون تدخل", Toast.LENGTH_LONG).show()
                    openAccessibilitySettings()
                    return@runOnUiThread
                }
                val currentlyEnabled = prefs.getBoolean("auto_ocr_enabled", true)
                val next = !currentlyEnabled
                prefs.edit().putBoolean("auto_ocr_enabled", next).commit()
                LocateGoAccessibilityService.syncFromPreferences(activity)
                Toast.makeText(
                    activity,
                    if (next) "تم تفعيل القراءة التلقائية (تستأنف وحدها بعد فتح الشاشة)" else "تم إيقاف القراءة التلقائية",
                    Toast.LENGTH_SHORT
                ).show()
                activity.syncStateToWeb()
            } else {
                if (ScreenOcrCaptureService.isCapturing) {
                    activity.stopScreenOcr()
                    Toast.makeText(activity, "تم إيقاف قراءة الشاشة (OCR)", Toast.LENGTH_SHORT).show()
                } else {
                    activity.requestStartScreenOcr()
                }
            }
        }
    }

    @JavascriptInterface
    fun startScreenOcr() {
        activity.runOnUiThread {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                prefs.edit().putBoolean("auto_ocr_enabled", true).commit()
                LocateGoAccessibilityService.syncFromPreferences(activity)
                if (!activity.isAccessibilityServiceEnabled()) {
                    openAccessibilitySettings()
                }
                activity.syncStateToWeb()
            } else if (!ScreenOcrCaptureService.isCapturing) {
                activity.requestStartScreenOcr()
            }
        }
    }

    @JavascriptInterface
    fun stopScreenOcr() {
        activity.runOnUiThread {
            prefs.edit().putBoolean("auto_ocr_enabled", false).commit()
            LocateGoAccessibilityService.syncFromPreferences(activity)
            activity.stopScreenOcr()
            Toast.makeText(activity, "تم إيقاف قراءة الشاشة (OCR)", Toast.LENGTH_SHORT).show()
            activity.syncStateToWeb()
        }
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
                Toast.makeText(activity, "يرجى تفعيل Locate Go من الخدمات المثبتة (وعند ظهور 'إعداد مقيد' اسمح به من معلومات التطبيق)", Toast.LENGTH_LONG).show()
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
                if (FloatingOverlayService.isOverlayShowing) {
                    val intent = Intent(activity, FloatingOverlayService::class.java)
                    activity.stopService(intent)
                    Toast.makeText(activity, "تم إغلاق النافذة العائمة", Toast.LENGTH_SHORT).show()
                } else {
                    val intent = Intent(activity, FloatingOverlayService::class.java)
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
