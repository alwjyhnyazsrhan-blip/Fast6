package com.noor.textdisplay

import android.annotation.SuppressLint
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import kotlin.math.abs

class QuickControlService : Service() {

    private var windowManager: WindowManager? = null
    private var rootContainer: LinearLayout? = null
    private var collapsedPill: LinearLayout? = null
    private var expandedPanel: LinearLayout? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var isExpanded = false

    private var pillStatusDot: View? = null
    private var pillText: TextView? = null
    private var powerBtn: Button? = null
    private var autoAcceptSwitch: Switch? = null
    private var autoRejectSwitch: Switch? = null
    private var testModeSwitch: Switch? = null
    private var notifAssistSwitch: Switch? = null
    private var accessibilityMaskSwitch: Switch? = null
    private var shizukuSwitch: Switch? = null
    private var distanceRuleSwitch: Switch? = null
    private var notifPermissionBtn: Button? = null
    private var pickupInput: EditText? = null
    private var deliveryInput: EditText? = null

    private var prefsListener: SharedPreferences.OnSharedPreferenceChangeListener? = null
    private var isRefreshingUi = false

    companion object {
        const val ACTION_STATE_CHANGED = "com.noor.textdisplay.STATE_CHANGED"
        var isOverlayShowing = false
            private set
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    @SuppressLint("ClickableViewAccessibility", "UseSwitchCompatOrMaterialCode")
    override fun onCreate() {
        super.onCreate()

        val prefs = getSharedPreferences(S.pPrefs, Context.MODE_PRIVATE)
        if (!prefs.getBoolean("is_vip_licensed", false) || !Settings.canDrawOverlays(this)) {
            stopSelf()
            return
        }

        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager

        val layoutType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            layoutType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(12)
            y = dp(90)
            title = "DisplayPanel"
        }
        layoutParams = params

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }

        // ======================================================
        // 1. الكبسولة العائمة المصغرة (Draggable Floating Pill)
        // ======================================================
        val pill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#EC0F172A"))
                cornerRadius = dp(24).toFloat()
                setStroke(dp(2), Color.parseColor("#10B981"))
            }
        }

        val dot = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(9), dp(9)).apply {
                marginEnd = dp(7)
            }
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#10B981"))
            }
        }
        pillStatusDot = dot

        val pillLabel = TextView(this).apply {
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
        }
        pillText = pillLabel

        pill.addView(dot)
        pill.addView(pillLabel)
        collapsedPill = pill

        // سحب الكبسولة أو النقر عليها لفتح اللوحة السريعة
        var initX = 0
        var initY = 0
        var touchX = 0f
        var touchY = 0f
        var moved = false
        pill.setOnTouchListener { _, ev ->
            when (ev.action) {
                MotionEvent.ACTION_DOWN -> {
                    initX = params.x
                    initY = params.y
                    touchX = ev.rawX
                    touchY = ev.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (ev.rawX - touchX).toInt()
                    val dy = (ev.rawY - touchY).toInt()
                    if (abs(dx) > dp(4) || abs(dy) > dp(4)) moved = true
                    params.x = initX + dx
                    params.y = initY + dy
                    try { windowManager?.updateViewLayout(root, params) } catch (_: Exception) {}
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        toggleExpanded(true)
                    }
                    true
                }
                else -> false
            }
        }

        // ======================================================
        // 2. لوحة التحكم السريعة المنبثقة فوق تطبيقات التوصيل
        // ======================================================
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(dp(14), dp(12), dp(14), dp(12))
            layoutParams = LinearLayout.LayoutParams(dp(295), LinearLayout.LayoutParams.WRAP_CONTENT)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#F50F172A"))
                cornerRadius = dp(20).toFloat()
                setStroke(dp(2), Color.parseColor("#1E293B"))
            }
        }

        // Header row
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(8))
        }
        val badgeTv = TextView(this).apply {
            text = "T"
            gravity = Gravity.CENTER
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#020617"))
            layoutParams = LinearLayout.LayoutParams(dp(26), dp(26)).apply { marginEnd = dp(8) }
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#10B981"))
            }
        }
        val titleTv = TextView(this).apply {
            text = "التحكم السريع"
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val closeBtn = TextView(this).apply {
            text = "✕"
            gravity = Gravity.CENTER
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#CBD5E1"))
            layoutParams = LinearLayout.LayoutParams(dp(28), dp(28))
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#1E293B"))
            }
            setOnClickListener { toggleExpanded(false) }
        }
        header.addView(badgeTv)
        header.addView(titleTv)
        header.addView(closeBtn)
        panel.addView(header)

        // Top Start/Stop Monitoring Button
        val pBtn = Button(this).apply {
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(40)
            ).apply { bottomMargin = dp(8) }
            setOnClickListener {
                val cur = prefs.getBoolean("helper_active", false)
                val next = !cur
                if (next && !prefs.getBoolean("is_vip_licensed", false)) {
                    Toast.makeText(this@QuickControlService, "يرجى تفعيل كود VIP أولاً", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                val editor = prefs.edit().putBoolean("helper_active", next)
                if (next &&
                    !prefs.getBoolean("auto_accept", true) &&
                    !prefs.getBoolean("auto_reject", false) &&
                    !prefs.getBoolean("test_mode", false)
                ) {
                    editor.putBoolean("auto_accept", true)
                }
                editor.apply()
                DisplayClarityService.syncFromPreferences(this@QuickControlService)
                syncMonitoringService(next)
                notifyStateChanged()
                refreshUiFromPrefs()
            }
        }
        powerBtn = pBtn
        panel.addView(pBtn)

        // Automation Switches Card
        val autoCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(8), dp(10), dp(8))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) }
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#1E293B"))
                cornerRadius = dp(12).toFloat()
            }
        }

        fun makeSwitchRow(title: String, subtitle: String, onToggle: (Boolean) -> Unit): Pair<LinearLayout, Switch> {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(4), 0, dp(4))
            }
            val textCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val tView = TextView(this).apply {
                text = title
                textSize = 12f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.WHITE)
            }
            val sView = TextView(this).apply {
                text = subtitle
                textSize = 10f
                setTextColor(Color.parseColor("#94A3B8"))
            }
            textCol.addView(tView)
            textCol.addView(sView)

            val sw = Switch(this).apply {
                setOnCheckedChangeListener { _, isChecked ->
                    if (!isRefreshingUi) {
                        onToggle(isChecked)
                    }
                }
            }
            row.addView(textCol)
            row.addView(sw)
            return row to sw
        }

        val (acceptRow, acceptSw) = makeSwitchRow("القبول التلقائي", "قبول الطلب عند استيفاء الشروط") { checked ->
            prefs.edit().putBoolean("auto_accept", checked).apply()
            DisplayClarityService.syncFromPreferences(this)
            notifyStateChanged()
            refreshPillDisplay()
        }
        autoAcceptSwitch = acceptSw

        val (rejectRow, rejectSw) = makeSwitchRow("الرفض التلقائي", "الضغط على رفض عند تجاوز الحد") { checked ->
            prefs.edit().putBoolean("auto_reject", checked).apply()
            DisplayClarityService.syncFromPreferences(this)
            notifyStateChanged()
            refreshPillDisplay()
        }
        autoRejectSwitch = rejectSw

        val (testRow, testSw) = makeSwitchRow("وضع الاختبار", "عرض القرار بالسجل فقط بدون نقر") { checked ->
            prefs.edit().putBoolean("test_mode", checked).apply()
            DisplayClarityService.syncFromPreferences(this)
            notifyStateChanged()
            refreshPillDisplay()
        }
        testModeSwitch = testSw

        val (notifRow, notifSw) = makeSwitchRow("التقاط الإشعارات الذكي", "رصد فوري فور وصول إشعار الطلب") { checked ->
            prefs.edit().putBoolean("notification_assist_enabled", checked).apply()
            DisplayClarityService.syncFromPreferences(this)
            notifyStateChanged()
        }
        notifAssistSwitch = notifSw

        val (maskRow, maskSw) = makeSwitchRow("قناع إخفاء الأتمتة 🛡️", "تخفيف بصمة خدمات الوصول عن التطبيقات") { checked ->
            prefs.edit().putBoolean("accessibility_mask_enabled", checked).apply()
            DisplayClarityService.syncFromPreferences(this)
            notifyStateChanged()
        }
        accessibilityMaskSwitch = maskSw

        val (shizukuRow, shizukuSw) = makeSwitchRow("محرك Shizuku (بدون روت) ⚡", "سحب ونقر على مستوى النظام عبر ADB") { checked ->
            prefs.edit().putBoolean("shizuku_enabled", checked).apply()
            if (checked) {
                ShellInputController.requestPermission(this)
            }
            DisplayClarityService.syncFromPreferences(this)
            notifyStateChanged()
        }
        shizukuSwitch = shizukuSw

        autoCard.addView(acceptRow)
        autoCard.addView(rejectRow)
        autoCard.addView(testRow)
        autoCard.addView(notifRow)
        autoCard.addView(maskRow)
        autoCard.addView(shizukuRow)
        panel.addView(autoCard)

        val nPermBtn = Button(this).apply {
            textSize = 11.5f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(8), dp(4), dp(8), dp(4))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(34)
            ).apply { bottomMargin = dp(8) }
            setOnClickListener {
                try {
                    val intent = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    startActivity(intent)
                    Toast.makeText(this@QuickControlService, "يرجى تفعيل السماح للإشعارات لـ (تحسين وضوح النص)", Toast.LENGTH_LONG).show()
                    toggleExpanded(false)
                } catch (_: Exception) {
                    Toast.makeText(this@QuickControlService, "افتح إعدادات الهاتف > وصول الإشعارات", Toast.LENGTH_SHORT).show()
                }
            }
        }
        notifPermissionBtn = nPermBtn
        panel.addView(nPermBtn)

        // Distance Rule Card
        val distCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(8), dp(10), dp(8))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) }
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#1E293B"))
                cornerRadius = dp(12).toFloat()
            }
        }

        val (distRow, distSw) = makeSwitchRow("تفعيل قاعدة المسافة", "اشتراط مسافة المطعم والعميل معاً") { checked ->
            prefs.edit().putBoolean("distance_rule_enabled", checked).apply()
            DisplayClarityService.syncFromPreferences(this)
            notifyStateChanged()
        }
        distanceRuleSwitch = distSw
        distCard.addView(distRow)

        fun makeDistanceRow(label: String): Pair<LinearLayout, EditText> {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(4), 0, dp(4))
            }
            val lbl = TextView(this).apply {
                text = label
                textSize = 11.5f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.parseColor("#E2E8F0"))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val input = EditText(this).apply {
                inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
                textSize = 13f
                typeface = Typeface.MONOSPACE
                gravity = Gravity.CENTER
                setTextColor(Color.parseColor("#22D3EE"))
                setPadding(dp(8), dp(4), dp(8), dp(4))
                layoutParams = LinearLayout.LayoutParams(dp(64), dp(34)).apply { marginEnd = dp(6) }
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#0F172A"))
                    cornerRadius = dp(8).toFloat()
                    setStroke(dp(1), Color.parseColor("#334155"))
                }
            }
            val minusBtn = Button(this).apply {
                text = "−"
                textSize = 13f
                setTextColor(Color.WHITE)
                setPadding(0, 0, 0, 0)
                layoutParams = LinearLayout.LayoutParams(dp(30), dp(30)).apply { marginEnd = dp(4) }
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#334155"))
                    cornerRadius = dp(8).toFloat()
                }
                setOnClickListener {
                    val cur = input.text.toString().toDoubleOrNull() ?: 1.5
                    val next = maxOf(0.2, kotlin.math.round((cur - 0.5) * 10.0) / 10.0)
                    input.setText(String.format(java.util.Locale.US, "%.1f", next))
                }
            }
            val plusBtn = Button(this).apply {
                text = "+"
                textSize = 13f
                setTextColor(Color.WHITE)
                setPadding(0, 0, 0, 0)
                layoutParams = LinearLayout.LayoutParams(dp(30), dp(30)).apply { marginEnd = dp(6) }
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#334155"))
                    cornerRadius = dp(8).toFloat()
                }
                setOnClickListener {
                    val cur = input.text.toString().toDoubleOrNull() ?: 1.5
                    val next = minOf(25.0, kotlin.math.round((cur + 0.5) * 10.0) / 10.0)
                    input.setText(String.format(java.util.Locale.US, "%.1f", next))
                }
            }
            val unit = TextView(this).apply {
                text = "كم"
                textSize = 11f
                setTextColor(Color.parseColor("#94A3B8"))
            }
            row.addView(lbl)
            row.addView(plusBtn)
            row.addView(input)
            row.addView(minusBtn)
            row.addView(unit)
            return row to input
        }

        val (pickRow, pickInput) = makeDistanceRow("المسافة إلى المطعم")
        pickupInput = pickInput
        val (delivRow, delivInput) = makeDistanceRow("المسافة إلى العميل")
        deliveryInput = delivInput

        distCard.addView(pickRow)
        distCard.addView(delivRow)
        panel.addView(distCard)

        // Bottom Buttons: Save + Reset
        val footerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val saveBtn = Button(this).apply {
            text = "حفظ"
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#020617"))
            layoutParams = LinearLayout.LayoutParams(0, dp(38), 1.3f).apply { marginEnd = dp(6) }
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#10B981"))
                cornerRadius = dp(10).toFloat()
            }
            setOnClickListener {
                val pKm = pickupInput?.text?.toString()?.replace(',', '.')?.toFloatOrNull()?.coerceIn(0.2f, 25f) ?: 1.5f
                val dKm = deliveryInput?.text?.toString()?.replace(',', '.')?.toFloatOrNull()?.coerceIn(0.5f, 25f) ?: 3.0f
                prefs.edit()
                    .putFloat("max_pickup_distance_km", pKm)
                    .putFloat("max_distance_km", dKm)
                    .commit()
                DisplayClarityService.syncFromPreferences(this@QuickControlService)
                notifyStateChanged()
                Toast.makeText(this@QuickControlService, "تم حفظ الإعدادات بنجاح", Toast.LENGTH_SHORT).show()
                toggleExpanded(false)
            }
        }
        val resetBtn = Button(this).apply {
            text = "إعادة الضبط"
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(0, dp(38), 1f)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#334155"))
                cornerRadius = dp(10).toFloat()
            }
            setOnClickListener {
                prefs.edit()
                    .putBoolean("auto_accept", true)
                    .putBoolean("auto_reject", false)
                    .putBoolean("test_mode", false)
                    .putBoolean("distance_rule_enabled", true)
                    .putBoolean("notification_assist_enabled", true)
                    .putBoolean("accessibility_mask_enabled", true)
                    .putBoolean("shizuku_enabled", false)
                    .putBoolean("root_mode_enabled", false)
                    .putFloat("max_pickup_distance_km", 1.5f)
                    .putFloat("max_distance_km", 3.0f)
                    .commit()
                DisplayClarityService.syncFromPreferences(this@QuickControlService)
                refreshUiFromPrefs()
                notifyStateChanged()
                Toast.makeText(this@QuickControlService, "تمت إعادة الضبط الافتراضي", Toast.LENGTH_SHORT).show()
            }
        }
        footerRow.addView(saveBtn)
        footerRow.addView(resetBtn)
        panel.addView(footerRow)

        expandedPanel = panel
        root.addView(pill)
        root.addView(panel)
        rootContainer = root

        refreshUiFromPrefs()

        prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            root.post {
                val shouldUpdateInputs = !isExpanded || key == "max_pickup_distance_km" || key == "max_distance_km" || key == null
                refreshUiFromPrefs(updateInputs = shouldUpdateInputs)
            }
        }
        prefs.registerOnSharedPreferenceChangeListener(prefsListener)

        try {
            windowManager?.addView(root, params)
            isOverlayShowing = true
        } catch (_: Exception) {
            rootContainer = null
            isOverlayShowing = false
            stopSelf()
        }
    }

    private fun toggleExpanded(expand: Boolean) {
        isExpanded = expand
        val params = layoutParams ?: return
        val root = rootContainer ?: return

        if (expand) {
            refreshUiFromPrefs(updateInputs = true)
            collapsedPill?.visibility = View.GONE
            expandedPanel?.visibility = View.VISIBLE
            params.flags = params.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
        } else {
            expandedPanel?.visibility = View.GONE
            collapsedPill?.visibility = View.VISIBLE
            params.flags = params.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        }
        try {
            windowManager?.updateViewLayout(root, params)
        } catch (_: Exception) {}
    }

    private fun refreshUiFromPrefs(updateInputs: Boolean = true) {
        val prefs = getSharedPreferences(S.pPrefs, Context.MODE_PRIVATE)
        val helperActive = prefs.getBoolean("helper_active", false)
        val autoAccept = prefs.getBoolean("auto_accept", true)
        val autoReject = prefs.getBoolean("auto_reject", false)
        val testMode = prefs.getBoolean("test_mode", false)
        val notifAssist = prefs.getBoolean("notification_assist_enabled", true)
        val maskEnabled = prefs.getBoolean("accessibility_mask_enabled", true)
        val shizukuEnabled = prefs.getBoolean("shizuku_enabled", false)
        val shizukuAuth = ShellInputController.isShizukuAuthorized()
        val notifGranted = OrderNotificationListenerService.isPermissionGranted(this)
        val distanceEnabled = prefs.getBoolean("distance_rule_enabled", true)
        val pickupKm = prefs.getFloat("max_pickup_distance_km", 1.5f)
        val deliveryKm = prefs.getFloat("max_distance_km", 3.0f)

        isRefreshingUi = true
        try {
            powerBtn?.apply {
                text = if (helperActive) "■ إيقاف المراقبة" else "▶ بدء المراقبة"
                background = GradientDrawable().apply {
                    setColor(Color.parseColor(if (helperActive) "#E11D48" else "#10B981"))
                    cornerRadius = dp(10).toFloat()
                }
                setTextColor(Color.parseColor(if (helperActive) "#FFFFFF" else "#020617"))
            }

            notifPermissionBtn?.apply {
                val shizukuTag = if (shizukuEnabled && shizukuAuth) " • ⚡ Shizuku متصل" else ""
                text = if (notifGranted) {
                    "🔔 الإشعارات: مفعل ✅$shizukuTag"
                } else {
                    "🔔 تفعيل صلاحية الإشعارات الذكية ⚡"
                }
                background = GradientDrawable().apply {
                    setColor(Color.parseColor(if (notifGranted) "#064E3B" else "#451A03"))
                    cornerRadius = dp(9).toFloat()
                    setStroke(dp(1), Color.parseColor(if (notifGranted) "#10B981" else "#F59E0B"))
                }
                setTextColor(Color.parseColor(if (notifGranted) "#A7F3D0" else "#FDE68A"))
            }

            autoAcceptSwitch?.isChecked = autoAccept
            autoRejectSwitch?.isChecked = autoReject
            testModeSwitch?.isChecked = testMode
            notifAssistSwitch?.isChecked = notifAssist
            accessibilityMaskSwitch?.isChecked = maskEnabled
            shizukuSwitch?.isChecked = shizukuEnabled
            distanceRuleSwitch?.isChecked = distanceEnabled
            if (updateInputs) {
                val pickupStr = String.format(java.util.Locale.US, "%.1f", pickupKm)
                if (pickupInput?.text?.toString() != pickupStr) {
                    pickupInput?.setText(pickupStr)
                }
                val deliveryStr = String.format(java.util.Locale.US, "%.1f", deliveryKm)
                if (deliveryInput?.text?.toString() != deliveryStr) {
                    deliveryInput?.setText(deliveryStr)
                }
            }
        } finally {
            isRefreshingUi = false
        }

        refreshPillDisplay()
    }

    private fun refreshPillDisplay() {
        val prefs = getSharedPreferences(S.pPrefs, Context.MODE_PRIVATE)
        val helperActive = prefs.getBoolean("helper_active", false)
        val testMode = prefs.getBoolean("test_mode", false)
        val pickupKm = prefs.getFloat("max_pickup_distance_km", 1.5f)
        val deliveryKm = prefs.getFloat("max_distance_km", 3.0f)

        val dotColor = when {
            !helperActive -> "#F43F5E"
            testMode -> "#F59E0B"
            else -> "#10B981"
        }
        (pillStatusDot?.background as? GradientDrawable)?.setColor(Color.parseColor(dotColor))
        (collapsedPill?.background as? GradientDrawable)?.setStroke(dp(2), Color.parseColor(dotColor))

        val stateWord = when {
            !helperActive -> "متوقف"
            testMode -> "اختبار"
            else -> "نشط"
        }
        pillText?.text = String.format(java.util.Locale.US, "⚡ %s • %.1f | %.1f كم", stateWord, pickupKm, deliveryKm)
    }

    private fun syncMonitoringService(active: Boolean) {
        try {
            val intent = Intent(this, DisplaySyncService::class.java).apply {
                action = if (active) DisplaySyncService.ACTION_START else DisplaySyncService.ACTION_STOP
            }
            if (active && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(intent)
            } else {
                startService(intent)
            }
        } catch (_: Exception) {}
    }

    private fun notifyStateChanged() {
        try {
            sendBroadcast(Intent(ACTION_STATE_CHANGED).apply { setPackage(packageName) })
        } catch (_: Exception) {}
    }

    override fun onDestroy() {
        super.onDestroy()
        prefsListener?.let {
            try {
                getSharedPreferences(S.pPrefs, Context.MODE_PRIVATE)
                    .unregisterOnSharedPreferenceChangeListener(it)
            } catch (_: Exception) {}
        }
        try {
            rootContainer?.let { windowManager?.removeView(it) }
        } catch (_: Exception) {}
        rootContainer = null
        isOverlayShowing = false
    }
}
