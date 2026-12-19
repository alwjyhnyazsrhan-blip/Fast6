package com.locatego.driver

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.AudioManager
import android.media.ImageReader
import android.media.ToneGenerator
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.DisplayMetrics
import android.util.Log
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.regex.Pattern
import kotlin.math.abs

/**
 * ScreenOcrCaptureService
 * خدمة اختيارية تعمل من الهاتف الأساسي (بإذن التقاط الشاشة MediaProjection الصريح من المستخدم)
 * لقراءة بطاقات عروض Locate Go المعروضة داخل نافذة VPhoneOS باستخدام ML Kit Latin OCR المحلي
 * (أرقام المسافتين 0.2 / 1.3، Payment Method، قيمة التوصيل، زر Reject) + تحديد موضع مقبض السحب
 * الفعلي من لون الدائرة الخضراء مباشرة أسفل زر Reject.
 */
class ScreenOcrCaptureService : Service() {

    companion object {
        const val CHANNEL_ID = "locate_go_ocr_channel"
        const val NOTIFICATION_ID = 1002
        const val ALERT_NOTIFICATION_ID = 1003
        const val ACTION_START = "com.locatego.driver.OCR_START"
        const val ACTION_STOP = "com.locatego.driver.OCR_STOP"
        const val EXTRA_RESULT_CODE = "ocr_result_code"
        const val EXTRA_RESULT_DATA = "ocr_result_data"
        const val EXTRA_AUTO_REQUEST_OCR = "auto_request_ocr"

        private const val TAG = "LocateGoOcr"
        private const val POST_ACCEPT_COOLDOWN_MS = 3_000L

        @Volatile var isCapturing: Boolean = false
            private set
        @Volatile var lastScanStatus: String = "stopped"
            private set
        @Volatile var lastDetectedSummary: String = ""
            private set
        @Volatile var lastDetectedAtMs: Long = 0L
            private set
        @Volatile var lastErrorMessage: String = ""
            private set
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())
    private var captureThread: HandlerThread? = null
    private var captureHandler: Handler? = null

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var textRecognizer: TextRecognizer? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var screenStateReceiver: BroadcastReceiver? = null

    private var fullScreenWidth = 1080
    private var fullScreenHeight = 2400
    private var screenDensityDpi = 420
    private var captureWidth = 720
    private var captureHeight = 1600

    private val isProcessingFrame = AtomicBoolean(false)
    private val isGestureInFlight = AtomicBoolean(false)
    @Volatile private var isScreenOff = false
    @Volatile private var stoppedByUser = false
    @Volatile private var frameProcessingStartedMs = 0L
    @Volatile private var lastProcessedMs = 0L
    @Volatile private var cooldownUntilMs = 0L
    private val processedCache = ConcurrentHashMap<String, Long>()
    private val skippedLogCache = ConcurrentHashMap<String, Long>()
    private val swipeRetryCounts = ConcurrentHashMap<String, Int>()
    @Volatile private var pendingConfirmKey: String? = null
    @Volatile private var pendingConfirmMeta: PendingOrderMeta? = null
    private var pendingConfirmTimeoutRunnable: Runnable? = null

    private data class PendingOrderMeta(
        val district: String?,
        val pickupKm: Double?,
        val deliveryKm: Double?,
        val payoutSar: Double
    )

    private val decimalNumberPattern = Pattern.compile("^(\\d{1,2}(?:[.,]\\d{1,2}))(?:\\s*(?:km|k\\.m|r|m|p|s|c|l))?$", Pattern.CASE_INSENSITIVE)
    private val embeddedDecimalPattern = Pattern.compile("(?<![:\\d.])(\\d{1,2}[.,]\\d{1,2})(?![:\\d])")
    private val payoutAmountPattern = Pattern.compile("(?<![:\\d.])(\\d{1,3}[.,]\\d{2})(?![:\\d])")
    private val timeStampPattern = Pattern.compile("\\b\\d{1,2}:\\d{2}\\s*(?:AM|PM)\\b", Pattern.CASE_INSENSITIVE)
    private val metersPattern = Pattern.compile("^(\\d{2,3})(?:\\s*m)?$", Pattern.CASE_INSENSITIVE)
    private val excludedDistrictWords = setOf(
        "payment", "method", "card", "cash", "online", "reject", "accept",
        "am", "pm", "january", "february", "march", "april", "may", "june",
        "july", "august", "september", "october", "november", "december",
        "km", "sar", "order", "total", "delivery"
    )
    private val stageTwoLockPhrases = listOf(
        "message the customer",
        "arrived at restaurant",
        "arrived at store",
        "confirm pickup",
        "start delivery",
        "mark delivered",
        "complete order",
        "acceptance time",
        "order date",
        "order time"
    )

    private var projectionCallback: MediaProjection.Callback? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        updateScreenMetrics()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stoppedByUser = true
                lastErrorMessage = ""
                stopCapture()
                cancelRevokedAlert()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_START -> {
                stoppedByUser = false
                cancelRevokedAlert()
                val prefs = getSharedPreferences("locate_go_prefs", Context.MODE_PRIVATE)
                if (!prefs.getBoolean("is_vip_licensed", false)) {
                    lastErrorMessage = "يرجى تفعيل كود VIP أولاً"
                    lastScanStatus = "error"
                    stopSelf()
                    return START_NOT_STICKY
                }
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
                val resultData: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(EXTRA_RESULT_DATA)
                }
                if (resultCode != Activity.RESULT_OK || resultData == null) {
                    lastErrorMessage = "لم يتم منح إذن قراءة الشاشة"
                    lastScanStatus = "error"
                    stopSelf()
                    return START_NOT_STICKY
                }

                val fgStarted = try {
                    val notification = buildNotification("قراءة الشاشة (OCR) جاهزة لمراقبة VPhoneOS")
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        startForeground(
                            NOTIFICATION_ID,
                            notification,
                            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                        )
                    } else {
                        startForeground(NOTIFICATION_ID, notification)
                    }
                    true
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to start foreground mediaProjection service: ${e.message}")
                    lastErrorMessage = "تعذر تشغيل خدمة قراءة الشاشة"
                    lastScanStatus = "error"
                    false
                }
                if (!fgStarted) {
                    stopSelf()
                    return START_NOT_STICKY
                }

                startCapture(resultCode, resultData)
            }
            else -> {
                stopCapture()
                stopSelf()
                return START_NOT_STICKY
            }
        }
        return START_NOT_STICKY
    }

    private fun updateScreenMetrics() {
        val wm = getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        val dm = DisplayMetrics()
        try {
            if (wm != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val b = wm.maximumWindowMetrics.bounds
                fullScreenWidth = b.width().coerceAtLeast(320)
                fullScreenHeight = b.height().coerceAtLeast(480)
                screenDensityDpi = resources.displayMetrics.densityDpi.coerceAtLeast(160)
            } else {
                @Suppress("DEPRECATION")
                wm?.defaultDisplay?.getRealMetrics(dm)
                fullScreenWidth = dm.widthPixels.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels.coerceAtLeast(320)
                fullScreenHeight = dm.heightPixels.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels.coerceAtLeast(480)
                screenDensityDpi = dm.densityDpi.takeIf { it > 0 } ?: resources.displayMetrics.densityDpi.coerceAtLeast(160)
            }
        } catch (_: Exception) {
            fullScreenWidth = resources.displayMetrics.widthPixels.coerceAtLeast(320)
            fullScreenHeight = resources.displayMetrics.heightPixels.coerceAtLeast(480)
            screenDensityDpi = resources.displayMetrics.densityDpi.coerceAtLeast(160)
        }

        // تحجيم العرض إلى 720px لتسريع OCR وتخفيف استهلاك المعالج والذاكرة مع الحفاظ على دقة الإحداثيات
        captureWidth = fullScreenWidth.coerceAtMost(720)
        captureHeight = ((fullScreenHeight.toFloat() * captureWidth) / fullScreenWidth.toFloat()).toInt().coerceAtLeast(480)
    }

    private fun startCapture(resultCode: Int, resultData: Intent) {
        stopCapture()
        updateScreenMetrics()
        lastErrorMessage = ""

        try {
            val mpManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val projection = mpManager.getMediaProjection(resultCode, resultData)
            if (projection == null) {
                lastErrorMessage = "تعذر الحصول على جلسة التقاط الشاشة"
                lastScanStatus = "error"
                stopSelf()
                return
            }

            val cb = object : MediaProjection.Callback() {
                override fun onStop() {
                    super.onStop()
                    val wasUserStop = stoppedByUser
                    stopCapture()
                    if (!wasUserStop) {
                        lastScanStatus = "revoked"
                        lastErrorMessage = "أوقف النظام جلسة قراءة الشاشة بعد القفل — اضغط لإعادة التفعيل"
                        postRevokedAlertNotification()
                    }
                    stopSelf()
                }
            }
            projectionCallback = cb
            projection.registerCallback(cb, mainHandler)
            mediaProjection = projection

            acquireWakeLock()
            registerScreenStateReceiver()

            val thread = HandlerThread("LocateGoOcrThread")
            thread.start()
            val handler = Handler(thread.looper)
            captureThread = thread
            captureHandler = handler

            textRecognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

            val reader = ImageReader.newInstance(captureWidth, captureHeight, PixelFormat.RGBA_8888, 2)
            imageReader = reader
            reader.setOnImageAvailableListener({ ir ->
                handleNewImage(ir)
            }, handler)

            virtualDisplay = projection.createVirtualDisplay(
                "LocateGoOcrDisplay",
                captureWidth,
                captureHeight,
                screenDensityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader.surface,
                null,
                handler
            )

            isCapturing = true
            isScreenOff = false
            lastScanStatus = "waiting_container"
            Log.i(TAG, "Screen OCR capture started (${captureWidth}x${captureHeight} -> ${fullScreenWidth}x${fullScreenHeight})")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to initialize MediaProjection/OCR: ${e.message}")
            lastErrorMessage = "تعذر بدء التقاط الشاشة"
            lastScanStatus = "error"
            stopCapture()
            stopSelf()
        }
    }

    private fun handleNewImage(reader: ImageReader) {
        val image = try {
            reader.acquireLatestImage()
        } catch (_: Exception) {
            null
        } ?: return

        try {
            val now = System.currentTimeMillis()
            if (!isCapturing ||
                !LocateGoAccessibilityService.liveIsVipLicensed ||
                !LocateGoAccessibilityService.liveHelperActive ||
                (!LocateGoAccessibilityService.liveAutoAccept &&
                    !LocateGoAccessibilityService.liveAutoReject &&
                    !LocateGoAccessibilityService.liveTestMode)
            ) {
                lastScanStatus = "paused"
                return
            }

            if (isScreenOff) {
                lastScanStatus = "screen_off"
                return
            }

            if (now < cooldownUntilMs) {
                lastScanStatus = "cooldown"
                return
            }

            if (isGestureInFlight.get()) {
                return
            }

            // فك أي قفل معلق إذا ألغت سامسونج مهمة ML Kit أثناء إطفاء الشاشة
            if (isProcessingFrame.get()) {
                if (frameProcessingStartedMs > 0L && now - frameProcessingStartedMs > 3_500L) {
                    isProcessingFrame.set(false)
                } else {
                    return
                }
            }

            val fgPkg = LocateGoAccessibilityService.liveForegroundPackage
            // حظر قطعي لتطبيقات الدردشة وتطبيقنا وشاشات النظام
            if (fgPkg.isNotBlank() && LocateGoAccessibilityService.isExcludedPackage(fgPkg)) {
                if (now - lastProcessedMs >= 500L) {
                    lastProcessedMs = now
                    lastScanStatus = "waiting_container"
                }
                return
            }

            val isTargetOrContainer = fgPkg.isBlank() ||
                LocateGoAccessibilityService.isTargetOrVirtualContainerPackage(fgPkg)
            if (!isTargetOrContainer) {
                if (now - lastProcessedMs >= 700L) {
                    lastProcessedMs = now
                    lastScanStatus = "waiting_container"
                }
                return
            }

            // فحص كل 320ms لتحقيق توازن ممتاز بين سرعة الاقتناص وخفة الاستهلاك
            if (now - lastProcessedMs < 320L) {
                return
            }
            lastProcessedMs = now
            lastScanStatus = "scanning"

            val plane = image.planes[0]
            val buffer = plane.buffer
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val rowPadding = rowStride - pixelStride * image.width
            val bitmapWidth = image.width + rowPadding / pixelStride
            val rawBitmap = Bitmap.createBitmap(bitmapWidth, image.height, Bitmap.Config.ARGB_8888)
            rawBitmap.copyPixelsFromBuffer(buffer)
            val frameBitmap = if (rowPadding > 0) {
                Bitmap.createBitmap(rawBitmap, 0, 0, image.width, image.height).also {
                    rawBitmap.recycle()
                }
            } else {
                rawBitmap
            }

            val recognizer = textRecognizer
            if (recognizer == null) {
                frameBitmap.recycle()
                return
            }

            isProcessingFrame.set(true)
            frameProcessingStartedMs = now
            val inputImage = InputImage.fromBitmap(frameBitmap, 0)
            recognizer.process(inputImage)
                .addOnSuccessListener { visionText ->
                    try {
                        processOcrResult(frameBitmap, visionText)
                    } catch (e: Exception) {
                        Log.w(TAG, "OCR parse error: ${e.message}")
                    } finally {
                        if (!frameBitmap.isRecycled) frameBitmap.recycle()
                        isProcessingFrame.set(false)
                    }
                }
                .addOnFailureListener {
                    if (!frameBitmap.isRecycled) frameBitmap.recycle()
                    isProcessingFrame.set(false)
                }
                .addOnCanceledListener {
                    if (!frameBitmap.isRecycled) frameBitmap.recycle()
                    isProcessingFrame.set(false)
                }
        } catch (_: Exception) {
            isProcessingFrame.set(false)
        } finally {
            try {
                image.close()
            } catch (_: Exception) {}
        }
    }

    private data class OcrNumberItem(
        val value: Double,
        val bounds: Rect
    )

    private data class OcrCardResult(
        val rejectBounds: Rect,
        val pickupKm: Double?,
        val deliveryKm: Double?,
        val payoutSar: Double,
        val district: String?,
        val hasThumbDetected: Boolean,
        val thumbX: Float,
        val thumbY: Float,
        val thumbOnLeft: Boolean,
        val trackLeft: Float,
        val trackRight: Float,
        val isStageTwoLocked: Boolean
    )

    private fun processOcrResult(bitmap: Bitmap, visionText: com.google.mlkit.vision.text.Text) {
        val parsed = parseLocateGoCardFromOcr(bitmap, visionText)
        if (parsed == null) {
            finalizePendingAcceptIfActive()
            return
        }
        if (parsed.isStageTwoLocked) {
            lastScanStatus = "stage2_locked"
            finalizePendingAcceptIfActive()
            return
        }

        val now = System.currentTimeMillis()
        val pickupKm = parsed.pickupKm
        val deliveryKm = parsed.deliveryKm
        val maxDelivery = LocateGoAccessibilityService.liveMaxAllowedKm
        val maxPickup = LocateGoAccessibilityService.liveMaxPickupKm
        val distanceRuleEnabled = LocateGoAccessibilityService.liveDistanceRuleEnabled

        val hasAnyDistance = pickupKm != null || deliveryKm != null
        val isMatching: Boolean
        val rejectReason: String?

        if (!distanceRuleEnabled) {
            isMatching = true
            rejectReason = null
        } else {
            val isDeliveryOk = deliveryKm != null && deliveryKm <= (maxDelivery + 0.001)
            val isPickupOk = pickupKm == null || pickupKm <= (maxPickup + 0.001)
            isMatching = hasAnyDistance && isDeliveryOk && isPickupOk
            rejectReason = if (isMatching) null else when {
                !hasAnyDistance -> "لم يتم قراءة مسافة رقمية واضحة من الصورة (OCR)"
                !isDeliveryOk && !isPickupOk -> "تجاوزت المسافتان الحد (المطعم $pickupKm كم > $maxPickup • العميل $deliveryKm كم > $maxDelivery)"
                !isDeliveryOk -> "مسافة العميل ($deliveryKm كم) تتجاوز الحد ($maxDelivery كم)"
                !isPickupOk -> "مسافة المطعم ($pickupKm كم) تتجاوز الحد ($maxPickup كم)"
                else -> "خارج النطاق المحدد"
            }
        }

        val yBucket = parsed.rejectBounds.centerY() / 24
        val dedupKey = "ocr|$yBucket|${pickupKm ?: -1}|${deliveryKm ?: -1}|${parsed.payoutSar}"
        lastDetectedSummary = "المطعم ${pickupKm ?: "—"} كم • العميل ${deliveryKm ?: "—"} كم"
        lastDetectedAtMs = now

        val scaleX = fullScreenWidth.toFloat() / bitmap.width.toFloat()
        val scaleY = fullScreenHeight.toFloat() / bitmap.height.toFloat()

        // 🧪 وضع الاختبار: تسجيل وقرار وصوت فقط بدون أي سحب أو نقر
        if (LocateGoAccessibilityService.liveTestMode) {
            if (processedCache[dedupKey]?.let { now - it < 4_000L } == true) return
            processedCache[dedupKey] = now
            lastScanStatus = if (isMatching) "matched" else "skipped"
            playToneAsync(isMatching)
            recordDecisionAsync(
                storeName = "طلب VPhoneOS (OCR)",
                district = parsed.district,
                pickupKm = pickupKm,
                deliveryKm = deliveryKm,
                payoutSar = parsed.payoutSar,
                status = if (isMatching) "accepted" else "rejected",
                actionMode = if (isMatching) "test_accepted" else "test_rejected",
                reason = if (isMatching) "🧪 وضع الاختبار (OCR): مستوفي الشروط" else "🧪 وضع الاختبار (OCR): ${rejectReason ?: "خارج الحد"}",
                autoAccepted = false
            )
            return
        }

        if (isMatching && LocateGoAccessibilityService.liveAutoAccept) {
            val attempts = swipeRetryCounts[dedupKey] ?: 0
            val minGapMs = if (attempts > 0) 900L else 550L
            if (processedCache[dedupKey]?.let { now - it < minGapMs } == true) return
            if (attempts >= 3 && processedCache[dedupKey]?.let { now - it < 4_000L } == true) return

            processedCache[dedupKey] = now
            lastScanStatus = "matched"

            val edgeMargin = 4f
            val rawStartX = (parsed.thumbX * scaleX)
            val startX = if (parsed.thumbOnLeft) {
                (rawStartX - (if (attempts > 0) 6f else 0f)).coerceIn(edgeMargin, fullScreenWidth - edgeMargin)
            } else {
                (rawStartX + (if (attempts > 0) 6f else 0f)).coerceIn(edgeMargin, fullScreenWidth - edgeMargin)
            }
            val startY = (parsed.thumbY * scaleY).coerceIn(edgeMargin, fullScreenHeight - edgeMargin)
            // سحب كامل يتجاوز حافة النهاية داخل شريط القبول مع زيادة بسيطة عند إعادة المحاولة
            val targetRatio = when (attempts) {
                0 -> 0.975f
                1 -> 0.985f
                else -> 0.992f
            }
            val endX = if (parsed.thumbOnLeft) {
                maxOf(parsed.trackRight * scaleX, fullScreenWidth * targetRatio).coerceIn(edgeMargin, fullScreenWidth - edgeMargin)
            } else {
                minOf(parsed.trackLeft * scaleX, fullScreenWidth * (1f - targetRatio)).coerceIn(edgeMargin, fullScreenWidth - edgeMargin)
            }
            val baseDragMs = LocateGoAccessibilityService.liveSwipeSpeedMs.coerceIn(60L, 850L)
            val dragMs = when (attempts) {
                0 -> baseDragMs
                1 -> (baseDragMs + 100L).coerceAtMost(900L)
                else -> (baseDragMs + 180L).coerceAtMost(900L)
            }
            val holdMs = when (attempts) {
                0 -> if (baseDragMs <= 160L) 85L else 130L
                1 -> 160L
                else -> 190L
            }

            cancelPendingTimeout()
            pendingConfirmKey = dedupKey
            pendingConfirmMeta = PendingOrderMeta(
                district = parsed.district,
                pickupKm = pickupKm,
                deliveryKm = deliveryKm,
                payoutSar = parsed.payoutSar
            )

            isGestureInFlight.set(true)
            val dispatched = LocateGoAccessibilityService.dispatchExternalSwipeWithHold(
                startX = startX,
                startY = startY,
                endX = endX,
                endY = startY,
                dragDurationMs = dragMs,
                holdDurationMs = holdMs,
                onComplete = {
                    isGestureInFlight.set(false)
                    swipeRetryCounts[dedupKey] = attempts + 1
                    // ننتظر 1.2 ثانية فقط للتأكد من اختفاء البطاقة قبل تسجيل القبول النهائي أو إعادة المحاولة تلقائياً
                    val timeoutTask = Runnable {
                        finalizePendingAcceptIfActive()
                    }
                    pendingConfirmTimeoutRunnable = timeoutTask
                    mainHandler.postDelayed(timeoutTask, 1_200L)
                },
                onCancel = {
                    isGestureInFlight.set(false)
                    cancelPendingTimeout()
                    pendingConfirmKey = null
                    pendingConfirmMeta = null
                    processedCache.remove(dedupKey)
                }
            )
            if (!dispatched) {
                isGestureInFlight.set(false)
                cancelPendingTimeout()
                pendingConfirmKey = null
                pendingConfirmMeta = null
                lastErrorMessage = "فعّل إمكانية الوصول لتنفيذ السحب"
            }
            return
        }

        if (!isMatching && LocateGoAccessibilityService.liveAutoReject) {
            if (processedCache[dedupKey]?.let { now - it < 1_800L } == true) return
            processedCache[dedupKey] = now
            lastScanStatus = "skipped"

            val rx = (parsed.rejectBounds.centerX() * scaleX).coerceIn(8f, fullScreenWidth - 8f)
            val ry = (parsed.rejectBounds.centerY() * scaleY).coerceIn(8f, fullScreenHeight - 8f)
            val tapPath = Path().apply {
                moveTo(rx, ry)
                lineTo(rx, ry)
            }
            isGestureInFlight.set(true)
            val dispatched = LocateGoAccessibilityService.dispatchExternalGesture(
                path = tapPath,
                durationMs = 18L,
                onComplete = {
                    isGestureInFlight.set(false)
                    playToneAsync(false)
                    recordDecisionAsync(
                        storeName = "طلب VPhoneOS (OCR)",
                        district = parsed.district,
                        pickupKm = pickupKm,
                        deliveryKm = deliveryKm,
                        payoutSar = parsed.payoutSar,
                        status = "rejected",
                        actionMode = "auto_rejected",
                        reason = "${rejectReason ?: "خارج الحد"} — تم الرفض التلقائي (OCR)",
                        autoAccepted = false
                    )
                },
                onCancel = {
                    isGestureInFlight.set(false)
                }
            )
            if (!dispatched) {
                isGestureInFlight.set(false)
            }
            return
        }

        // توثيق التخطي لمرة واحدة دون تكرار
        if (!isMatching && skippedLogCache[dedupKey]?.let { now - it < 8_000L } != true) {
            skippedLogCache[dedupKey] = now
            lastScanStatus = "skipped"
            recordDecisionAsync(
                storeName = "طلب VPhoneOS (OCR)",
                district = parsed.district,
                pickupKm = pickupKm,
                deliveryKm = deliveryKm,
                payoutSar = parsed.payoutSar,
                status = "rejected",
                actionMode = "skipped",
                reason = rejectReason,
                autoAccepted = false
            )
        }
    }

    private fun parseLocateGoCardFromOcr(
        bitmap: Bitmap,
        visionText: com.google.mlkit.vision.text.Text
    ): OcrCardResult? {
        val w = bitmap.width
        val h = bitmap.height
        val fullLower = visionText.text.lowercase()

        // 1. قفل قطعي عند ظهور شاشة الطلب النشط (المرحلة الثانية)
        if (stageTwoLockPhrases.any { fullLower.contains(it) }) {
            return OcrCardResult(
                rejectBounds = Rect(),
                pickupKm = null,
                deliveryKm = null,
                payoutSar = 0.0,
                district = null,
                hasThumbDetected = false,
                thumbX = 0f,
                thumbY = 0f,
                thumbOnLeft = true,
                trackLeft = 0f,
                trackRight = 0f,
                isStageTwoLocked = true
            )
        }

        // 2. البحث عن زر Reject الإنجليزي الصريح في النصف السفلي من بطاقة العرض
        var rejectBounds: Rect? = null
        var paymentMethodTopY: Int? = null
        var timestampTopY: Int? = null
        var hasPaymentAnchor = false
        var hasTimestampAnchor = false
        val allElements = mutableListOf<com.google.mlkit.vision.text.Text.Element>()

        for (block in visionText.textBlocks) {
            for (line in block.lines) {
                val lineLower = line.text.trim().lowercase()
                val lb = line.boundingBox ?: continue

                if (lineLower.contains("payment") && (lineLower.contains("method") || fullLower.contains("card") || fullLower.contains("cash"))) {
                    hasPaymentAnchor = true
                    if (paymentMethodTopY == null || lb.top < paymentMethodTopY) {
                        paymentMethodTopY = lb.top
                    }
                }
                if (timeStampPattern.matcher(line.text).find()) {
                    hasTimestampAnchor = true
                    if (timestampTopY == null || lb.top < timestampTopY) {
                        timestampTopY = lb.top
                    }
                }

                for (el in line.elements) {
                    val eb = el.boundingBox ?: continue
                    val elClean = el.text.trim().lowercase().replace(Regex("[^a-z]"), "")
                    if (elClean == "reject" &&
                        eb.centerY() in (h * 0.32f).toInt()..(h * 0.90f).toInt() &&
                        eb.centerX() in (w * 0.16f).toInt()..(w * 0.84f).toInt()
                    ) {
                        rejectBounds = Rect(eb)
                    }
                    allElements.add(el)
                }
            }
        }

        val rBounds = rejectBounds ?: return null

        // 3. تحديد موقع مقبض السحب الأخضر (Teal/Mint Circle) مباشرة أسفل زر Reject
        val thumbInfo = findTealSliderThumb(bitmap, rBounds)

        // 4. استخراج المسافات من الصف الذي يعلو سطر Payment Method / التاريخ مباشرة
        val distBandBottom = (timestampTopY ?: paymentMethodTopY ?: (rBounds.top - (h * 0.12f).toInt()))
            .coerceIn((h * 0.18f).toInt(), rBounds.top)
        val distBandTop = (distBandBottom - (h * 0.25f).toInt()).coerceAtLeast((h * 0.10f).toInt())

        val candidateDistances = mutableListOf<OcrNumberItem>()
        var districtCandidate: String? = null

        for (el in allElements) {
            val eb = el.boundingBox ?: continue
            if (eb.centerY() !in distBandTop..distBandBottom) continue
            val raw = el.text.trim()
            if (raw.contains(":") || raw.contains("/")) continue

            val decMatch = decimalNumberPattern.matcher(raw)
            if (decMatch.find()) {
                val value = decMatch.group(1)?.replace(',', '.')?.toDoubleOrNull()
                if (value != null && value in 0.01..99.9) {
                    candidateDistances.add(OcrNumberItem(value, Rect(eb)))
                    continue
                }
            }
            val embMatch = embeddedDecimalPattern.matcher(raw)
            if (embMatch.find() && raw.length <= 7) {
                val value = embMatch.group(1)?.replace(',', '.')?.toDoubleOrNull()
                if (value != null && value in 0.01..99.9) {
                    candidateDistances.add(OcrNumberItem(value, Rect(eb)))
                    continue
                }
            }
            val meterMatch = metersPattern.matcher(raw)
            if (meterMatch.find()) {
                val meters = meterMatch.group(1)?.toDoubleOrNull()
                if (meters != null && meters in 50.0..999.0) {
                    candidateDistances.add(OcrNumberItem(meters / 1000.0, Rect(eb)))
                    continue
                }
            }

            if (districtCandidate == null && raw.length in 3..18) {
                val cleanWord = raw.lowercase().replace(Regex("[^a-z]"), "")
                if (cleanWord.length >= 3 && cleanWord !in excludedDistrictWords) {
                    districtCandidate = raw
                }
            }
        }

        // اختيار زوج الأرقام الموجود على نفس السطر الأفقي الأقرب أعلى سطر Payment Method
        val rowTolerance = (h * 0.036f).toInt().coerceAtLeast(18)
        var bestPair: Pair<OcrNumberItem, OcrNumberItem>? = null
        var bestPairY = -1
        for (i in candidateDistances.indices) {
            for (j in i + 1 until candidateDistances.size) {
                val a = candidateDistances[i]
                val b = candidateDistances[j]
                if (abs(a.bounds.centerY() - b.bounds.centerY()) <= rowTolerance &&
                    abs(a.bounds.centerX() - b.bounds.centerX()) >= (w * 0.12f)
                ) {
                    val avgY = (a.bounds.centerY() + b.bounds.centerY()) / 2
                    if (avgY > bestPairY) {
                        bestPairY = avgY
                        bestPair = if (a.bounds.centerX() < b.bounds.centerX()) a to b else b to a
                    }
                }
            }
        }

        val pickupKm: Double?
        val deliveryKm: Double?
        val isEnglishLtr = LocateGoAccessibilityService.liveOrderCardLanguage == "en"
        if (bestPair != null) {
            if (isEnglishLtr) {
                pickupKm = bestPair.first.value
                deliveryKm = bestPair.second.value
            } else {
                // الواجهة العربية كما في لقطة Locate Go: موقعك يمين -> مسافة المتجر (يمين) -> المتجر -> مسافة العميل (يسار) -> العميل
                pickupKm = bestPair.second.value
                deliveryKm = bestPair.first.value
            }
        } else {
            pickupKm = null
            deliveryKm = candidateDistances.maxByOrNull { it.bounds.centerY() }?.value
        }

        // اشتراط مؤشر ثانوي مؤكد مع كلمة Reject لمنع أي تفاعل خاطئ مع شاشات عشوائية
        val hasSecondaryOrderAnchor = hasPaymentAnchor || hasTimestampAnchor || bestPair != null || thumbInfo.detected
        if (!hasSecondaryOrderAnchor) return null

        // 5. استخراج قيمة التوصيل (مثال: 13.00) بين Payment Method وزر Reject
        val payoutTop = paymentMethodTopY ?: (rBounds.top - (h * 0.17f).toInt())
        var payoutSar = 0.0
        for (el in allElements) {
            val eb = el.boundingBox ?: continue
            if (eb.centerY() !in payoutTop..rBounds.top) continue
            val m = payoutAmountPattern.matcher(el.text.trim())
            if (m.find()) {
                val parsedVal = m.group(1)?.replace(',', '.')?.toDoubleOrNull()
                if (parsedVal != null && parsedVal in 1.0..500.0) {
                    payoutSar = parsedVal
                    break
                }
            }
        }

        return OcrCardResult(
            rejectBounds = rBounds,
            pickupKm = pickupKm,
            deliveryKm = deliveryKm,
            payoutSar = payoutSar,
            district = districtCandidate,
            hasThumbDetected = thumbInfo.detected,
            thumbX = thumbInfo.thumbX,
            thumbY = thumbInfo.thumbY,
            thumbOnLeft = thumbInfo.thumbOnLeft,
            trackLeft = thumbInfo.trackLeft,
            trackRight = thumbInfo.trackRight,
            isStageTwoLocked = false
        )
    }

    private data class SliderThumbResult(
        val detected: Boolean,
        val thumbX: Float,
        val thumbY: Float,
        val thumbOnLeft: Boolean,
        val trackLeft: Float,
        val trackRight: Float
    )

    private fun findTealSliderThumb(bitmap: Bitmap, rejectBounds: Rect): SliderThumbResult {
        val w = bitmap.width
        val h = bitmap.height
        val yStart = (rejectBounds.bottom + (h * 0.012f).toInt()).coerceIn(0, h - 1)
        val yEnd = (rejectBounds.bottom + (h * 0.15f).toInt()).coerceIn(yStart + 1, h)
        val leftMaxX = (w * 0.34f).toInt()
        val rightMinX = (w * 0.66f).toInt()

        var leftCount = 0
        var leftSumX = 0L
        var leftSumY = 0L
        var rightCount = 0
        var rightSumX = 0L
        var rightSumY = 0L

        val step = 2
        val rowPixels = IntArray(w)
        var y = yStart
        while (y < yEnd) {
            bitmap.getPixels(rowPixels, 0, w, 0, y, w, 1)
            var x = (w * 0.04f).toInt()
            val xEnd = (w * 0.96f).toInt()
            while (x < xEnd) {
                if (x <= leftMaxX || x >= rightMinX) {
                    val p = rowPixels[x]
                    val r = (p shr 16) and 0xFF
                    val g = (p shr 8) and 0xFF
                    val b = p and 0xFF
                    // مطابقة لون المقبض الأخضر الفيروزي الخاص بشريط السحب في Locate Go
                    if (g >= 135 && b >= 115 && (g - r) >= 24 && (b - r) >= 12 && r <= 185) {
                        if (x <= leftMaxX) {
                            leftCount++
                            leftSumX += x
                            leftSumY += y
                        } else {
                            rightCount++
                            rightSumX += x
                            rightSumY += y
                        }
                    }
                }
                x += step
            }
            y += step
        }

        val minPixels = ((w / 720f) * 38f).toInt().coerceAtLeast(18)
        val defaultTrackLeft = (w * 0.03f)
        val defaultTrackRight = (w * 0.97f)

        return when {
            leftCount >= minPixels && leftCount >= rightCount -> {
                SliderThumbResult(
                    detected = true,
                    thumbX = leftSumX.toFloat() / leftCount.toFloat(),
                    thumbY = leftSumY.toFloat() / leftCount.toFloat(),
                    thumbOnLeft = true,
                    trackLeft = defaultTrackLeft,
                    trackRight = defaultTrackRight
                )
            }
            rightCount >= minPixels -> {
                SliderThumbResult(
                    detected = true,
                    thumbX = rightSumX.toFloat() / rightCount.toFloat(),
                    thumbY = rightSumY.toFloat() / rightCount.toFloat(),
                    thumbOnLeft = false,
                    trackLeft = defaultTrackLeft,
                    trackRight = defaultTrackRight
                )
            }
            else -> {
                val fallbackY = (rejectBounds.bottom + rejectBounds.height() * 1.48f).coerceIn(0f, h - 8f)
                val fallbackLeft = (w * 0.13f)
                SliderThumbResult(
                    detected = false,
                    thumbX = fallbackLeft,
                    thumbY = fallbackY,
                    thumbOnLeft = true,
                    trackLeft = defaultTrackLeft,
                    trackRight = defaultTrackRight
                )
            }
        }
    }

    private fun recordDecisionAsync(
        storeName: String,
        district: String?,
        pickupKm: Double?,
        deliveryKm: Double?,
        payoutSar: Double,
        status: String,
        actionMode: String,
        reason: String?,
        autoAccepted: Boolean
    ) {
        serviceScope.launch {
            try {
                val deviceId = RenderApiClient(this@ScreenOcrCaptureService).deviceId
                DecisionLogStore.recordDecision(
                    context = this@ScreenOcrCaptureService,
                    deviceId = deviceId,
                    appName = "Locate Go (OCR)",
                    storeName = storeName,
                    customerDistrict = district,
                    pickupDistanceKm = pickupKm,
                    deliveryDistanceKm = deliveryKm,
                    distanceKm = deliveryKm ?: pickupKm ?: 0.0,
                    payoutSar = payoutSar,
                    status = status,
                    actionMode = actionMode,
                    rejectionReason = reason,
                    autoAccepted = autoAccepted
                )
            } catch (_: Exception) {}
        }
    }

    private fun playToneAsync(accepted: Boolean) {
        if (!LocateGoAccessibilityService.liveSoundAlerts) return
        serviceScope.launch {
            var tg: ToneGenerator? = null
            try {
                tg = ToneGenerator(AudioManager.STREAM_NOTIFICATION, if (accepted) 90 else 75)
                tg.startTone(if (accepted) ToneGenerator.TONE_PROP_ACK else ToneGenerator.TONE_PROP_NACK, 200)
                delay(240)
            } catch (_: Exception) {
            } finally {
                try { tg?.release() } catch (_: Exception) {}
            }
        }
    }

    private fun cancelPendingTimeout() {
        pendingConfirmTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingConfirmTimeoutRunnable = null
    }

    private fun finalizePendingAcceptIfActive() {
        val key = pendingConfirmKey ?: return
        val meta = pendingConfirmMeta
        cancelPendingTimeout()
        pendingConfirmKey = null
        pendingConfirmMeta = null
        swipeRetryCounts.remove(key)
        cooldownUntilMs = System.currentTimeMillis() + POST_ACCEPT_COOLDOWN_MS
        if (meta != null) {
            playToneAsync(true)
            recordDecisionAsync(
                storeName = "طلب VPhoneOS (OCR)",
                district = meta.district,
                pickupKm = meta.pickupKm,
                deliveryKm = meta.deliveryKm,
                payoutSar = meta.payoutSar,
                status = "accepted",
                actionMode = "auto_accepted",
                reason = null,
                autoAccepted = true
            )
        }
    }

    private fun acquireWakeLock() {
        try {
            if (wakeLock?.isHeld == true) return
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "LocateGo::OcrWakeLock").apply {
                setReferenceCounted(false)
                acquire(6 * 60 * 60 * 1000L) // حتى 6 ساعات أثناء جلسة العمل
            }
        } catch (_: Exception) {}
    }

    private fun releaseWakeLock() {
        try {
            wakeLock?.let { if (it.isHeld) it.release() }
        } catch (_: Exception) {}
        wakeLock = null
    }

    private fun registerScreenStateReceiver() {
        if (screenStateReceiver != null) return
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                when (intent?.action) {
                    Intent.ACTION_SCREEN_OFF -> {
                        isScreenOff = true
                        isProcessingFrame.set(false)
                        if (isCapturing) {
                            lastScanStatus = "screen_off"
                        }
                    }
                    Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT -> {
                        isScreenOff = false
                        isProcessingFrame.set(false)
                        lastProcessedMs = 0L
                        if (isCapturing) {
                            lastScanStatus = "waiting_container"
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

    private fun unregisterScreenStateReceiver() {
        screenStateReceiver?.let { r ->
            try { unregisterReceiver(r) } catch (_: Exception) {}
        }
        screenStateReceiver = null
    }

    private fun postRevokedAlertNotification() {
        try {
            val openIntent = Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
                putExtra(EXTRA_AUTO_REQUEST_OCR, true)
            }
            val pendingIntent = PendingIntent.getActivity(
                this,
                2,
                openIntent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val alert = NotificationCompat.Builder(this, CHANNEL_ID)
                .setContentTitle("توقفت قراءة الشاشة (OCR)")
                .setContentText("أوقف النظام الجلسة بعد قفل الشاشة — اضغط هنا لإعادة التفعيل فوراً")
                .setSmallIcon(android.R.drawable.ic_dialog_alert)
                .setAutoCancel(true)
                .setContentIntent(pendingIntent)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .build()
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            nm?.notify(ALERT_NOTIFICATION_ID, alert)
        } catch (_: Exception) {}
    }

    private fun cancelRevokedAlert() {
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            nm?.cancel(ALERT_NOTIFICATION_ID)
        } catch (_: Exception) {}
    }

    private fun stopCapture() {
        isCapturing = false
        isScreenOff = false
        isProcessingFrame.set(false)
        isGestureInFlight.set(false)
        frameProcessingStartedMs = 0L
        cancelPendingTimeout()
        pendingConfirmKey = null
        pendingConfirmMeta = null
        swipeRetryCounts.clear()
        if (lastScanStatus != "revoked" && lastScanStatus != "error") {
            lastScanStatus = "stopped"
        }

        unregisterScreenStateReceiver()
        releaseWakeLock()

        try { virtualDisplay?.release() } catch (_: Exception) {}
        virtualDisplay = null

        try { imageReader?.close() } catch (_: Exception) {}
        imageReader = null

        try {
            projectionCallback?.let { cb -> mediaProjection?.unregisterCallback(cb) }
            mediaProjection?.stop()
        } catch (_: Exception) {}
        projectionCallback = null
        mediaProjection = null

        try { textRecognizer?.close() } catch (_: Exception) {}
        textRecognizer = null

        try { captureThread?.quitSafely() } catch (_: Exception) {}
        captureThread = null
        captureHandler = null
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "قراءة الشاشة (OCR) لـ VPhoneOS",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "التقاط الشاشة محلياً لقراءة عروض Locate Go داخل VPhoneOS"
                setShowBadge(false)
            }
            val nm = getSystemService(NotificationManager::class.java)
            nm?.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(text: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(
            this,
            1,
            openIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Locate Go • قراءة الشاشة (OCR)")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setOngoing(true)
            .setContentIntent(pendingIntent)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    override fun onDestroy() {
        stopCapture()
        serviceScope.cancel()
        super.onDestroy()
    }
}
