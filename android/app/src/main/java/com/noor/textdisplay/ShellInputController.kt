package com.noor.textdisplay

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import android.provider.Settings
import rikka.shizuku.Shizuku
import java.io.DataOutputStream
import java.io.File
import java.util.concurrent.TimeUnit

object ShellInputController {

    private const val SHIZUKU_PKG = "moe.shizuku.manager"
    private const val REQUEST_CODE_SHIZUKU = 9412
    private const val SERVICE_TAG = "td_shell_input_v1"

    @Volatile
    private var shellService: IShellInputService? = null

    @Volatile
    private var isBinding: Boolean = false

    @Volatile
    private var listenersRegistered: Boolean = false

    @Volatile
    private var cachedRootAvailable: Boolean? = null

    private var userServiceArgs: Shizuku.UserServiceArgs? = null

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        shellService = null
        isBinding = false
    }

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        // Binder became active
    }

    private val permissionResultListener =
        Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
            if (requestCode == REQUEST_CODE_SHIZUKU && grantResult == PackageManager.PERMISSION_GRANTED) {
                appContextRef?.let { ensureBound(it) }
            }
        }

    @Volatile
    private var appContextRef: Context? = null

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            isBinding = false
            shellService = if (service != null && service.pingBinder()) {
                IShellInputService.Stub.asInterface(service)
            } else {
                null
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            isBinding = false
            shellService = null
        }
    }

    fun init(context: Context) {
        val appCtx = context.applicationContext
        appContextRef = appCtx
        if (!listenersRegistered) {
            listenersRegistered = true
            try {
                Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
                Shizuku.addBinderDeadListener(binderDeadListener)
                Shizuku.addRequestPermissionResultListener(permissionResultListener)
            } catch (_: Throwable) {}
        }
        val prefs = appCtx.getSharedPreferences(S.pPrefs, Context.MODE_PRIVATE)
        if (prefs.getBoolean("shizuku_enabled", false)) {
            ensureBound(appCtx)
        }
    }

    fun isShizukuInstalled(context: Context): Boolean {
        return try {
            context.packageManager.getPackageInfo(SHIZUKU_PKG, 0)
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun isShizukuRunning(): Boolean {
        return try {
            Shizuku.pingBinder()
        } catch (_: Throwable) {
            false
        }
    }

    fun isShizukuAuthorized(): Boolean {
        return try {
            Shizuku.pingBinder() &&
                !Shizuku.isPreV11() &&
                Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        } catch (_: Throwable) {
            false
        }
    }

    fun isShizukuReady(): Boolean {
        return isShizukuAuthorized() && shellService?.asBinder()?.pingBinder() == true
    }

    fun requestPermission(context: Context): Boolean {
        init(context)
        return try {
            if (!Shizuku.pingBinder()) {
                openShizukuOrAdbSettings(context)
                false
            } else if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                ensureBound(context)
                true
            } else {
                Shizuku.requestPermission(REQUEST_CODE_SHIZUKU)
                true
            }
        } catch (_: Throwable) {
            openShizukuOrAdbSettings(context)
            false
        }
    }

    fun openShizukuOrAdbSettings(context: Context) {
        try {
            val launch = context.packageManager.getLaunchIntentForPackage(SHIZUKU_PKG)
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(launch)
                return
            }
        } catch (_: Throwable) {}
        try {
            val devIntent = Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(devIntent)
        } catch (_: Throwable) {
            try {
                val settingsIntent = Intent(Settings.ACTION_SETTINGS).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(settingsIntent)
            } catch (_: Throwable) {}
        }
    }

    fun ensureBound(context: Context) {
        val appCtx = context.applicationContext
        appContextRef = appCtx
        if (!isShizukuAuthorized()) return
        val existing = shellService
        if (existing != null && existing.asBinder().pingBinder()) return
        if (isBinding) return

        isBinding = true
        try {
            val args = userServiceArgs ?: Shizuku.UserServiceArgs(
                ComponentName(appCtx.packageName, ShellInputUserService::class.java.name)
            )
                .daemon(false)
                .processNameSuffix("shx")
                .tag(SERVICE_TAG)
                .version(BuildConfig.VERSION_CODE)
                .also { userServiceArgs = it }
            Shizuku.bindUserService(args, serviceConnection)
        } catch (_: Throwable) {
            isBinding = false
        }
    }

    fun isRootBinaryPresent(): Boolean {
        cachedRootAvailable?.let { return it }
        val paths = arrayOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/vendor/bin/su",
            "/su/bin/su",
            "/data/local/su",
            "/data/local/bin/su",
            "/data/local/xbin/su"
        )
        val present = paths.any {
            try {
                File(it).exists()
            } catch (_: Throwable) {
                false
            }
        }
        cachedRootAvailable = present
        return present
    }

    fun tryInjectSwipe(
        context: Context,
        useShizuku: Boolean,
        useRoot: Boolean,
        x1: Int,
        y1: Int,
        x2: Int,
        y2: Int,
        durationMs: Int
    ): Boolean {
        if (useShizuku && isShizukuAuthorized()) {
            ensureBound(context)
            val svc = shellService
            if (svc != null && svc.asBinder().pingBinder()) {
                val ok = try {
                    svc.injectSwipe(x1, y1, x2, y2, durationMs)
                } catch (_: Throwable) {
                    shellService = null
                    false
                }
                if (ok) return true
            }
        }
        if (useRoot && isRootBinaryPresent()) {
            val cmd = "input touchscreen swipe $x1 $y1 $x2 $y2 ${durationMs.coerceIn(60, 1200)}"
            if (execSuCommand(cmd)) return true
        }
        return false
    }

    fun tryInjectTap(
        context: Context,
        useShizuku: Boolean,
        useRoot: Boolean,
        x: Int,
        y: Int
    ): Boolean {
        if (useShizuku && isShizukuAuthorized()) {
            ensureBound(context)
            val svc = shellService
            if (svc != null && svc.asBinder().pingBinder()) {
                val ok = try {
                    svc.injectTap(x, y)
                } catch (_: Throwable) {
                    shellService = null
                    false
                }
                if (ok) return true
            }
        }
        if (useRoot && isRootBinaryPresent()) {
            val cmd = "input touchscreen tap $x $y"
            if (execSuCommand(cmd)) return true
        }
        return false
    }

    private fun execSuCommand(shellCmd: String): Boolean {
        var proc: Process? = null
        return try {
            proc = Runtime.getRuntime().exec("su")
            DataOutputStream(proc.outputStream).use { os ->
                os.writeBytes("$shellCmd\n")
                os.writeBytes("exit\n")
                os.flush()
            }
            val finished = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                proc.waitFor(900, TimeUnit.MILLISECONDS)
            } else {
                proc.waitFor() == 0
            }
            finished && proc.exitValue() == 0
        } catch (_: Throwable) {
            false
        } finally {
            try { proc?.destroy() } catch (_: Throwable) {}
        }
    }
}
