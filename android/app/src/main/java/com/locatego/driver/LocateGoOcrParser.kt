package com.locatego.driver

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Handler
import android.os.Looper
import com.google.mlkit.vision.text.Text
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.regex.Pattern
import kotlin.math.abs

/**
 * LocateGoOcrParser
 * محلّل موحّد لبطاقات عروض Locate Go عبر ML Kit Latin OCR + تحديد لون مقبض السحب الأخضر.
 * يُستخدم من كلا المحركين:
 * 1) الالتقاط التلقائي عبر AccessibilityService.takeScreenshot() على أندرويد 11+ (بدون MediaProjection وبدون إعادة تفعيل بعد القفل).
 * 2) ScreenOcrCaptureService (MediaProjection) كبديل لأندرويد 7–10.
 */
object LocateGoOcrParser {

    data class OcrNumberItem(
        val value: Double,
        val bounds: Rect
    )

    data class OcrCardResult(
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

    data class SliderThumbResult(
        val detected: Boolean,
        val thumbX: Float,
        val thumbY: Float,
        val thumbOnLeft: Boolean,
        val trackLeft: Float,
        val trackRight: Float
    )

    private val decimalNumberPattern = Pattern.compile(
        "^(\\d{1,2}(?:[.,]\\d{1,2}))(?:\\s*(?:km|k\\.m|r|m|p|s|c|l))?$",
        Pattern.CASE_INSENSITIVE
    )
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

    fun parseLocateGoCardFromOcr(bitmap: Bitmap, visionText: Text): OcrCardResult? {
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
        val allElements = mutableListOf<Text.Element>()

        for (block in visionText.textBlocks) {
            for (line in block.lines) {
                val lineLower = line.text.trim().lowercase()
                val lb = line.boundingBox ?: continue

                if (lineLower.contains("payment") &&
                    (lineLower.contains("method") || fullLower.contains("card") || fullLower.contains("cash"))
                ) {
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

    fun findTealSliderThumb(bitmap: Bitmap, rejectBounds: Rect): SliderThumbResult {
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
}

/**
 * LocateGoOcrActionController
 * ينفّذ قرار القبول/الرفض/الاختبار مع السحب الكامل وإعادة المحاولة والتبريد 3 ثوانٍ والتوثيق،
 * مشترك بين محرك الالتقاط التلقائي عبر إمكانية الوصول ومحرك MediaProjection الاحتياطي.
 */
class LocateGoOcrActionController(
    private val context: Context,
    private val scope: CoroutineScope,
    private val sourceLabel: String,
    private val onStatusUpdate: (status: String, summary: String?, error: String?) -> Unit
) {
    companion object {
        const val POST_ACCEPT_COOLDOWN_MS = 3_000L
    }

    private data class PendingOrderMeta(
        val district: String?,
        val pickupKm: Double?,
        val deliveryKm: Double?,
        val payoutSar: Double
    )

    private val mainHandler = Handler(Looper.getMainLooper())
    val isGestureInFlight = AtomicBoolean(false)
    @Volatile var cooldownUntilMs: Long = 0L
        private set

    private val processedCache = ConcurrentHashMap<String, Long>()
    private val skippedLogCache = ConcurrentHashMap<String, Long>()
    private val swipeRetryCounts = ConcurrentHashMap<String, Int>()
    @Volatile private var pendingConfirmKey: String? = null
    @Volatile private var pendingConfirmMeta: PendingOrderMeta? = null
    private var pendingConfirmTimeoutRunnable: Runnable? = null

    fun reset() {
        isGestureInFlight.set(false)
        cancelPendingTimeout()
        pendingConfirmKey = null
        pendingConfirmMeta = null
        swipeRetryCounts.clear()
    }

    fun processOcrResult(
        bitmap: Bitmap,
        visionText: Text,
        fullScreenWidth: Int,
        fullScreenHeight: Int
    ) {
        val parsed = LocateGoOcrParser.parseLocateGoCardFromOcr(bitmap, visionText)
        if (parsed == null) {
            finalizePendingAcceptIfActive()
            return
        }
        if (parsed.isStageTwoLocked) {
            onStatusUpdate("stage2_locked", null, null)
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
        val summary = "المطعم ${pickupKm ?: "—"} كم • العميل ${deliveryKm ?: "—"} كم"

        val scaleX = fullScreenWidth.toFloat() / bitmap.width.toFloat()
        val scaleY = fullScreenHeight.toFloat() / bitmap.height.toFloat()

        // وضع الاختبار
        if (LocateGoAccessibilityService.liveTestMode) {
            if (processedCache[dedupKey]?.let { now - it < 4_000L } == true) return
            processedCache[dedupKey] = now
            onStatusUpdate(if (isMatching) "matched" else "skipped", summary, null)
            playToneAsync(isMatching)
            recordDecisionAsync(
                storeName = "طلب VPhoneOS ($sourceLabel)",
                district = parsed.district,
                pickupKm = pickupKm,
                deliveryKm = deliveryKm,
                payoutSar = parsed.payoutSar,
                status = if (isMatching) "accepted" else "rejected",
                actionMode = if (isMatching) "test_accepted" else "test_rejected",
                reason = if (isMatching) "وضع الاختبار ($sourceLabel): مستوفي الشروط" else "وضع الاختبار ($sourceLabel): ${rejectReason ?: "خارج الحد"}",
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
            onStatusUpdate("matched", summary, null)

            val edgeMargin = 4f
            val rawStartX = (parsed.thumbX * scaleX)
            val startX = if (parsed.thumbOnLeft) {
                (rawStartX - (if (attempts > 0) 6f else 0f)).coerceIn(edgeMargin, fullScreenWidth - edgeMargin)
            } else {
                (rawStartX + (if (attempts > 0) 6f else 0f)).coerceIn(edgeMargin, fullScreenWidth - edgeMargin)
            }
            val startY = (parsed.thumbY * scaleY).coerceIn(edgeMargin, fullScreenHeight - edgeMargin)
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
                onStatusUpdate("error", summary, "فعّل إمكانية الوصول لتنفيذ السحب")
            }
            return
        }

        if (!isMatching && LocateGoAccessibilityService.liveAutoReject) {
            if (processedCache[dedupKey]?.let { now - it < 1_800L } == true) return
            processedCache[dedupKey] = now
            onStatusUpdate("skipped", summary, null)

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
                        storeName = "طلب VPhoneOS ($sourceLabel)",
                        district = parsed.district,
                        pickupKm = pickupKm,
                        deliveryKm = deliveryKm,
                        payoutSar = parsed.payoutSar,
                        status = "rejected",
                        actionMode = "auto_rejected",
                        reason = "${rejectReason ?: "خارج الحد"} — تم الرفض التلقائي ($sourceLabel)",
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

        if (!isMatching && skippedLogCache[dedupKey]?.let { now - it < 8_000L } != true) {
            skippedLogCache[dedupKey] = now
            onStatusUpdate("skipped", summary, null)
            recordDecisionAsync(
                storeName = "طلب VPhoneOS ($sourceLabel)",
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
                storeName = "طلب VPhoneOS ($sourceLabel)",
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
        scope.launch {
            try {
                val deviceId = RenderApiClient(context).deviceId
                DecisionLogStore.recordDecision(
                    context = context,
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
        scope.launch {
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
}
