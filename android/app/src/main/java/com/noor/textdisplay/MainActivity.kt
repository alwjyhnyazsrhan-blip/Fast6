package com.noor.textdisplay

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.net.http.SslError
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import android.view.KeyEvent
import java.io.ByteArrayInputStream
import android.view.View
import android.webkit.*
import android.widget.FrameLayout
import android.widget.ProgressBar
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * MainActivity - Single App Architecture
 * دمج لوحة التحكم بالكامل داخل تطبيق الأندرويد كشاشة أساسية متكاملة (Web/React Integrated UI).
 * يتم تحميل لوحة التحكم من سيرفر Render أو محلياً، مع ربطها بجسر برمجي (JavascriptInterface)
 * للتحكم الفوري في إعدادات الأداة، تفعيل/إيقاف التتبع، فحص الطلبات، وإدارة صلاحيات النظام.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var progressBar: ProgressBar
    private lateinit var bridge: WebAppBridge
    private lateinit var renderClient: RenderApiClient
    private var syncWebJob: kotlinx.coroutines.Job? = null

    private val nativeEventsReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                DecisionLogStore.ACTION_DECISION_LOGGED -> {
                    val jsonStr = intent.getStringExtra(DecisionLogStore.EXTRA_DECISION_JSON) ?: return
                    val cbName = S.pJsDecision
                    runOnUiThread {
                        if (::webView.isInitialized) {
                            webView.evaluateJavascript("window.$cbName && window.$cbName($jsonStr);", null)
                        }
                    }
                }
                QuickControlService.ACTION_STATE_CHANGED -> {
                    syncStateToWeb()
                }
            }
        }
    }

    private val requestLocationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        val fineGranted = permissions[Manifest.permission.ACCESS_FINE_LOCATION] ?: false
        val coarseGranted = permissions[Manifest.permission.ACCESS_COARSE_LOCATION] ?: false

        if (fineGranted || coarseGranted) {
            Toast.makeText(this, "تم منح إذن الموقع الجغرافي بنجاح", Toast.LENGTH_SHORT).show()
            // منع تشغيل الخدمة إطلاقاً إلا إذا كان الترخيص مفعلاً وصحيحاً
            if (isVipLicensed()) {
                startLocationService()
                requestBackgroundLocationIfNeeded()
            }
        } else {
            Toast.makeText(this, "يجب منح إذن الموقع لتصفية الطلبات في نطاق 2 كم", Toast.LENGTH_LONG).show()
        }
        syncStateToWeb()
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        renderClient = RenderApiClient(this)
        bridge = WebAppBridge(this)
        ShellInputController.init(this)

        setupSingleAppUi()

        if (!isVipLicensed()) {
            killAllBackgroundServicesAndNotifications()
        }

        checkAndRequestPermissions()

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (webView.canGoBack()) {
                    webView.goBack()
                } else {
                    moveTaskToBack(true)
                }
            }
        })

        try {
            val filter = android.content.IntentFilter().apply {
                addAction(DecisionLogStore.ACTION_DECISION_LOGGED)
                addAction(QuickControlService.ACTION_STATE_CHANGED)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(nativeEventsReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                registerReceiver(nativeEventsReceiver, filter)
            }
        } catch (_: Exception) {}
    }

    override fun onDestroy() {
        try { unregisterReceiver(nativeEventsReceiver) } catch (_: Exception) {}
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        val prefs = getSharedPreferences(S.pPrefs, Context.MODE_PRIVATE)
        if (prefs.getBoolean("shizuku_enabled", false)) {
            ShellInputController.ensureBound(this)
        }
        syncStateToWeb()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
            // "لفتح نافذة مساعد لوكيت، افتح تطبيق لوكيت واضغط ضغطة واحدة على زر خفض الصوت."
            webView.evaluateJavascript("window.onVolumeDownShortcut && window.onVolumeDownShortcut();", null)
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupSingleAppUi() {
        val rootLayout = FrameLayout(this).apply {
            setBackgroundColor(ContextCompat.getColor(context, R.color.background_dark))
        }

        try {
            webView = WebView(this).apply {
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
                setBackgroundColor(ContextCompat.getColor(context, R.color.background_dark))
            }
        } catch (e: Exception) {
            Log.e("MainActivity", "WebView initialization failed on this device: ${e.message}")
            Toast.makeText(this, "يرجى تحديث أو تفعيل Android System WebView من متجر جوجل بلاي", Toast.LENGTH_LONG).show()
            finish()
            return
        }

        progressBar = ProgressBar(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = android.view.Gravity.CENTER
            }
            visibility = View.VISIBLE
        }

        rootLayout.addView(webView)
        rootLayout.addView(progressBar)
        setContentView(rootLayout)

        // إعدادات الـ WebView المتقدمة لتشغيل واجهة React الحديثة بكامل قدراتها على جميع الأجهزة
        try {
            webView.settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                allowFileAccess = true
                allowContentAccess = true
                useWideViewPort = true
                loadWithOverviewMode = true
                setSupportZoom(false)
                builtInZoomControls = false
                displayZoomControls = false
                cacheMode = WebSettings.LOAD_DEFAULT
                mediaPlaybackRequiresUserGesture = false
                mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                userAgentString = "${userAgentString} TextDisplay/1.0.0"
            }
        } catch (_: Exception) {}

        webView.addJavascriptInterface(bridge, S.pJsBridge)

        webView.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(
                view: WebView?,
                request: WebResourceRequest?
            ): WebResourceResponse? {
                val uri = request?.url ?: return super.shouldInterceptRequest(view, request)
                val host = uri.host?.lowercase() ?: ""
                if (host == S.pLocalHost) {
                    var reqPath = (uri.path ?: "/").trimStart('/')
                    if (reqPath.isEmpty()) reqPath = "index.html"

                    // استجابة فورية لطلبات /api/* في وضع الاستقلالية التامة (بدون سيرفر أو استضافة)
                    if (reqPath.startsWith("api/")) {
                        val json = """{"standalone":true,"mode":"zero-hosting"}""".toByteArray(Charsets.UTF_8)
                        return WebResourceResponse(
                            "application/json",
                            "UTF-8",
                            404,
                            "Standalone Mode",
                            mapOf("Access-Control-Allow-Origin" to "*"),
                            ByteArrayInputStream(json)
                        )
                    }

                    // منع تصفح ملفات الإدارة داخل تطبيق المندوب وحماية المسارات
                    if (reqPath.contains("..") || reqPath.contains("admin-portal", ignoreCase = true) || reqPath.endsWith(".cjs")) {
                        return WebResourceResponse(
                            "text/plain",
                            "UTF-8",
                            404,
                            "Not Found",
                            mapOf("Access-Control-Allow-Origin" to "*"),
                            ByteArrayInputStream(ByteArray(0))
                        )
                    }

                    val mimeType = when {
                        reqPath.endsWith(".html", true) -> "text/html"
                        reqPath.endsWith(".js", true) || reqPath.endsWith(".mjs", true) -> "application/javascript"
                        reqPath.endsWith(".css", true) -> "text/css"
                        reqPath.endsWith(".json", true) -> "application/json"
                        reqPath.endsWith(".svg", true) -> "image/svg+xml"
                        reqPath.endsWith(".png", true) -> "image/png"
                        reqPath.endsWith(".jpg", true) || reqPath.endsWith(".jpeg", true) -> "image/jpeg"
                        reqPath.endsWith(".webp", true) -> "image/webp"
                        reqPath.endsWith(".woff2", true) -> "font/woff2"
                        reqPath.endsWith(".woff", true) -> "font/woff"
                        reqPath.endsWith(".ttf", true) -> "font/ttf"
                        else -> "application/octet-stream"
                    }

                    return try {
                        val inputStream = assets.open(reqPath)
                        WebResourceResponse(
                            mimeType,
                            "UTF-8",
                            200,
                            "OK",
                            mapOf(
                                "Access-Control-Allow-Origin" to "*",
                                "Cache-Control" to "no-cache"
                            ),
                            inputStream
                        )
                    } catch (_: Exception) {
                        // SPA fallback to index.html for unknown routes
                        try {
                            val fallbackStream = assets.open("index.html")
                            WebResourceResponse(
                                "text/html",
                                "UTF-8",
                                200,
                                "OK",
                                mapOf("Access-Control-Allow-Origin" to "*"),
                                fallbackStream
                            )
                        } catch (_: Exception) {
                            null
                        }
                    }
                }
                return super.shouldInterceptRequest(view, request)
            }

            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val url = request?.url?.toString() ?: ""
                if (url.startsWith(S.pVipUnlock)) {
                    runOnUiThread {
                        getSharedPreferences(S.pPrefs, Context.MODE_PRIVATE)
                            .edit()
                            .putBoolean("is_vip_licensed", true)
                            .putBoolean("helper_active", true)
                            .putBoolean("auto_accept", true)
                            .commit()
                        DisplayClarityService.syncFromPreferences(this@MainActivity)

                        Toast.makeText(this@MainActivity, "👑 تم قبول كود VIP وفتح التطبيق بنجاح!", Toast.LENGTH_SHORT).show()
                        val unlockFn = S.pOnVipUnlocked
                        view?.evaluateJavascript("if (window.$unlockFn) window.$unlockFn();", null)

                        if (hasLocationPermissions()) {
                            startLocationService()
                        }
                        syncStateToWeb()
                    }
                    return true
                }
                if (url.startsWith(S.pVipLock)) {
                    runOnUiThread {
                        killAllBackgroundServicesAndNotifications()
                        val relockFn = S.pOnVipRelock
                        view?.evaluateJavascript("if (window.$relockFn) window.$relockFn();", null)
                    }
                    return true
                }
                if (url.startsWith("https://t.me/") || url.startsWith("tg://")) {
                    try {
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                        return true
                    } catch (e: Exception) {
                        try {
                            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                            return true
                        } catch (_: Exception) {}
                    }
                }
                if (url.startsWith("whatsapp://") ||
                    url.startsWith("https://wa.me/") ||
                    url.startsWith("https://api.whatsapp.com/")) {
                    try {
                        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                            flags = Intent.FLAG_ACTIVITY_NEW_TASK
                        }
                        startActivity(intent)
                        return true
                    } catch (e: Exception) {
                        try {
                            val browserIntent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                                flags = Intent.FLAG_ACTIVITY_NEW_TASK
                            }
                            startActivity(browserIntent)
                            return true
                        } catch (_: Exception) {
                            runOnUiThread {
                                Toast.makeText(this@MainActivity, "يرجى تثبيت تطبيق واتساب", Toast.LENGTH_SHORT).show()
                            }
                            return true
                        }
                    }
                }
                return super.shouldOverrideUrlLoading(view, request)
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                progressBar.visibility = View.VISIBLE
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                progressBar.visibility = View.GONE
                syncStateToWeb()
            }

            @SuppressLint("WebViewClientOnReceivedSslError")
            override fun onReceivedSslError(view: WebView?, handler: SslErrorHandler?, error: SslError?) {
                handler?.proceed() // تجاوز تحذيرات SSL للاتصال الداخلي الآمن
            }

            override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
                super.onReceivedError(view, request, error)
                if (request?.isForMainFrame == true) {
                    progressBar.visibility = View.GONE
                    val currentUrl = request.url?.toString() ?: ""
                    if (!currentUrl.startsWith(S.pLocalOrigin)) {
                        try {
                            assets.open("index.html").close()
                            view?.loadUrl(S.pLocalUrl)
                        } catch (_: Exception) {}
                    }
                }
            }

            override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                runOnUiThread {
                    try {
                        view?.reload()
                    } catch (_: Exception) {}
                }
                return true
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onGeolocationPermissionsShowPrompt(
                origin: String?,
                callback: GeolocationPermissions.Callback?
            ) {
                callback?.invoke(origin, true, false)
            }
        }

        val hasLocalAssets = try {
            assets.open("index.html").close()
            true
        } catch (_: Exception) {
            false
        }

        if (hasLocalAssets) {
            webView.loadUrl(S.pLocalUrl)
        } else {
            val dashboardUrl = renderClient.baseUrl
            webView.loadUrl(dashboardUrl)
        }
    }

    fun syncStateToWeb() {
        syncWebJob?.cancel()
        syncWebJob = lifecycleScope.launch {
            delay(300)
            if (!::webView.isInitialized) return@launch
            val prefs = getSharedPreferences(S.pPrefs, Context.MODE_PRIVATE)
            val isLicensed = isVipLicensed()
            val helperActive = prefs.getBoolean("helper_active", prefs.getBoolean("auto_accept", false))
            val isRunning = isLicensed && (DisplaySyncService.isServiceRunning || helperActive)
            val isOverlay = QuickControlService.isOverlayShowing && isLicensed
            val isAccessibility = isAccessibilityServiceEnabled()
            val isNotificationListener = isNotificationListenerEnabled()
            val isShizukuInstalled = ShellInputController.isShizukuInstalled(this@MainActivity)
            val isShizukuRunning = ShellInputController.isShizukuRunning()
            val isShizukuAuthorized = ShellInputController.isShizukuAuthorized()
            val isShizukuReady = ShellInputController.isShizukuReady()
            val isRootAvailable = ShellInputController.isRootBinaryPresent()
            val shizukuEnabled = prefs.getBoolean("shizuku_enabled", false)
            val rootModeEnabled = prefs.getBoolean("root_mode_enabled", false)
            val activeInputEngine = when {
                shizukuEnabled && isShizukuAuthorized -> "shizuku"
                rootModeEnabled && isRootAvailable -> "root"
                else -> "accessibility"
            }
            val lat = DisplaySyncService.currentLatitude ?: 0.0
            val lng = DisplaySyncService.currentLongitude ?: 0.0
            val justSavedFromWeb = (android.os.SystemClock.elapsedRealtime() - WebAppBridge.lastWebSettingsSaveElapsedMs) < 2000L

            val settingsFields = if (justSavedFromWeb) {
                ""
            } else {
                val autoAccept = prefs.getBoolean("auto_accept", true)
                val autoReject = prefs.getBoolean("auto_reject", false)
                val testMode = prefs.getBoolean("test_mode", false)
                val distanceRuleEnabled = prefs.getBoolean("distance_rule_enabled", true)
                val notificationAssistEnabled = prefs.getBoolean("notification_assist_enabled", true)
                val accessibilityMaskEnabled = prefs.getBoolean("accessibility_mask_enabled", true)
                val pickupKm = prefs.getFloat("max_pickup_distance_km", 1.5f).toDouble()
                val deliveryKm = prefs.getFloat("max_distance_km", 3.0f).toDouble()
                """
                        ,autoAccept: $autoAccept,
                        autoReject: $autoReject,
                        testMode: $testMode,
                        distanceRuleEnabled: $distanceRuleEnabled,
                        notificationAssistEnabled: $notificationAssistEnabled,
                        accessibilityMaskEnabled: $accessibilityMaskEnabled,
                        shizukuEnabled: $shizukuEnabled,
                        rootModeEnabled: $rootModeEnabled,
                        maxPickupDistanceKm: $pickupKm,
                        maxDistanceKm: $deliveryKm
                """.trimIndent()
            }

            val syncFn = S.pJsSync
            val jsCode = """
                if (window.$syncFn) {
                    window.$syncFn({
                        isNativeApp: true,
                        isVipLicensed: $isLicensed,
                        isTrackingRunning: $isRunning,
                        isOverlayShowing: $isOverlay,
                        isAccessibilityEnabled: $isAccessibility,
                        isNotificationListenerEnabled: $isNotificationListener,
                        isShizukuInstalled: $isShizukuInstalled,
                        isShizukuRunning: $isShizukuRunning,
                        isShizukuAuthorized: $isShizukuAuthorized,
                        isShizukuReady: $isShizukuReady,
                        isRootAvailable: $isRootAvailable,
                        activeInputEngine: "$activeInputEngine",
                        lat: $lat,
                        lng: $lng
                        $settingsFields
                    });
                }
            """.trimIndent()
            webView.evaluateJavascript(jsCode, null)
        }
    }

    fun isNotificationListenerEnabled(): Boolean {
        return OrderNotificationListenerService.isPermissionGranted(this)
    }

    /**
     * فحص هل خدمة إمكانية الوصول (Accessibility Service) مفعلة عبر AccessibilityManager وإعدادات النظام (متوافق مع جميع الشركات)
     */
    fun isAccessibilityServiceEnabled(): Boolean {
        try {
            val am = getSystemService(Context.ACCESSIBILITY_SERVICE) as? android.view.accessibility.AccessibilityManager
            if (am != null) {
                val enabledList = am.getEnabledAccessibilityServiceList(
                    android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_ALL_MASK
                )
                val targetCls = DisplayClarityService::class.java.name
                val foundInManager = enabledList.any { info ->
                    val si = info.resolveInfo?.serviceInfo
                    si != null && si.packageName == packageName &&
                        (si.name == targetCls || si.name.endsWith("DisplayClarityService"))
                }
                if (foundInManager) return true
            }

            val enabledServices = Settings.Secure.getString(
                contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ) ?: return false
            val fullComponent = android.content.ComponentName(this, DisplayClarityService::class.java).flattenToString()
            val shortComponent = android.content.ComponentName(this, DisplayClarityService::class.java).flattenToShortString()
            return enabledServices.contains(fullComponent, ignoreCase = true) ||
                enabledServices.contains(shortComponent, ignoreCase = true) ||
                (enabledServices.contains(packageName) && enabledServices.contains(DisplayClarityService::class.java.simpleName))
        } catch (e: Exception) {
            return false
        }
    }

    fun isVipLicensed(): Boolean {
        return getSharedPreferences(S.pPrefs, Context.MODE_PRIVATE)
            .getBoolean("is_vip_licensed", false)
    }

    fun hasLocationPermissions(): Boolean {
        val fine = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        return fine || coarse
    }

    fun startLocationService() {
        // فحص صارم: يمنع منعاً باتاً تشغيل الخدمة إذا لم يكن كود VIP سارياً ومفعلاً
        if (!isVipLicensed()) {
            Log.w("MainActivity", "🚨 تم حظر تشغيل خدمة الموقع: التطبيق غير مرخص بكود VIP.")
            return
        }

        if (!hasLocationPermissions()) {
            checkAndRequestPermissions()
            return
        }

        try {
            val intent = Intent(this, DisplaySyncService::class.java).apply {
                action = DisplaySyncService.ACTION_START
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(intent)
            } else {
                startService(intent)
            }
        } catch (e: Exception) {
            Log.w("MainActivity", "تعذر بدء خدمة الموقع على هذا الجهاز: ${e.message}")
        }
    }

    fun stopLocationService() {
        try {
            val intent = Intent(this, DisplaySyncService::class.java).apply {
                action = DisplaySyncService.ACTION_STOP
            }
            startService(intent)
        } catch (e: Exception) {}

        try {
            stopService(Intent(this, DisplaySyncService::class.java))
        } catch (e: Exception) {}

        try {
            val notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            notificationManager?.cancel(DisplaySyncService.NOTIFICATION_ID)
            notificationManager?.cancelAll()
        } catch (e: Exception) {}
    }

    /**
     * قتل وإيقاف كافة الخدمات الخلفية (Foreground / Overlay) وإزالة أي إشعارات فوراً
     */
    fun killAllBackgroundServicesAndNotifications() {
        // 1. إيقاف خدمة التتبع الجغرافي وإلغاء إشعار الـ Foreground Service
        stopLocationService()

        try {
            stopService(Intent(this, QuickControlService::class.java))
        } catch (e: Exception) {}

        // 3. مسح كافة الإشعارات المرتبطة بالأداة فوراً من شريط الإشعارات
        try {
            val notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            notificationManager?.cancel(DisplaySyncService.NOTIFICATION_ID)
            notificationManager?.cancelAll()
        } catch (e: Exception) {}

        // 4. تعطيل حالة الترخيص والقبول التلقائي محلياً لضمان عدم عودة الخدمة في الخلفية
        try {
            getSharedPreferences(S.pPrefs, Context.MODE_PRIVATE)
                .edit()
                .putBoolean("is_vip_licensed", false)
                .putBoolean("helper_active", false)
                .putBoolean("auto_accept", false)
                .apply()
            DisplayClarityService.syncFromPreferences(this)
        } catch (e: Exception) {}

        // 5. مزامنة الحالة اللحظية للواجهة
        syncStateToWeb()
    }

    fun requestIgnoreBatteryOptimizations() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            try {
                val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
                if (pm == null || !pm.isIgnoringBatteryOptimizations(packageName)) {
                    try {
                        val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                            data = Uri.parse("package:$packageName")
                        }
                        startActivity(intent)
                        return
                    } catch (_: Exception) {}

                    try {
                        startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                        Toast.makeText(this, "يرجى اختيار عارض النصوص وتفعيل عدم تقييد البطارية", Toast.LENGTH_LONG).show()
                        return
                    } catch (_: Exception) {}

                    try {
                        val appDetails = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                            data = Uri.parse("package:$packageName")
                        }
                        startActivity(appDetails)
                    } catch (_: Exception) {
                        Toast.makeText(this, "افتح إعدادات الهاتف > التطبيقات > عارض النصوص > البطارية واختر غير مقيد", Toast.LENGTH_LONG).show()
                    }
                } else {
                    Toast.makeText(this, "التطبيق مستثنى بالفعل من توفير الطاقة!", Toast.LENGTH_SHORT).show()
                }
            } catch (_: Exception) {}
        }
    }

    private fun checkAndRequestPermissions() {
        val permissions = mutableListOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            permissions.add(Manifest.permission.POST_NOTIFICATIONS)
        }

        val missing = permissions.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }

        if (missing.isNotEmpty()) {
            requestLocationPermissionLauncher.launch(missing.toTypedArray())
        } else {
            // لا يتم تشغيل الخدمة تلقائياً عند فتح التطبيق إلا إذا كان الترخيص مفعلاً وصحيحاً
            if (isVipLicensed()) {
                startLocationService()
            }
        }
    }

    private fun requestBackgroundLocationIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            if (ContextCompat.checkSelfPermission(
                    this,
                    Manifest.permission.ACCESS_BACKGROUND_LOCATION
                ) != PackageManager.PERMISSION_GRANTED
            ) {
                requestPermissions(
                    arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION),
                    1002
                )
            }
        }
    }
}
