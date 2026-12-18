package com.locatego.driver

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.Looper
import android.util.Log
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationCompat
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.location.*
import kotlinx.coroutines.*
import kotlin.math.*

/**
 * LocationTrackingService
 * خدمة خلفية دائمة (Foreground Service) متوافقة مع جميع أجهزة أندرويد (7.0 إلى 15+)
 * وتدعم العمل سواءً بتوفر خدمات جوجل (GMS) أو عبر GPS النظام الأصيل (هواوي / أونور / الأجهزة بدون GMS).
 */
class LocationTrackingService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var fusedLocationClient: FusedLocationProviderClient? = null
    private var locationCallback: LocationCallback? = null
    private var systemLocationManager: LocationManager? = null
    private var nativeLocationListener: LocationListener? = null
    private lateinit var renderApiClient: RenderApiClient
    private var hasUpdatedNotificationWithFix: Boolean = false

    companion object {
        const val CHANNEL_ID = "locate_go_location_channel"
        const val NOTIFICATION_ID = 1001

        const val ACTION_START = "com.locatego.driver.ACTION_START"
        const val ACTION_STOP = "com.locatego.driver.ACTION_STOP"

        // آخر إحداثيات معروفة للمندوب
        @Volatile
        var currentLatitude: Double? = null
            private set

        @Volatile
        var currentLongitude: Double? = null
            private set

        @Volatile
        var isServiceRunning = false
            private set

        /**
         * معادلة Haversine لحساب المسافة الجغرافية بالكيلومتر بين نقطتين على الكرة الأرضية
         */
        fun calculateDistanceKm(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
            val r = 6371.0 // نصف قطر الأرض بالكيلومتر
            val dLat = Math.toRadians(lat2 - lat1)
            val dLon = Math.toRadians(lon2 - lon1)
            val a = sin(dLat / 2).pow(2) +
                    cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) *
                    sin(dLon / 2).pow(2)
            val c = 2 * atan2(sqrt(a), sqrt(1 - a))
            return round((r * c) * 100.0) / 100.0
        }

        /**
         * التحقق مما إذا كان المتجر ضمن نطاق 2 كم المحدد
         */
        fun isWithinCourierRadius(storeLat: Double, storeLng: Double, maxRadiusKm: Double = 2.0): Boolean {
            val driverLat = currentLatitude ?: return true // إذا لم يتوفر الموقع بعد، نعتمد مسافة النص
            val driverLng = currentLongitude ?: return true
            val dist = calculateDistanceKm(driverLat, driverLng, storeLat, storeLng)
            return dist <= maxRadiusKm
        }
    }

    override fun onCreate() {
        super.onCreate()
        val prefs = getSharedPreferences("locate_go_prefs", Context.MODE_PRIVATE)
        val isLicensed = prefs.getBoolean("is_vip_licensed", false)
        if (!isLicensed) {
            Log.w("LocationService", "🚨 محاولة إنشاء خدمة التتبع بدون ترخيص VIP! تم إيقاف الخدمة فوراً.")
            stopSelf()
            return
        }
        renderApiClient = RenderApiClient(this)
        systemLocationManager = getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        try {
            if (isGooglePlayServicesAvailable()) {
                fusedLocationClient = LocationServices.getFusedLocationProviderClient(this)
                locationCallback = object : LocationCallback() {
                    override fun onLocationResult(result: LocationResult) {
                        val location = result.lastLocation ?: return
                        onNewLocation(location)
                    }
                }
            }
        } catch (e: Exception) {
            Log.w("LocationService", "GMS FusedLocation unavailable, using native LocationManager: ${e.message}")
            fusedLocationClient = null
        }
        createNotificationChannel()
    }

    private fun isGooglePlayServicesAvailable(): Boolean {
        return try {
            GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(this) == ConnectionResult.SUCCESS
        } catch (_: Exception) {
            false
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopTracking()
                stopSelf()
                return START_NOT_STICKY
            }
            else -> {
                val prefs = getSharedPreferences("locate_go_prefs", Context.MODE_PRIVATE)
                val isLicensed = prefs.getBoolean("is_vip_licensed", false)
                if (!isLicensed) {
                    Log.w("LocationService", "🚨 منع تشغيل الخدمة: كود VIP غير مفعل. يتم إيقاف الخدمة فوراً.")
                    stopTracking()
                    stopSelf()
                    return START_NOT_STICKY
                }
                if (!hasLocationPermission()) {
                    Log.w("LocationService", "⚠️ Location permission not yet granted — deferring Foreground Location Service safely.")
                    stopSelf()
                    return START_NOT_STICKY
                }
                val fgStarted = try {
                    val notification = buildForegroundNotification("جاري تتبع الموقع النشط...")
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
                    } else {
                        startForeground(NOTIFICATION_ID, notification)
                    }
                    true
                } catch (e: Exception) {
                    Log.w("LocationService", "⚠️ Could not elevate foreground service on this device: ${e.message}")
                    false
                }
                if (!fgStarted) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                startTracking()
                isServiceRunning = true
            }
        }
        return START_STICKY
    }

    @SuppressLint("MissingPermission")
    private fun startTracking() {
        if (!hasLocationPermission()) {
            Log.w("LocationService", "Location permissions missing.")
            return
        }

        val client = fusedLocationClient
        val callback = locationCallback
        if (client != null && callback != null && isGooglePlayServicesAvailable()) {
            try {
                val locationRequest = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 4000)
                    .setMinUpdateIntervalMillis(2000)
                    .setMinUpdateDistanceMeters(5.0f)
                    .build()

                client.requestLocationUpdates(
                    locationRequest,
                    callback,
                    Looper.getMainLooper()
                ).addOnFailureListener {
                    startNativeLocationFallback()
                }
                Log.i("LocationService", "High-accuracy GMS Courier Tracking started.")
                return
            } catch (e: Exception) {
                Log.w("LocationService", "GMS location request failed, switching to native LocationManager: ${e.message}")
            }
        }

        startNativeLocationFallback()
    }

    @SuppressLint("MissingPermission")
    private fun startNativeLocationFallback() {
        val lm = systemLocationManager ?: return
        if (!hasLocationPermission()) return

        if (nativeLocationListener == null) {
            nativeLocationListener = object : LocationListener {
                override fun onLocationChanged(location: Location) {
                    onNewLocation(location)
                }

                @Deprecated("Deprecated in Android API 29")
                override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
                override fun onProviderEnabled(provider: String) {}
                override fun onProviderDisabled(provider: String) {}
            }
        }

        val isLegacyAndroid = Build.VERSION.SDK_INT <= Build.VERSION_CODES.N_MR1
        val gpsIntervalMs = if (isLegacyAndroid) 8000L else 4000L
        val gpsMinDistM = if (isLegacyAndroid) 15f else 5f
        val netIntervalMs = if (isLegacyAndroid) 10000L else 5000L
        val netMinDistM = if (isLegacyAndroid) 20f else 10f

        val listener = nativeLocationListener ?: return
        try {
            if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, gpsIntervalMs, gpsMinDistM, listener, Looper.getMainLooper())
            }
        } catch (_: Exception) {}
        try {
            if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, netIntervalMs, netMinDistM, listener, Looper.getMainLooper())
            }
        } catch (_: Exception) {}
        Log.i("LocationService", "Native Android LocationManager Courier Tracking started (No-GMS Compatible).")
    }

    private fun onNewLocation(location: Location) {
        currentLatitude = location.latitude
        currentLongitude = location.longitude

        Log.d("LocationService", "GPS Update: (${location.latitude}, ${location.longitude}) Accuracy: ${location.accuracy}m")

        if (!hasUpdatedNotificationWithFix) {
            hasUpdatedNotificationWithFix = true
            try {
                val notification = buildForegroundNotification("الموقع نشط • مساعد لوكيت يعمل")
                val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                manager?.notify(NOTIFICATION_ID, notification)
            } catch (_: Exception) {}
        }

        // مزامنة الموقع مع خادم Render في الخلفية
        serviceScope.launch {
            renderApiClient.updateDriverLocation(location.latitude, location.longitude)
        }
    }

    private fun stopTracking() {
        try {
            val client = fusedLocationClient
            val callback = locationCallback
            if (client != null && callback != null) {
                client.removeLocationUpdates(callback)
            }
        } catch (_: Exception) {}

        try {
            val listener = nativeLocationListener
            if (listener != null) {
                systemLocationManager?.removeUpdates(listener)
            }
        } catch (_: Exception) {}

        isServiceRunning = false
        hasUpdatedNotificationWithFix = false
        currentLatitude = null
        currentLongitude = null

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } else {
                @Suppress("DEPRECATION")
                stopForeground(true)
            }
        } catch (_: Exception) {}

        try {
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            manager?.cancel(NOTIFICATION_ID)
            manager?.cancelAll()
        } catch (_: Exception) {}

        Log.i("LocationService", "Location tracking stopped, foreground stopped, notifications removed.")
    }

    private fun hasLocationPermission(): Boolean {
        val fine = ActivityCompat.checkSelfPermission(
            this,
            android.Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val coarse = ActivityCompat.checkSelfPermission(
            this,
            android.Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        return fine || coarse
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.location_service_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.location_service_channel_desc)
                setShowBadge(false)
            }
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(channel)
        }
    }

    private fun buildForegroundNotification(contentText: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Locate Go • خدمة الكوريور النشطة")
            .setContentText(contentText)
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setOngoing(true)
            .setContentIntent(pendingIntent)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    override fun onDestroy() {
        super.onDestroy()
        stopTracking()
        serviceScope.cancel()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
