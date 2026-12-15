package com.noor.textdisplay

import android.annotation.SuppressLint
import android.os.Process
import android.os.SystemClock
import android.view.InputDevice
import android.view.InputEvent
import android.view.MotionEvent
import androidx.annotation.Keep
import java.lang.reflect.Method
import java.util.concurrent.ThreadLocalRandom

@Keep
class ShellInputUserService : IShellInputService.Stub() {

    private val lock = Any()
    private var cachedInjectorObj: Any? = null
    private var cachedInjectMethod: Method? = null
    private var injectorLookupDone = false

    override fun destroy() {
        System.exit(0)
    }

    override fun getUid(): Int {
        return Process.myUid()
    }

    override fun injectSwipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Int): Boolean {
        synchronized(lock) {
            val dur = durationMs.coerceIn(60, 1200)
            if (tryDirectMotionSwipe(x1.toFloat(), y1.toFloat(), x2.toFloat(), y2.toFloat(), dur)) {
                return true
            }
            return execInputCommand(
                arrayOf(
                    "input",
                    "touchscreen",
                    "swipe",
                    x1.toString(),
                    y1.toString(),
                    x2.toString(),
                    y2.toString(),
                    dur.toString()
                )
            )
        }
    }

    override fun injectTap(x: Int, y: Int): Boolean {
        synchronized(lock) {
            if (tryDirectMotionTap(x.toFloat(), y.toFloat())) {
                return true
            }
            return execInputCommand(
                arrayOf("input", "touchscreen", "tap", x.toString(), y.toString())
            )
        }
    }

    @SuppressLint("PrivateApi")
    private fun resolveInputInjector(): Pair<Any, Method>? {
        if (injectorLookupDone) {
            val o = cachedInjectorObj
            val m = cachedInjectMethod
            return if (o != null && m != null) o to m else null
        }
        injectorLookupDone = true

        val candidateClasses = listOf(
            "android.hardware.input.InputManagerGlobal",
            "android.hardware.input.InputManager"
        )
        for (clsName in candidateClasses) {
            try {
                val cls = Class.forName(clsName)
                val getInstance = cls.getMethod("getInstance")
                val instance = getInstance.invoke(null) ?: continue
                val injectMethod = cls.getMethod(
                    "injectInputEvent",
                    InputEvent::class.java,
                    Int::class.javaPrimitiveType
                )
                cachedInjectorObj = instance
                cachedInjectMethod = injectMethod
                return instance to injectMethod
            } catch (_: Throwable) {
            }
        }
        return null
    }

    private fun injectEvent(instance: Any, method: Method, event: MotionEvent, mode: Int): Boolean {
        return try {
            val res = method.invoke(instance, event, mode)
            (res as? Boolean) ?: true
        } catch (_: Throwable) {
            false
        }
    }

    private fun tryDirectMotionTap(x: Float, y: Float): Boolean {
        val (instance, method) = resolveInputInjector() ?: return false
        val jx = x + (ThreadLocalRandom.current().nextFloat() - 0.5f) * 3f
        val jy = y + (ThreadLocalRandom.current().nextFloat() - 0.5f) * 3f
        val downTime = SystemClock.uptimeMillis()
        var down: MotionEvent? = null
        var up: MotionEvent? = null
        return try {
            down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, jx, jy, 0)
            down.source = InputDevice.SOURCE_TOUCHSCREEN
            if (!injectEvent(instance, method, down, 2)) return false

            Thread.sleep(ThreadLocalRandom.current().nextLong(22L, 42L))
            val upTime = SystemClock.uptimeMillis()
            up = MotionEvent.obtain(downTime, upTime, MotionEvent.ACTION_UP, jx, jy, 0)
            up.source = InputDevice.SOURCE_TOUCHSCREEN
            injectEvent(instance, method, up, 2)
        } catch (_: Throwable) {
            false
        } finally {
            try { down?.recycle() } catch (_: Throwable) {}
            try { up?.recycle() } catch (_: Throwable) {}
        }
    }

    private fun tryDirectMotionSwipe(
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        durationMs: Int
    ): Boolean {
        val (instance, method) = resolveInputInjector() ?: return false
        val steps = (durationMs / 12).coerceIn(6, 22)
        val stepSleep = (durationMs.toLong() / steps.toLong()).coerceIn(6L, 40L)
        val arcOffset = ((ThreadLocalRandom.current().nextFloat() - 0.5f) * 8f)
        val downTime = SystemClock.uptimeMillis()

        val events = ArrayList<MotionEvent>(steps + 2)
        return try {
            val down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, x1, y1, 0)
            down.source = InputDevice.SOURCE_TOUCHSCREEN
            events.add(down)
            if (!injectEvent(instance, method, down, 2)) return false

            for (i in 1 until steps) {
                Thread.sleep(stepSleep)
                val t = i.toFloat() / steps.toFloat()
                val eased = 1f - (1f - t) * (1f - t) * 0.65f - (1f - t) * 0.35f
                val cx = x1 + (x2 - x1) * eased
                val cy = y1 + (y2 - y1) * eased + kotlin.math.sin(t * Math.PI).toFloat() * arcOffset
                val evTime = SystemClock.uptimeMillis()
                val move = MotionEvent.obtain(downTime, evTime, MotionEvent.ACTION_MOVE, cx, cy, 0)
                move.source = InputDevice.SOURCE_TOUCHSCREEN
                events.add(move)
                if (!injectEvent(instance, method, move, 0)) return false
            }

            Thread.sleep(stepSleep)
            val upTime = SystemClock.uptimeMillis()
            val up = MotionEvent.obtain(downTime, upTime, MotionEvent.ACTION_UP, x2, y2, 0)
            up.source = InputDevice.SOURCE_TOUCHSCREEN
            events.add(up)
            injectEvent(instance, method, up, 2)
        } catch (_: Throwable) {
            false
        } finally {
            for (ev in events) {
                try { ev.recycle() } catch (_: Throwable) {}
            }
        }
    }

    private fun execInputCommand(cmd: Array<String>): Boolean {
        return try {
            val proc = Runtime.getRuntime().exec(cmd)
            val code = proc.waitFor()
            code == 0
        } catch (_: Throwable) {
            false
        }
    }
}
