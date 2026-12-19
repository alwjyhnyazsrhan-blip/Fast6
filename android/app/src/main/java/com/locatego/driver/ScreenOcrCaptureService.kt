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
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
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
import java.util.concurrent.atomic.AtomicBoolean

/**
 * ScreenOcrCaptureService
 * خدمة احتياطية لأجهزة أندرويد 7–10 (API 24–29) عبر MediaProjection لقراءة بطاقات
 * Locate Go داخل VPhoneOS. على أندرويد 11+ يعمل المحرك التلقائي المدمج في
 * LocateGoAccessibilityService عبر takeScreenshot() دون الحاجة لـ MediaProjection
 * ويستأنف تلقائياً بعد قفل/فتح الشاشة دون أي تدخل يدوي.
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
    private var ocrController: LocateGoOcrActionController? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var screenStateReceiver: BroadcastReceiver? = null
    private var projectionCallback: MediaProjection.Callback? = null

    private var fullScreenWidth = 1080
    private var fullScreenHeight = 2400
    private var screenDensityDpi = 420
    private var captureWidth = 720
    private var captureHeight = 1600

    private val isProcessingFrame = AtomicBoolean(false)
    @Volatile private var isScreenOff = false
    @Volatile private var stoppedByUser = false
    @Volatile private var frameProcessingStartedMs = 0L
    @Volatile private var lastProcessedMs = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        updateScreenMetrics()
        ocrController = LocateGoOcrActionController(
            context = this,
            scope = serviceScope,
            sourceLabel = "OCR"
        ) { status, summary, error ->
            lastScanStatus = status
            if (!summary.isNullOrBlank()) {
                lastDetectedSummary = summary
                lastDetectedAtMs = System.currentTimeMillis()
            }
            if (error != null) {
                lastErrorMessage = error
            } else if (status == "matched" || status == "skipped" || status == "scanning") {
                lastErrorMessage = ""
            }
        }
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
            val controller = ocrController
            if (!isCapturing ||
                controller == null ||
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

            if (now < controller.cooldownUntilMs) {
                lastScanStatus = "cooldown"
                return
            }

            if (controller.isGestureInFlight.get()) {
                return
            }

            if (isProcessingFrame.get()) {
                if (frameProcessingStartedMs > 0L && now - frameProcessingStartedMs > 3_500L) {
                    isProcessingFrame.set(false)
                } else {
                    return
                }
            }

            val fgPkg = LocateGoAccessibilityService.liveForegroundPackage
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
                        controller.processOcrResult(frameBitmap, visionText, fullScreenWidth, fullScreenHeight)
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

    private fun acquireWakeLock() {
        try {
            if (wakeLock?.isHeld == true) return
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "LocateGo::OcrWakeLock").apply {
                setReferenceCounted(false)
                acquire(6 * 60 * 60 * 1000L)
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
        frameProcessingStartedMs = 0L
        ocrController?.reset()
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
