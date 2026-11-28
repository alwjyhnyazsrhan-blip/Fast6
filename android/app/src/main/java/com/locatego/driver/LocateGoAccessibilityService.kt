package com.locatego.driver

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Path
import android.graphics.Rect
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.*
import java.util.concurrent.ConcurrentHashMap
import java.util.regex.Pattern

/**
 * LocateGoAccessibilityService
 * محرك الرصد الخارق والنقر الفوري بدون أي تأخير (Zero-Delay Ultra-Fast Auto-Accept Engine).
 *
 * المواصفات الفنية للسرعة القصوى:
 * 1. NotificationTimeout = 0ms: إلغاء كلي لأي تأخير أو كبح على مستوى نظام تشغيل أندرويد.
 * 2. In-Memory Volatile Settings: قراءة إعدادات المسافة والقبول من الذاكرة الحية (0ns) دون الوصول للقرص.
 * 3. Single-Pass O(N) Scan: فحص الشاشة واستخراج مسافة العميل واصطياد زر القبول في دورة مسح واحدة فائقة السرعة.
 * 4. Zero-Delay Hardware Tap: تنفيذ النقر المزدوج (ACTION_CLICK + Gesture Tap 1ms) في أجزاء من الثانية فور ظهور العنصر.
 * 5. معيار القبول الصارم: مسافة العميل / الوجهة <= الحد الأقصى (مثلاً 2 كم) مع فتح مسافة المطعم دون أي قيد.
 * 6. إلغاء أي تأخيرات أو Timeouts: تحويل جميع عمليات التوثيق، الصوت، والاهتزاز إلى مسارات خلفية غير معطلة (Dispatchers.IO).
 */
class LocateGoAccessibilityService : AccessibilityService() {

    companion object {
        // مصفوفة حزم تطبيقات التوصيل المستهدفة
        val TARGET_PACKAGES = setOf(
            "sa.lg.android.locate",
            "sa.lg.android.locatcc",
            "sa.lg.android.locati",
            "sa.lg.android.locatm",
            "sa.lg.android.locatg",
            "sa.lg.android.locatf",
            "Sa.lg.android.locate",
            "Sa.lg.android.locati",
            "Sa.lg.android.locatf"
        )

        fun isTargetPackage(pkg: String?): Boolean {
            if (pkg.isNullOrBlank()) return false
            val p = pkg.trim().lowercase()
            // 🛡️ استبعاد قطعي وشامل لتطبيق واتساب وواتساب الأعمال وتطبيقات الدردشة: ممنوع مراقبتها أو السحب أو النقر عليها
            if (p.contains("whatsapp") || p.contains("com.whatsapp") || p == "com.whatsapp.w4b" || p.contains("telegram")) return false
            // استثناء نظام أندرويد ولوحات المفاتيح وتطبيقنا المساعد
            if (p == "com.locatego.driver" || p.contains("android.systemui") || p.contains("inputmethod") || p.contains("launcher")) return false
            return TARGET_PACKAGES.any { p.contains(it.lowercase()) } ||
                    p.contains("locate") ||
                    p.contains("locat") ||
                    p.contains("jahez") ||
                    p.contains("saned") ||
                    p.contains("hunger") ||
                    p.contains("mrsool") ||
                    p.contains("toyou") ||
                    p.contains("ninja") ||
                    p.contains("chefz") ||
                    p.contains("driver") ||
                    p.contains("courier") ||
                    p.contains("delivery") ||
                    p.contains("captain") ||
                    p.contains("rider") ||
                    p.contains("order") ||
                    p.contains("shgardi") ||
                    p.contains("barq") ||
                    p.contains("keta") ||
                    p.contains("careem") ||
                    p.contains("lugmety")
        }

        // قائمة الكلمات والنصوص الواجب تجاهلها
        private val IGNORED_NAV_TEXTS = setOf(
            "الرئيسية", "حسابي", "الملف الشخصي", "الإعدادات", "المحفظة", "الدعم", "مساعدة",
            "المساعدة", "تسجيل الخروج", "تسجيل خروج", "خروج", "الأرشيف", "السجل", "الإشعارات",
            "شروط الاستخدام", "سياسة الخصوصية", "حول التطبيق", "تحديث التطبيق", "تقييم",
            "المظهر", "اللغة", "الوضع الليلي", "حفظ", "إغلاق", "رجوع", "تخطي", "موافق",
            "إلغاء", "تأكيد الهاتف", "رمز التحقق", "التفاصيل", "عرض التفاصيل", "التالي", "السابق",
            "home", "profile", "settings", "wallet", "support", "help", "logout", "history",
            "notifications", "about", "close", "back", "cancel", "menu", "next", "skip"
        )

        // كلمات أشرطة وأزرار القبول المستهدفة بالكامل (أشرطة السحب + الأزرار المباشرة)
        private val ACCEPT_SLIDER_KEYWORDS = listOf(
            "اسحب لقبول الطلب", "اسحب للموافقة", "اسحب لتأكيد الطلب", "اسحب لتأكيد", "اسحب للقبول",
            "اسحب للموافقه", "اسحب للتاكيد", "اسحب", "سحب للقبول", "سحب لقبول الطلب", "سحب للموافقة",
            "slide to accept", "swipe to accept", "slide_to_accept", "swipe_to_accept", "drag to accept"
        )

        // كلمات أزرار القبول المباشرة (Instant Accept Buttons)
        private val ACCEPT_DIRECT_BUTTON_KEYWORDS = listOf(
            "قبول الطلب", "قبول", "موافقة", "الموافقة", "تأكيد الطلب", "تأكيد", "استلام الطلب",
            "استلام", "موافق", "وافق", "إسناد", "accept order", "accept", "confirm order", "confirm", "take order"
        )

        // جميع كلمات القبول المدمجة للرصد السريع
        private val ALL_ACCEPT_KEYWORDS = ACCEPT_SLIDER_KEYWORDS + ACCEPT_DIRECT_BUTTON_KEYWORDS

        // كلمات وأزرار القبول لاستبعادها عند استخراج اسم المتجر
        private val ACCEPT_BUTTON_KEYWORDS = ALL_ACCEPT_KEYWORDS

        // معرّفات عناصر أشرطة وأزرار القبول المحتملة في الواجهات البرمجية
        private val ACCEPT_VIEW_IDS = listOf(
            "slide_to_accept", "swipe_to_accept", "slider", "swipe_btn", "swipe_view", "drag_to_accept",
            "btn_swipe", "swipe_button", "slider_button", "swipe_layout", "order_swipe",
            "btn_accept", "accept", "accept_order", "btnaccept", "btn_confirm",
            "order_accept", "take_order", "button_accept", "action_accept", "btn_take",
            "accept_layout", "button_order_accept", "accept_btn"
        )

        // تخزين الإعدادات في الذاكرة الحية المشتركة (0ns) لتحديثها لحظياً فور الحفظ من LocateGoNativeBridge
        @Volatile var liveIsVipLicensed: Boolean = false
        @Volatile var liveMaxAllowedKm: Double = 3.0
        @Volatile var liveMaxPickupKm: Double = 1.5
        @Volatile var liveMinPayoutSar: Double = 0.0
        @Volatile var liveAutoAccept: Boolean = true
        @Volatile var liveSoundAlerts: Boolean = true
        @Volatile var liveSwipeSpeedMs: Long = 90L
        @Volatile var liveTapIntervalMs: Long = 10L
        @Volatile var liveEnableCustomInterval: Boolean = false
        @Volatile var liveOrderCardLanguage: String = "ar"

        fun syncFromPreferences(context: Context) {
            try {
                val prefs = context.getSharedPreferences("locate_go_prefs", Context.MODE_PRIVATE)
                liveIsVipLicensed = prefs.getBoolean("is_vip_licensed", false)
                liveMaxAllowedKm = prefs.getFloat("max_distance_km", 3.0f).toDouble()
                liveMaxPickupKm = prefs.getFloat("max_pickup_distance_km", 1.5f).toDouble()
                liveMinPayoutSar = prefs.getFloat("min_payout_sar", 0.0f).toDouble()
                liveAutoAccept = prefs.getBoolean("auto_accept", true)
                liveSoundAlerts = prefs.getBoolean("sound_alerts", true)
                val savedSpeed = prefs.getInt("swipe_speed_ms", 90)
                liveSwipeSpeedMs = (if (savedSpeed < 50) 90 else savedSpeed).toLong().coerceIn(50L, 500L)
                liveTapIntervalMs = prefs.getInt("tap_interval_ms", 10).toLong()
                liveEnableCustomInterval = prefs.getBoolean("enable_custom_interval", false)
                liveOrderCardLanguage = prefs.getString("order_card_language", "ar") ?: "ar"
            } catch (_: Exception) {}
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var renderClient: RenderApiClient
    private var sharedPrefsListener: SharedPreferences.OnSharedPreferenceChangeListener? = null
    private val POST_ACCEPT_COOLDOWN_MS = 5_000L
    @Volatile private var isBatchGestureRunning: Boolean = false
    @Volatile private var pendingRescanAfterBatch: Boolean = false
    @Volatile private var pendingRescanPackage: String = ""
    @Volatile private var postAcceptCooldownUntilMs: Long = 0L
    @Volatile private var cooldownResumePackage: String = ""
    private var cooldownRescanJob: Job? = null
    private val packageLearnedRtl = ConcurrentHashMap<String, Boolean>()

    // تعابير نمطية مستهدفة بدقة عالية تدعم صيغتي: "المتجر 2.0 كم" وأيضاً "2.0 كم المتجر"
    private val pickupDistancePattern = Pattern.compile(
        "(?:(?:مسافة\\s*(?:المتجر|المطعم|الاستلام)|المتجر\\s*يبعد|المطعم\\s*يبعد|مسافة\\s*الاستلام|الاستلام|المطعم|المتجر|pickup|store)\\s*[:]?\\s*(\\d+(?:[.,]\\d+)?)\\s*(?:كم|كيلو|km|k\\.m)|(\\d+(?:[.,]\\d+)?)\\s*(?:كم|كيلو|km|k\\.m)\\s*[:]?\\s*(?:المتجر|المطعم|الاستلام|pickup|store))",
        Pattern.CASE_INSENSITIVE or Pattern.UNICODE_CASE
    )

    private val deliveryDistancePattern = Pattern.compile(
        "(?:(?:مسافة\\s*(?:العميل|التوصيل|الوجهة)|العميل\\s*يبعد|مسافة\\s*التوصيل|التوصيل|العميل|الوجهة|delivery|dropoff|customer)\\s*[:]?\\s*(\\d+(?:[.,]\\d+)?)\\s*(?:كم|كيلو|km|k\\.m)|(\\d+(?:[.,]\\d+)?)\\s*(?:كم|كيلو|km|k\\.m)\\s*[:]?\\s*(?:العميل|التوصيل|الوجهة|delivery|dropoff|customer))",
        Pattern.CASE_INSENSITIVE or Pattern.UNICODE_CASE
    )

    private val generalDistancePattern = Pattern.compile(
        "(?:المسافة\\s*الإجمالية|إجمالي\\s*المسافة|المسافة\\s*الكلية|المسافة|يبعد|تبعد|distance|total)?\\s*[:]?\\s*(\\d+(?:[.,]\\d+)?)\\s*(?:كم|كيلو|km|k\\.m)",
        Pattern.CASE_INSENSITIVE or Pattern.UNICODE_CASE
    )

    private val payoutPattern = Pattern.compile(
        "(?:الأجر|المبلغ|السعر|قيمة\\s*التوصيل|الربح|الأرباح|fee|sar|payout)?\\s*[:]?\\s*(\\d+(?:[.,]\\d+)?)\\s*(?:ر\\.س|ريال|sar|SAR|ر\\.\\s*س)",
        Pattern.CASE_INSENSITIVE or Pattern.UNICODE_CASE
    )

    private val orderIdPattern = Pattern.compile(
        "(?:رقم\\s*الطلب|الطلب\\s*رقم|طلب\\s*#|Order\\s*#?|ID\\s*[:#]?|#)\\s*([A-Za-z0-9\\-_]{3,15})",
        Pattern.CASE_INSENSITIVE or Pattern.UNICODE_CASE
    )

    private val districtPattern = Pattern.compile(
        "(?:التوصيل\\s*إلى|الوجهة|العميل|حي|district)?\\s*[:]?\\s*(حي\\s+[\\u0600-\\u06FF]+(?:\\s+[\\u0600-\\u06FF]+)?)",
        Pattern.CASE_INSENSITIVE or Pattern.UNICODE_CASE
    )

    private val kmPattern = Pattern.compile(
        "(\\d+(?:[.,]\\d+)?)\\s*(?:كم|كيلو|km|k\\.m)",
        Pattern.CASE_INSENSITIVE or Pattern.UNICODE_CASE
    )
    private val meterPattern = Pattern.compile(
        "(?<![:\\d.])(\\d{2,4})\\s*(?:متر|امتار|أمتار|meters?|meter|m|م)(?=$|[\\s\\)\\]،,.])",
        Pattern.CASE_INSENSITIVE or Pattern.UNICODE_CASE
    )
    private val bidiStripRegex = Regex("[\\u200E\\u200F\\u202A-\\u202E\\u2066-\\u2069]")

    private var cachedDisplayRefreshHz: Float = 60f
    private var currentForegroundPackage = ""
    private val processedOrdersCache = ConcurrentHashMap<String, Long>()
    private val failedSwipeBackoffCache = ConcurrentHashMap<String, Long>()

    private fun getRealScreenSize(): Pair<Float, Float> {
        return try {
            val wm = getSystemService(Context.WINDOW_SERVICE) as? android.view.WindowManager
            if (wm != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val b = wm.maximumWindowMetrics.bounds
                if (b.width() > 0 && b.height() > 0) {
                    return b.width().toFloat() to b.height().toFloat()
                }
            }
            @Suppress("DEPRECATION")
            val display = wm?.defaultDisplay
            if (display != null) {
                val realMetrics = android.util.DisplayMetrics()
                @Suppress("DEPRECATION")
                display.getRealMetrics(realMetrics)
                if (realMetrics.widthPixels > 0 && realMetrics.heightPixels > 0) {
                    return realMetrics.widthPixels.toFloat() to realMetrics.heightPixels.toFloat()
                }
            }
            val dm = resources.displayMetrics
            dm.widthPixels.toFloat() to dm.heightPixels.toFloat()
        } catch (_: Exception) {
            val dm = resources.displayMetrics
            dm.widthPixels.toFloat() to dm.heightPixels.toFloat()
        }
    }

    private fun dpPx(dp: Float): Float {
        return dp * resources.displayMetrics.density.coerceIn(1.0f, 5.0f)
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        renderClient = RenderApiClient(this)
        cachedDisplayRefreshHz = try {
            val dm = getSystemService(Context.DISPLAY_SERVICE) as? android.hardware.display.DisplayManager
            dm?.getDisplay(android.view.Display.DEFAULT_DISPLAY)?.refreshRate ?: 60f
        } catch (_: Exception) {
            60f
        }.coerceIn(30f, 240f)

        // 1. تهيئة خدمة Accessibility بأقصى سرعة ممكنة بدون أي تأخير مع الحفاظ على خصائص النظام لجميع الأجهزة
        try {
            val info = serviceInfo
            if (info != null) {
                info.notificationTimeout = 0L
                info.eventTypes = AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED or
                        AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or
                        AccessibilityEvent.TYPE_WINDOWS_CHANGED
                info.feedbackType = AccessibilityServiceInfo.FEEDBACK_GENERIC
                info.flags = info.flags or
                        AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
                        AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS or
                        AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS
                serviceInfo = info
            }
        } catch (_: Exception) {}

        // 2. تفعيل ذاكرة الإعدادات الفورية
        initLiveSettingsCache()

        Log.i("LocateGoService", "⚡⚡ ULTRA ZERO-DELAY Auto-Accept Engine ACTIVATED (${cachedDisplayRefreshHz}Hz • Timeout=0ms).")
    }

    private fun initLiveSettingsCache() {
        syncFromPreferences(this)
        val prefs = getSharedPreferences("locate_go_prefs", Context.MODE_PRIVATE)

        sharedPrefsListener = SharedPreferences.OnSharedPreferenceChangeListener { sp, key ->
            when (key) {
                "is_vip_licensed" -> liveIsVipLicensed = sp.getBoolean("is_vip_licensed", false)
                "max_distance_km" -> liveMaxAllowedKm = sp.getFloat("max_distance_km", 3.0f).toDouble()
                "max_pickup_distance_km" -> liveMaxPickupKm = sp.getFloat("max_pickup_distance_km", 1.5f).toDouble()
                "min_payout_sar" -> liveMinPayoutSar = sp.getFloat("min_payout_sar", 0.0f).toDouble()
                "auto_accept" -> {
                    liveAutoAccept = sp.getBoolean("auto_accept", true)
                    if (!liveAutoAccept) {
                        postAcceptCooldownUntilMs = 0L
                        cooldownRescanJob?.cancel()
                    }
                }
                "sound_alerts" -> liveSoundAlerts = sp.getBoolean("sound_alerts", true)
                "swipe_speed_ms" -> {
                    val updated = sp.getInt("swipe_speed_ms", 90)
                    liveSwipeSpeedMs = (if (updated < 50) 90 else updated).toLong().coerceIn(50L, 500L)
                }
                "tap_interval_ms" -> liveTapIntervalMs = sp.getInt("tap_interval_ms", 10).toLong()
                "enable_custom_interval" -> liveEnableCustomInterval = sp.getBoolean("enable_custom_interval", false)
                "order_card_language" -> liveOrderCardLanguage = sp.getString("order_card_language", "ar") ?: "ar"
            }
        }
        prefs.registerOnSharedPreferenceChangeListener(sharedPrefsListener)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return

        // فحص صارم وسريع لحالة ترخيص VIP من الذاكرة الحية في 0 نانو ثانية دون إبطاء الواجهة
        if (!liveIsVipLicensed) return

        // فحص سريع: إذا كان القبول التلقائي مغلقاً في الذاكرة الحية نخرج فوراً
        if (!liveAutoAccept) return

        val packageName: String = event.packageName?.toString() ?: ""
        val lowerPkg = packageName.trim().lowercase()

        // 🛡️ حظر قطعي لتطبيق واتساب: ممنوع منعاً باتاً مراقبة شاشة الواتساب أو فحص نصوصها أو السحب أو النقر عليها نهائياً
        if (lowerPkg.contains("whatsapp") || lowerPkg == "com.whatsapp" || lowerPkg == "com.whatsapp.w4b" || lowerPkg.contains("telegram")) {
            return
        }

        if (!isTargetPackage(packageName)) {
            return
        }

        currentForegroundPackage = packageName

        val type = event.eventType
        if (type != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED &&
            type != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            type != AccessibilityEvent.TYPE_WINDOWS_CHANGED) return

        val activeRoot = rootInActiveWindow?.takeIf { r ->
            val rPkg = r.packageName?.toString() ?: ""
            rPkg.equals(packageName, ignoreCase = true) || isTargetPackage(rPkg)
        }
        val windowRoots = findPackageWindowRoots(packageName)
        val root = activeRoot ?: windowRoots.firstOrNull() ?: event.source ?: return
        inspectScreenForOrderOffer(root, packageName, windowRoots)
    }

    private fun findPackageWindowRoots(targetPackage: String): List<AccessibilityNodeInfo> {
        return try {
            val allWindows = windows ?: return emptyList()
            val roots = mutableListOf<AccessibilityNodeInfo>()
            for (w in allWindows) {
                val r = w.root ?: continue
                val pkg = r.packageName?.toString() ?: ""
                if (pkg.equals(targetPackage, ignoreCase = true) || isTargetPackage(pkg)) {
                    roots.add(r)
                }
            }
            roots
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun findPackageWindowRoot(targetPackage: String): AccessibilityNodeInfo? {
        return findPackageWindowRoots(targetPackage).firstOrNull()
    }

    private data class AcceptCandidate(
        val node: AccessibilityNodeInfo,
        val bounds: Rect,
        val isSlider: Boolean
    )

    /**
     * نتيجة المسح الفوري الأحادي للشاشة
     */
    private data class FastScanResult(
        val texts: MutableList<String> = mutableListOf(),
        val positionedTexts: MutableList<Pair<Int, String>> = mutableListOf(),
        val acceptCandidates: MutableList<AcceptCandidate> = mutableListOf(),
        val positionedDistances: MutableList<Triple<Int, Int, Double>> = mutableListOf(),
        var driverAnchorX: Int? = null,
        var driverAnchorY: Int? = null,
        var storeAnchorX: Int? = null,
        var storeAnchorY: Int? = null,
        val driverAnchors: MutableList<Pair<Int, Int>> = mutableListOf(),
        val storeAnchors: MutableList<Pair<Int, Int>> = mutableListOf(),
        var directDeliveryKm: Double? = null,
        var directPickupKm: Double? = null,
        var directPayoutSar: Double? = null
    )

    private data class EvaluatedOrderCard(
        val candidate: AcceptCandidate?,
        val dedupKey: String,
        val isMatching: Boolean,
        val rejectReason: String?,
        val storeName: String,
        val customerDistrict: String?,
        val orderId: String?,
        val payoutSar: Double,
        val evalDeliveryKm: Double?,
        val evalPickupKm: Double?,
        val targetEvaluationDistanceKm: Double
    )

    private fun evaluateTextsAgainstRules(
        texts: List<String>,
        directDeliveryKm: Double?,
        directPickupKm: Double?,
        directPayoutSar: Double?,
        candidate: AcceptCandidate?
    ): EvaluatedOrderCard {
        val joinedContent = texts.joinToString(" ")
        val maxAllowedDelivery = liveMaxAllowedKm
        val maxAllowedPickup = liveMaxPickupKm

        val allDists = extractAllDistancesFromTexts(texts)

        var deliveryDistKm: Double? = directDeliveryKm
        var pickupDistKm: Double? = directPickupKm

        if (allDists.size >= 2) {
            val sortedDists = allDists.sorted()
            if (pickupDistKm == null) {
                pickupDistKm = sortedDists.first()
            }
            if (deliveryDistKm == null) {
                deliveryDistKm = if (sortedDists.size > 2 && sortedDists.last() > (sortedDists[0] + sortedDists[1]) * 0.9) {
                    sortedDists[sortedDists.size - 2]
                } else {
                    sortedDists.last()
                }
            }
        } else if (allDists.size == 1) {
            val singleDist = allDists[0]
            val hasStoreContext = joinedContent.contains("متجر") || joinedContent.contains("مطعم") || joinedContent.contains("موقعك")
            val hasCustomerContext = joinedContent.contains("عميل") || joinedContent.contains("زبون") || joinedContent.contains("توصيل") || joinedContent.contains("وجهة")

            if (hasCustomerContext && !hasStoreContext) {
                deliveryDistKm = singleDist
            } else if (hasStoreContext && !hasCustomerContext) {
                pickupDistKm = singleDist
            } else {
                deliveryDistKm = singleDist
            }
        }

        val targetEvaluationDistanceKm = deliveryDistKm ?: pickupDistKm ?: allDists.firstOrNull() ?: 1.0

        var payoutSar = directPayoutSar ?: 18.0
        if (directPayoutSar == null) {
            val payoutMatcher = payoutPattern.matcher(joinedContent)
            if (payoutMatcher.find()) {
                payoutMatcher.group(1)?.replace(',', '.')?.toDoubleOrNull()?.let { payoutSar = it }
            }
        }

        var extractedOrderId: String? = null
        val idMatcher = orderIdPattern.matcher(joinedContent)
        if (idMatcher.find()) {
            extractedOrderId = idMatcher.group(1)
        }

        val storeName = extractStoreName(texts)
        val customerDistrict = extractCustomerDistrict(joinedContent, texts)
        val yBucket = (candidate?.bounds?.centerY() ?: 0) / 35
        val dedupKey = "${extractedOrderId ?: ""}|y$yBucket|$targetEvaluationDistanceKm|$pickupDistKm|$storeName|${joinedContent.hashCode()}"

        val hasAnyDistance = allDists.isNotEmpty() || deliveryDistKm != null || pickupDistKm != null

        val evalDeliveryKm = deliveryDistKm ?: allDists.maxOrNull()
        val evalPickupKm = pickupDistKm ?: (if (allDists.size >= 2) allDists.minOrNull() else null)

        val isDeliveryWithinLimit = evalDeliveryKm != null && evalDeliveryKm <= maxAllowedDelivery
        val isPickupWithinLimit = evalPickupKm == null || evalPickupKm <= maxAllowedPickup
        val isOrderMatching = hasAnyDistance && isDeliveryWithinLimit && isPickupWithinLimit

        val rejectReason = if (isOrderMatching) null else when {
            !hasAnyDistance -> "لم يتم العثور على مسافة رقمية واضحة في العرض"
            !isDeliveryWithinLimit -> "مسافة العميل ($evalDeliveryKm كم) تتجاوز الحد الأقصى ($maxAllowedDelivery كم)"
            !isPickupWithinLimit -> "مسافة المطعم ($evalPickupKm كم) تتجاوز الحد الأقصى ($maxAllowedPickup كم)"
            else -> "معطل أو خارج النطاق المحدد"
        }

        return EvaluatedOrderCard(
            candidate = candidate,
            dedupKey = dedupKey,
            isMatching = isOrderMatching,
            rejectReason = rejectReason,
            storeName = storeName,
            customerDistrict = customerDistrict,
            orderId = extractedOrderId,
            payoutSar = payoutSar,
            evalDeliveryKm = evalDeliveryKm,
            evalPickupKm = evalPickupKm,
            targetEvaluationDistanceKm = targetEvaluationDistanceKm
        )
    }

    /**
     * عزل حاوية كل بطاقة طلب على حدة والتأكد من أنها تحتوي مسافة واحدة تخص هذه البطاقة فقط ولا تضم بطاقة أخرى
     */
    private fun scanIsolatedOrderCardRoot(
        candidate: AcceptCandidate,
        allCandidates: List<AcceptCandidate>,
        scanResult: FastScanResult,
        displayHeight: Int
    ): FastScanResult? {
        var current: AccessibilityNodeInfo? = candidate.node.parent
        var bestCardNode: AccessibilityNodeInfo? = null
        val maxCardHeight = (displayHeight * 0.72f).toInt()

        while (current != null) {
            val className = current.className?.toString()?.lowercase() ?: ""
            if (className.contains("recyclerview") ||
                className.contains("listview") ||
                className.contains("scrollview") ||
                className.contains("gridview") ||
                className.contains("viewpager")
            ) {
                break
            }

            val cBounds = Rect()
            current.getBoundsInScreen(cBounds)
            if (cBounds.height() > maxCardHeight) {
                break
            }

            val containsOtherCandidate = allCandidates.any { other ->
                other !== candidate && cBounds.contains(other.bounds.centerX(), other.bounds.centerY())
            }
            if (containsOtherCandidate) {
                break
            }

            // فحص O(1) في الذاكرة بدلاً من إعادة مسح الشجرة في كل مستوى
            val driverAnchorsInside = scanResult.driverAnchors.count { (_, y) -> y in cBounds.top..cBounds.bottom }
            val storeAnchorsInside = scanResult.storeAnchors.count { (_, y) -> y in cBounds.top..cBounds.bottom }
            if (driverAnchorsInside > 1 || storeAnchorsInside > 1) {
                break
            }

            if (cBounds.height() >= candidate.bounds.height() + 60) {
                bestCardNode = current
            }
            current = current.parent
        }

        val targetNode = bestCardNode ?: return null
        val probeScan = FastScanResult()
        fastSinglePassTraversal(targetNode, probeScan, displayHeight, collectButtons = false)
        if (probeScan.driverAnchors.size > 1 || probeScan.storeAnchors.size > 1) {
            return null
        }
        if (extractAllDistancesFromTexts(probeScan.texts).isEmpty()) {
            return null
        }
        resolveSpatialRowDistances(probeScan)
        return probeScan
    }

    /**
     * عزل نصوص ومسافات البطاقة مكانياً حسب موقع شريط السحب الفعلي (أعلى الشريط هو محتوى البطاقة دائماً)
     */
    private fun evaluateCandidateByYBand(
        cand: AcceptCandidate,
        idx: Int,
        candidates: List<AcceptCandidate>,
        scanResult: FastScanResult,
        displayHeight: Int
    ): EvaluatedOrderCard {
        val prevBottom = if (idx > 0) candidates[idx - 1].bounds.bottom + 4 else 0
        var bandTop = prevBottom
        val bandBottom = (cand.bounds.bottom + 24).coerceAtMost(displayHeight)

        // إذا رُصد شريط واحد فقط رغم وجود أكثر من بطاقة طلب في الشاشة، نقصر النطاق على البطاقة الأقرب فوق هذا الشريط
        if (candidates.size == 1) {
            val anchorsAbove = (scanResult.storeAnchors + scanResult.driverAnchors)
                .map { it.second }
                .filter { it in 0..cand.bounds.top }
                .sorted()
            if (anchorsAbove.size >= 2) {
                // اختيار البطاقة صاحبة الصف الأقرب مباشرة أعلى شريط السحب
                val targetAnchorY = anchorsAbove.last()
                val anchorGapPx = dpPx(50f).toInt()
                val anchorOffsetPx = dpPx(32f).toInt()
                val earlierAnchorY = anchorsAbove.lastOrNull { kotlin.math.abs(targetAnchorY - it) > anchorGapPx }
                if (earlierAnchorY != null) {
                    bandTop = maxOf(bandTop, earlierAnchorY + anchorOffsetPx)
                }
            }
        }

        val bandTextsPrimary = scanResult.positionedTexts
            .filter { (y, _) -> y in bandTop..bandBottom }
            .map { it.second }

        // احتياط فقط للواجهات النادرة التي يظهر فيها زر القبول أعلى البطاقة وليس أسفلها
        val useTopButtonFallbackBand = extractAllDistancesFromTexts(bandTextsPrimary).isEmpty() && idx < candidates.lastIndex
        val finalTop = if (useTopButtonFallbackBand) (cand.bounds.top - 24).coerceAtLeast(prevBottom) else bandTop
        val finalBottom = if (useTopButtonFallbackBand) (candidates[idx + 1].bounds.top - 12).coerceAtLeast(bandBottom) else bandBottom

        val slicedTexts = scanResult.positionedTexts
            .filter { (y, _) -> y in finalTop..finalBottom }
            .map { it.second }

        val bandScan = FastScanResult()
        bandScan.positionedDistances.addAll(
            scanResult.positionedDistances.filter { (_, y, _) -> y in finalTop..finalBottom }
        )
        scanResult.driverAnchors.lastOrNull { (_, y) -> y in finalTop..finalBottom }?.let {
            bandScan.driverAnchorX = it.first
            bandScan.driverAnchorY = it.second
        }
        scanResult.storeAnchors.lastOrNull { (_, y) -> y in finalTop..finalBottom }?.let {
            bandScan.storeAnchorX = it.first
            bandScan.storeAnchorY = it.second
        }
        resolveSpatialRowDistances(bandScan)

        return evaluateTextsAgainstRules(
            texts = slicedTexts,
            directDeliveryKm = bandScan.directDeliveryKm,
            directPickupKm = bandScan.directPickupKm,
            directPayoutSar = null,
            candidate = cand
        )
    }

    /**
     * فحص الشاشة بدقة فائقة: يربط كل شريط سحب ببطاقته ومسافاته حصراً (1-to-1) سواءً لطلب واحد أو عدة طلبات
     */
    private fun inspectScreenForOrderOffer(
        root: AccessibilityNodeInfo,
        packageName: String,
        cachedWindowRoots: List<AccessibilityNodeInfo>? = null
    ) {
        if (isBatchGestureRunning) {
            pendingRescanAfterBatch = true
            pendingRescanPackage = packageName
            return
        }
        if (System.currentTimeMillis() < postAcceptCooldownUntilMs) {
            cooldownResumePackage = packageName
            return
        }

        val displayHeight = getRealScreenSize().second.toInt()
        val scanResult = FastScanResult()

        // دورة مسح واحدة تجمع النصوص وترصد جميع أزرار/أشرطة القبول في نفس اللحظة
        fastSinglePassTraversal(root, scanResult, displayHeight)

        // في حال كانت نافذة الطلب المنبثقة (Dialog/BottomSheet/Overlay) داخل نافذة أخرى للتطبيق
        if (scanResult.acceptCandidates.isEmpty()) {
            val windowRoots = cachedWindowRoots ?: findPackageWindowRoots(packageName)
            for (altWindowRoot in windowRoots) {
                if (altWindowRoot == root) continue
                val altScan = FastScanResult()
                fastSinglePassTraversal(altWindowRoot, altScan, displayHeight)
                if (altScan.acceptCandidates.isNotEmpty() || (scanResult.texts.isEmpty() && altScan.texts.isNotEmpty())) {
                    scanResult.texts.clear()
                    scanResult.texts.addAll(altScan.texts)
                    scanResult.positionedTexts.clear()
                    scanResult.positionedTexts.addAll(altScan.positionedTexts)
                    scanResult.positionedDistances.clear()
                    scanResult.positionedDistances.addAll(altScan.positionedDistances)
                    scanResult.driverAnchors.clear()
                    scanResult.driverAnchors.addAll(altScan.driverAnchors)
                    scanResult.storeAnchors.clear()
                    scanResult.storeAnchors.addAll(altScan.storeAnchors)
                    scanResult.driverAnchorX = altScan.driverAnchorX
                    scanResult.driverAnchorY = altScan.driverAnchorY
                    scanResult.storeAnchorX = altScan.storeAnchorX
                    scanResult.storeAnchorY = altScan.storeAnchorY
                    scanResult.acceptCandidates.addAll(altScan.acceptCandidates)
                    scanResult.directDeliveryKm = altScan.directDeliveryKm
                    scanResult.directPickupKm = altScan.directPickupKm
                    scanResult.directPayoutSar = altScan.directPayoutSar
                    if (altScan.acceptCandidates.isNotEmpty()) break
                }
            }
        }

        if (scanResult.texts.isEmpty()) return

        val lowerPkg = packageName.lowercase()
        val resolvedAppName = when {
            lowerPkg.contains("locatcc") -> "Locate CC"
            lowerPkg.contains("locati") -> "Locate I"
            lowerPkg.contains("locatm") -> "Locate M"
            lowerPkg.contains("locatg") -> "Locate G"
            lowerPkg.contains("locatf") -> "Locate F"
            lowerPkg.contains("locate") -> "Locate Go"
            lowerPkg.contains("jahez") -> "جاهز"
            lowerPkg.contains("hunger") -> "هنقرستيشن"
            lowerPkg.contains("toyou") -> "تو يو"
            lowerPkg.contains("mrsool") -> "مرسول"
            lowerPkg.contains("ninja") -> "نينجا"
            lowerPkg.contains("chefz") -> "ذا شفز"
            lowerPkg.contains("saned") -> "ساند"
            lowerPkg.contains("shgardi") -> "شقردي"
            lowerPkg.contains("barq") -> "برق"
            else -> "تطبيق المندوب"
        }

        val candidates = scanResult.acceptCandidates.sortedBy { it.bounds.centerY() }
        val evaluatedCards = mutableListOf<EvaluatedOrderCard>()

        if (candidates.isNotEmpty()) {
            // تقييم كل شريط/زر قبول بشكل معزول ومقيد ببطاقته فقط (سواءً ظهر طلب واحد أو أكثر في الشاشة)
            for ((idx, cand) in candidates.withIndex()) {
                val isolatedScan = scanIsolatedOrderCardRoot(cand, candidates, scanResult, displayHeight)
                if (isolatedScan != null) {
                    evaluatedCards.add(
                        evaluateTextsAgainstRules(
                            texts = isolatedScan.texts,
                            directDeliveryKm = isolatedScan.directDeliveryKm,
                            directPickupKm = isolatedScan.directPickupKm,
                            directPayoutSar = isolatedScan.directPayoutSar,
                            candidate = cand
                        )
                    )
                } else {
                    evaluatedCards.add(
                        evaluateCandidateByYBand(cand, idx, candidates, scanResult, displayHeight)
                    )
                }
            }
        } else {
            resolveSpatialRowDistances(scanResult)
            evaluatedCards.add(
                evaluateTextsAgainstRules(
                    texts = scanResult.texts,
                    directDeliveryKm = scanResult.directDeliveryKm,
                    directPickupKm = scanResult.directPickupKm,
                    directPayoutSar = scanResult.directPayoutSar,
                    candidate = null
                )
            )
        }

        val now = System.currentTimeMillis()
        val matchingBatch = evaluatedCards.filter { card ->
            card.isMatching &&
                processedOrdersCache[card.dedupKey]?.let { now - it < 55 } != true &&
                failedSwipeBackoffCache[card.dedupKey]?.let { now - it < 220 } != true
        }

        val skippedList = evaluatedCards.filter { card ->
            !card.isMatching && processedOrdersCache[card.dedupKey]?.let { now - it < 120 } != true
        }

        for (skipped in skippedList) {
            processedOrdersCache[skipped.dedupKey] = now
            Log.w("LocateGoService", "🚫 ORDER SKIPPED: ${skipped.rejectReason}")
        }
        if (skippedList.isNotEmpty() && matchingBatch.isEmpty()) {
            notifyDriverRejectedAsync()
            val firstSkip = skippedList.first()
            serviceScope.launch {
                try {
                    renderClient.evaluateOrder(
                        appName = resolvedAppName,
                        storeName = firstSkip.storeName,
                        distanceKm = firstSkip.evalDeliveryKm ?: firstSkip.targetEvaluationDistanceKm,
                        payoutSar = firstSkip.payoutSar,
                        orderId = firstSkip.orderId,
                        customerDistrict = firstSkip.customerDistrict,
                        driverLat = LocationTrackingService.currentLatitude,
                        driverLng = LocationTrackingService.currentLongitude,
                        pickupDistanceKm = firstSkip.evalPickupKm,
                        deliveryDistanceKm = firstSkip.evalDeliveryKm
                    )
                } catch (_: Exception) {}
            }
        }

        if (matchingBatch.isEmpty()) return

        // حجز الدفعة وتنفيذ قبول جميع الطلبات المطابقة بالتتابع مع التحقق الفعلي من اكتمال السحب قبل تشغيل فترة الـ 5 ثوانٍ
        isBatchGestureRunning = true
        for (card in matchingBatch) {
            processedOrdersCache[card.dedupKey] = now
        }

        serviceScope.launch {
            var anyOrderAccepted = false
            try {
                for ((index, card) in matchingBatch.withIndex()) {
                    if (!liveIsVipLicensed || !liveAutoAccept) break

                    val cand = card.candidate
                    val accepted = if (cand != null) {
                        performAcceptSuspended(
                            node = cand.node,
                            isSlider = cand.isSlider,
                            allowOppositeFallback = true,
                            isFollowUpInBatch = (index > 0),
                            preBounds = cand.bounds
                        )
                    } else if (scanResult.driverAnchors.size <= 1 && scanResult.storeAnchors.size <= 1) {
                        executeFallbackAccept(root)
                    } else {
                        false
                    }

                    if (accepted) {
                        anyOrderAccepted = true
                        failedSwipeBackoffCache.remove(card.dedupKey)
                        Log.i(
                            "LocateGoService",
                            "✅✅ AUTO-ACCEPTED [${index + 1}/${matchingBatch.size}] [Speed=${liveSwipeSpeedMs}ms] App='$resolvedAppName' Store='${card.storeName}' | Pickup: ${card.evalPickupKm ?: "N/A"} km | Delivery: ${card.evalDeliveryKm ?: card.targetEvaluationDistanceKm} km"
                        )

                        notifyDriverAcceptedAsync()

                        launch {
                            try {
                                renderClient.evaluateOrder(
                                    appName = resolvedAppName,
                                    storeName = card.storeName,
                                    distanceKm = card.evalDeliveryKm ?: card.targetEvaluationDistanceKm,
                                    payoutSar = card.payoutSar,
                                    orderId = card.orderId,
                                    customerDistrict = card.customerDistrict,
                                    driverLat = LocationTrackingService.currentLatitude,
                                    driverLng = LocationTrackingService.currentLongitude,
                                    pickupDistanceKm = card.evalPickupKm,
                                    deliveryDistanceKm = card.evalDeliveryKm
                                )
                            } catch (_: Exception) {}
                        }
                    } else {
                        failedSwipeBackoffCache[card.dedupKey] = System.currentTimeMillis()
                        Log.w(
                            "LocateGoService",
                            "⚠️ Swipe did not clear slider [${index + 1}/${matchingBatch.size}] [Speed=${liveSwipeSpeedMs}ms] — keeping scanner unlocked (no 5s lockout)."
                        )
                    }
                }
            } finally {
                isBatchGestureRunning = false
            }

            if (anyOrderAccepted) {
                // إيقاف السحب مؤقتاً لمدة 5 ثوانٍ بعد قبول الطلب أو الطلبات فعلياً ثم استئناف السحب تلقائياً
                val resumePkg = pendingRescanPackage.ifBlank { packageName }
                pendingRescanAfterBatch = false
                cooldownResumePackage = resumePkg
                postAcceptCooldownUntilMs = System.currentTimeMillis() + POST_ACCEPT_COOLDOWN_MS
                Log.i("LocateGoService", "⏸️ Post-accept 5s cooldown started (${POST_ACCEPT_COOLDOWN_MS}ms pause before next swipe).")

                cooldownRescanJob?.cancel()
                cooldownRescanJob = serviceScope.launch {
                    delay(POST_ACCEPT_COOLDOWN_MS)
                    postAcceptCooldownUntilMs = 0L
                    val targetPkg = cooldownResumePackage.ifBlank { resumePkg }
                    try {
                        val freshRoots = findPackageWindowRoots(targetPkg)
                        val activeFresh = rootInActiveWindow?.takeIf { isTargetPackage(it.packageName?.toString()) }
                        val freshRoot = activeFresh ?: freshRoots.firstOrNull()
                        if (freshRoot != null && liveIsVipLicensed && liveAutoAccept) {
                            Log.i("LocateGoService", "▶️ Post-accept 5s cooldown finished — resuming swipe scan.")
                            inspectScreenForOrderOffer(freshRoot, targetPkg, freshRoots)
                        }
                    } catch (_: Exception) {}
                }
            } else if (pendingRescanAfterBatch || matchingBatch.size > 1) {
                val rescanPkg = pendingRescanPackage.ifBlank { packageName }
                pendingRescanAfterBatch = false
                delay(40L)
                try {
                    val freshRoots = findPackageWindowRoots(rescanPkg)
                    val activeFresh = rootInActiveWindow?.takeIf { isTargetPackage(it.packageName?.toString()) }
                    val freshRoot = activeFresh ?: freshRoots.firstOrNull()
                    if (freshRoot != null && liveIsVipLicensed && liveAutoAccept) {
                        inspectScreenForOrderOffer(freshRoot, rescanPkg, freshRoots)
                    }
                } catch (_: Exception) {}
            }
        }
    }

    private fun containsAnyDigit(input: String): Boolean {
        for (ch in input) {
            if (ch in '0'..'9' || ch in '\u0660'..'\u0669' || ch in '\u06F0'..'\u06F9') return true
        }
        return false
    }

    /**
     * مسح شجرة العناصر في دورة أحادية فائقة الخفة (<2ms):
     * - تخطي عقد الخريطة والرسومات غير النصية فوراً لتفادي بطء التحديثات الحية.
     * - رصد أشرطة القبول وأزرار القبول مباشرة، وقصر فحص المسافات على النصوص المحتوية على أرقام فقط.
     */
    private fun fastSinglePassTraversal(
        node: AccessibilityNodeInfo?,
        result: FastScanResult,
        displayHeight: Int,
        collectButtons: Boolean = true
    ) {
        if (node == null) return

        val nodeClass = node.className?.toString()?.lowercase() ?: ""
        if (nodeClass.contains("mapview")) {
            return
        }

        val text = node.text?.toString()?.trim()
        val desc = node.contentDescription?.toString()?.trim()
        val viewId = node.viewIdResourceName?.lowercase() ?: ""

        val rawContent = when {
            !text.isNullOrEmpty() -> text
            !desc.isNullOrEmpty() -> desc
            else -> null
        }

        // 1. فحص ورصد جميع أزرار القبول أو أشرطة السحب الظاهرة في الشاشة (وليس الأول فقط!)
        if (collectButtons && node.isVisibleToUser) {
            val isAcceptId = ACCEPT_VIEW_IDS.any { viewId.endsWith(it) || viewId.contains(it) }
            val isAcceptKeyword = rawContent != null && ALL_ACCEPT_KEYWORDS.any { rawContent.contains(it, ignoreCase = true) }

            if (isAcceptId || isAcceptKeyword) {
                val lowerStr = rawContent?.lowercase() ?: ""
                val isBlacklisted = lowerStr.contains("reject") ||
                        lowerStr.contains("رفض") ||
                        lowerStr.contains("إلغاء") ||
                        lowerStr.contains("تجاهل") ||
                        lowerStr.contains("خروج") ||
                        lowerStr.contains("رجوع") ||
                        lowerStr.contains("cancel") ||
                        lowerStr.contains("decline") ||
                        lowerStr.contains("dismiss") ||
                        lowerStr.contains("موقعك") ||
                        viewId.contains("reject") ||
                        viewId.contains("cancel") ||
                        viewId.contains("decline") ||
                        viewId.contains("dismiss") ||
                        viewId.contains("location") ||
                        viewId.contains("gps")

                if (!isBlacklisted) {
                    val nodeBounds = Rect()
                    node.getBoundsInScreen(nodeBounds)
                    if (!nodeBounds.isEmpty && nodeBounds.width() > 24 && nodeBounds.height() > 16) {
                        val isOverlappingExisting = result.acceptCandidates.any { existing ->
                            kotlin.math.abs(existing.bounds.centerY() - nodeBounds.centerY()) < 42 &&
                                kotlin.math.abs(existing.bounds.centerX() - nodeBounds.centerX()) < 350
                        }
                        if (!isOverlappingExisting) {
                            val hasExplicitSliderSignal =
                                (rawContent != null && ACCEPT_SLIDER_KEYWORDS.any { rawContent.contains(it, ignoreCase = true) }) ||
                                        viewId.contains("slide") ||
                                        viewId.contains("swipe") ||
                                        viewId.contains("drag") ||
                                        viewId.contains("seek")
                            val hasExplicitButtonSignal =
                                rawContent != null && ACCEPT_DIRECT_BUTTON_KEYWORDS.any { rawContent.contains(it, ignoreCase = true) }
                            val isSliderNode = hasExplicitSliderSignal ||
                                    (!hasExplicitButtonSignal && !node.isClickable && nodeBounds.width() > nodeBounds.height() * 3.4f)
                            result.acceptCandidates.add(AcceptCandidate(node, nodeBounds, isSliderNode))
                        }
                    }
                }
            }
        }

        // 2. إضافة النص المؤهل وفحص المسافات المباشرة والمكانية بدون أي إبطاء
        if (rawContent != null && rawContent.length in 2..1500) {
            val lowerStr = rawContent.lowercase()
            val isIgnored = IGNORED_NAV_TEXTS.any { lowerStr == it || lowerStr.startsWith("$it ") }
            if (!isIgnored) {
                val hasDigits = containsAnyDigit(rawContent)
                val normalizedContent = if (hasDigits) normalizeArabicDigits(rawContent) else rawContent
                result.texts.add(normalizedContent)

                val tb = Rect()
                node.getBoundsInScreen(tb)
                if (!tb.isEmpty) {
                    if (collectButtons) {
                        result.positionedTexts.add(tb.centerY() to normalizedContent)
                    }
                    if (!hasDigits && lowerStr.length <= 24) {
                        val anchorLabel = lowerStr.replace(bidiStripRegex, "").trim()
                        if (anchorLabel == "موقعك" || anchorLabel == "الموقع" || anchorLabel.contains("your location")) {
                            if (result.driverAnchorX == null) {
                                result.driverAnchorX = tb.centerX()
                                result.driverAnchorY = tb.centerY()
                            }
                            result.driverAnchors.add(tb.centerX() to tb.centerY())
                        } else if (anchorLabel == "المتجر" || anchorLabel == "المطعم" || anchorLabel == "store" || anchorLabel == "restaurant") {
                            if (result.storeAnchorX == null) {
                                result.storeAnchorX = tb.centerX()
                                result.storeAnchorY = tb.centerY()
                            }
                            result.storeAnchors.add(tb.centerX() to tb.centerY())
                        }
                    }
                    if (hasDigits) {
                        val singleDistList = extractAllDistancesFromTexts(listOf(normalizedContent))
                        if (singleDistList.size == 1) {
                            result.positionedDistances.add(Triple(tb.centerX(), tb.centerY(), singleDistList[0]))
                        }
                    }
                }

                // فحص سريع لنصوص المسافات أثناء المرور فقط إذا كان النص يحتوي على أرقام
                if (hasDigits) {
                    if (result.directDeliveryKm == null && (lowerStr.contains("عميل") || lowerStr.contains("توصيل") || lowerStr.contains("وجهة") || lowerStr.contains("delivery") || lowerStr.contains("dropoff"))) {
                        val m = deliveryDistancePattern.matcher(normalizedContent)
                        if (m.find()) {
                            val valStr = m.group(1) ?: m.group(2)
                            result.directDeliveryKm = valStr?.replace(',', '.')?.toDoubleOrNull()
                        }
                    }

                    if (result.directPickupKm == null && (lowerStr.contains("مطعم") || lowerStr.contains("متجر") || lowerStr.contains("استلام") || lowerStr.contains("pickup") || lowerStr.contains("store"))) {
                        val m = pickupDistancePattern.matcher(normalizedContent)
                        if (m.find()) {
                            val valStr = m.group(1) ?: m.group(2)
                            result.directPickupKm = valStr?.replace(',', '.')?.toDoubleOrNull()
                        }
                    }

                    if (result.directPayoutSar == null && (lowerStr.contains("ريال") || lowerStr.contains("ر.س") || lowerStr.contains("sar"))) {
                        val m = payoutPattern.matcher(normalizedContent)
                        if (m.find()) {
                            result.directPayoutSar = m.group(1)?.replace(',', '.')?.toDoubleOrNull()
                        }
                    }
                }
            }
        }

        // النزول للأبناء
        val childCount = node.childCount
        for (i in 0 until childCount) {
            fastSinglePassTraversal(node.getChild(i), result, displayHeight, collectButtons)
        }
    }

    /**
     * ربط المسافات مكانياً حسب صف بطاقة لوكيت: (موقعك -> [مسافة المتجر/المطعم] -> المتجر -> [مسافة العميل] -> العميل)
     */
    private fun resolveSpatialRowDistances(scan: FastScanResult) {
        val dX = scan.driverAnchorX ?: return
        val sX = scan.storeAnchorX ?: return
        if (scan.positionedDistances.size < 2 || dX == sX) return

        val anchorY = scan.storeAnchorY ?: scan.driverAnchorY
        val rowDistances = if (anchorY != null) {
            val nearby = scan.positionedDistances.filter { (_, y, _) ->
                kotlin.math.abs(y - anchorY) <= 180
            }
            if (nearby.size >= 2) nearby else scan.positionedDistances
        } else {
            scan.positionedDistances
        }

        val rtlFlow = dX > sX
        val minBetween = minOf(dX, sX)
        val maxBetween = maxOf(dX, sX)

        val pickupMatch = rowDistances.firstOrNull { (x, _, _) ->
            x in minBetween..maxBetween
        }
        val deliveryMatch = rowDistances.firstOrNull { (x, _, _) ->
            if (rtlFlow) x < sX else x > sX
        } ?: rowDistances.firstOrNull { it !== pickupMatch }

        if (pickupMatch != null && scan.directPickupKm == null) {
            scan.directPickupKm = pickupMatch.third
        }
        if (deliveryMatch != null && scan.directDeliveryKm == null) {
            scan.directDeliveryKm = deliveryMatch.third
        }
    }

    /**
     * التحقق من عدم احتواء الحاوية على أزرار رفض/إلغاء/GPS لمنع امتداد حدود السحب نحو صف Reject العلوي
     */
    private fun containsForbiddenControl(root: AccessibilityNodeInfo?, depth: Int = 0): Boolean {
        if (root == null || depth > 3) return false
        val txt = root.text?.toString()?.lowercase() ?: ""
        val desc = root.contentDescription?.toString()?.lowercase() ?: ""
        val viewId = root.viewIdResourceName?.lowercase() ?: ""
        if (txt.contains("reject") || txt.contains("رفض") || txt.contains("إلغاء") ||
            txt.contains("cancel") || txt.contains("decline") || txt.contains("dismiss") ||
            desc.contains("reject") || desc.contains("رفض") || desc.contains("cancel") ||
            viewId.contains("reject") || viewId.contains("cancel") ||
            viewId.contains("decline") || viewId.contains("dismiss")
        ) {
            return true
        }
        val count = root.childCount
        for (i in 0 until count) {
            if (containsForbiddenControl(root.getChild(i), depth + 1)) return true
        }
        return false
    }

    /**
     * تحديد موضع مقبض شريط السحب (هل يبدأ من اليمين أم من اليسار؟) ضمن الارتفاع العمودي للشريط فقط
     */
    private fun detectThumbStartsOnRight(container: AccessibilityNodeInfo, containerBounds: Rect): Boolean? {
        val centerX = containerBounds.centerX()
        val maxThumbSize = (containerBounds.height() * 2.1f).toInt().coerceAtLeast(80)
        val minY = containerBounds.top - 12
        val maxY = containerBounds.bottom + 12
        val maxThumbHeight = (containerBounds.height() * 1.25f).toInt().coerceAtLeast(60)
        var foundRightThumb = false
        var foundLeftThumb = false

        fun inspectChildren(n: AccessibilityNodeInfo?, depth: Int) {
            if (n == null || depth > 4) return
            val count = n.childCount
            for (i in 0 until count) {
                val child = n.getChild(i) ?: continue
                val cls = child.className?.toString()?.lowercase() ?: ""
                val hasText = !child.text.isNullOrBlank()
                val cb = Rect()
                child.getBoundsInScreen(cb)
                val onSameSliderRow = cb.centerY() in minY..maxY && cb.height() <= maxThumbHeight
                val isIconOrThumb = !hasText && (
                    cls.contains("image") ||
                    cls.contains("thumb") ||
                    cls.contains("icon") ||
                    cls.contains("circle") ||
                    child.childCount == 0
                )
                if (!cb.isEmpty && onSameSliderRow && isIconOrThumb && cb.width() in 18..maxThumbSize) {
                    if (cb.centerX() > centerX + 35) foundRightThumb = true
                    if (cb.centerX() < centerX - 35) foundLeftThumb = true
                }
                inspectChildren(child, depth + 1)
            }
        }
        inspectChildren(container, 0)
        return when {
            foundRightThumb && !foundLeftThumb -> true
            foundLeftThumb && !foundRightThumb -> false
            else -> null
        }
    }

    private suspend fun dispatchGestureAwaitingCompletion(gesture: GestureDescription, maxWaitMs: Long): Boolean {
        return withTimeoutOrNull(maxWaitMs) {
            suspendCancellableCoroutine<Boolean> { cont ->
                val dispatched = dispatchGesture(gesture, object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resumeWith(Result.success(true))
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resumeWith(Result.success(false))
                    }
                }, null)
                if (!dispatched && cont.isActive) {
                    cont.resumeWith(Result.success(false))
                }
            }
        } ?: false
    }

    /**
     * تنفيذ القبول الحقيقي بسحب إصبع طبيعي ومتوازن يصل إلى نهاية الشريط مع تثبيت لحظي (Settle Hold) عند النهاية:
     * - يتكيف تلقائياً مع تردد شاشة أي جهاز (60Hz / 90Hz / 120Hz) لمنع الانفلات في المنتصف.
     * - يتحقق من اختفاء الشريط بعد السحب وينفذ إعادة سحب قوية تلقائياً إذا ارتد المقبض.
     */
    private suspend fun performAcceptSuspended(
        node: AccessibilityNodeInfo?,
        isSlider: Boolean,
        allowOppositeFallback: Boolean = true,
        isFollowUpInBatch: Boolean = false,
        preBounds: Rect? = null
    ): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false
        if (node == null) return false

        val currentPkg = currentForegroundPackage.trim().lowercase()
        if (currentPkg.contains("whatsapp") || currentPkg == "com.whatsapp" || currentPkg == "com.whatsapp.w4b" || currentPkg.contains("telegram")) {
            Log.w("LocateGoService", "🚫 Blocked gesture: Target is WhatsApp/Chat - Gestures strictly forbidden!")
            return false
        }

        val (screenWidth, screenHeight) = getRealScreenSize()

        if (isFollowUpInBatch) {
            delay(28L)
        }

        val bounds = Rect()
        if (!isFollowUpInBatch && preBounds != null && !preBounds.isEmpty) {
            bounds.set(preBounds)
        } else {
            val refreshed = try { node.refresh() } catch (_: Exception) { true }
            if (isFollowUpInBatch && !refreshed) return false
            node.getBoundsInScreen(bounds)
        }

        val initialHeight = bounds.height().coerceAtLeast(dpPx(14f).toInt())
        val maxControlHeight = if (isSlider) {
            (screenHeight * 0.095f).toInt().coerceIn(dpPx(52f).toInt(), dpPx(88f).toInt())
        } else {
            (initialHeight * 2.1f).toInt().coerceIn(dpPx(48f).toInt(), dpPx(88f).toInt())
        }
        val maxVerticalShift = dpPx(22f).toInt()

        var targetContainer: AccessibilityNodeInfo = node
        if (!isSlider || bounds.width() < screenWidth * 0.78f) {
            var pNode: AccessibilityNodeInfo? = node.parent
            var climbDepth = 0
            while (pNode != null && climbDepth < 4) {
                val pBounds = Rect()
                pNode.getBoundsInScreen(pBounds)
                val verticalShift = kotlin.math.abs(pBounds.centerY() - bounds.centerY())
                if (pBounds.width() >= bounds.width() &&
                    pBounds.height() in initialHeight..maxControlHeight &&
                    verticalShift < maxVerticalShift &&
                    pBounds.height() < (screenHeight * 0.115f) &&
                    !containsForbiddenControl(pNode)
                ) {
                    bounds.set(pBounds)
                    targetContainer = pNode
                    pNode = pNode.parent
                    climbDepth++
                } else {
                    break
                }
            }
        }

        if (bounds.isEmpty || bounds.centerY() < (screenHeight * 0.06f)) {
            Log.w("LocateGoService", "⚠️ Target bounds invalid, skipping to protect UI.")
            return false
        }

        val cx = bounds.centerX().toFloat().coerceIn(2f, screenWidth - 2f)
        val cy = bounds.centerY().toFloat().coerceIn(2f, screenHeight - 2f)
        val durationMs = liveSwipeSpeedMs.coerceIn(50L, 500L)

        // إذا كان زر قبول مباشر وليس شريط سحب: نقر فوري مباشر
        if (!isSlider) {
            try {
                var clickTarget: AccessibilityNodeInfo? = node
                repeat(3) {
                    clickTarget?.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    clickTarget = clickTarget?.parent
                }
            } catch (_: Exception) {}

            val tapPath = Path().apply {
                moveTo(cx, cy)
                lineTo(cx, cy)
            }
            val tapGesture = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(tapPath, 0L, 18L))
                .build()
            val ok = dispatchGestureAwaitingCompletion(tapGesture, 110L)

            if (liveEnableCustomInterval) {
                val tapDelay = liveTapIntervalMs.coerceIn(5L, 300L)
                delay(tapDelay)
                try {
                    node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    node.parent?.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                } catch (_: Exception) {}
            }
            return ok
        }

        // شريط السحب (Slider): استخدام عرض الشريط الفعلي الكامل لتغطية المقبض حتى نهاية المسار
        val trackLeft = if (bounds.width() < screenWidth * 0.72f) {
            (screenWidth * 0.055f)
        } else {
            bounds.left.toFloat()
        }
        val trackRight = if (bounds.width() < screenWidth * 0.72f) {
            (screenWidth * 0.945f)
        } else {
            bounds.right.toFloat()
        }

        val effectiveHeight = bounds.height().toFloat().coerceIn(dpPx(34f), dpPx(78f))
        val thumbCenterInset = (effectiveHeight * 0.50f).coerceIn(dpPx(12f), dpPx(34f))
        val endInset = (effectiveHeight * 0.14f).coerceIn(dpPx(3f), dpPx(9f))

        val edgeMargin = dpPx(4f).coerceIn(4f, 16f)
        val ltrStartX = (trackLeft + thumbCenterInset).coerceIn(edgeMargin, screenWidth - edgeMargin)
        val ltrEndX = (trackRight - endInset).coerceIn(edgeMargin, screenWidth - edgeMargin)
        val rtlStartX = (trackRight - thumbCenterInset).coerceIn(edgeMargin, screenWidth - edgeMargin)
        val rtlEndX = (trackLeft + endInset).coerceIn(edgeMargin, screenWidth - edgeMargin)

        if (trackRight <= trackLeft + dpPx(24f)) {
            val tapPath = Path().apply { moveTo(cx, cy); lineTo(cx, cy) }
            val tapGesture = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(tapPath, 0L, 18L))
                .build()
            return dispatchGestureAwaitingCompletion(tapGesture, 110L)
        }

        val isLocateApp = currentPkg.contains("locat")
        val learnedRtl = packageLearnedRtl[currentForegroundPackage]
        val thumbOnRight = when {
            learnedRtl != null -> learnedRtl
            isLocateApp -> false // شريط لوكيت دائماً مقبضه في اليسار والسحب لليمين
            else -> detectThumbStartsOnRight(targetContainer, bounds)
                ?: targetContainer.parent?.let { p ->
                    val pb = Rect()
                    p.getBoundsInScreen(pb)
                    if (pb.height() in bounds.height()..(bounds.height() * 2 + 40) && !containsForbiddenControl(p)) {
                        detectThumbStartsOnRight(p, bounds)
                    } else null
                }
        }
        val directionKnown = (learnedRtl != null || isLocateApp || thumbOnRight != null)
        val preferRtl = thumbOnRight ?: (liveOrderCardLanguage == "ar")

        val primaryStartX = if (preferRtl) rtlStartX else ltrStartX
        val primaryEndX = if (preferRtl) rtlEndX else ltrEndX

        // حساب زمن السحب الآمن المتوازن وفق معدل تحديث الشاشة (60Hz / 90Hz / 120Hz) مع تثبيت لحظي عند النهاية
        val frameMs = 1000f / cachedDisplayRefreshHz
        val minReliableDragMs = (frameMs * 4.5f).toLong().coerceIn(55L, 78L)
        val settleHoldMs = 22L
        val effectiveDragMs = (durationMs - settleHoldMs).coerceAtLeast(minReliableDragMs)

        fun isSliderStillOnSameRow(): Boolean {
            return try {
                val stillAlive = try { node.refresh() && node.isVisibleToUser } catch (_: Exception) { false }
                if (!stillAlive) return false
                val currentRoot = rootInActiveWindow?.takeIf { isTargetPackage(it.packageName?.toString()) }
                    ?: findPackageWindowRoot(currentForegroundPackage)
                    ?: return false
                listOf("اسحب", "slide").any { kw ->
                    currentRoot.findAccessibilityNodeInfosByText(kw).any { found ->
                        val fb = Rect()
                        found.getBoundsInScreen(fb)
                        !fb.isEmpty && kotlin.math.abs(fb.centerY() - cy) < 60f
                    }
                }
            } catch (_: Exception) {
                false
            }
        }

        suspend fun dispatchRealFingerSwipe(sx: Float, ex: Float, dragMs: Long, holdMs: Long): Boolean {
            val dragPath = Path().apply {
                moveTo(sx, cy)
                lineTo(ex, cy)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && holdMs > 0L) {
                val dragStroke = GestureDescription.StrokeDescription(dragPath, 0L, dragMs, true)
                val dragGesture = GestureDescription.Builder()
                    .addStroke(dragStroke)
                    .build()
                val settled = withTimeoutOrNull(dragMs + holdMs + 220L) {
                    suspendCancellableCoroutine<Boolean> { cont ->
                        val dispatched1 = dispatchGesture(dragGesture, object : GestureResultCallback() {
                            override fun onCompleted(gestureDescription: GestureDescription?) {
                                val holdPath = Path().apply {
                                    moveTo(ex, cy)
                                    lineTo(ex, cy)
                                }
                                val holdStroke = dragStroke.continueStroke(holdPath, 0L, holdMs, false)
                                val holdGesture = GestureDescription.Builder()
                                    .addStroke(holdStroke)
                                    .build()
                                val dispatched2 = dispatchGesture(holdGesture, object : GestureResultCallback() {
                                    override fun onCompleted(g2: GestureDescription?) {
                                        if (cont.isActive) cont.resumeWith(Result.success(true))
                                    }

                                    override fun onCancelled(g2: GestureDescription?) {
                                        if (cont.isActive) cont.resumeWith(Result.success(false))
                                    }
                                }, null)
                                if (!dispatched2 && cont.isActive) {
                                    cont.resumeWith(Result.success(false))
                                }
                            }

                            override fun onCancelled(gestureDescription: GestureDescription?) {
                                if (cont.isActive) cont.resumeWith(Result.success(false))
                            }
                        }, null)
                        if (!dispatched1 && cont.isActive) {
                            cont.resumeWith(Result.success(false))
                        }
                    }
                } ?: false
                if (settled) return true
            }

            val totalMs = dragMs + holdMs
            val fallbackPath = Path().apply {
                moveTo(sx, cy)
                lineTo(ex, cy)
            }
            val fallbackGesture = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(fallbackPath, 0L, totalMs))
                .build()
            return dispatchGestureAwaitingCompletion(fallbackGesture, totalMs + 120L)
        }

        Log.i(
            "LocateGoService",
            "⚡ Real-Finger Swipe (drag=${effectiveDragMs}ms + hold=${settleHoldMs}ms @ ${cachedDisplayRefreshHz}Hz): RTL=$preferRtl | X=$primaryStartX->$primaryEndX | Y=$cy"
        )
        val completed = dispatchRealFingerSwipe(primaryStartX, primaryEndX, effectiveDragMs, settleHoldMs)
        if (!completed) return false

        // انتظار لحظي قصير (إطاري شاشة) للتحقق الحقيقي هل تم القبول واختفى الشريط أم ارتد
        delay(28L)
        val stillPresentAfterPrimary = isSliderStillOnSameRow()
        if (!stillPresentAfterPrimary) {
            if (!directionKnown && currentForegroundPackage.isNotBlank()) {
                packageLearnedRtl[currentForegroundPackage] = preferRtl
            }
            return true
        }

        // إذا بقي الشريط على نفس الصف بعد السحب الأول، ننفذ محاولة إعادة سحب أبطأ وأثبت مرة واحدة
        if (!directionKnown && allowOppositeFallback) {
            val altStartX = if (preferRtl) ltrStartX else rtlStartX
            val altEndX = if (preferRtl) ltrEndX else rtlEndX
            val altDragMs = (effectiveDragMs + 30L).coerceAtLeast(85L)
            dispatchRealFingerSwipe(altStartX, altEndX, altDragMs, 26L)
            delay(28L)
            val stillPresentAfterAlt = isSliderStillOnSameRow()
            if (!stillPresentAfterAlt && currentForegroundPackage.isNotBlank()) {
                packageLearnedRtl[currentForegroundPackage] = !preferRtl
            }
            return !stillPresentAfterAlt
        } else {
            val firmDragMs = (effectiveDragMs + 35L).coerceIn(95L, 175L)
            val firmStartX = if (preferRtl) {
                (primaryStartX + 8f).coerceAtMost(screenWidth - 10f)
            } else {
                (primaryStartX - 8f).coerceAtLeast(10f)
            }
            Log.i("LocateGoService", "🔁 Slider still present — executing firm retry (${firmDragMs}ms + 26ms hold)")
            dispatchRealFingerSwipe(firmStartX, primaryEndX, firmDragMs, 26L)
            delay(28L)
            return !isSliderStillOnSameRow()
        }
    }

    private suspend fun executeFallbackAccept(root: AccessibilityNodeInfo): Boolean {
        val currentRoot = rootInActiveWindow ?: root

        for (keyword in ALL_ACCEPT_KEYWORDS) {
            val nodes = currentRoot.findAccessibilityNodeInfosByText(keyword)
            if (nodes.isNotEmpty()) {
                for (node in nodes) {
                    val bounds = Rect()
                    node.getBoundsInScreen(bounds)
                    if (bounds.width() > 60) {
                        val isSlider = ACCEPT_SLIDER_KEYWORDS.any { keyword.contains(it, ignoreCase = true) }
                        if (performAcceptSuspended(node, isSlider = isSlider, preBounds = bounds)) return true
                    }
                }
            }
        }

        for (viewId in ACCEPT_VIEW_IDS) {
            val fullId = "${currentForegroundPackage}:id/$viewId"
            val nodes = currentRoot.findAccessibilityNodeInfosByViewId(fullId)
            if (nodes.isNotEmpty()) {
                for (node in nodes) {
                    val isSlider = viewId.contains("slide") || viewId.contains("swipe")
                    if (performAcceptSuspended(node, isSlider = isSlider)) return true
                }
            }
        }

        return false
    }

    private fun normalizeArabicDigits(input: String): String {
        val sb = StringBuilder(input.length)
        for (ch in input) {
            when (ch) {
                in '\u0660'..'\u0669' -> sb.append(('0' + (ch - '\u0660')))
                in '\u06F0'..'\u06F9' -> sb.append(('0' + (ch - '\u06F0')))
                '\u066B', '\u066C', '،' -> sb.append('.')
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    private fun extractAllDistancesFromTexts(texts: List<String>): List<Double> {
        val result = mutableListOf<Double>()
        for (item in texts) {
            if (!containsAnyDigit(item)) continue
            val normalizedText = normalizeArabicDigits(item)
            val m = kmPattern.matcher(normalizedText)
            while (m.find()) {
                val raw = m.group(1) ?: continue
                raw.replace(',', '.').toDoubleOrNull()?.let {
                    if (it in 0.0..150.0) result.add(it)
                }
            }
            val mm = meterPattern.matcher(normalizedText)
            while (mm.find()) {
                val raw = mm.group(1) ?: continue
                raw.toDoubleOrNull()?.let { meters ->
                    if (meters in 10.0..999.0) {
                        result.add(meters / 1000.0)
                    }
                }
            }
        }
        return result
    }

    private fun extractStoreName(texts: List<String>): String {
        for (item in texts) {
            val trimmed = item.trim()
            if (trimmed.length in 3..35 &&
                !generalDistancePattern.matcher(trimmed).find() &&
                !payoutPattern.matcher(trimmed).find() &&
                !orderIdPattern.matcher(trimmed).find() &&
                !ACCEPT_BUTTON_KEYWORDS.any { trimmed.contains(it, ignoreCase = true) } &&
                !trimmed.contains("توصيل", true) &&
                !trimmed.contains("طلب", true) &&
                !trimmed.contains("رفض", true) &&
                !trimmed.contains("تجاهل", true) &&
                !trimmed.contains("استلام", true)
            ) {
                return trimmed
            }
        }
        return "متجر العرض"
    }

    private fun extractCustomerDistrict(fullContent: String, texts: List<String>): String? {
        val matcher = districtPattern.matcher(fullContent)
        if (matcher.find()) {
            return matcher.group(1)?.trim()
        }

        return texts.firstOrNull {
            it.contains("حي ", true) ||
            it.contains("شارع ", true) ||
            it.contains("طريق ", true) ||
            it.contains("مجمع ", true)
        }
    }

    private fun notifyDriverAcceptedAsync() {
        if (!liveSoundAlerts) return
        serviceScope.launch {
            var toneGen: ToneGenerator? = null
            try {
                toneGen = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 90)
                toneGen.startTone(ToneGenerator.TONE_PROP_ACK, 220)
                delay(280)
            } catch (_: Exception) {
            } finally {
                try {
                    toneGen?.release()
                } catch (_: Exception) {}
            }
        }
    }

    private fun notifyDriverRejectedAsync() {
        if (!liveSoundAlerts) return
        serviceScope.launch {
            var toneGen: ToneGenerator? = null
            try {
                toneGen = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 75)
                toneGen.startTone(ToneGenerator.TONE_PROP_NACK, 200)
                delay(260)
            } catch (_: Exception) {
            } finally {
                try {
                    toneGen?.release()
                } catch (_: Exception) {}
            }
        }
    }

    override fun onDestroy() {
        sharedPrefsListener?.let {
            getSharedPreferences("locate_go_prefs", Context.MODE_PRIVATE)
                .unregisterOnSharedPreferenceChangeListener(it)
        }
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onInterrupt() {
        // لا توجد مؤقتات أو مهام معلقة
    }
}
