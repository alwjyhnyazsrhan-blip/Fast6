package com.locatego.driver

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.accessibilityservice.GestureDescription
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.Log
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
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

        // حزم المحاكيات والهواتف الافتراضية (مثل VPhoneOS / VPhoneGaGa / VMOS) لقراءة Locate Go إن عرضت عناصره أو عند التشغيل داخلها
        val VIRTUAL_CONTAINER_PACKAGES = setOf(
            "com.vphonegaga.titan",
            "com.vphonegaga.app",
            "com.vphoneos.android",
            "com.vphoneos.app",
            "com.vphoneos.lite",
            "com.titan.vphoneos",
            "com.vmos.pro",
            "com.vmos.app",
            "com.x8zs.sandbox",
            "com.f1player",
            "com.gspace.android",
            "com.lbe.parallel.intl",
            "com.parallel.space.lite",
            "com.dualspace.multispace.android",
            "com.excelliance.dualaid",
            "com.cloneapp.parallelspace.dualspace"
        )

        private val VIRTUAL_CONTAINER_TOKENS = listOf(
            "vphoneos", "vphonegaga", "vphone", "titan.vphone", "virtualandroid",
            "virtualmaster", "vmos", "x8sandbox", "x8zs", "f1vm", "f1player",
            "gspace", "parallel.space", "dualspace", "multispace", "dualaid",
            "cloneapp", "virtualspace", "vspace"
        )

        // تشخيص حي لمعرفة إن كان VPhoneOS على الهاتف الأساسي يعرض نصوص Locate Go أم يعزلها كسطح فيديو (SurfaceView)
        @Volatile var lastVirtualContainerPkg: String = ""
        @Volatile var lastVirtualContainerSeenMs: Long = 0L
        @Volatile var lastVirtualContainerReadableMs: Long = 0L
        @Volatile var lastVirtualContainerHasReadableNodes: Boolean = false
        @Volatile var lastVirtualContainerOrderSeenMs: Long = 0L

        fun isExcludedPackage(pkg: String?): Boolean {
            if (pkg.isNullOrBlank()) return true
            val p = pkg.trim().lowercase()
            // 🛡️ استبعاد قطعي وشامل لتطبيق واتساب وواتساب الأعمال وتطبيقات الدردشة: ممنوع مراقبتها أو السحب أو النقر عليها
            if (p.contains("whatsapp") || p.contains("com.whatsapp") || p == "com.whatsapp.w4b" || p.contains("telegram")) return true
            // استثناء نظام أندرويد ولوحات المفاتيح وتطبيقنا المساعد
            if (p == "com.locatego.driver" || p.contains("android.systemui") || p.contains("inputmethod") || p.contains("launcher")) return true
            return false
        }

        fun isVirtualContainerPackage(pkg: String?): Boolean {
            if (isExcludedPackage(pkg)) return false
            val p = pkg!!.trim().lowercase()
            return VIRTUAL_CONTAINER_PACKAGES.any { p == it || p.contains(it) } ||
                    VIRTUAL_CONTAINER_TOKENS.any { p.contains(it) }
        }

        fun isTargetPackage(pkg: String?): Boolean {
            if (isExcludedPackage(pkg)) return false
            val p = pkg!!.trim().lowercase()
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

        fun isTargetOrVirtualContainerPackage(pkg: String?): Boolean {
            return isTargetPackage(pkg) || isVirtualContainerPackage(pkg)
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

        // عبارات صريحة خاصة بأشرطة قبول عروض الطلبات فقط (الشاشة الأولى للطلبات)
        private val EXPLICIT_OFFER_SLIDER_KEYWORDS = listOf(
            "اسحب لقبول الطلب", "اسحب للموافقة على الطلب", "اسحب للموافقة", "اسحب لتأكيد الطلب",
            "اسحب للتأكيد", "اسحب للقبول", "اسحب للموافقه", "اسحب للتاكيد",
            "سحب لقبول الطلب", "سحب للقبول", "سحب للموافقة", "اسحب للقبول الطلب",
            "slide to accept", "swipe to accept", "slide_to_accept", "swipe_to_accept", "drag to accept"
        )

        private val ACCEPT_SLIDER_KEYWORDS = EXPLICIT_OFFER_SLIDER_KEYWORDS + listOf("اسحب")

        // عبارات صريحة خاصة بأزرار قبول عرض الطلب فقط
        private val EXPLICIT_OFFER_BUTTON_KEYWORDS = listOf(
            "قبول الطلب", "قبول العرض", "موافقة على الطلب", "تأكيد القبول",
            "تأكيد الطلب", "إسناد الطلب", "أخذ الطلب", "accept order"
        )

        private val ACCEPT_DIRECT_BUTTON_KEYWORDS = EXPLICIT_OFFER_BUTTON_KEYWORDS + listOf("قبول", "accept")

        private val EXPLICIT_ORDER_ACCEPT_PHRASES = EXPLICIT_OFFER_SLIDER_KEYWORDS + EXPLICIT_OFFER_BUTTON_KEYWORDS

        // جميع كلمات القبول المدمجة للرصد السريع
        private val ALL_ACCEPT_KEYWORDS = ACCEPT_SLIDER_KEYWORDS + ACCEPT_DIRECT_BUTTON_KEYWORDS

        // كلمات وأزرار القبول لاستبعادها عند استخراج اسم المتجر
        private val ACCEPT_BUTTON_KEYWORDS = ALL_ACCEPT_KEYWORDS + listOf(
            "وصول", "استلام", "تسليم", "إنهاء", "تأكيد"
        )

        // إشارات هوية شاشة عروض الطلبات المتاحة
        private val OFFER_SCREEN_HEADER_SIGNALS = listOf(
            "الطلبات المتاحة", "طلبات متاحة", "طلبات جديدة", "طلب جديد", "طلب توصيل",
            "لديك طلب", "عروض الطلبات", "العروض المتاحة", "عرض طلب", "طلبات قريبة",
            "available orders", "new order", "new delivery", "order offer", "delivery request", "nearby orders"
        )

        // كلمات أزرار محظور الضغط أو السحب عليها كزر قبول (تشمل أزرار المرحلة الثانية وأزرار النظام)
        private val FORBIDDEN_ACCEPT_BUTTON_KEYWORDS = listOf(
            "وصول", "وصلت", "استلمت", "تم الاستلام", "تسليم", "سلمت", "تم التوصيل",
            "مغادرة", "غادرت", "إنهاء", "انهاء", "إلغاء الطلب", "الغاء الطلب",
            "بدء التوصيل", "ابدأ التوصيل", "بدء الرحلة", "تفاصيل الطلب", "اتصال", "مراسلة", "دردشة",
            "للتحديث", "تحديث", "الرصيد", "سحب الرصيد", "سحب المبلغ", "الشروط", "الخصوصية",
            "التالي", "السابق", "إغلاق", "حفظ", "تعديل",
            "arrived", "arrival", "picked up", "pickup order", "start delivery", "mark delivered",
            "complete order", "finish order", "cancel order", "call customer", "chat",
            "refresh", "withdraw", "terms", "privacy"
        )

        // إشارات حصرية قاطعة لشاشة «قيد التوصيل» النشطة بعد قبول الطلب (تمنع التفاعل نهائياً حتى لو بقي التبويب السابق في الذاكرة)
        private val ACTIVE_DELIVERY_LOCK_SIGNALS = listOf(
            "وقت القبول", "تاريخ الطلب", "وقت الطلب", "message the customer",
            "رسالة للعميل", "مراسلة العميل", "على وشك الوصول",
            "acceptance time", "order date", "order time"
        )

        // إشارات قوية حصرية لبقية الشاشات غير شاشة عروض الطلبات (تفاصيل الطلب النشط، المحفظة، السجل، الحساب، الإعدادات، الدعم)
        private val NON_OFFER_SCREEN_SIGNALS = ACTIVE_DELIVERY_LOCK_SIGNALS + listOf(
            // شاشة الطلب النشط (الشاشة الثانية)
            "وصلت للمطعم", "وصلت للمتجر", "الوصول للمطعم", "الوصول للمتجر", "تأكيد الوصول", "تم الوصول",
            "استلمت الطلب", "تم الاستلام", "تأكيد الاستلام", "بدء التوصيل", "ابدأ التوصيل", "بدء الرحلة",
            "وصلت للعميل", "تم التوصيل", "تأكيد التسليم", "إنهاء الطلب", "إلغاء الطلب",
            "اتصال بالعميل", "اتصال بالمتجر", "الطلبات النشطة", "الطلبات الحالية", "قيمة الفاتورة", "رقم الفاتورة",
            "arrived at store", "arrived at restaurant", "confirm pickup", "start delivery",
            "mark delivered", "complete order", "cancel order", "active order", "current order",
            // شاشات المحفظة والسجل والأرشيف والحساب والإعدادات والدعم والشروط
            "الرصيد الحالي", "سحب الرصيد", "تحويل بنكي", "المعاملات المالية", "كشف حساب", "المحفظة المالية",
            "الطلبات المكتملة", "الطلبات السابقة", "الطلبات الملغاة", "سجل الطلبات", "تاريخ الطلبات", "أرشيف الطلبات",
            "تعديل الملف الشخصي", "تغيير كلمة المرور", "معلومات المركبة", "الوثائق والمستندات", "الهوية الوطنية",
            "شروط الاستخدام", "سياسة الخصوصية", "الدعم الفني", "تواصل مع الدعم",
            "my wallet", "withdraw balance", "order history", "completed orders", "past orders", "cancelled orders",
            "account settings", "privacy policy", "terms of service", "edit profile", "help center"
        )

        // معرّفات عناصر أشرطة وأزرار قبول العرض في شاشة الطلبات الأولى فقط
        private val EXPLICIT_ACCEPT_VIEW_IDS = listOf(
            "slide_to_accept", "swipe_to_accept", "drag_to_accept",
            "order_swipe", "accept_order", "order_accept", "button_order_accept"
        )

        private val ACCEPT_VIEW_IDS = EXPLICIT_ACCEPT_VIEW_IDS + listOf(
            "btn_accept", "btnaccept", "button_accept", "action_accept", "accept_layout", "accept_btn"
        )

        // تخزين الإعدادات في الذاكرة الحية المشتركة (0ns) لتحديثها لحظياً فور الحفظ من LocateGoNativeBridge
        @Volatile var liveIsVipLicensed: Boolean = false
        @Volatile var liveHelperActive: Boolean = false
        @Volatile var liveMaxAllowedKm: Double = 3.0
        @Volatile var liveMaxPickupKm: Double = 1.5
        @Volatile var liveMinPayoutSar: Double = 0.0
        @Volatile var liveAutoAccept: Boolean = true
        @Volatile var liveAutoReject: Boolean = false
        @Volatile var liveTestMode: Boolean = false
        @Volatile var liveDistanceRuleEnabled: Boolean = true
        @Volatile var liveSoundAlerts: Boolean = true
        @Volatile var liveSwipeSpeedMs: Long = 350L
        @Volatile var liveTapIntervalMs: Long = 10L
        @Volatile var liveEnableCustomInterval: Boolean = false
        @Volatile var liveOrderCardLanguage: String = "ar"
        @Volatile var liveAutoOcrEnabled: Boolean = true
        @Volatile var liveForegroundPackage: String = ""
        @Volatile var autoOcrActive: Boolean = false
        @Volatile var autoOcrStatus: String = "stopped"
        @Volatile var autoOcrLastSummary: String = ""
        @Volatile var autoOcrLastError: String = ""
        @Volatile var autoOcrLastDetectedAtMs: Long = 0L
        @Volatile private var activeServiceRef: java.lang.ref.WeakReference<LocateGoAccessibilityService>? = null

        fun dispatchExternalGesture(
            path: Path,
            durationMs: Long,
            onComplete: () -> Unit,
            onCancel: () -> Unit
        ): Boolean {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false
            val service = activeServiceRef?.get() ?: return false
            return try {
                val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs.coerceIn(10L, 1200L))
                val gesture = GestureDescription.Builder().addStroke(stroke).build()
                service.dispatchGesture(gesture, object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        onComplete()
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        onCancel()
                    }
                }, null)
            } catch (_: Exception) {
                false
            }
        }

        /**
         * سحب كامل مع تثبيت قصير في نهاية الشريط (Hold at end) قبل رفع الإصبع،
         * لضمان وصول اللمسة للنهاية داخل بيئة VPhoneOS دون توقف في منتصف الشريط.
         */
        fun dispatchExternalSwipeWithHold(
            startX: Float,
            startY: Float,
            endX: Float,
            endY: Float,
            dragDurationMs: Long,
            holdDurationMs: Long,
            onComplete: () -> Unit,
            onCancel: () -> Unit
        ): Boolean {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false
            val service = activeServiceRef?.get() ?: return false
            val safeDragMs = dragDurationMs.coerceIn(180L, 900L)
            val safeHoldMs = holdDurationMs.coerceIn(60L, 300L)

            return try {
                val dragPath = Path().apply {
                    moveTo(startX, startY)
                    lineTo(endX, endY)
                }

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    val dragStroke = GestureDescription.StrokeDescription(dragPath, 0L, safeDragMs, true)
                    val dragGesture = GestureDescription.Builder().addStroke(dragStroke).build()
                    service.dispatchGesture(dragGesture, object : GestureResultCallback() {
                        override fun onCompleted(gestureDescription: GestureDescription?) {
                            try {
                                val holdPath = Path().apply {
                                    moveTo(endX, endY)
                                    lineTo(endX, endY)
                                }
                                val holdStroke = dragStroke.continueStroke(holdPath, 0L, safeHoldMs, false)
                                val holdGesture = GestureDescription.Builder().addStroke(holdStroke).build()
                                val sent = service.dispatchGesture(holdGesture, object : GestureResultCallback() {
                                    override fun onCompleted(gd: GestureDescription?) {
                                        onComplete()
                                    }

                                    override fun onCancelled(gd: GestureDescription?) {
                                        onComplete()
                                    }
                                }, null)
                                if (!sent) {
                                    onComplete()
                                }
                            } catch (_: Exception) {
                                onComplete()
                            }
                        }

                        override fun onCancelled(gestureDescription: GestureDescription?) {
                            onCancel()
                        }
                    }, null)
                } else {
                    val fullStroke = GestureDescription.StrokeDescription(dragPath, 0L, safeDragMs + safeHoldMs)
                    val fullGesture = GestureDescription.Builder().addStroke(fullStroke).build()
                    service.dispatchGesture(fullGesture, object : GestureResultCallback() {
                        override fun onCompleted(gestureDescription: GestureDescription?) {
                            onComplete()
                        }

                        override fun onCancelled(gestureDescription: GestureDescription?) {
                            onCancel()
                        }
                    }, null)
                }
            } catch (_: Exception) {
                false
            }
        }

        fun syncFromPreferences(context: Context) {
            try {
                val prefs = context.getSharedPreferences("locate_go_prefs", Context.MODE_PRIVATE)
                liveIsVipLicensed = prefs.getBoolean("is_vip_licensed", false)
                liveAutoAccept = prefs.getBoolean("auto_accept", true)
                liveAutoReject = prefs.getBoolean("auto_reject", false)
                liveTestMode = prefs.getBoolean("test_mode", false)
                liveDistanceRuleEnabled = prefs.getBoolean("distance_rule_enabled", true)
                liveHelperActive = prefs.getBoolean("helper_active", liveAutoAccept)
                liveMaxAllowedKm = prefs.getFloat("max_distance_km", 3.0f).toDouble()
                liveMaxPickupKm = prefs.getFloat("max_pickup_distance_km", 1.5f).toDouble()
                liveMinPayoutSar = prefs.getFloat("min_payout_sar", 0.0f).toDouble()
                liveSoundAlerts = prefs.getBoolean("sound_alerts", true)
                val savedSpeed = prefs.getInt("swipe_speed_ms", 350)
                liveSwipeSpeedMs = (if (savedSpeed < 60) 350 else savedSpeed).toLong().coerceIn(60L, 850L)
                liveTapIntervalMs = prefs.getInt("tap_interval_ms", 10).toLong()
                liveEnableCustomInterval = prefs.getBoolean("enable_custom_interval", false)
                liveOrderCardLanguage = prefs.getString("order_card_language", "ar") ?: "ar"
                liveAutoOcrEnabled = prefs.getBoolean("auto_ocr_enabled", true)
            } catch (_: Exception) {}
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var renderClient: RenderApiClient
    private var sharedPrefsListener: SharedPreferences.OnSharedPreferenceChangeListener? = null
    private val POST_ACCEPT_COOLDOWN_MS = 3_000L
    @Volatile private var isBatchGestureRunning: Boolean = false
    @Volatile private var pendingRescanAfterBatch: Boolean = false
    @Volatile private var pendingRescanPackage: String = ""
    @Volatile private var postAcceptCooldownUntilMs: Long = 0L
    @Volatile private var cooldownResumePackage: String = ""
    private var cooldownRescanJob: Job? = null
    private val packageLearnedRtl = ConcurrentHashMap<String, Boolean>()

    // تعابير نمطية مستهدفة بدقة عالية تدعم الكيلومتر والمتر وصيغتي: "المتجر 2.0 كم" و"2.0 كم المتجر"
    private val pickupDistancePattern = Pattern.compile(
        "(?:(?:مسافة\\s*(?:المتجر|المطعم|الاستلام)|المتجر\\s*يبعد|المطعم\\s*يبعد|مسافة\\s*الاستلام|الاستلام|المطعم|المتجر|pickup|store)\\s*[:]?\\s*(\\d+(?:[.,]\\d+)?)\\s*(كم|كيلو|km|k\\.m|متر|امتار|أمتار|meters?|meter|m|م)(?![\\p{L}\\d])|(\\d+(?:[.,]\\d+)?)\\s*(كم|كيلو|km|k\\.m|متر|امتار|أمتار|meters?|meter|m|م)\\s*[:]?\\s*(?:المتجر|المطعم|الاستلام|pickup|store))",
        Pattern.CASE_INSENSITIVE or Pattern.UNICODE_CASE
    )

    private val deliveryDistancePattern = Pattern.compile(
        "(?:(?:مسافة\\s*(?:العميل|التوصيل|الوجهة)|العميل\\s*يبعد|مسافة\\s*التوصيل|التوصيل|العميل|الوجهة|delivery|dropoff|customer)\\s*[:]?\\s*(\\d+(?:[.,]\\d+)?)\\s*(كم|كيلو|km|k\\.m|متر|امتار|أمتار|meters?|meter|m|م)(?![\\p{L}\\d])|(\\d+(?:[.,]\\d+)?)\\s*(كم|كيلو|km|k\\.m|متر|امتار|أمتار|meters?|meter|m|م)\\s*[:]?\\s*(?:العميل|التوصيل|الوجهة|delivery|dropoff|customer))",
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
        "(?<![:\\d.])(\\d{2,4})\\s*(?:متر|امتار|أمتار|meters?|meter|m|م)(?![\\p{L}\\d])",
        Pattern.CASE_INSENSITIVE or Pattern.UNICODE_CASE
    )
    private val bidiStripRegex = Regex("[\\u200E\\u200F\\u202A-\\u202E\\u2066-\\u2069]")
    private val shortMeterUnitRegex = Regex("\\d\\s*[مm](?=$|[^\\p{L}])", RegexOption.IGNORE_CASE)

    @Volatile private var cachedDisplayRefreshHz: Float = 60f
    @Volatile private var cachedScreenWidth: Float = 1080f
    @Volatile private var cachedScreenHeight: Float = 2400f
    @Volatile private var cachedDensity: Float = 2.5f
    private val mainHandler by lazy { android.os.Handler(android.os.Looper.getMainLooper()) }
    private var currentForegroundPackage = ""
    private val processedOrdersCache = ConcurrentHashMap<String, Long>()
    private val skippedLogCache = ConcurrentHashMap<String, Long>()
    private val failedSwipeBackoffCache = ConcurrentHashMap<String, Long>()
    private val failedSwipeCountCache = ConcurrentHashMap<String, Int>()
    @Volatile private var lastIdleContentScanMs: Long = 0L
    @Volatile private var lastStructuralContentScanMs: Long = 0L
    @Volatile private var isLegacyOrVirtualEnv: Boolean = false

    // محرك قراءة الشاشة التلقائي المدمج (Android 11+ / API 30+) — يعمل عبر AccessibilityService.takeScreenshot
    // ولا يحتاج MediaProjection ولا يتوقف أو يطلب إعادة تفعيل بعد قفل الشاشة على سامسونج
    private var autoOcrThread: HandlerThread? = null
    private var autoOcrHandler: Handler? = null
    private var autoOcrExecutor: Executor? = null
    private var autoOcrRecognizer: TextRecognizer? = null
    private var autoOcrController: LocateGoOcrActionController? = null
    private var screenStateReceiver: BroadcastReceiver? = null
    private val isAutoOcrInFlight = AtomicBoolean(false)
    @Volatile private var isAutoOcrScreenOff: Boolean = false
    @Volatile private var isServiceDestroyed: Boolean = false
    @Volatile private var autoOcrStartedAtMs: Long = 0L
    @Volatile private var autoOcrIntervalMs: Long = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) 650L else 1_050L
    private val autoOcrTickRunnable = Runnable { runAutoOcrTick() }

    private fun detectLegacyOrVirtualEnvironment(): Boolean {
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.N_MR1) return true
        return try {
            val combined = listOf(
                Build.FINGERPRINT,
                Build.MODEL,
                Build.MANUFACTURER,
                Build.BRAND,
                Build.PRODUCT,
                Build.DEVICE,
                Build.HARDWARE,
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

    private fun refreshCachedDisplayMetrics() {
        cachedDisplayRefreshHz = try {
            val dm = getSystemService(Context.DISPLAY_SERVICE) as? android.hardware.display.DisplayManager
            dm?.getDisplay(android.view.Display.DEFAULT_DISPLAY)?.refreshRate ?: 60f
        } catch (_: Exception) {
            60f
        }.coerceIn(30f, 240f)

        cachedDensity = resources.displayMetrics.density.coerceIn(1.0f, 5.0f)

        try {
            val wm = getSystemService(Context.WINDOW_SERVICE) as? android.view.WindowManager
            if (wm != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val b = wm.maximumWindowMetrics.bounds
                if (b.width() > 0 && b.height() > 0) {
                    cachedScreenWidth = b.width().toFloat()
                    cachedScreenHeight = b.height().toFloat()
                    return
                }
            }
            @Suppress("DEPRECATION")
            val display = wm?.defaultDisplay
            if (display != null) {
                val realMetrics = android.util.DisplayMetrics()
                @Suppress("DEPRECATION")
                display.getRealMetrics(realMetrics)
                if (realMetrics.widthPixels > 0 && realMetrics.heightPixels > 0) {
                    cachedScreenWidth = realMetrics.widthPixels.toFloat()
                    cachedScreenHeight = realMetrics.heightPixels.toFloat()
                    return
                }
            }
        } catch (_: Exception) {}

        val dm = resources.displayMetrics
        if (dm.widthPixels > 0 && dm.heightPixels > 0) {
            cachedScreenWidth = dm.widthPixels.toFloat()
            cachedScreenHeight = dm.heightPixels.toFloat()
        }
    }

    private fun getRealScreenSize(): Pair<Float, Float> {
        return cachedScreenWidth to cachedScreenHeight
    }

    private fun dpPx(dp: Float): Float {
        return dp * cachedDensity
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        refreshCachedDisplayMetrics()
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        activeServiceRef = java.lang.ref.WeakReference(this)
        renderClient = RenderApiClient(this)
        isLegacyOrVirtualEnv = detectLegacyOrVirtualEnvironment()
        refreshCachedDisplayMetrics()

        // 1. تهيئة خدمة Accessibility بأقصى سرعة مع حماية أندرويد 7 وبيئة VPhoneOS من التعليق
        try {
            val info = serviceInfo
            if (info != null) {
                info.notificationTimeout = if (isLegacyOrVirtualEnv) 60L else 0L
                info.eventTypes = AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED or
                        AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or
                        AccessibilityEvent.TYPE_WINDOWS_CHANGED or
                        AccessibilityEvent.TYPE_VIEW_SCROLLED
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

        // 3. تفعيل محرك قراءة الشاشة التلقائي (Android 11+) ليستأنف وحده بعد قفل/فتح الشاشة بدون أي تدخل يدوي
        isServiceDestroyed = false
        initAutoOcrIfSupported()

        Log.i("LocateGoService", "⚡ Engine ACTIVATED (${cachedDisplayRefreshHz}Hz • ${cachedScreenWidth.toInt()}x${cachedScreenHeight.toInt()} • LiteMode=$isLegacyOrVirtualEnv • Timeout=${if (isLegacyOrVirtualEnv) 60 else 0}ms • AutoOcr=${Build.VERSION.SDK_INT >= Build.VERSION_CODES.R}).")
    }

    private fun initLiveSettingsCache() {
        syncFromPreferences(this)
        val prefs = getSharedPreferences("locate_go_prefs", Context.MODE_PRIVATE)

        sharedPrefsListener = SharedPreferences.OnSharedPreferenceChangeListener { sp, key ->
            when (key) {
                "is_vip_licensed" -> liveIsVipLicensed = sp.getBoolean("is_vip_licensed", false)
                "helper_active" -> {
                    liveHelperActive = sp.getBoolean("helper_active", false)
                    if (!liveHelperActive) {
                        postAcceptCooldownUntilMs = 0L
                        cooldownRescanJob?.cancel()
                    }
                }
                "max_distance_km" -> liveMaxAllowedKm = sp.getFloat("max_distance_km", 3.0f).toDouble()
                "max_pickup_distance_km" -> liveMaxPickupKm = sp.getFloat("max_pickup_distance_km", 1.5f).toDouble()
                "min_payout_sar" -> liveMinPayoutSar = sp.getFloat("min_payout_sar", 0.0f).toDouble()
                "auto_accept" -> liveAutoAccept = sp.getBoolean("auto_accept", true)
                "auto_reject" -> liveAutoReject = sp.getBoolean("auto_reject", false)
                "test_mode" -> liveTestMode = sp.getBoolean("test_mode", false)
                "distance_rule_enabled" -> liveDistanceRuleEnabled = sp.getBoolean("distance_rule_enabled", true)
                "sound_alerts" -> liveSoundAlerts = sp.getBoolean("sound_alerts", true)
                "swipe_speed_ms" -> {
                    val updated = sp.getInt("swipe_speed_ms", 350)
                    liveSwipeSpeedMs = (if (updated < 60) 350 else updated).toLong().coerceIn(60L, 850L)
                }
                "tap_interval_ms" -> liveTapIntervalMs = sp.getInt("tap_interval_ms", 10).toLong()
                "enable_custom_interval" -> liveEnableCustomInterval = sp.getBoolean("enable_custom_interval", false)
                "order_card_language" -> liveOrderCardLanguage = sp.getString("order_card_language", "ar") ?: "ar"
                "auto_ocr_enabled" -> {
                    liveAutoOcrEnabled = sp.getBoolean("auto_ocr_enabled", true)
                    if (liveAutoOcrEnabled) {
                        autoOcrLastError = ""
                        scheduleAutoOcrTick(150L)
                    } else {
                        autoOcrStatus = "stopped"
                        autoOcrActive = false
                        autoOcrHandler?.removeCallbacks(autoOcrTickRunnable)
                    }
                }
            }
        }
        prefs.registerOnSharedPreferenceChangeListener(sharedPrefsListener)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return

        // فحص صارم وسريع لحالة ترخيص VIP والمراقبة النشطة من الذاكرة الحية في 0 نانو ثانية
        if (!liveIsVipLicensed) return
        if (!liveHelperActive) return
        if (!liveAutoAccept && !liveAutoReject && !liveTestMode) return

        val packageName: String = event.packageName?.toString() ?: ""
        val lowerPkg = packageName.trim().lowercase()
        if (packageName.isNotBlank() && !lowerPkg.contains("android.systemui") && !lowerPkg.contains("inputmethod")) {
            liveForegroundPackage = packageName
        }

        // 🛡️ حظر قطعي لتطبيق واتساب: ممنوع منعاً باتاً مراقبة شاشة الواتساب أو فحص نصوصها أو السحب أو النقر عليها نهائياً
        if (lowerPkg.contains("whatsapp") || lowerPkg == "com.whatsapp" || lowerPkg == "com.whatsapp.w4b" || lowerPkg.contains("telegram")) {
            return
        }

        val isVirtualContainer = isVirtualContainerPackage(packageName)
        if (!isTargetPackage(packageName) && !isVirtualContainer) {
            return
        }

        currentForegroundPackage = packageName
        if (isVirtualContainer) {
            lastVirtualContainerPkg = packageName
            lastVirtualContainerSeenMs = System.currentTimeMillis()
            scheduleAutoOcrTick(180L)
        }

        val type = event.eventType
        if (type != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED &&
            type != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            type != AccessibilityEvent.TYPE_WINDOWS_CHANGED &&
            type != AccessibilityEvent.TYPE_VIEW_SCROLLED) return

        // منع استنزاف المعالج في التحديثات المتطابقة: تقييد خفيف تكيفي على أندرويد 7 وVPhoneOS يمنع التعليق مع بقاء الرصد لحظياً
        if (type == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED && !isBatchGestureRunning) {
            val changeTypes = event.contentChangeTypes
            val isStructural = (changeTypes and AccessibilityEvent.CONTENT_CHANGE_TYPE_SUBTREE) != 0
            val nowMs = System.currentTimeMillis()
            if (isStructural) {
                val minStructuralGap = if (isLegacyOrVirtualEnv) 55L else 0L
                if (minStructuralGap > 0L && nowMs - lastStructuralContentScanMs < minStructuralGap) return
                lastStructuralContentScanMs = nowMs
            } else {
                val minIdleGap = if (isLegacyOrVirtualEnv) 110L else 10L
                if (nowMs - lastIdleContentScanMs < minIdleGap) return
                lastIdleContentScanMs = nowMs
            }
        }

        val activeRoot = rootInActiveWindow?.takeIf { r ->
            val rPkg = r.packageName?.toString() ?: ""
            rPkg.equals(packageName, ignoreCase = true) || isTargetOrVirtualContainerPackage(rPkg)
        }
        val root = activeRoot ?: findPackageWindowRoot(packageName) ?: event.source ?: return
        inspectScreenForOrderOffer(root, packageName, isVirtualContainer = isVirtualContainer)
    }

    private fun findPackageWindowRoots(targetPackage: String): List<AccessibilityNodeInfo> {
        return try {
            val allWindows = windows ?: return emptyList()
            val matched = mutableListOf<Pair<Int, AccessibilityNodeInfo>>()
            for (w in allWindows) {
                val r = w.root ?: continue
                val pkg = r.packageName?.toString() ?: ""
                if (pkg.equals(targetPackage, ignoreCase = true) || isTargetOrVirtualContainerPackage(pkg)) {
                    matched.add(w.layer to r)
                }
            }
            // ترتيب النوافذ من الأعلى (Dialog / BottomSheet / Overlay) إلى الأسفل لاقتناص العرض من أول فحص
            matched.sortByDescending { it.first }
            matched.map { it.second }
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

    private data class RejectCandidate(
        val node: AccessibilityNodeInfo,
        val bounds: Rect
    )

    /**
     * نتيجة المسح الفوري الأحادي للشاشة
     */
    private data class FastScanResult(
        val texts: MutableList<String> = mutableListOf(),
        val positionedTexts: MutableList<Pair<Int, String>> = mutableListOf(),
        val acceptCandidates: MutableList<AcceptCandidate> = mutableListOf(),
        val rejectCandidates: MutableList<RejectCandidate> = mutableListOf(),
        val positionedDistances: MutableList<Triple<Int, Int, Double>> = mutableListOf(),
        var driverAnchorX: Int? = null,
        var driverAnchorY: Int? = null,
        var storeAnchorX: Int? = null,
        var storeAnchorY: Int? = null,
        val driverAnchors: MutableList<Pair<Int, Int>> = mutableListOf(),
        val storeAnchors: MutableList<Pair<Int, Int>> = mutableListOf(),
        var directDeliveryKm: Double? = null,
        var directPickupKm: Double? = null,
        var directPayoutSar: Double? = null,
        var hasOfferAcceptKeyword: Boolean = false,
        var hasExplicitOrderAcceptPhrase: Boolean = false,
        var hasRejectOfferSignal: Boolean = false,
        var hasOrdersOfferHeaderSignal: Boolean = false,
        var hasScreenTwoStageSignal: Boolean = false,
        var hasActiveDeliveryLock: Boolean = false
    )

    private data class EvaluatedOrderCard(
        val candidate: AcceptCandidate?,
        val dedupKey: String,
        val isMatching: Boolean,
        val rejectReason: String?,
        val rawTexts: List<String>,
        val directPayoutHint: Double?,
        val evalDeliveryKm: Double?,
        val evalPickupKm: Double?,
        val targetEvaluationDistanceKm: Double
    )

    private fun resolveOrderMetadata(
        texts: List<String>,
        directPayoutHint: Double?
    ): Triple<String, String?, Pair<String?, Double>> {
        val joinedContent = texts.joinToString(" ")
        var payoutSar = directPayoutHint ?: 18.0
        if (directPayoutHint == null) {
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
        return Triple(storeName, customerDistrict, extractedOrderId to payoutSar)
    }

    private fun evaluateTextsAgainstRules(
        texts: List<String>,
        directDeliveryKm: Double?,
        directPickupKm: Double?,
        directPayoutSar: Double?,
        candidate: AcceptCandidate?
    ): EvaluatedOrderCard {
        val maxAllowedDelivery = liveMaxAllowedKm
        val maxAllowedPickup = liveMaxPickupKm

        var deliveryDistKm: Double? = directDeliveryKm
        var pickupDistKm: Double? = directPickupKm
        var allDists: List<Double> = emptyList()

        // تجنب إعادة تحليل جميع النصوص إذا حُسمت مسافتا المطعم والعميل بالفعل أثناء المرور الأحادي
        if (deliveryDistKm == null || pickupDistKm == null) {
            allDists = extractAllDistancesFromTexts(texts)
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
                val hasStoreContext = texts.any { it.contains("متجر") || it.contains("مطعم") || it.contains("موقعك") }
                val hasCustomerContext = texts.any { it.contains("عميل") || it.contains("زبون") || it.contains("توصيل") || it.contains("وجهة") }

                if (hasCustomerContext && !hasStoreContext) {
                    deliveryDistKm = singleDist
                } else if (hasStoreContext && !hasCustomerContext) {
                    pickupDistKm = singleDist
                } else {
                    deliveryDistKm = singleDist
                }
            }
        }

        val targetEvaluationDistanceKm = deliveryDistKm ?: pickupDistKm ?: allDists.firstOrNull() ?: 1.0
        val yBucket = (candidate?.bounds?.centerY() ?: 0) / 35
        val dedupKey = "y$yBucket|${pickupDistKm ?: -1}|${deliveryDistKm ?: -1}|${texts.firstOrNull() ?: ""}|${texts.size}"

        val hasAnyDistance = deliveryDistKm != null || pickupDistKm != null || allDists.isNotEmpty()
        val evalDeliveryKm = deliveryDistKm ?: allDists.maxOrNull()
        val evalPickupKm = pickupDistKm ?: (if (allDists.size >= 2) allDists.minOrNull() else null)

        val isOrderMatching: Boolean
        val rejectReason: String?

        if (!liveDistanceRuleEnabled) {
            isOrderMatching = true
            rejectReason = null
        } else {
            val isDeliveryWithinLimit = evalDeliveryKm != null && evalDeliveryKm <= (maxAllowedDelivery + 0.001)
            val isPickupWithinLimit = evalPickupKm == null || evalPickupKm <= (maxAllowedPickup + 0.001)
            isOrderMatching = hasAnyDistance && isDeliveryWithinLimit && isPickupWithinLimit
            rejectReason = if (isOrderMatching) null else when {
                !hasAnyDistance -> "لم يتم العثور على مسافة رقمية واضحة في العرض"
                !isDeliveryWithinLimit && !isPickupWithinLimit ->
                    "تجاوزت المسافتان الحد الأقصى (المطعم $evalPickupKm كم > $maxAllowedPickup كم • العميل $evalDeliveryKm كم > $maxAllowedDelivery كم)"
                !isDeliveryWithinLimit -> "مسافة العميل ($evalDeliveryKm كم) تتجاوز الحد الأقصى ($maxAllowedDelivery كم)"
                !isPickupWithinLimit -> "مسافة المطعم ($evalPickupKm كم) تتجاوز الحد الأقصى ($maxAllowedPickup كم)"
                else -> "معطل أو خارج النطاق المحدد"
            }
        }

        return EvaluatedOrderCard(
            candidate = candidate,
            dedupKey = dedupKey,
            isMatching = isOrderMatching,
            rejectReason = rejectReason,
            rawTexts = texts,
            directPayoutHint = directPayoutSar,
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
     * التحقق الإيجابي الصارم أن الشاشة الحالية هي شاشة عروض الطلبات فقط، وتجاهل بقية الشاشات بالكامل
     */
    private fun isVerifiedOrdersOfferScreen(
        scanResult: FastScanResult,
        isVirtualContainer: Boolean = false
    ): Boolean {
        if (scanResult.acceptCandidates.isEmpty()) return false
        // قفل قطعي عند ظهور شاشة «قيد التوصيل» النشطة (وقت القبول / تاريخ الطلب / Message the customer)
        if (scanResult.hasActiveDeliveryLock) return false

        // إذا ظهر أي مؤشر قطعي لبقية الشاشات (تفاصيل الطلب النشط، المحفظة، السجل، الحساب، الإعدادات) بدون عبارة عرض طلب صريحة -> تجاهل تام
        if (scanResult.hasScreenTwoStageSignal &&
            !scanResult.hasExplicitOrderAcceptPhrase &&
            !scanResult.hasRejectOfferSignal
        ) {
            return false
        }

        val hasRouteAnchors = scanResult.driverAnchors.isNotEmpty() && scanResult.storeAnchors.isNotEmpty()
        val hasAnyDistance = scanResult.directDeliveryKm != null ||
                scanResult.directPickupKm != null ||
                scanResult.positionedDistances.isNotEmpty()

        // داخل حاوية افتراضية (مثل VPhoneOS): تشديد إضافي يمنع التفاعل مع واجهة المحاكي أو المتجر أو الإعدادات
        if (isVirtualContainer) {
            val hasStrongLocateOfferSignature =
                scanResult.hasExplicitOrderAcceptPhrase && (hasAnyDistance || hasRouteAnchors || scanResult.hasRejectOfferSignal)
            val hasCompleteOfferCard =
                scanResult.hasOfferAcceptKeyword &&
                    !scanResult.hasScreenTwoStageSignal &&
                    hasAnyDistance &&
                    (scanResult.hasRejectOfferSignal || hasRouteAnchors || scanResult.hasOrdersOfferHeaderSignal)
            return hasStrongLocateOfferSignature || hasCompleteOfferCard
        }

        val hasOrderDistanceWithAccept = scanResult.hasOfferAcceptKeyword &&
            !scanResult.hasScreenTwoStageSignal &&
            hasAnyDistance

        return scanResult.hasExplicitOrderAcceptPhrase ||
                scanResult.hasRejectOfferSignal ||
                hasRouteAnchors ||
                scanResult.hasOrdersOfferHeaderSignal ||
                hasOrderDistanceWithAccept
    }

    private fun pruneOrderCaches(now: Long) {
        if (processedOrdersCache.size > 60) {
            val it = processedOrdersCache.entries.iterator()
            while (it.hasNext()) {
                if (now - it.next().value > 25_000L) it.remove()
            }
        }
        if (skippedLogCache.size > 60) {
            val it = skippedLogCache.entries.iterator()
            while (it.hasNext()) {
                if (now - it.next().value > 20_000L) it.remove()
            }
        }
        if (failedSwipeBackoffCache.size > 40) {
            val it = failedSwipeBackoffCache.entries.iterator()
            while (it.hasNext()) {
                if (now - it.next().value > 10_000L) it.remove()
            }
        }
        if (failedSwipeCountCache.size > 40) {
            failedSwipeCountCache.clear()
        }
    }

    /**
     * فحص الشاشة بأقصى سرعة (Zero-Latency): يلتقط الشاشة الأولى للعرض فقط ويتجاهل الشاشة الثانية تماماً
     */
    private fun inspectScreenForOrderOffer(
        root: AccessibilityNodeInfo,
        packageName: String,
        cachedWindowRoots: List<AccessibilityNodeInfo>? = null,
        isVirtualContainer: Boolean = isVirtualContainerPackage(packageName)
    ) {
        if (isBatchGestureRunning) {
            pendingRescanAfterBatch = true
            pendingRescanPackage = packageName
            return
        }
        val now = System.currentTimeMillis()
        if (now < postAcceptCooldownUntilMs) {
            cooldownResumePackage = packageName
            return
        }

        val displayHeight = getRealScreenSize().second.toInt()
        val scanResult = FastScanResult()

        // دورة مسح واحدة فائقة الخفة تجمع النصوص وترصد أزرار/أشرطة القبول في نفس اللحظة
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
                    scanResult.acceptCandidates.clear()
                    scanResult.acceptCandidates.addAll(altScan.acceptCandidates)
                    scanResult.rejectCandidates.clear()
                    scanResult.rejectCandidates.addAll(altScan.rejectCandidates)
                    scanResult.directDeliveryKm = altScan.directDeliveryKm
                    scanResult.directPickupKm = altScan.directPickupKm
                    scanResult.directPayoutSar = altScan.directPayoutSar
                    scanResult.hasOfferAcceptKeyword = altScan.hasOfferAcceptKeyword
                    scanResult.hasExplicitOrderAcceptPhrase = altScan.hasExplicitOrderAcceptPhrase
                    scanResult.hasRejectOfferSignal = altScan.hasRejectOfferSignal
                    scanResult.hasOrdersOfferHeaderSignal = altScan.hasOrdersOfferHeaderSignal
                    scanResult.hasScreenTwoStageSignal = altScan.hasScreenTwoStageSignal
                    scanResult.hasActiveDeliveryLock = altScan.hasActiveDeliveryLock
                    if (altScan.acceptCandidates.isNotEmpty()) break
                }
            }
        }

        if (isVirtualContainer) {
            val hasMeaningfulNodes = scanResult.texts.size >= 2 || scanResult.acceptCandidates.isNotEmpty()
            lastVirtualContainerPkg = packageName
            lastVirtualContainerSeenMs = now
            lastVirtualContainerHasReadableNodes = hasMeaningfulNodes
            if (hasMeaningfulNodes) {
                lastVirtualContainerReadableMs = now
            }
        }

        if (scanResult.texts.isEmpty()) return

        // 🛡️ بوابة شاشة الطلبات فقط: إذا لم تكن الشاشة شاشة عروض الطلبات المؤكدة، لا تتعرف عليها ولا تضغط ولا تسحب نهائياً
        if (!isVerifiedOrdersOfferScreen(scanResult, isVirtualContainer)) {
            return
        }

        if (isVirtualContainer) {
            lastVirtualContainerOrderSeenMs = now
        }

        val lowerPkg = packageName.lowercase()
        val resolvedAppName = when {
            lowerPkg.contains("locatcc") -> "Locate CC"
            lowerPkg.contains("locati") -> "Locate I"
            lowerPkg.contains("locatm") -> "Locate M"
            lowerPkg.contains("locatg") -> "Locate G"
            lowerPkg.contains("locatf") -> "Locate F"
            lowerPkg.contains("locate") -> "Locate Go"
            lowerPkg.contains("vphone") || lowerPkg.contains("titan") -> "Locate Go (VPhoneOS)"
            isVirtualContainer -> "Locate Go (محاكي)"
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

        if (candidates.size == 1 && scanResult.driverAnchors.size <= 1 && scanResult.storeAnchors.size <= 1) {
            // المسار السريع الفوري (0 IPC إضافي) للعرض الفردي على الشاشة الأولى
            resolveSpatialRowDistances(scanResult)
            evaluatedCards.add(
                evaluateTextsAgainstRules(
                    texts = scanResult.texts,
                    directDeliveryKm = scanResult.directDeliveryKm,
                    directPickupKm = scanResult.directPickupKm,
                    directPayoutSar = scanResult.directPayoutSar,
                    candidate = candidates[0]
                )
            )
        } else if (candidates.isNotEmpty()) {
            // تقييم كل شريط/زر قبول بشكل معزول عند ظهور عدة طلبات معاً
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
            return
        }

        pruneOrderCaches(now)

        // 🧪 وضع الاختبار: فحص وعرض القرار في السجل فقط بدون أي نقر أو سحب فعلي على الشاشة
        if (liveTestMode) {
            val testFreshCards = evaluatedCards.filter { card ->
                processedOrdersCache[card.dedupKey]?.let { now - it < 4_000L } != true
            }
            if (testFreshCards.isEmpty()) return

            var playedSound = false
            for (card in testFreshCards) {
                processedOrdersCache[card.dedupKey] = now
                if (!playedSound) {
                    if (card.isMatching) notifyDriverAcceptedAsync() else notifyDriverRejectedAsync()
                    playedSound = true
                }
                val actionMode = if (card.isMatching) "test_accepted" else "test_rejected"
                val statusStr = if (card.isMatching) "accepted" else "rejected"
                val reasonText = if (card.isMatching) {
                    "🧪 وضع الاختبار: جميع الشروط مستوفاة (لم يتم النقر فعلياً)"
                } else {
                    "🧪 وضع الاختبار: ${card.rejectReason ?: "تجاوز حد المسافة"} (لم يتم النقر فعلياً)"
                }
                serviceScope.launch {
                    try {
                        val (storeName, customerDistrict, idAndPayout) = resolveOrderMetadata(card.rawTexts, card.directPayoutHint)
                        Log.i(
                            "LocateGoService",
                            "🧪 TEST MODE [$statusStr] App='$resolvedAppName' Store='$storeName' | Pickup=${card.evalPickupKm} | Delivery=${card.evalDeliveryKm}"
                        )
                        DecisionLogStore.recordDecision(
                            context = this@LocateGoAccessibilityService,
                            deviceId = renderClient.deviceId,
                            appName = resolvedAppName,
                            storeName = storeName,
                            customerDistrict = customerDistrict,
                            pickupDistanceKm = card.evalPickupKm,
                            deliveryDistanceKm = card.evalDeliveryKm,
                            distanceKm = card.evalDeliveryKm ?: card.targetEvaluationDistanceKm,
                            payoutSar = idAndPayout.second,
                            status = statusStr,
                            actionMode = actionMode,
                            rejectionReason = reasonText,
                            autoAccepted = false
                        )
                    } catch (_: Exception) {}
                }
            }
            return
        }

        val matchingBatch = if (liveAutoAccept) {
            evaluatedCards.filter { card ->
                card.isMatching &&
                    processedOrdersCache[card.dedupKey]?.let { now - it < 700L } != true &&
                    failedSwipeBackoffCache[card.dedupKey]?.let { now - it < 75L } != true
            }
        } else {
            emptyList()
        }

        val skippedList = evaluatedCards.filter { card ->
            !card.isMatching && processedOrdersCache[card.dedupKey]?.let { now - it < 350L } != true
        }

        // إذا كان هناك طلبات مطابقة والقبول التلقائي مفعل، الأولوية المطلقة للقبول الفوري بدون تأخير
        if (matchingBatch.isNotEmpty()) {
            isBatchGestureRunning = true
            for (card in matchingBatch) {
                processedOrdersCache[card.dedupKey] = now
            }

            dispatchInstantAcceptChain(
                matchingBatch = matchingBatch,
                index = 0,
                anyAcceptedSoFar = false,
                packageName = packageName,
                resolvedAppName = resolvedAppName
            )
            return
        }

        // معالجة الطلبات المستبعدة: إما الرفض التلقائي بالنقر الفوري على زر الرفض أو التوثيق لمرة واحدة دون تكرار مزعج
        if (skippedList.isNotEmpty()) {
            val firstSkip = skippedList.first()
            val rejectTarget = if (liveAutoReject) findRejectCandidateForCard(firstSkip, scanResult.rejectCandidates) else null

            if (liveAutoReject && rejectTarget != null) {
                processedOrdersCache[firstSkip.dedupKey] = now
                isBatchGestureRunning = true
                dispatchInstantRejectTap(
                    card = firstSkip,
                    rejectCand = rejectTarget,
                    packageName = packageName,
                    resolvedAppName = resolvedAppName
                )
            } else {
                for (skipped in skippedList) {
                    processedOrdersCache[skipped.dedupKey] = now
                }
                val alreadyLoggedRecently = skippedLogCache[firstSkip.dedupKey]?.let { now - it < 8_000L } == true
                if (!alreadyLoggedRecently) {
                    skippedLogCache[firstSkip.dedupKey] = now
                    Log.w("LocateGoService", "🚫 ORDER SKIPPED: ${firstSkip.rejectReason}")
                    serviceScope.launch {
                        try {
                            val (storeName, customerDistrict, idAndPayout) = resolveOrderMetadata(firstSkip.rawTexts, firstSkip.directPayoutHint)
                            DecisionLogStore.recordDecision(
                                context = this@LocateGoAccessibilityService,
                                deviceId = renderClient.deviceId,
                                appName = resolvedAppName,
                                storeName = storeName,
                                customerDistrict = customerDistrict,
                                pickupDistanceKm = firstSkip.evalPickupKm,
                                deliveryDistanceKm = firstSkip.evalDeliveryKm,
                                distanceKm = firstSkip.evalDeliveryKm ?: firstSkip.targetEvaluationDistanceKm,
                                payoutSar = idAndPayout.second,
                                status = "rejected",
                                actionMode = "skipped",
                                rejectionReason = firstSkip.rejectReason,
                                autoAccepted = false
                            )
                            renderClient.evaluateOrder(
                                appName = resolvedAppName,
                                storeName = storeName,
                                distanceKm = firstSkip.evalDeliveryKm ?: firstSkip.targetEvaluationDistanceKm,
                                payoutSar = idAndPayout.second,
                                orderId = idAndPayout.first,
                                customerDistrict = customerDistrict,
                                driverLat = LocationTrackingService.currentLatitude,
                                driverLng = LocationTrackingService.currentLongitude,
                                pickupDistanceKm = firstSkip.evalPickupKm,
                                deliveryDistanceKm = firstSkip.evalDeliveryKm
                            )
                        } catch (_: Exception) {}
                    }
                }
            }
        }
    }

    private fun startPostAcceptCooldown(resumePkg: String) {
        pendingRescanAfterBatch = false
        cooldownResumePackage = resumePkg
        postAcceptCooldownUntilMs = System.currentTimeMillis() + POST_ACCEPT_COOLDOWN_MS
        Log.i("LocateGoService", "⏸️ Post-accept 3s cooldown started (${POST_ACCEPT_COOLDOWN_MS}ms pause).")

        cooldownRescanJob?.cancel()
        cooldownRescanJob = serviceScope.launch {
            delay(POST_ACCEPT_COOLDOWN_MS)
            postAcceptCooldownUntilMs = 0L
            val targetPkg = cooldownResumePackage.ifBlank { resumePkg }
            if (!liveHelperActive || (!liveAutoAccept && !liveAutoReject && !liveTestMode)) return@launch
            try {
                val freshRoots = findPackageWindowRoots(targetPkg)
                val activeFresh = rootInActiveWindow?.takeIf { isTargetOrVirtualContainerPackage(it.packageName?.toString()) }
                val freshRoot = activeFresh ?: freshRoots.firstOrNull()
                if (freshRoot != null && liveIsVipLicensed && liveHelperActive) {
                    Log.i("LocateGoService", "▶️ Post-accept 3s cooldown finished — resuming offer scan.")
                    inspectScreenForOrderOffer(freshRoot, targetPkg, freshRoots)
                }
            } catch (_: Exception) {}
        }
    }

    private fun findRejectCandidateForCard(
        card: EvaluatedOrderCard,
        rejectCandidates: List<RejectCandidate>
    ): RejectCandidate? {
        if (rejectCandidates.isEmpty()) return null
        val acceptCenterY = card.candidate?.bounds?.centerY() ?: return rejectCandidates.firstOrNull()
        val maxDistanceY = dpPx(260f).toInt()
        return rejectCandidates
            .filter { kotlin.math.abs(it.bounds.centerY() - acceptCenterY) <= maxDistanceY }
            .minByOrNull { kotlin.math.abs(it.bounds.centerY() - acceptCenterY) }
            ?: if (rejectCandidates.size == 1) rejectCandidates.first() else null
    }

    private fun dispatchInstantRejectTap(
        card: EvaluatedOrderCard,
        rejectCand: RejectCandidate,
        packageName: String,
        resolvedAppName: String
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
            isBatchGestureRunning = false
            return
        }

        val (screenWidth, screenHeight) = getRealScreenSize()
        val bounds = Rect()
        val refreshed = try { rejectCand.node.refresh() } catch (_: Exception) { false }
        if (refreshed) rejectCand.node.getBoundsInScreen(bounds)
        if (bounds.isEmpty) bounds.set(rejectCand.bounds)

        if (bounds.isEmpty || bounds.centerY() < (screenHeight * 0.06f)) {
            isBatchGestureRunning = false
            return
        }

        val cx = bounds.centerX().toFloat().coerceIn(2f, screenWidth - 2f)
        val cy = bounds.centerY().toFloat().coerceIn(2f, screenHeight - 2f)
        val tapPath = Path().apply {
            moveTo(cx, cy)
            lineTo(cx, cy)
        }
        val tapGesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(tapPath, 0L, 14L))
            .build()

        val watchdog = Runnable {
            isBatchGestureRunning = false
        }
        mainHandler.postDelayed(watchdog, 85L)

        val dispatched = try {
            dispatchGesture(tapGesture, object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    mainHandler.removeCallbacks(watchdog)
                    isBatchGestureRunning = false
                    notifyDriverRejectedAsync()

                    serviceScope.launch {
                        try {
                            val (storeName, customerDistrict, idAndPayout) = resolveOrderMetadata(card.rawTexts, card.directPayoutHint)
                            val reason = "${card.rejectReason ?: "تجاوز الحد الأقصى"} — تم الرفض التلقائي"
                            Log.i(
                                "LocateGoService",
                                "🚫⚡ HYPER AUTO-REJECTED App='$resolvedAppName' Store='$storeName' | Pickup=${card.evalPickupKm} | Delivery=${card.evalDeliveryKm}"
                            )
                            DecisionLogStore.recordDecision(
                                context = this@LocateGoAccessibilityService,
                                deviceId = renderClient.deviceId,
                                appName = resolvedAppName,
                                storeName = storeName,
                                customerDistrict = customerDistrict,
                                pickupDistanceKm = card.evalPickupKm,
                                deliveryDistanceKm = card.evalDeliveryKm,
                                distanceKm = card.evalDeliveryKm ?: card.targetEvaluationDistanceKm,
                                payoutSar = idAndPayout.second,
                                status = "rejected",
                                actionMode = "auto_rejected",
                                rejectionReason = reason,
                                autoAccepted = false
                            )
                            renderClient.evaluateOrder(
                                appName = resolvedAppName,
                                storeName = storeName,
                                distanceKm = card.evalDeliveryKm ?: card.targetEvaluationDistanceKm,
                                payoutSar = idAndPayout.second,
                                orderId = idAndPayout.first,
                                customerDistrict = customerDistrict,
                                driverLat = LocationTrackingService.currentLatitude,
                                driverLng = LocationTrackingService.currentLongitude,
                                pickupDistanceKm = card.evalPickupKm,
                                deliveryDistanceKm = card.evalDeliveryKm
                            )
                        } catch (_: Exception) {}
                    }

                    if (pendingRescanAfterBatch) {
                        val rescanPkg = pendingRescanPackage.ifBlank { packageName }
                        pendingRescanAfterBatch = false
                        mainHandler.postDelayed({
                            try {
                                val freshRoots = findPackageWindowRoots(rescanPkg)
                                val activeFresh = rootInActiveWindow?.takeIf { isTargetOrVirtualContainerPackage(it.packageName?.toString()) }
                                val freshRoot = activeFresh ?: freshRoots.firstOrNull()
                                if (freshRoot != null && liveIsVipLicensed && liveHelperActive) {
                                    inspectScreenForOrderOffer(freshRoot, rescanPkg, freshRoots)
                                }
                            } catch (_: Exception) {}
                        }, 12L)
                    }
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    mainHandler.removeCallbacks(watchdog)
                    isBatchGestureRunning = false
                }
            }, null)
        } catch (_: Exception) {
            false
        }

        if (!dispatched) {
            mainHandler.removeCallbacks(watchdog)
            isBatchGestureRunning = false
        }
    }

    private fun dispatchInstantAcceptChain(
        matchingBatch: List<EvaluatedOrderCard>,
        index: Int,
        anyAcceptedSoFar: Boolean,
        packageName: String,
        resolvedAppName: String
    ) {
        if (index >= matchingBatch.size || !liveIsVipLicensed || !liveHelperActive || !liveAutoAccept) {
            isBatchGestureRunning = false
            if (anyAcceptedSoFar) {
                startPostAcceptCooldown(pendingRescanPackage.ifBlank { packageName })
            } else if (pendingRescanAfterBatch) {
                val rescanPkg = pendingRescanPackage.ifBlank { packageName }
                pendingRescanAfterBatch = false
                try {
                    val freshRoots = findPackageWindowRoots(rescanPkg)
                    val activeFresh = rootInActiveWindow?.takeIf { isTargetOrVirtualContainerPackage(it.packageName?.toString()) }
                    val freshRoot = activeFresh ?: freshRoots.firstOrNull()
                    if (freshRoot != null && liveIsVipLicensed && liveHelperActive) {
                        inspectScreenForOrderOffer(freshRoot, rescanPkg, freshRoots)
                    }
                } catch (_: Exception) {}
            }
            return
        }

        val card = matchingBatch[index]
        val cand = card.candidate
        if (cand == null) {
            failedSwipeBackoffCache[card.dedupKey] = System.currentTimeMillis()
            processedOrdersCache.remove(card.dedupKey)
            dispatchInstantAcceptChain(matchingBatch, index + 1, anyAcceptedSoFar, packageName, resolvedAppName)
            return
        }

        val retryAttempt = failedSwipeCountCache[card.dedupKey] ?: 0
        val built = buildFastAcceptGestureWithMeta(
            node = cand.node,
            isSlider = cand.isSlider,
            preBounds = cand.bounds,
            retryAttempt = retryAttempt
        )
        if (built == null) {
            failedSwipeBackoffCache[card.dedupKey] = System.currentTimeMillis()
            processedOrdersCache.remove(card.dedupKey)
            dispatchInstantAcceptChain(matchingBatch, index + 1, anyAcceptedSoFar, packageName, resolvedAppName)
            return
        }

        val (gesture, gestureMs, usedPreferRtl) = built
        val watchdog = Runnable {
            if (isBatchGestureRunning) {
                isBatchGestureRunning = false
            }
        }
        mainHandler.postDelayed(watchdog, gestureMs + 140L)

        val dispatched = try {
            dispatchGesture(gesture, object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    mainHandler.removeCallbacks(watchdog)

                    // التحقق الفعلي بعد 140ms: هل تحول التطبيق لواجهة «قيد التوصيل» أو اختفى الشريط/انزاح عن الشاشة؟
                    mainHandler.postDelayed({
                        val stageTwoVisible = isStageTwoActiveOnScreen()
                        val stillUntouchedOnOfferScreen = if (stageTwoVisible) {
                            false
                        } else {
                            try {
                                val (scrW, _) = getRealScreenSize()
                                val liveBounds = Rect()
                                val alive = cand.node.refresh() && cand.node.isVisibleToUser && cand.node.isEnabled
                                if (alive) {
                                    cand.node.getBoundsInScreen(liveBounds)
                                    val onHorizontalScreen = liveBounds.centerX() in (scrW * 0.10f).toInt()..(scrW * 0.90f).toInt()
                                    val sameVerticalRow = kotlin.math.abs(liveBounds.centerY() - cand.bounds.centerY()) < dpPx(28f)
                                    !liveBounds.isEmpty && onHorizontalScreen && sameVerticalRow
                                } else {
                                    false
                                }
                            } catch (_: Exception) {
                                false
                            }
                        }

                        if (stillUntouchedOnOfferScreen) {
                            // إذا لم تتجاوب البطاقة بعد النقر المباشر، نجرب ACTION_CLICK فوراً
                            if (!cand.isSlider) {
                                try {
                                    var clickNode: AccessibilityNodeInfo? = cand.node
                                    var depth = 0
                                    while (clickNode != null && depth < 3) {
                                        if (clickNode.isClickable && clickNode.performAction(AccessibilityNodeInfo.ACTION_CLICK)) break
                                        clickNode = clickNode.parent
                                        depth++
                                    }
                                } catch (_: Exception) {}
                            }

                            if (retryAttempt < 2 && liveIsVipLicensed && liveHelperActive && liveAutoAccept) {
                                failedSwipeCountCache[card.dedupKey] = retryAttempt + 1
                                Log.w("LocateGoService", "⚠️ Swipe/Tap did not transition to active delivery — instant self-heal retry #${retryAttempt + 1} (RTL=$usedPreferRtl)")
                                dispatchInstantAcceptChain(matchingBatch, index, anyAcceptedSoFar, packageName, resolvedAppName)
                                return@postDelayed
                            }

                            // فشل فعلي بعد المحاولات: لا تصدر صوت قبول ولا تسجل قبولاً وهمياً ولا تقفل 3 ثوانٍ
                            failedSwipeBackoffCache[card.dedupKey] = System.currentTimeMillis()
                            failedSwipeCountCache.remove(card.dedupKey)
                            processedOrdersCache.remove(card.dedupKey)
                            dispatchInstantAcceptChain(matchingBatch, index + 1, anyAcceptedSoFar, packageName, resolvedAppName)
                            return@postDelayed
                        }

                        // تم القبول المؤكد (ظهر تبويب قيد التوصيل أو اختفى شريط العرض)
                        failedSwipeBackoffCache.remove(card.dedupKey)
                        failedSwipeCountCache.remove(card.dedupKey)
                        if (cand.isSlider && packageName.isNotBlank()) {
                            packageLearnedRtl[packageName] = usedPreferRtl
                        }
                        notifyDriverAcceptedAsync()

                        serviceScope.launch {
                            try {
                                val (storeName, customerDistrict, idAndPayout) = resolveOrderMetadata(card.rawTexts, card.directPayoutHint)
                                Log.i(
                                    "LocateGoService",
                                    "✅✅ CONFIRMED AUTO-ACCEPTED [${index + 1}/${matchingBatch.size}] [Stage2=$stageTwoVisible | Speed=${gestureMs}ms | RTL=$usedPreferRtl] App='$resolvedAppName' Store='$storeName' | Pickup: ${card.evalPickupKm ?: "N/A"} km | Delivery: ${card.evalDeliveryKm ?: card.targetEvaluationDistanceKm} km"
                                )
                                DecisionLogStore.recordDecision(
                                    context = this@LocateGoAccessibilityService,
                                    deviceId = renderClient.deviceId,
                                    appName = resolvedAppName,
                                    storeName = storeName,
                                    customerDistrict = customerDistrict,
                                    pickupDistanceKm = card.evalPickupKm,
                                    deliveryDistanceKm = card.evalDeliveryKm,
                                    distanceKm = card.evalDeliveryKm ?: card.targetEvaluationDistanceKm,
                                    payoutSar = idAndPayout.second,
                                    status = "accepted",
                                    actionMode = "auto_accepted",
                                    rejectionReason = null,
                                    autoAccepted = true
                                )
                                renderClient.evaluateOrder(
                                    appName = resolvedAppName,
                                    storeName = storeName,
                                    distanceKm = card.evalDeliveryKm ?: card.targetEvaluationDistanceKm,
                                    payoutSar = idAndPayout.second,
                                    orderId = idAndPayout.first,
                                    customerDistrict = customerDistrict,
                                    driverLat = LocationTrackingService.currentLatitude,
                                    driverLng = LocationTrackingService.currentLongitude,
                                    pickupDistanceKm = card.evalPickupKm,
                                    deliveryDistanceKm = card.evalDeliveryKm
                                )
                            } catch (_: Exception) {}
                        }

                        if (!stageTwoVisible && index + 1 < matchingBatch.size) {
                            dispatchInstantAcceptChain(matchingBatch, index + 1, true, packageName, resolvedAppName)
                        } else {
                            isBatchGestureRunning = false
                            startPostAcceptCooldown(pendingRescanPackage.ifBlank { packageName })
                        }
                    }, 140L)
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    mainHandler.removeCallbacks(watchdog)
                    failedSwipeBackoffCache[card.dedupKey] = System.currentTimeMillis()
                    failedSwipeCountCache[card.dedupKey] = retryAttempt + 1
                    processedOrdersCache.remove(card.dedupKey)
                    dispatchInstantAcceptChain(matchingBatch, index + 1, anyAcceptedSoFar, packageName, resolvedAppName)
                }
            }, null)
        } catch (_: Exception) {
            false
        }

        if (!dispatched) {
            mainHandler.removeCallbacks(watchdog)
            failedSwipeBackoffCache[card.dedupKey] = System.currentTimeMillis()
            failedSwipeCountCache[card.dedupKey] = retryAttempt + 1
            processedOrdersCache.remove(card.dedupKey)
            dispatchInstantAcceptChain(matchingBatch, index + 1, anyAcceptedSoFar, packageName, resolvedAppName)
        }
    }

    private fun isStageTwoActiveOnScreen(): Boolean {
        val activeRoot = rootInActiveWindow?.takeIf {
            isTargetOrVirtualContainerPackage(it.packageName?.toString())
        } ?: findPackageWindowRoot(currentForegroundPackage) ?: return false
        val stageTwoKeys = arrayOf(
            "وقت القبول", "Message the customer", "تاريخ الطلب", "وقت الطلب",
            "على وشك الوصول", "وصلت للمطعم", "وصلت للمتجر", "تم الاستلام", "بدء التوصيل"
        )
        for (key in stageTwoKeys) {
            val found = try { activeRoot.findAccessibilityNodeInfosByText(key) } catch (_: Exception) { null }
            if (!found.isNullOrEmpty() && found.any { it.isVisibleToUser }) {
                return true
            }
        }
        return false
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
        collectButtons: Boolean = true,
        depth: Int = 0
    ) {
        val maxDepth = if (isLegacyOrVirtualEnv) 26 else 38
        if (node == null || depth > maxDepth) return

        val nodeClass = node.className?.toString()?.lowercase() ?: ""
        if (nodeClass.contains("mapview")) {
            return
        }
        // تخطي الأفرع المخفية أو تبويبات الشاشات غير الظاهرة فوراً لتسريع الفحص ومنع التداخل
        if (depth > 0 && !node.isVisibleToUser) {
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

        // 1. فحص ورصد جميع أزرار القبول/الرفض أو أشرطة السحب الخاصة بالعرض الأول فقط
        if (collectButtons && node.isVisibleToUser) {
            val lowerStr = rawContent?.lowercase() ?: ""
            val isForbiddenAcceptBtn = FORBIDDEN_ACCEPT_BUTTON_KEYWORDS.any { lowerStr.contains(it) || viewId.contains(it) }
            if (!result.hasScreenTwoStageSignal && NON_OFFER_SCREEN_SIGNALS.any { lowerStr.contains(it) }) {
                result.hasScreenTwoStageSignal = true
            }

            // رصد زر رفض العرض الصريح (ممنوع تماماً تطابقه مع إلغاء الطلب أو أزرار الشاشة الثانية)
            val isExplicitRejectBtn = !isForbiddenAcceptBtn && (
                lowerStr == "رفض" ||
                lowerStr == "تجاهل" ||
                lowerStr == "reject" ||
                lowerStr == "decline" ||
                lowerStr == "dismiss" ||
                lowerStr.contains("رفض الطلب") ||
                lowerStr.contains("reject order") ||
                lowerStr.contains("decline order") ||
                viewId.endsWith("reject") ||
                viewId.endsWith("btn_reject") ||
                viewId.endsWith("button_reject") ||
                viewId.endsWith("decline") ||
                viewId.endsWith("dismiss")
            )

            if (isExplicitRejectBtn) {
                result.hasRejectOfferSignal = true
                val rejBounds = Rect()
                node.getBoundsInScreen(rejBounds)
                if (!rejBounds.isEmpty && rejBounds.width() > 24 && rejBounds.height() > 16) {
                    val alreadyAdded = result.rejectCandidates.any { existing ->
                        kotlin.math.abs(existing.bounds.centerY() - rejBounds.centerY()) < 36 &&
                            kotlin.math.abs(existing.bounds.centerX() - rejBounds.centerX()) < 120
                    }
                    if (!alreadyAdded) {
                        result.rejectCandidates.add(RejectCandidate(node, rejBounds))
                    }
                }
            }

            val isAcceptId = ACCEPT_VIEW_IDS.any { viewId.endsWith(it) || viewId.contains(it) }
            val isAcceptKeyword = rawContent != null && ALL_ACCEPT_KEYWORDS.any { rawContent.contains(it, ignoreCase = true) }

            if (!isForbiddenAcceptBtn && !isExplicitRejectBtn && (isAcceptId || isAcceptKeyword)) {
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
                            if (hasExplicitSliderSignal || hasExplicitButtonSignal || isAcceptId) {
                                result.hasOfferAcceptKeyword = true
                            }
                            val hasStrictOfferPhrase =
                                (rawContent != null && EXPLICIT_ORDER_ACCEPT_PHRASES.any { rawContent.contains(it, ignoreCase = true) }) ||
                                        EXPLICIT_ACCEPT_VIEW_IDS.any { viewId.endsWith(it) || viewId.contains(it) }
                            if (hasStrictOfferPhrase) {
                                result.hasExplicitOrderAcceptPhrase = true
                            }
                            result.acceptCandidates.add(AcceptCandidate(node, nodeBounds, isSliderNode))
                        }
                    }
                }
            }
        }

        // 2. إضافة النص المؤهل وتجنب استدعاء IPC مكلف (getBoundsInScreen) إلا لعقد المسافات والروابط
        if (rawContent != null && rawContent.length in 2..1500) {
            val lowerStr = rawContent.lowercase()
            if (lowerStr == "رفض" || lowerStr == "reject" || lowerStr.contains("رفض الطلب") || lowerStr.contains("decline") || lowerStr == "تجاهل") {
                result.hasRejectOfferSignal = true
            } else if (!result.hasOrdersOfferHeaderSignal && OFFER_SCREEN_HEADER_SIGNALS.any { lowerStr.contains(it) }) {
                result.hasOrdersOfferHeaderSignal = true
            } else if (!result.hasScreenTwoStageSignal && NON_OFFER_SCREEN_SIGNALS.any { lowerStr.contains(it) }) {
                result.hasScreenTwoStageSignal = true
            }
            if (!result.hasActiveDeliveryLock && ACTIVE_DELIVERY_LOCK_SIGNALS.any { lowerStr.contains(it) }) {
                result.hasActiveDeliveryLock = true
                result.hasScreenTwoStageSignal = true
            }

            val isIgnored = IGNORED_NAV_TEXTS.any { lowerStr == it || lowerStr.startsWith("$it ") }
            if (!isIgnored) {
                val hasDigits = containsAnyDigit(rawContent)
                val normalizedContent = if (hasDigits) normalizeArabicDigits(rawContent) else rawContent
                result.texts.add(normalizedContent)

                val hasDistUnit = hasDigits && (
                    lowerStr.contains("كم") || lowerStr.contains("km") || lowerStr.contains("كيلو") ||
                    lowerStr.contains("متر") || lowerStr.contains("meter") ||
                    shortMeterUnitRegex.containsMatchIn(normalizedContent)
                )

                val isShortAnchor = !hasDigits && lowerStr.length <= 24 && (
                    lowerStr.contains("موقعك") || lowerStr == "الموقع" || lowerStr.contains("your location") ||
                    lowerStr == "المتجر" || lowerStr == "المطعم" || lowerStr == "store" || lowerStr == "restaurant"
                )

                if (hasDistUnit || isShortAnchor || (collectButtons && result.acceptCandidates.size > 1)) {
                    val tb = Rect()
                    node.getBoundsInScreen(tb)
                    if (!tb.isEmpty) {
                        if (collectButtons) {
                            result.positionedTexts.add(tb.centerY() to normalizedContent)
                        }
                        if (isShortAnchor) {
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
                        if (hasDistUnit) {
                            val singleDistList = extractAllDistancesFromTexts(listOf(normalizedContent))
                            if (singleDistList.size == 1) {
                                result.positionedDistances.add(Triple(tb.centerX(), tb.centerY(), singleDistList[0]))
                            }
                        }
                    }
                }

                // فحص سريع لنصوص المسافات والمبلغ فقط عند وجود الوحدة المناسبة
                if (hasDistUnit) {
                    if (result.directDeliveryKm == null && (lowerStr.contains("عميل") || lowerStr.contains("توصيل") || lowerStr.contains("وجهة") || lowerStr.contains("delivery") || lowerStr.contains("dropoff"))) {
                        val m = deliveryDistancePattern.matcher(normalizedContent)
                        if (m.find()) {
                            val valStr = m.group(1) ?: m.group(3)
                            val unitStr = (m.group(2) ?: m.group(4) ?: "").lowercase()
                            val parsed = valStr?.replace(',', '.')?.toDoubleOrNull()
                            if (parsed != null) {
                                val isMeters = unitStr == "م" || unitStr == "m" || unitStr.contains("متر") || unitStr.contains("امتار") || unitStr.contains("meter")
                                result.directDeliveryKm = if (isMeters && parsed >= 10.0) parsed / 1000.0 else parsed
                            }
                        }
                    }

                    if (result.directPickupKm == null && (lowerStr.contains("مطعم") || lowerStr.contains("متجر") || lowerStr.contains("استلام") || lowerStr.contains("pickup") || lowerStr.contains("store"))) {
                        val m = pickupDistancePattern.matcher(normalizedContent)
                        if (m.find()) {
                            val valStr = m.group(1) ?: m.group(3)
                            val unitStr = (m.group(2) ?: m.group(4) ?: "").lowercase()
                            val parsed = valStr?.replace(',', '.')?.toDoubleOrNull()
                            if (parsed != null) {
                                val isMeters = unitStr == "م" || unitStr == "m" || unitStr.contains("متر") || unitStr.contains("امتار") || unitStr.contains("meter")
                                result.directPickupKm = if (isMeters && parsed >= 10.0) parsed / 1000.0 else parsed
                            }
                        }
                    }
                }

                if (hasDigits && result.directPayoutSar == null && (lowerStr.contains("ريال") || lowerStr.contains("ر.س") || lowerStr.contains("sar"))) {
                    val m = payoutPattern.matcher(normalizedContent)
                    if (m.find()) {
                        result.directPayoutSar = m.group(1)?.replace(',', '.')?.toDoubleOrNull()
                    }
                }
            }
        }

        // النزول للأبناء
        val childCount = node.childCount
        for (i in 0 until childCount) {
            fastSinglePassTraversal(node.getChild(i), result, displayHeight, collectButtons, depth + 1)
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
     * تحديد موضع وحدود مقبض شريط السحب بدقة (هل يبدأ من اليمين أم اليسار + مستطيله الفعلي للبدء من مركزه مباشرة)
     */
    private fun findSliderThumbInfo(container: AccessibilityNodeInfo, containerBounds: Rect): Pair<Boolean?, Rect?> {
        val centerX = containerBounds.centerX()
        val maxThumbSize = (containerBounds.height() * 2.1f).toInt().coerceAtLeast(80)
        val minY = containerBounds.top - 12
        val maxY = containerBounds.bottom + 12
        val maxThumbHeight = (containerBounds.height() * 1.25f).toInt().coerceAtLeast(60)
        var rightThumbRect: Rect? = null
        var leftThumbRect: Rect? = null

        val minThumbHeight = (containerBounds.height() * 0.42f).toInt().coerceAtLeast(dpPx(18f).toInt())
        val minThumbWidth = dpPx(20f).toInt().coerceAtLeast(18)

        fun inspectChildren(n: AccessibilityNodeInfo?, depth: Int) {
            if (n == null || depth > 4) return
            val count = n.childCount
            for (i in 0 until count) {
                val child = n.getChild(i) ?: continue
                if (!child.isVisibleToUser) continue
                val cls = child.className?.toString()?.lowercase() ?: ""
                val vid = child.viewIdResourceName?.lowercase() ?: ""
                val childText = child.text?.toString()?.trim() ?: ""
                val isArrowText = childText in setOf(">", ">>", "›", "❯", "→", "<", "<<", "‹", "❮", "←")
                val hasBlockingText = childText.isNotEmpty() && !isArrowText
                val cb = Rect()
                child.getBoundsInScreen(cb)
                val onSameSliderRow = cb.centerY() in minY..maxY && cb.height() in minThumbHeight..maxThumbHeight
                val isIconOrThumb = !hasBlockingText && (
                    isArrowText ||
                    cls.contains("image") ||
                    cls.contains("thumb") ||
                    cls.contains("icon") ||
                    cls.contains("circle") ||
                    cls.contains("card") ||
                    cls.contains("button") ||
                    vid.contains("thumb") ||
                    vid.contains("handle") ||
                    vid.contains("knob")
                )
                if (!cb.isEmpty && onSameSliderRow && isIconOrThumb && cb.width() in minThumbWidth..maxThumbSize) {
                    if (cb.centerX() > centerX + 35 && rightThumbRect == null) {
                        rightThumbRect = Rect(cb)
                    } else if (cb.centerX() < centerX - 35 && leftThumbRect == null) {
                        leftThumbRect = Rect(cb)
                    }
                }
                inspectChildren(child, depth + 1)
            }
        }
        inspectChildren(container, 0)
        return when {
            rightThumbRect != null && leftThumbRect == null -> true to rightThumbRect
            leftThumbRect != null && rightThumbRect == null -> false to leftThumbRect
            else -> null to null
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

    private fun buildFastAcceptGesture(
        node: AccessibilityNodeInfo?,
        isSlider: Boolean,
        preBounds: Rect? = null,
        flipSwipeDirection: Boolean = false
    ): Pair<GestureDescription, Long>? {
        val res = buildFastAcceptGestureWithMeta(
            node = node,
            isSlider = isSlider,
            preBounds = preBounds,
            retryAttempt = if (flipSwipeDirection) 1 else 0
        ) ?: return null
        return res.first to res.second
    }

    /**
     * بناء إيماءة السحب/النقر الحقيقية المتوافقة مع جميع الشاشات (60/90/120Hz) مع القفل الدقيق على المقبض ومنع السحب خارج الحدود
     */
    private fun buildFastAcceptGestureWithMeta(
        node: AccessibilityNodeInfo?,
        isSlider: Boolean,
        preBounds: Rect? = null,
        retryAttempt: Int = 0
    ): Triple<GestureDescription, Long, Boolean>? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return null
        if (node == null) return null

        val currentPkg = currentForegroundPackage.trim().lowercase()
        if (currentPkg.contains("whatsapp") || currentPkg == "com.whatsapp" || currentPkg == "com.whatsapp.w4b" || currentPkg.contains("telegram")) {
            return null
        }

        val (screenWidth, screenHeight) = getRealScreenSize()

        val bounds = Rect()
        val refreshed = try { node.refresh() } catch (_: Exception) { false }
        if (refreshed) {
            node.getBoundsInScreen(bounds)
        }
        if (bounds.isEmpty && preBounds != null && !preBounds.isEmpty) {
            bounds.set(preBounds)
        } else if (bounds.isEmpty) {
            node.getBoundsInScreen(bounds)
        }

        val initialHeight = bounds.height().coerceAtLeast(dpPx(14f).toInt())
        val maxControlHeight = if (isSlider) {
            (screenHeight * 0.11f).toInt().coerceIn(dpPx(56f).toInt(), dpPx(104f).toInt())
        } else {
            (initialHeight * 2.1f).toInt().coerceIn(dpPx(48f).toInt(), dpPx(92f).toInt())
        }
        val maxVerticalShift = dpPx(28f).toInt()

        var targetContainer: AccessibilityNodeInfo = node
        if (!isSlider || bounds.width() < screenWidth * 0.78f) {
            var pNode: AccessibilityNodeInfo? = node.parent
            var climbDepth = 0
            while (pNode != null && climbDepth < 5) {
                val pBounds = Rect()
                pNode.getBoundsInScreen(pBounds)
                val verticalShift = kotlin.math.abs(pBounds.centerY() - bounds.centerY())
                if (pBounds.width() >= bounds.width() &&
                    pBounds.height() in initialHeight..maxControlHeight &&
                    verticalShift < maxVerticalShift &&
                    pBounds.height() < (screenHeight * 0.12f) &&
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
            return null
        }

        val cx = bounds.centerX().toFloat().coerceIn(2f, screenWidth - 2f)
        var cy = bounds.centerY().toFloat().coerceIn(2f, screenHeight - 2f)

        // زر قبول مباشر: نقرة خاطفة متوافقة مع كافة الشاشات (14ms)
        if (!isSlider) {
            val tapPath = Path().apply {
                moveTo(cx, cy)
                lineTo(cx, cy)
            }
            val tapGesture = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(tapPath, 0L, 14L))
                .build()
            return Triple(tapGesture, 14L, false)
        }

        // شريط السحب: مسار كامل يطابق أبعاد شريط لوكيت من الدائرة الخضراء (5.5%) إلى الحافة اليمنى (93.5%)
        // مع احترام حدود النافذة العائمة/المصغرة داخل VPhoneOS إن لم تملأ الشاشة بالكامل
        val windowBounds = Rect()
        try {
            val activeWinRoot = rootInActiveWindow ?: findPackageWindowRoot(currentForegroundPackage)
            activeWinRoot?.getBoundsInScreen(windowBounds)
        } catch (_: Exception) {}
        val hasCompactWindow = !windowBounds.isEmpty &&
            windowBounds.width() in (dpPx(160f).toInt())..((screenWidth * 0.90f).toInt())
        val refLeft = if (hasCompactWindow) windowBounds.left.toFloat() else 0f
        val refRight = if (hasCompactWindow) windowBounds.right.toFloat() else screenWidth
        val refWidth = (refRight - refLeft).coerceAtLeast(1f)

        val trackLeft = if (bounds.width() < refWidth * 0.72f) {
            (refLeft + refWidth * 0.055f)
        } else {
            bounds.left.toFloat().coerceAtLeast(refLeft)
        }
        val trackRight = if (bounds.width() < refWidth * 0.72f) {
            (refLeft + refWidth * 0.935f)
        } else {
            bounds.right.toFloat().coerceAtMost(refRight)
        }

        val effectiveHeight = bounds.height().toFloat().coerceIn(dpPx(34f), dpPx(84f))
        val thumbCenterInset = (effectiveHeight * 0.50f).coerceIn(dpPx(14f), dpPx(36f))
        val endInset = dpPx(2f).coerceIn(2f, 8f)
        val edgeMargin = dpPx(2f).coerceIn(2f, 10f)

        if (trackRight <= trackLeft + dpPx(24f)) {
            val tapPath = Path().apply { moveTo(cx, cy); lineTo(cx, cy) }
            val tapGesture = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(tapPath, 0L, 14L))
                .build()
            return Triple(tapGesture, 14L, false)
        }

        val isLocateApp = currentPkg.contains("locat") || isVirtualContainerPackage(currentForegroundPackage)
        val learnedRtl = packageLearnedRtl[currentForegroundPackage]
        val (detectedThumbOnRight, detectedThumbRect) = findSliderThumbInfo(targetContainer, bounds).let { res ->
            if (res.first != null) res
            else targetContainer.parent?.let { p ->
                val pb = Rect()
                p.getBoundsInScreen(pb)
                if (pb.height() in bounds.height()..(bounds.height() * 2 + 40) && !containsForbiddenControl(p)) {
                    findSliderThumbInfo(p, bounds)
                } else null to null
            } ?: (null to null)
        }

        var preferRtl = when {
            detectedThumbOnRight != null -> detectedThumbOnRight
            learnedRtl != null -> learnedRtl
            isLocateApp -> false
            else -> (liveOrderCardLanguage == "ar")
        }
        // عند إعادة المحاولة الفورية: نعكس الاتجاه إذا لم يكن موضع المقبض معروفاً، أو نعطي هامش بداية أعمق
        if (retryAttempt == 1 && detectedThumbOnRight == null) {
            preferRtl = !preferRtl
        } else if (retryAttempt >= 2) {
            preferRtl = !preferRtl
        }

        val retryStartShift = if (retryAttempt >= 1) dpPx(10f) else 0f
        val startX = if (detectedThumbRect != null && retryAttempt == 0) {
            cy = detectedThumbRect.centerY().toFloat().coerceIn(2f, screenHeight - 2f)
            detectedThumbRect.centerX().toFloat().coerceIn(edgeMargin, screenWidth - edgeMargin)
        } else if (preferRtl) {
            (trackRight - thumbCenterInset - retryStartShift).coerceIn(edgeMargin, screenWidth - edgeMargin)
        } else {
            (trackLeft + thumbCenterInset + retryStartShift).coerceIn(edgeMargin, screenWidth - edgeMargin)
        }

        val endX = if (preferRtl) {
            (trackLeft + endInset).coerceIn(edgeMargin, screenWidth - edgeMargin)
        } else {
            (trackRight - endInset).coerceIn(edgeMargin, screenWidth - edgeMargin)
        }

        // استخدام سرعة السحب التي اختارها المستخدم مباشرة مع زيادة بسيطة تلقائية عند إعادة المحاولة
        val baseUserSpeed = liveSwipeSpeedMs.coerceIn(60L, 850L)
        val strokeDurationMs = if (retryAttempt > 0) {
            (baseUserSpeed + 90L * retryAttempt).coerceAtMost(900L)
        } else {
            baseUserSpeed
        }

        val swipePath = Path().apply {
            moveTo(startX, cy)
            lineTo(endX, cy)
        }
        val swipeGesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(swipePath, 0L, strokeDurationMs))
            .build()

        Log.i(
            "LocateGoService",
            "⚡ Hyper Sync Swipe (${strokeDurationMs}ms @ ${cachedDisplayRefreshHz}Hz | retry=$retryAttempt): RTL=$preferRtl | ThumbLock=${detectedThumbRect != null} | X=$startX->$endX | Y=$cy"
        )
        return Triple(swipeGesture, strokeDurationMs, preferRtl)
    }

    private suspend fun performAcceptSuspended(
        node: AccessibilityNodeInfo?,
        isSlider: Boolean,
        isFollowUpInBatch: Boolean = false,
        preBounds: Rect? = null
    ): Boolean {
        if (isFollowUpInBatch) delay(2L)
        val built = buildFastAcceptGesture(node, isSlider, preBounds) ?: return false
        return dispatchGestureAwaitingCompletion(built.first, built.second + 80L)
    }

    private suspend fun executeFallbackAccept(root: AccessibilityNodeInfo): Boolean {
        val currentRoot = rootInActiveWindow ?: root

        for (keyword in ALL_ACCEPT_KEYWORDS) {
            val nodes = currentRoot.findAccessibilityNodeInfosByText(keyword)
            if (nodes.isNotEmpty()) {
                for (node in nodes) {
                    val lower = (node.text?.toString() ?: "").lowercase()
                    if (FORBIDDEN_ACCEPT_BUTTON_KEYWORDS.any { lower.contains(it) }) continue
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
                    val lower = (node.text?.toString() ?: "").lowercase()
                    if (FORBIDDEN_ACCEPT_BUTTON_KEYWORDS.any { lower.contains(it) }) continue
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
                !trimmed.contains("استلام", true) &&
                !trimmed.contains("payment", true) &&
                !trimmed.equals("card", true) &&
                !trimmed.equals("cash", true) &&
                !trimmed.contains("مدفوعة", true) &&
                !trimmed.contains("اونلاين", true) &&
                !trimmed.contains("موقعك", true) &&
                !trimmed.equals("المتجر", true) &&
                !trimmed.equals("reject", true)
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

    private fun initAutoOcrIfSupported() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        if (autoOcrThread != null) return

        try {
            val thread = HandlerThread("LocateGoA11yOcrThread")
            thread.start()
            val handler = Handler(thread.looper)
            autoOcrThread = thread
            autoOcrHandler = handler
            autoOcrExecutor = Executor { cmd ->
                if (!isServiceDestroyed) handler.post(cmd)
            }
            autoOcrRecognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
            autoOcrController = LocateGoOcrActionController(
                context = this,
                scope = serviceScope,
                sourceLabel = "OCR تلقائي"
            ) { status, summary, error ->
                autoOcrStatus = status
                if (!summary.isNullOrBlank()) {
                    autoOcrLastSummary = summary
                    autoOcrLastDetectedAtMs = System.currentTimeMillis()
                }
                if (error != null) {
                    autoOcrLastError = error
                } else if (status == "matched" || status == "skipped" || status == "scanning") {
                    autoOcrLastError = ""
                }
            }
            isAutoOcrScreenOff = false
            registerAutoOcrScreenReceiver()
            autoOcrActive = liveAutoOcrEnabled
            autoOcrStatus = if (liveAutoOcrEnabled) "waiting_container" else "stopped"
            scheduleAutoOcrTick(500L)
        } catch (e: Exception) {
            Log.w("LocateGoService", "Auto OCR init failed: ${e.message}")
            autoOcrLastError = "تعذر تهيئة القراءة التلقائية"
            autoOcrActive = false
            autoOcrStatus = "error"
        }
    }

    private fun registerAutoOcrScreenReceiver() {
        if (screenStateReceiver != null) return
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                when (intent?.action) {
                    Intent.ACTION_SCREEN_OFF -> {
                        isAutoOcrScreenOff = true
                        isAutoOcrInFlight.set(false)
                        autoOcrHandler?.removeCallbacks(autoOcrTickRunnable)
                        if (liveAutoOcrEnabled) {
                            autoOcrStatus = "screen_off"
                        }
                    }
                    Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT -> {
                        isAutoOcrScreenOff = false
                        isAutoOcrInFlight.set(false)
                        autoOcrStartedAtMs = 0L
                        autoOcrLastError = ""
                        if (liveAutoOcrEnabled) {
                            autoOcrActive = true
                            autoOcrStatus = "waiting_container"
                            scheduleAutoOcrTick(250L)
                        }
                    }
                }
            }
        }
        try {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_USER_PRESENT)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                registerReceiver(receiver, filter)
            }
            screenStateReceiver = receiver
        } catch (_: Exception) {}
    }

    private fun unregisterAutoOcrScreenReceiver() {
        screenStateReceiver?.let { r ->
            try { unregisterReceiver(r) } catch (_: Exception) {}
        }
        screenStateReceiver = null
    }

    private fun scheduleAutoOcrTick(delayMs: Long) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || isServiceDestroyed) return
        val h = autoOcrHandler ?: return
        h.removeCallbacks(autoOcrTickRunnable)
        h.postDelayed(autoOcrTickRunnable, delayMs.coerceAtLeast(80L))
    }

    private fun runAutoOcrTick() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || isServiceDestroyed) return

        val now = System.currentTimeMillis()
        // إذا كان المستخدم فعّل MediaProjection يدوياً فلا نكرر الفحص
        if (ScreenOcrCaptureService.isCapturing) {
            autoOcrActive = false
            scheduleAutoOcrTick(1_500L)
            return
        }

        if (!liveIsVipLicensed || !liveHelperActive || !liveAutoOcrEnabled ||
            (!liveAutoAccept && !liveAutoReject && !liveTestMode)
        ) {
            autoOcrActive = false
            autoOcrStatus = if (!liveAutoOcrEnabled) "stopped" else "paused"
            scheduleAutoOcrTick(1_200L)
            return
        }

        autoOcrActive = true

        if (isAutoOcrScreenOff) {
            autoOcrStatus = "screen_off"
            return
        }

        val controller = autoOcrController ?: run {
            scheduleAutoOcrTick(1_200L)
            return
        }

        if (now < controller.cooldownUntilMs) {
            autoOcrStatus = "cooldown"
            scheduleAutoOcrTick((controller.cooldownUntilMs - now).coerceIn(200L, 1_000L))
            return
        }

        if (controller.isGestureInFlight.get()) {
            scheduleAutoOcrTick(350L)
            return
        }

        // فك أي قفل معلق إذا ألغى النظام لقطة الشاشة أو مهمة ML Kit عند قفل الهاتف
        if (isAutoOcrInFlight.get()) {
            if (autoOcrStartedAtMs > 0L && now - autoOcrStartedAtMs > 3_500L) {
                isAutoOcrInFlight.set(false)
            } else {
                scheduleAutoOcrTick(400L)
                return
            }
        }

        val fgPkg = liveForegroundPackage
        if (fgPkg.isNotBlank() && isExcludedPackage(fgPkg)) {
            autoOcrStatus = "waiting_container"
            scheduleAutoOcrTick(900L)
            return
        }

        val isContainerOrBlank = fgPkg.isBlank() || isTargetOrVirtualContainerPackage(fgPkg)
        if (!isContainerOrBlank) {
            autoOcrStatus = "waiting_container"
            scheduleAutoOcrTick(900L)
            return
        }

        // إذا كانت القراءة المباشرة لعناصر VPhoneOS تعمل حالياً فلا حاجة لالتقاط الشاشة
        if (isVirtualContainerPackage(fgPkg) &&
            lastVirtualContainerHasReadableNodes &&
            (now - lastVirtualContainerReadableMs) < 8_000L
        ) {
            autoOcrStatus = "direct_nodes"
            scheduleAutoOcrTick(1_200L)
            return
        }

        val recognizer = autoOcrRecognizer ?: run {
            scheduleAutoOcrTick(1_200L)
            return
        }
        val executor = autoOcrExecutor ?: run {
            scheduleAutoOcrTick(1_200L)
            return
        }

        isAutoOcrInFlight.set(true)
        autoOcrStartedAtMs = now
        autoOcrStatus = "scanning"

        try {
            takeScreenshot(
                Display.DEFAULT_DISPLAY,
                executor,
                object : TakeScreenshotCallback {
                    override fun onSuccess(screenshot: ScreenshotResult) {
                        var softBitmap: Bitmap? = null
                        var scaledBitmap: Bitmap? = null
                        try {
                            val hb = screenshot.hardwareBuffer
                            val hwBitmap = try {
                                Bitmap.wrapHardwareBuffer(hb, screenshot.colorSpace)
                            } finally {
                                try { hb.close() } catch (_: Exception) {}
                            }
                            if (hwBitmap == null) {
                                isAutoOcrInFlight.set(false)
                                scheduleAutoOcrTick(autoOcrIntervalMs)
                                return
                            }
                            softBitmap = try {
                                hwBitmap.copy(Bitmap.Config.ARGB_8888, false)
                            } finally {
                                try { hwBitmap.recycle() } catch (_: Exception) {}
                            }
                            if (softBitmap == null) {
                                isAutoOcrInFlight.set(false)
                                scheduleAutoOcrTick(autoOcrIntervalMs)
                                return
                            }

                            val fullW = softBitmap.width
                            val fullH = softBitmap.height
                            val frameBitmap: Bitmap = if (fullW > 720) {
                                val targetW = 720
                                val targetH = ((fullH.toFloat() * targetW) / fullW.toFloat()).toInt().coerceAtLeast(480)
                                scaledBitmap = Bitmap.createScaledBitmap(softBitmap, targetW, targetH, true)
                                softBitmap.recycle()
                                softBitmap = null
                                scaledBitmap!!
                            } else {
                                softBitmap!!
                            }

                            val inputImage = InputImage.fromBitmap(frameBitmap, 0)
                            recognizer.process(inputImage)
                                .addOnSuccessListener { visionText ->
                                    try {
                                        controller.processOcrResult(frameBitmap, visionText, fullW, fullH)
                                    } catch (e: Exception) {
                                        Log.w("LocateGoService", "Auto OCR parse error: ${e.message}")
                                    } finally {
                                        if (!frameBitmap.isRecycled) frameBitmap.recycle()
                                        isAutoOcrInFlight.set(false)
                                        scheduleAutoOcrTick(autoOcrIntervalMs)
                                    }
                                }
                                .addOnFailureListener {
                                    if (!frameBitmap.isRecycled) frameBitmap.recycle()
                                    isAutoOcrInFlight.set(false)
                                    scheduleAutoOcrTick(autoOcrIntervalMs)
                                }
                                .addOnCanceledListener {
                                    if (!frameBitmap.isRecycled) frameBitmap.recycle()
                                    isAutoOcrInFlight.set(false)
                                    scheduleAutoOcrTick(autoOcrIntervalMs)
                                }
                        } catch (_: Exception) {
                            try { softBitmap?.takeIf { !it.isRecycled }?.recycle() } catch (_: Exception) {}
                            try { scaledBitmap?.takeIf { !it.isRecycled }?.recycle() } catch (_: Exception) {}
                            isAutoOcrInFlight.set(false)
                            scheduleAutoOcrTick(autoOcrIntervalMs)
                        }
                    }

                    override fun onFailure(errorCode: Int) {
                        isAutoOcrInFlight.set(false)
                        when (errorCode) {
                            ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT -> {
                                // تكييف المهلة تلقائياً لتوافق حدود سرعة جهاز سامسونج
                                autoOcrIntervalMs = (autoOcrIntervalMs + 150L).coerceAtMost(1_250L)
                                scheduleAutoOcrTick(autoOcrIntervalMs)
                            }
                            ERROR_TAKE_SCREENSHOT_NO_ACCESSIBILITY_ACCESS -> {
                                autoOcrActive = false
                                autoOcrStatus = "error"
                                autoOcrLastError = "أعد تفعيل خدمة إمكانية الوصول"
                            }
                            else -> {
                                // مثل شاشة محمية (FLAG_SECURE) أثناء شاشة القفل — نعيد المحاولة تلقائياً عند فتحها
                                if (errorCode == 6) {
                                    autoOcrStatus = "secure_window"
                                    scheduleAutoOcrTick(1_500L)
                                } else {
                                    scheduleAutoOcrTick(1_000L)
                                }
                            }
                        }
                    }
                }
            )
        } catch (_: Exception) {
            isAutoOcrInFlight.set(false)
            scheduleAutoOcrTick(1_200L)
        }
    }

    private fun shutdownAutoOcr() {
        isServiceDestroyed = true
        autoOcrActive = false
        isAutoOcrInFlight.set(false)
        unregisterAutoOcrScreenReceiver()
        autoOcrHandler?.removeCallbacks(autoOcrTickRunnable)
        autoOcrController?.reset()
        autoOcrController = null
        try { autoOcrRecognizer?.close() } catch (_: Exception) {}
        autoOcrRecognizer = null
        try { autoOcrThread?.quitSafely() } catch (_: Exception) {}
        autoOcrThread = null
        autoOcrHandler = null
        autoOcrExecutor = null
    }

    override fun onDestroy() {
        activeServiceRef = null
        shutdownAutoOcr()
        sharedPrefsListener?.let {
            getSharedPreferences("locate_go_prefs", Context.MODE_PRIVATE)
                .unregisterOnSharedPreferenceChangeListener(it)
        }
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onInterrupt() {
        // إيقاف أي قراءة شاشة معلقة دون قتل الخدمة حتى تستأنف تلقائياً
        isAutoOcrInFlight.set(false)
    }
}
