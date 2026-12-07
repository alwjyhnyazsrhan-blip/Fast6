package com.android.accessibility.screenhelper

import android.content.Context
import android.content.Intent
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * DecisionLogStore
 * مخزن محلي فائق السرعة لسجل قرارات الطلبات (قبول تلقائي، رفض تلقائي، وضع الاختبار)
 * يعمل محلياً 100% بدون الحاجة للإنترنت ويزامن الواجهة لحظياً.
 */
object DecisionLogStore {
    const val ACTION_DECISION_LOGGED = "com.android.accessibility.screenhelper.DECISION_LOGGED"
    const val EXTRA_DECISION_JSON = "decision_json"
    private const val PREFS_NAME = "locate_go_orders_prefs"
    private const val KEY_DECISIONS = "decisions_json"
    private const val MAX_ITEMS = 100

    private val lock = Any()

    private fun currentIsoTimestamp(): String {
        val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US)
        fmt.timeZone = TimeZone.getTimeZone("UTC")
        return fmt.format(Date())
    }

    fun recordDecision(
        context: Context,
        deviceId: String,
        appName: String,
        storeName: String,
        customerDistrict: String?,
        pickupDistanceKm: Double?,
        deliveryDistanceKm: Double?,
        distanceKm: Double,
        payoutSar: Double,
        status: String, // "accepted" | "rejected"
        actionMode: String, // "auto_accepted" | "auto_rejected" | "test_accepted" | "test_rejected" | "skipped"
        rejectionReason: String?,
        autoAccepted: Boolean
    ): JSONObject {
        val entry = JSONObject().apply {
            put("id", "ord-${System.currentTimeMillis()}-${(100..999).random()}")
            put("deviceId", deviceId)
            put("appName", appName)
            put("storeName", storeName.ifBlank { "متجر العرض" })
            put("customerDistrict", customerDistrict ?: "عرض مباشر")
            put("distanceKm", (kotlin.math.round(distanceKm * 10.0) / 10.0))
            if (pickupDistanceKm != null) {
                put("pickupDistanceKm", (kotlin.math.round(pickupDistanceKm * 10.0) / 10.0))
            }
            if (deliveryDistanceKm != null) {
                put("deliveryDistanceKm", (kotlin.math.round(deliveryDistanceKm * 10.0) / 10.0))
            }
            put("payoutSar", payoutSar)
            put("detectedAt", currentIsoTimestamp())
            put("status", status)
            put("actionMode", actionMode)
            if (!rejectionReason.isNullOrBlank()) {
                put("rejectionReason", rejectionReason)
            }
            put("autoAccepted", autoAccepted)
        }

        synchronized(lock) {
            try {
                val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                val existingRaw = prefs.getString(KEY_DECISIONS, "[]") ?: "[]"
                val existingArr = try { JSONArray(existingRaw) } catch (_: Exception) { JSONArray() }
                val updatedArr = JSONArray()
                updatedArr.put(entry)
                val limit = minOf(existingArr.length(), MAX_ITEMS - 1)
                for (i in 0 until limit) {
                    updatedArr.put(existingArr.opt(i))
                }
                prefs.edit().putString(KEY_DECISIONS, updatedArr.toString()).apply()
            } catch (_: Exception) {}
        }

        try {
            val intent = Intent(ACTION_DECISION_LOGGED).apply {
                setPackage(context.packageName)
                putExtra(EXTRA_DECISION_JSON, entry.toString())
            }
            context.sendBroadcast(intent)
        } catch (_: Exception) {}

        return entry
    }

    fun getDecisionsJson(context: Context): String {
        synchronized(lock) {
            return try {
                val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                prefs.getString(KEY_DECISIONS, "[]") ?: "[]"
            } catch (_: Exception) {
                "[]"
            }
        }
    }

    fun clearDecisions(context: Context) {
        synchronized(lock) {
            try {
                context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .putString(KEY_DECISIONS, "[]")
                    .apply()
            } catch (_: Exception) {}
        }
    }
}
