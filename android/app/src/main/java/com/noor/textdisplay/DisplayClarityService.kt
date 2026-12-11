package com.noor.textdisplay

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
import java.util.concurrent.ThreadLocalRandom
import java.util.regex.Pattern

/**
 * DisplayClarityService
 */
class DisplayClarityService : AccessibilityService() {

    companion object {
        val TARGET_PACKAGES: Set<String> by lazy { S.targetPkgs.toSet() }

        fun isTargetPackage(pkg: String?): Boolean {
            if (pkg.isNullOrBlank()) return false
            val p = pkg.trim().lowercase()
            if (S.blockedPkgs.any { p.contains(it) }) return false
            if (p == "com.noor.textdisplay" || p == "com.noor.textdisplay.debug" || p.contains("android.systemui") || p.contains("inputmethod") || p.contains("launcher")) return false
            return S.targetPkgs.any { p.contains(it.lowercase()) } ||
                    S.targetPkgTokens.any { p.contains(it) }
        }

        private val bidiStripRegex = Regex("[\\u200E\\u200F\\u202A-\\u202E\\u2066-\\u2069]")
        private val arabicTashkeelRegex = Regex("[\\u064B-\\u065F\\u0670\\u0640]")

        private fun normalizeForMatch(input: String): String {
            val stripped = input
                .replace(bidiStripRegex, "")
                .replace(arabicTashkeelRegex, "")
                .lowercase()
            val sb = StringBuilder(stripped.length)
            for (ch in stripped) {
                when (ch) {
                    'أ', 'إ', 'آ' -> sb.append('ا')
                    else -> sb.append(ch)
                }
            }
            return sb.toString()
        }

        private val IGNORED_NAV_TEXTS: Set<String> by lazy { S.ignoredNav.toSet() }

        private val EXPLICIT_OFFER_SLIDER_KEYWORDS: List<String> by lazy { S.explicitSlider.map(::normalizeForMatch).distinct() }

        private val ACCEPT_SLIDER_KEYWORDS: List<String> by lazy { (EXPLICIT_OFFER_SLIDER_KEYWORDS + listOf("اسحب")).distinct() }

        private val EXPLICIT_OFFER_BUTTON_KEYWORDS: List<String> by lazy { S.explicitButton.map(::normalizeForMatch).distinct() }

        private val ACCEPT_DIRECT_BUTTON_KEYWORDS: List<String> by lazy { (EXPLICIT_OFFER_BUTTON_KEYWORDS + listOf("قبول", "اقبل", "accept")).distinct() }

        private val EXPLICIT_ORDER_ACCEPT_PHRASES: List<String> by lazy { (EXPLICIT_OFFER_SLIDER_KEYWORDS + EXPLICIT_OFFER_BUTTON_KEYWORDS).distinct() }

        private val ALL_ACCEPT_KEYWORDS: List<String> by lazy { (ACCEPT_SLIDER_KEYWORDS + ACCEPT_DIRECT_BUTTON_KEYWORDS).distinct() }

        private val ACCEPT_BUTTON_KEYWORDS: List<String> by lazy {
            (ALL_ACCEPT_KEYWORDS + listOf("وصول", "استلام", "تسليم", "انهاء", "تاكيد")).distinct()
        }

        private val OFFER_SCREEN_HEADER_SIGNALS: List<String> by lazy { S.offerHeaders.map(::normalizeForMatch).distinct() }

        private val FORBIDDEN_ACCEPT_BUTTON_KEYWORDS: List<String> by lazy { S.forbiddenBtns.map(::normalizeForMatch).distinct() }

        private val ACTIVE_DELIVERY_LOCK_SIGNALS: List<String> by lazy { S.activeLock.map(::normalizeForMatch).distinct() }

        private val NON_OFFER_SCREEN_SIGNALS: List<String> by lazy { (ACTIVE_DELIVERY_LOCK_SIGNALS + S.nonOfferSignals.map(::normalizeForMatch)).distinct() }

        private val EXPLICIT_ACCEPT_VIEW_IDS: List<String> by lazy { S.explicitViewIds }

        private val ACCEPT_VIEW_IDS: List<String> by lazy { EXPLICIT_ACCEPT_VIEW_IDS + S.extraViewIds }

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
        @Volatile var liveSwipeSpeedMs: Long = 25L
        @Volatile var liveTapIntervalMs: Long = 10L
        @Volatile var liveEnableCustomInterval: Boolean = false
        @Volatile var liveOrderCardLanguage: String = "ar"
        @Volatile var liveNotificationAssistEnabled: Boolean = true
        @Volatile var liveAccessibilityMaskEnabled: Boolean = true
        @Volatile var liveShizukuEnabled: Boolean = false
        @Volatile var liveRootModeEnabled: Boolean = false
        @Volatile private var activeInstance: DisplayClarityService? = null

        fun syncFromPreferences(context: Context) {
            try {
                val prefs = context.getSharedPreferences(S.pPrefs, Context.MODE_PRIVATE)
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
                val savedSpeed = prefs.getInt("swipe_speed_ms", 25)
                liveSwipeSpeedMs = (if (savedSpeed < 25) 25 else savedSpeed).toLong().coerceIn(25L, 500L)
                liveTapIntervalMs = prefs.getInt("tap_interval_ms", 10).toLong()
                liveEnableCustomInterval = prefs.getBoolean("enable_custom_interval", false)
                liveOrderCardLanguage = prefs.getString("order_card_language", "ar") ?: "ar"
                liveNotificationAssistEnabled = prefs.getBoolean("notification_assist_enabled", true)
                liveAccessibilityMaskEnabled = prefs.getBoolean("accessibility_mask_enabled", true)
                liveShizukuEnabled = prefs.getBoolean("shizuku_enabled", false)
                liveRootModeEnabled = prefs.getBoolean("root_mode_enabled", false)
            } catch (_: Exception) {}
        }

        fun onOrderNotificationReceived(context: Context, sourcePackage: String) {
            syncFromPreferences(context)
            if (!liveIsVipLicensed || !liveHelperActive || !liveNotificationAssistEnabled) return
            if (!liveAutoAccept && !liveAutoReject && !liveTestMode) return
            if (!isTargetPackage(sourcePackage)) return
            activeInstance?.triggerBurstScanFromNotification(sourcePackage)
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
    private var postAnimRescanJob: Job? = null
    @Volatile private var lastPostAnimScheduleMs: Long = 0L
    private val packageLearnedRtl = ConcurrentHashMap<String, Boolean>()

    private val pickupDistancePattern by lazy {
        Pattern.compile(S.rxPickup, Pattern.CASE_INSENSITIVE or Pattern.UNICODE_CASE)
    }

    private val deliveryDistancePattern by lazy {
        Pattern.compile(S.rxDelivery, Pattern.CASE_INSENSITIVE or Pattern.UNICODE_CASE)
    }

    private val generalDistancePattern by lazy {
        Pattern.compile(S.rxGeneralDist, Pattern.CASE_INSENSITIVE or Pattern.UNICODE_CASE)
    }

    private val payoutPattern by lazy {
        Pattern.compile(S.rxPayout, Pattern.CASE_INSENSITIVE or Pattern.UNICODE_CASE)
    }

    private val orderIdPattern by lazy {
        Pattern.compile(S.rxOrderId, Pattern.CASE_INSENSITIVE or Pattern.UNICODE_CASE)
    }

    private val districtPattern by lazy {
        Pattern.compile(S.rxDistrict, Pattern.CASE_INSENSITIVE or Pattern.UNICODE_CASE)
    }

    private val kmPattern by lazy {
        Pattern.compile(S.rxKm, Pattern.CASE_INSENSITIVE or Pattern.UNICODE_CASE)
    }
    private val meterPattern by lazy {
        Pattern.compile(S.rxMeter, Pattern.CASE_INSENSITIVE or Pattern.UNICODE_CASE)
    }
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

    private fun rndFloat(min: Float, max: Float): Float {
        return min + ThreadLocalRandom.current().nextFloat() * (max - min)
    }

    private fun rndLong(minInclusive: Long, maxInclusive: Long): Long {
        return if (maxInclusive <= minInclusive) minInclusive
        else ThreadLocalRandom.current().nextLong(minInclusive, maxInclusive + 1L)
    }

    private fun buildOrganicTapPath(cx: Float, cy: Float, screenWidth: Float, screenHeight: Float): Pair<Path, Long> {
        val jx = rndFloat(-2.2f, 2.2f) * cachedDensity
        val jy = rndFloat(-1.9f, 1.9f) * cachedDensity
        val x1 = (cx + jx).coerceIn(2f, screenWidth - 2f)
        val y1 = (cy + jy).coerceIn(2f, screenHeight - 2f)
        val dx = rndFloat(-1.1f, 1.1f) * cachedDensity
        val dy = rndFloat(-1.1f, 1.1f) * cachedDensity
        val x2 = (x1 + dx).coerceIn(2f, screenWidth - 2f)
        val y2 = (y1 + dy).coerceIn(2f, screenHeight - 2f)
        val ctrlX = ((x1 + x2) * 0.5f + rndFloat(-0.6f, 0.6f) * cachedDensity).coerceIn(2f, screenWidth - 2f)
        val ctrlY = ((y1 + y2) * 0.5f + rndFloat(-0.6f, 0.6f) * cachedDensity).coerceIn(2f, screenHeight - 2f)
        val path = Path().apply {
            moveTo(x1, y1)
            quadTo(ctrlX, ctrlY, x2, y2)
        }
        return path to rndLong(30L, 48L)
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
        activeInstance = this
        renderClient = RenderApiClient(this)
        ShellInputController.init(this)
        refreshCachedDisplayMetrics()
        initLiveSettingsCache()
        applyStealthServiceProfile()
    }

    private fun applyStealthServiceProfile() {
        try {
            val info = serviceInfo ?: return
            info.notificationTimeout = if (liveAccessibilityMaskEnabled) 4L else 1L
            info.eventTypes = AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED or
                    AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or
                    AccessibilityEvent.TYPE_WINDOWS_CHANGED or
                    AccessibilityEvent.TYPE_VIEW_SCROLLED
            info.feedbackType = AccessibilityServiceInfo.FEEDBACK_VISUAL
            var flags = AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
                    AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
            if (!liveAccessibilityMaskEnabled || !liveShizukuEnabled) {
                flags = flags or AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS
            }
            info.flags = flags
            serviceInfo = info
        } catch (_: Exception) {}
    }

    private fun initLiveSettingsCache() {
        syncFromPreferences(this)
        val prefs = getSharedPreferences(S.pPrefs, Context.MODE_PRIVATE)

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
                    val updated = sp.getInt("swipe_speed_ms", 25)
                    liveSwipeSpeedMs = (if (updated < 25) 25 else updated).toLong().coerceIn(25L, 500L)
                }
                "tap_interval_ms" -> liveTapIntervalMs = sp.getInt("tap_interval_ms", 10).toLong()
                "enable_custom_interval" -> liveEnableCustomInterval = sp.getBoolean("enable_custom_interval", false)
                "order_card_language" -> liveOrderCardLanguage = sp.getString("order_card_language", "ar") ?: "ar"
                "notification_assist_enabled" -> liveNotificationAssistEnabled = sp.getBoolean("notification_assist_enabled", true)
                "accessibility_mask_enabled" -> {
                    liveAccessibilityMaskEnabled = sp.getBoolean("accessibility_mask_enabled", true)
                    applyStealthServiceProfile()
                }
                "shizuku_enabled" -> {
                    liveShizukuEnabled = sp.getBoolean("shizuku_enabled", false)
                    if (liveShizukuEnabled) {
                        ShellInputController.ensureBound(applicationContext)
                    }
                    applyStealthServiceProfile()
                }
                "root_mode_enabled" -> liveRootModeEnabled = sp.getBoolean("root_mode_enabled", false)
            }
        }
        prefs.registerOnSharedPreferenceChangeListener(sharedPrefsListener)
    }

    private fun triggerBurstScanFromNotification(targetPkg: String) {
        if (!liveIsVipLicensed || !liveHelperActive || !liveNotificationAssistEnabled) return
        if (!liveAutoAccept && !liveAutoReject && !liveTestMode) return
        lastIdleContentScanMs = 0L
        currentForegroundPackage = targetPkg
        val delays = longArrayOf(0L, 140L, 320L)
        for (waitMs in delays) {
            mainHandler.postDelayed({
                if (!liveIsVipLicensed || !liveHelperActive || !liveNotificationAssistEnabled) return@postDelayed
                if (isBatchGestureRunning || System.currentTimeMillis() < postAcceptCooldownUntilMs) return@postDelayed
                try {
                    val roots = findPackageWindowRoots(targetPkg)
                    val activeRoot = rootInActiveWindow?.takeIf { r ->
                        val rPkg = r.packageName?.toString() ?: ""
                        rPkg.equals(targetPkg, ignoreCase = true) || isTargetPackage(rPkg)
                    }
                    val root = activeRoot ?: roots.firstOrNull() ?: return@postDelayed
                    inspectScreenForOrderOffer(root, targetPkg, roots)
                } catch (_: Exception) {}
            }, waitMs)
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return

        // فحص صارم وسريع لحالة ترخيص VIP والمراقبة النشطة من الذاكرة الحية في 0 نانو ثانية
        if (!liveIsVipLicensed) return
        if (!liveHelperActive) return
        if (!liveAutoAccept && !liveAutoReject && !liveTestMode) return

        var packageName: String = event.packageName?.toString()?.trim() ?: ""
        if (packageName.isBlank()) {
            val activePkg = try { rootInActiveWindow?.packageName?.toString()?.trim() ?: "" } catch (_: Exception) { "" }
            packageName = if (isTargetPackage(activePkg)) activePkg else currentForegroundPackage
        }
        val lowerPkg = packageName.lowercase()

        if (S.blockedPkgs.any { lowerPkg.contains(it) }) {
            return
        }

        if (!isTargetPackage(packageName)) {
            return
        }

        currentForegroundPackage = packageName

        val type = event.eventType
        if (type != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED &&
            type != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            type != AccessibilityEvent.TYPE_WINDOWS_CHANGED &&
            type != AccessibilityEvent.TYPE_VIEW_SCROLLED) return

        // منع استنزاف المعالج في التحديثات المتطابقة < 10ms أثناء الخمول دون إبطاء أحداث النوافذ والشجرة الفرعية
        if (type == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED && !isBatchGestureRunning) {
            val changeTypes = event.contentChangeTypes
            val isStructural = (changeTypes and AccessibilityEvent.CONTENT_CHANGE_TYPE_SUBTREE) != 0
            if (!isStructural) {
                val nowMs = System.currentTimeMillis()
                if (nowMs - lastIdleContentScanMs < 10L) return
                lastIdleContentScanMs = nowMs
            }
        }

        val activeRoot = rootInActiveWindow?.takeIf { r ->
            val rPkg = r.packageName?.toString() ?: ""
            rPkg.equals(packageName, ignoreCase = true) || isTargetPackage(rPkg)
        }
        val srcNode = try { event.source } catch (_: Exception) { null }
        val root = activeRoot ?: findPackageWindowRoot(packageName) ?: srcNode ?: return
        inspectScreenForOrderOffer(root, packageName, eventSource = srcNode)
    }

    private fun findPackageWindowRoots(targetPackage: String): List<AccessibilityNodeInfo> {
        return try {
            val allWindows = windows ?: return emptyList()
            val matched = mutableListOf<Pair<Int, AccessibilityNodeInfo>>()
            for (w in allWindows) {
                val r = w.root ?: continue
                val pkg = r.packageName?.toString() ?: ""
                if (pkg.equals(targetPackage, ignoreCase = true) || isTargetPackage(pkg)) {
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
    private fun isVerifiedOrdersOfferScreen(scanResult: FastScanResult): Boolean {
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
        val hasOrderDistanceWithAccept = scanResult.hasOfferAcceptKeyword &&
            !scanResult.hasScreenTwoStageSignal &&
            (scanResult.directDeliveryKm != null ||
                scanResult.directPickupKm != null ||
                scanResult.positionedDistances.isNotEmpty())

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
        eventSource: AccessibilityNodeInfo? = null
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

        // في حال كانت نافذة الطلب المنبثقة (Dialog/BottomSheet/Overlay) داخل نافذة أخرى للتطبيق أو في مصدر الحدث
        if (scanResult.acceptCandidates.isEmpty()) {
            val windowRoots = (cachedWindowRoots ?: findPackageWindowRoots(packageName)).toMutableList()
            if (eventSource != null && windowRoots.none { it == eventSource }) {
                val esPkg = eventSource.packageName?.toString() ?: ""
                if (esPkg.equals(packageName, ignoreCase = true) || isTargetPackage(esPkg)) {
                    windowRoots.add(eventSource)
                }
            }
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

        if (scanResult.acceptCandidates.isEmpty() &&
            !scanResult.hasActiveDeliveryLock &&
            !scanResult.hasScreenTwoStageSignal &&
            scanResult.rejectCandidates.isNotEmpty()
        ) {
            val screenW = getRealScreenSize().first.toInt()
            val refReject = scanResult.rejectCandidates.first().bounds
            val fallbackRoots = mutableListOf(root)
            if (eventSource != null && fallbackRoots.none { it == eventSource }) fallbackRoots.add(eventSource)
            for (r in fallbackRoots) {
                val inferredSlider = findSliderCandidateBelowReject(r, refReject, screenW, displayHeight)
                if (inferredSlider != null) {
                    scanResult.acceptCandidates.add(inferredSlider)
                    scanResult.hasOfferAcceptKeyword = true
                    break
                }
            }
        }

        if (scanResult.acceptCandidates.isEmpty()) {
            // إعادة مسح سريعة بعد استقرار حركة انبثاق البطاقة (Slide-in / Fade-in Animation) دون إهدار المعالج
            if (!scanResult.hasActiveDeliveryLock && (now - lastPostAnimScheduleMs) > 160L) {
                lastPostAnimScheduleMs = now
                postAnimRescanJob?.cancel()
                postAnimRescanJob = serviceScope.launch {
                    delay(180L)
                    if (!liveIsVipLicensed || !liveHelperActive || (!liveAutoAccept && !liveAutoReject && !liveTestMode)) return@launch
                    if (isBatchGestureRunning || System.currentTimeMillis() < postAcceptCooldownUntilMs) return@launch
                    try {
                        val freshRoots = findPackageWindowRoots(packageName)
                        val activeFresh = rootInActiveWindow?.takeIf { r ->
                            val rPkg = r.packageName?.toString() ?: ""
                            rPkg.equals(packageName, ignoreCase = true) || isTargetPackage(rPkg)
                        }
                        val freshRoot = activeFresh ?: freshRoots.firstOrNull() ?: return@launch
                        val probe = FastScanResult()
                        fastSinglePassTraversal(freshRoot, probe, getRealScreenSize().second.toInt())
                        if (probe.acceptCandidates.isNotEmpty()) {
                            inspectScreenForOrderOffer(freshRoot, packageName, freshRoots)
                        } else {
                            for (alt in freshRoots) {
                                if (alt == freshRoot) continue
                                val altProbe = FastScanResult()
                                fastSinglePassTraversal(alt, altProbe, getRealScreenSize().second.toInt())
                                if (altProbe.acceptCandidates.isNotEmpty()) {
                                    inspectScreenForOrderOffer(alt, packageName, freshRoots)
                                    break
                                }
                            }
                        }
                    } catch (_: Exception) {}
                }
            }
            return
        }

        postAnimRescanJob?.cancel()

        if (scanResult.texts.isEmpty()) return

        // 🛡️ بوابة شاشة الطلبات فقط: إذا لم تكن الشاشة شاشة عروض الطلبات المؤكدة، لا تتعرف عليها ولا تضغط ولا تسحب نهائياً
        if (!isVerifiedOrdersOfferScreen(scanResult)) {
            return
        }

        val lowerPkg = packageName.lowercase()
        var resolvedAppName = S.appNames.last()
        val appPairs = S.appNames
        var pairIdx = 0
        while (pairIdx + 1 < appPairs.size) {
            val tok = appPairs[pairIdx]
            if (tok.isEmpty() || lowerPkg.contains(tok)) {
                resolvedAppName = appPairs[pairIdx + 1]
                break
            }
            pairIdx += 2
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
                        DecisionLogStore.recordDecision(
                            context = this@DisplayClarityService,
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
                    serviceScope.launch {
                        try {
                            val (storeName, customerDistrict, idAndPayout) = resolveOrderMetadata(firstSkip.rawTexts, firstSkip.directPayoutHint)
                            DecisionLogStore.recordDecision(
                                context = this@DisplayClarityService,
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
                                driverLat = DisplaySyncService.currentLatitude,
                                driverLng = DisplaySyncService.currentLongitude,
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

        cooldownRescanJob?.cancel()
        cooldownRescanJob = serviceScope.launch {
            delay(POST_ACCEPT_COOLDOWN_MS)
            postAcceptCooldownUntilMs = 0L
            val targetPkg = cooldownResumePackage.ifBlank { resumePkg }
            if (!liveHelperActive || (!liveAutoAccept && !liveAutoReject && !liveTestMode)) return@launch
            try {
                val freshRoots = findPackageWindowRoots(targetPkg)
                val activeFresh = rootInActiveWindow?.takeIf { isTargetPackage(it.packageName?.toString()) }
                val freshRoot = activeFresh ?: freshRoots.firstOrNull()
                if (freshRoot != null && liveIsVipLicensed && liveHelperActive) {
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
        val (tapPath, tapDurationMs) = buildOrganicTapPath(cx, cy, screenWidth, screenHeight)
        val tapGesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(tapPath, 0L, tapDurationMs))
            .build()

        val watchdog = Runnable {
            isBatchGestureRunning = false
        }
        mainHandler.postDelayed(watchdog, 450L)

        val onRejectCompleted = {
            mainHandler.removeCallbacks(watchdog)
            isBatchGestureRunning = false
            notifyDriverRejectedAsync()

            serviceScope.launch {
                try {
                    val (storeName, customerDistrict, idAndPayout) = resolveOrderMetadata(card.rawTexts, card.directPayoutHint)
                    val reason = "${card.rejectReason ?: "تجاوز الحد الأقصى"} — تم الرفض التلقائي"
                    DecisionLogStore.recordDecision(
                        context = this@DisplayClarityService,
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
                        driverLat = DisplaySyncService.currentLatitude,
                        driverLng = DisplaySyncService.currentLongitude,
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
                        val activeFresh = rootInActiveWindow?.takeIf { isTargetPackage(it.packageName?.toString()) }
                        val freshRoot = activeFresh ?: freshRoots.firstOrNull()
                        if (freshRoot != null && liveIsVipLicensed && liveHelperActive) {
                            inspectScreenForOrderOffer(freshRoot, rescanPkg, freshRoots)
                        }
                    } catch (_: Exception) {}
                }, 12L)
            }
        }

        val preferShell = (liveShizukuEnabled && ShellInputController.isShizukuAuthorized()) ||
            (liveRootModeEnabled && ShellInputController.isRootBinaryPresent())

        if (preferShell) {
            serviceScope.launch {
                val shellOk = ShellInputController.tryInjectTap(
                    context = applicationContext,
                    useShizuku = liveShizukuEnabled,
                    useRoot = liveRootModeEnabled,
                    x = cx.toInt(),
                    y = cy.toInt()
                )
                mainHandler.post {
                    if (shellOk) {
                        onRejectCompleted()
                    } else {
                        val dispatchedFallback = try {
                            dispatchGesture(tapGesture, object : GestureResultCallback() {
                                override fun onCompleted(gestureDescription: GestureDescription?) {
                                    onRejectCompleted()
                                }

                                override fun onCancelled(gestureDescription: GestureDescription?) {
                                    mainHandler.removeCallbacks(watchdog)
                                    isBatchGestureRunning = false
                                }
                            }, null)
                        } catch (_: Exception) {
                            false
                        }
                        if (!dispatchedFallback) {
                            mainHandler.removeCallbacks(watchdog)
                            isBatchGestureRunning = false
                        }
                    }
                }
            }
            return
        }

        val dispatched = try {
            dispatchGesture(tapGesture, object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    onRejectCompleted()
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
                    val activeFresh = rootInActiveWindow?.takeIf { isTargetPackage(it.packageName?.toString()) }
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
        val plan = buildFastAcceptPlan(
            node = cand.node,
            isSlider = cand.isSlider,
            preBounds = cand.bounds,
            retryAttempt = retryAttempt
        )
        if (plan == null) {
            failedSwipeBackoffCache[card.dedupKey] = System.currentTimeMillis()
            processedOrdersCache.remove(card.dedupKey)
            dispatchInstantAcceptChain(matchingBatch, index + 1, anyAcceptedSoFar, packageName, resolvedAppName)
            return
        }

        val gesture = plan.gesture
        val gestureMs = plan.durationMs
        val usedPreferRtl = plan.preferRtl
        val watchdog = Runnable {
            if (isBatchGestureRunning) {
                isBatchGestureRunning = false
            }
        }
        mainHandler.postDelayed(watchdog, gestureMs + 750L)

        val onAcceptDispatched: () -> Unit = {
            mainHandler.removeCallbacks(watchdog)

            // التحقق الفعلي بعد 180ms: هل تحول التطبيق لواجهة «قيد التوصيل» أو اختفى الشريط/انزاح عن الشاشة؟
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
                        dispatchInstantAcceptChain(matchingBatch, index, anyAcceptedSoFar, packageName, resolvedAppName)
                        return@postDelayed
                    }

                    failedSwipeBackoffCache[card.dedupKey] = System.currentTimeMillis()
                    failedSwipeCountCache.remove(card.dedupKey)
                    processedOrdersCache.remove(card.dedupKey)
                    dispatchInstantAcceptChain(matchingBatch, index + 1, anyAcceptedSoFar, packageName, resolvedAppName)
                    return@postDelayed
                }

                failedSwipeBackoffCache.remove(card.dedupKey)
                failedSwipeCountCache.remove(card.dedupKey)
                if (cand.isSlider && packageName.isNotBlank()) {
                    packageLearnedRtl[packageName] = usedPreferRtl
                }
                notifyDriverAcceptedAsync()

                serviceScope.launch {
                    try {
                        val (storeName, customerDistrict, idAndPayout) = resolveOrderMetadata(card.rawTexts, card.directPayoutHint)
                        DecisionLogStore.recordDecision(
                            context = this@DisplayClarityService,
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
                            driverLat = DisplaySyncService.currentLatitude,
                            driverLng = DisplaySyncService.currentLongitude,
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
            }, 180L)
        }

        val preferShell = (liveShizukuEnabled && ShellInputController.isShizukuAuthorized()) ||
            (liveRootModeEnabled && ShellInputController.isRootBinaryPresent())

        if (preferShell) {
            serviceScope.launch {
                val shellOk = if (plan.isSlider) {
                    ShellInputController.tryInjectSwipe(
                        context = applicationContext,
                        useShizuku = liveShizukuEnabled,
                        useRoot = liveRootModeEnabled,
                        x1 = plan.startX.toInt(),
                        y1 = plan.startY.toInt(),
                        x2 = plan.endX.toInt(),
                        y2 = plan.endY.toInt(),
                        durationMs = gestureMs.toInt()
                    )
                } else {
                    ShellInputController.tryInjectTap(
                        context = applicationContext,
                        useShizuku = liveShizukuEnabled,
                        useRoot = liveRootModeEnabled,
                        x = plan.startX.toInt(),
                        y = plan.startY.toInt()
                    )
                }
                mainHandler.post {
                    if (shellOk) {
                        onAcceptDispatched()
                    } else {
                        val dispatchedFallback = try {
                            dispatchGesture(gesture, object : GestureResultCallback() {
                                override fun onCompleted(gestureDescription: GestureDescription?) {
                                    onAcceptDispatched()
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
                        if (!dispatchedFallback) {
                            mainHandler.removeCallbacks(watchdog)
                            failedSwipeBackoffCache[card.dedupKey] = System.currentTimeMillis()
                            failedSwipeCountCache[card.dedupKey] = retryAttempt + 1
                            processedOrdersCache.remove(card.dedupKey)
                            dispatchInstantAcceptChain(matchingBatch, index + 1, anyAcceptedSoFar, packageName, resolvedAppName)
                        }
                    }
                }
            }
            return
        }

        val dispatched = try {
            dispatchGesture(gesture, object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    onAcceptDispatched()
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
        val activeRoot = rootInActiveWindow ?: return false
        for (key in S.stageTwoKeys) {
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
        if (node == null || depth > 64) return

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
            val matchStr = if (lowerStr.isNotEmpty()) normalizeForMatch(lowerStr) else ""
            val isForbiddenAcceptBtn = FORBIDDEN_ACCEPT_BUTTON_KEYWORDS.any { lowerStr.contains(it) || matchStr.contains(it) || viewId.contains(it) }
            if (!result.hasScreenTwoStageSignal && NON_OFFER_SCREEN_SIGNALS.any { lowerStr.contains(it) || matchStr.contains(it) }) {
                result.hasScreenTwoStageSignal = true
            }

            // رصد زر رفض العرض الصريح (ممنوع تماماً تطابقه مع إلغاء الطلب أو أزرار الشاشة الثانية)
            val isExplicitRejectBtn = !isForbiddenAcceptBtn && (
                matchStr == "رفض" ||
                matchStr == "تجاهل" ||
                matchStr == "reject" ||
                matchStr == "decline" ||
                matchStr == "dismiss" ||
                matchStr.contains("رفض الطلب") ||
                matchStr.contains("reject order") ||
                matchStr.contains("decline order") ||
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
            val isGenericSliderViewId = !isAcceptId &&
                (viewId.contains("slide") || viewId.contains("swipe") || viewId.contains("slider")) &&
                !viewId.contains("refresh") &&
                !viewId.contains("pager") &&
                !viewId.contains("carousel") &&
                !viewId.contains("banner") &&
                !viewId.contains("tab")
            val isAcceptKeyword = rawContent != null && ALL_ACCEPT_KEYWORDS.any { kw ->
                rawContent.contains(kw, ignoreCase = true) || matchStr.contains(kw)
            }

            if (!isForbiddenAcceptBtn && !isExplicitRejectBtn && (isAcceptId || isGenericSliderViewId || isAcceptKeyword)) {
                val isBlacklisted = lowerStr.contains("reject") ||
                        lowerStr.contains("رفض") ||
                        lowerStr.contains("إلغاء") ||
                        matchStr.contains("الغاء") ||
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
                    val passesGeometry = if (isGenericSliderViewId && !isAcceptKeyword) {
                        nodeBounds.width() >= (cachedScreenWidth * 0.48f).toInt() &&
                            nodeBounds.height() in dpPx(32f).toInt()..dpPx(105f).toInt()
                    } else {
                        !nodeBounds.isEmpty && nodeBounds.width() > 24 && nodeBounds.height() > 16
                    }
                    if (passesGeometry) {
                        val isOverlappingExisting = result.acceptCandidates.any { existing ->
                            kotlin.math.abs(existing.bounds.centerY() - nodeBounds.centerY()) < 42 &&
                                kotlin.math.abs(existing.bounds.centerX() - nodeBounds.centerX()) < 350
                        }
                        if (!isOverlappingExisting) {
                            val hasExplicitSliderSignal =
                                (rawContent != null && ACCEPT_SLIDER_KEYWORDS.any { rawContent.contains(it, ignoreCase = true) || matchStr.contains(it) }) ||
                                        viewId.contains("slide") ||
                                        viewId.contains("swipe") ||
                                        viewId.contains("drag") ||
                                        viewId.contains("seek")
                            val hasExplicitButtonSignal =
                                rawContent != null && ACCEPT_DIRECT_BUTTON_KEYWORDS.any { rawContent.contains(it, ignoreCase = true) || matchStr.contains(it) }
                            val isSliderNode = hasExplicitSliderSignal ||
                                    isGenericSliderViewId ||
                                    (!hasExplicitButtonSignal && !node.isClickable && nodeBounds.width() > nodeBounds.height() * 3.4f)
                            if (hasExplicitSliderSignal || hasExplicitButtonSignal || isAcceptId || isGenericSliderViewId) {
                                result.hasOfferAcceptKeyword = true
                            }
                            val hasStrictOfferPhrase =
                                (rawContent != null && EXPLICIT_ORDER_ACCEPT_PHRASES.any { rawContent.contains(it, ignoreCase = true) || matchStr.contains(it) }) ||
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
            val matchStr = normalizeForMatch(lowerStr)
            if (matchStr == "رفض" || matchStr == "reject" || matchStr.contains("رفض الطلب") || matchStr.contains("decline") || matchStr == "تجاهل") {
                result.hasRejectOfferSignal = true
            } else if (!result.hasOrdersOfferHeaderSignal && OFFER_SCREEN_HEADER_SIGNALS.any { lowerStr.contains(it) || matchStr.contains(it) }) {
                result.hasOrdersOfferHeaderSignal = true
            } else if (!result.hasScreenTwoStageSignal && NON_OFFER_SCREEN_SIGNALS.any { lowerStr.contains(it) || matchStr.contains(it) }) {
                result.hasScreenTwoStageSignal = true
            }
            if (!result.hasActiveDeliveryLock && ACTIVE_DELIVERY_LOCK_SIGNALS.any { lowerStr.contains(it) || matchStr.contains(it) }) {
                result.hasActiveDeliveryLock = true
                result.hasScreenTwoStageSignal = true
            }

            val isIgnored = IGNORED_NAV_TEXTS.any { lowerStr == it || lowerStr.startsWith("$it ") }
            if (!isIgnored) {
                val hasDigits = containsAnyDigit(rawContent)
                val normalizedContent = if (hasDigits) normalizeArabicDigits(rawContent) else rawContent
                result.texts.add(normalizedContent)

                val hasDistUnit = hasDigits && (
                    lowerStr.contains("كم") || lowerStr.contains("ك.م") ||
                    lowerStr.contains("km") || lowerStr.contains("k.m") ||
                    lowerStr.contains("كيلو") ||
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
        val rowBandTolerancePx = dpPx(85f).toInt()
        val rowDistances = if (anchorY != null) {
            val nearby = scan.positionedDistances.filter { (_, y, _) ->
                kotlin.math.abs(y - anchorY) <= rowBandTolerancePx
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
     * بحث هندسي احتياطي عن شريط السحب أسفل زر الرفض إذا رُسم نص الشريط عبر Canvas أو تغيّر معرّف العنصر
     */
    private fun findSliderCandidateBelowReject(
        root: AccessibilityNodeInfo,
        rejectBounds: Rect,
        screenWidth: Int,
        screenHeight: Int
    ): AcceptCandidate? {
        val minWidth = (screenWidth * 0.52f).toInt()
        val minHeight = dpPx(34f).toInt()
        val maxHeight = dpPx(102f).toInt()
        val minTop = rejectBounds.bottom - dpPx(14f).toInt()
        val maxTop = (rejectBounds.bottom + dpPx(170f).toInt()).coerceAtMost(screenHeight - minHeight)
        var bestNode: AccessibilityNodeInfo? = null
        var bestBounds: Rect? = null
        var bestScore = Int.MAX_VALUE

        fun walk(n: AccessibilityNodeInfo?, depth: Int) {
            if (n == null || depth > 64) return
            if (depth > 0 && !n.isVisibleToUser) return
            val cls = n.className?.toString()?.lowercase() ?: ""
            if (cls.contains("mapview")) return

            val b = Rect()
            n.getBoundsInScreen(b)
            val isScrollContainer = cls.contains("recyclerview") ||
                cls.contains("listview") ||
                cls.contains("scrollview") ||
                cls.contains("gridview") ||
                cls.contains("viewpager")

            if (!isScrollContainer &&
                !b.isEmpty &&
                b.width() >= minWidth &&
                b.height() in minHeight..maxHeight &&
                b.top in minTop..maxTop &&
                !b.contains(rejectBounds.centerX(), rejectBounds.centerY()) &&
                !containsForbiddenControl(n)
            ) {
                val txt = n.text?.toString()?.lowercase() ?: ""
                val vid = n.viewIdResourceName?.lowercase() ?: ""
                val forbidden = FORBIDDEN_ACCEPT_BUTTON_KEYWORDS.any { txt.contains(it) || vid.contains(it) }
                if (!forbidden) {
                    val gapScore = kotlin.math.abs(b.top - rejectBounds.bottom) + kotlin.math.abs(b.height() - dpPx(54f).toInt())
                    if (gapScore < bestScore) {
                        bestScore = gapScore
                        bestNode = n
                        bestBounds = Rect(b)
                    }
                }
            }

            val count = n.childCount
            for (i in 0 until count) {
                walk(n.getChild(i), depth + 1)
            }
        }

        walk(root, 0)
        val foundNode = bestNode ?: return null
        val foundBounds = bestBounds ?: return null
        return AcceptCandidate(foundNode, foundBounds, isSlider = true)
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

        val minThumbHeight = (containerBounds.height() * 0.22f).toInt().coerceAtLeast(dpPx(12f).toInt())
        val minThumbWidth = dpPx(12f).toInt().coerceAtLeast(10)
        val sideThreshold = (containerBounds.width() * 0.14f).toInt().coerceAtLeast(dpPx(24f).toInt())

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
                val isCompactSideCircle = !hasBlockingText &&
                    cb.width() in minThumbWidth..maxThumbSize &&
                    cb.height() in minThumbHeight..maxThumbHeight &&
                    kotlin.math.abs(cb.width() - cb.height()) <= dpPx(18f).toInt() &&
                    kotlin.math.abs(cb.centerX() - centerX) > sideThreshold
                val isIconOrThumb = !hasBlockingText && (
                    isArrowText ||
                    isCompactSideCircle ||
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
                    if (cb.centerX() > centerX + sideThreshold && rightThumbRect == null) {
                        rightThumbRect = Rect(cb)
                    } else if (cb.centerX() < centerX - sideThreshold && leftThumbRect == null) {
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

    private data class BuiltGesturePlan(
        val gesture: GestureDescription,
        val durationMs: Long,
        val preferRtl: Boolean,
        val isSlider: Boolean,
        val startX: Float,
        val startY: Float,
        val endX: Float,
        val endY: Float
    )

    private fun buildFastAcceptGesture(
        node: AccessibilityNodeInfo?,
        isSlider: Boolean,
        preBounds: Rect? = null,
        flipSwipeDirection: Boolean = false
    ): Pair<GestureDescription, Long>? {
        val res = buildFastAcceptPlan(
            node = node,
            isSlider = isSlider,
            preBounds = preBounds,
            retryAttempt = if (flipSwipeDirection) 1 else 0
        ) ?: return null
        return res.gesture to res.durationMs
    }

    private fun buildFastAcceptGestureWithMeta(
        node: AccessibilityNodeInfo?,
        isSlider: Boolean,
        preBounds: Rect? = null,
        retryAttempt: Int = 0
    ): Triple<GestureDescription, Long, Boolean>? {
        val plan = buildFastAcceptPlan(node, isSlider, preBounds, retryAttempt) ?: return null
        return Triple(plan.gesture, plan.durationMs, plan.preferRtl)
    }

    /**
     * بناء إيماءة السحب/النقر الحقيقية المتوافقة مع جميع الشاشات (60/90/120Hz) مع القفل الدقيق على المقبض ومنع السحب خارج الحدود
     */
    private fun buildFastAcceptPlan(
        node: AccessibilityNodeInfo?,
        isSlider: Boolean,
        preBounds: Rect? = null,
        retryAttempt: Int = 0
    ): BuiltGesturePlan? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return null
        if (node == null) return null

        val currentPkg = currentForegroundPackage.trim().lowercase()
        if (S.blockedPkgs.any { currentPkg.contains(it) }) {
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

        if (!isSlider) {
            val (tapPath, tapDurationMs) = buildOrganicTapPath(cx, cy, screenWidth, screenHeight)
            val tapGesture = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(tapPath, 0L, tapDurationMs))
                .build()
            return BuiltGesturePlan(tapGesture, tapDurationMs, false, false, cx, cy, cx, cy)
        }

        val trackLeft = if (bounds.width() < screenWidth * 0.72f) {
            (screenWidth * 0.055f)
        } else {
            bounds.left.toFloat()
        }
        val trackRight = if (bounds.width() < screenWidth * 0.72f) {
            (screenWidth * 0.935f)
        } else {
            bounds.right.toFloat()
        }

        val effectiveHeight = bounds.height().toFloat().coerceIn(dpPx(34f), dpPx(84f))
        val thumbCenterInset = (effectiveHeight * 0.50f).coerceIn(dpPx(14f), dpPx(36f))
        val endInset = dpPx(1f).coerceIn(1f, 4f)
        val edgeMargin = dpPx(2f).coerceIn(2f, 10f)

        if (trackRight <= trackLeft + dpPx(24f)) {
            val (tapPath, tapDurationMs) = buildOrganicTapPath(cx, cy, screenWidth, screenHeight)
            val tapGesture = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(tapPath, 0L, tapDurationMs))
                .build()
            return BuiltGesturePlan(tapGesture, tapDurationMs, false, false, cx, cy, cx, cy)
        }

        val isLocateApp = currentPkg.contains(S.targetPkgTokens[1])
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
        if (retryAttempt >= 1 && detectedThumbOnRight == null) {
            preferRtl = !preferRtl
        }

        val retryStartShift = if (retryAttempt >= 1) dpPx(8f) else 0f
        val startX = if (detectedThumbRect != null) {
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

        val strokeDurationMs = if (retryAttempt > 0) {
            rndLong(260L, 315L)
        } else {
            rndLong(185L, 235L)
        }

        val startJitterX = (startX + dpPx(rndFloat(-1.4f, 1.4f))).coerceIn(edgeMargin, screenWidth - edgeMargin)
        val startJitterY = (cy + dpPx(rndFloat(-1.2f, 1.2f))).coerceIn(2f, screenHeight - 2f)
        val endJitterX = (endX + dpPx(rndFloat(-1.0f, 1.0f))).coerceIn(edgeMargin, screenWidth - edgeMargin)
        val endJitterY = (cy + dpPx(rndFloat(-1.0f, 1.0f))).coerceIn(2f, screenHeight - 2f)
        val dxSpan = endJitterX - startJitterX
        val t1 = rndFloat(0.14f, 0.22f)
        val t2 = rndFloat(0.68f, 0.82f)
        val arcSign1 = if (ThreadLocalRandom.current().nextBoolean()) 1f else -1f
        val arcSign2 = if (ThreadLocalRandom.current().nextFloat() < 0.65f) -arcSign1 else arcSign1
        val c1x = (startJitterX + dxSpan * t1).coerceIn(edgeMargin, screenWidth - edgeMargin)
        val c1y = (startJitterY + arcSign1 * dpPx(rndFloat(0.9f, 2.2f))).coerceIn(2f, screenHeight - 2f)
        val c2x = (startJitterX + dxSpan * t2).coerceIn(edgeMargin, screenWidth - edgeMargin)
        val c2y = (endJitterY + arcSign2 * dpPx(rndFloat(0.6f, 1.8f))).coerceIn(2f, screenHeight - 2f)
        val settleShift = dpPx(rndFloat(2.0f, 4.5f))
        val settleX = if (preferRtl) (endJitterX - settleShift).coerceIn(edgeMargin, screenWidth - edgeMargin) else (endJitterX + settleShift).coerceIn(edgeMargin, screenWidth - edgeMargin)
        val settleY = (endJitterY + dpPx(rndFloat(-0.6f, 0.6f))).coerceIn(2f, screenHeight - 2f)

        val swipePath = Path().apply {
            moveTo(startJitterX, startJitterY)
            cubicTo(c1x, c1y, c2x, c2y, endJitterX, endJitterY)
            quadTo((endJitterX + settleX) * 0.5f, settleY, settleX, settleY)
        }
        val swipeGesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(swipePath, 0L, strokeDurationMs))
            .build()

        return BuiltGesturePlan(
            gesture = swipeGesture,
            durationMs = strokeDurationMs,
            preferRtl = preferRtl,
            isSlider = true,
            startX = startJitterX,
            startY = startJitterY,
            endX = settleX,
            endY = settleY
        )
    }

    private suspend fun performAcceptSuspended(
        node: AccessibilityNodeInfo?,
        isSlider: Boolean,
        isFollowUpInBatch: Boolean = false,
        preBounds: Rect? = null
    ): Boolean {
        if (isFollowUpInBatch) delay(2L)
        val plan = buildFastAcceptPlan(node, isSlider, preBounds) ?: return false
        val preferShell = (liveShizukuEnabled && ShellInputController.isShizukuAuthorized()) ||
            (liveRootModeEnabled && ShellInputController.isRootBinaryPresent())
        if (preferShell) {
            val shellOk = withContext(Dispatchers.IO) {
                if (plan.isSlider) {
                    ShellInputController.tryInjectSwipe(
                        context = applicationContext,
                        useShizuku = liveShizukuEnabled,
                        useRoot = liveRootModeEnabled,
                        x1 = plan.startX.toInt(),
                        y1 = plan.startY.toInt(),
                        x2 = plan.endX.toInt(),
                        y2 = plan.endY.toInt(),
                        durationMs = plan.durationMs.toInt()
                    )
                } else {
                    ShellInputController.tryInjectTap(
                        context = applicationContext,
                        useShizuku = liveShizukuEnabled,
                        useRoot = liveRootModeEnabled,
                        x = plan.startX.toInt(),
                        y = plan.startY.toInt()
                    )
                }
            }
            if (shellOk) return true
        }
        return dispatchGestureAwaitingCompletion(plan.gesture, plan.durationMs + 80L)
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
                    if (meters in 0.0..50000.0) {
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
                !ACCEPT_BUTTON_KEYWORDS.any { trimmed.contains(it, ignoreCase = true) || normalizeForMatch(trimmed).contains(it) } &&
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

    override fun onDestroy() {
        if (activeInstance === this) {
            activeInstance = null
        }
        sharedPrefsListener?.let {
            getSharedPreferences(S.pPrefs, Context.MODE_PRIVATE)
                .unregisterOnSharedPreferenceChangeListener(it)
        }
        cooldownRescanJob?.cancel()
        postAnimRescanJob?.cancel()
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onInterrupt() {
        // لا توجد مؤقتات أو مهام معلقة
    }
}
