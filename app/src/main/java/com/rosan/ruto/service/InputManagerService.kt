package com.rosan.ruto.service

import android.content.Context
import android.graphics.PointF
import android.os.Build
import android.os.IBinder
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.view.Display
import android.view.InputDevice
import android.view.InputEvent
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.annotation.Keep
import com.rosan.installer.ext.service.ServiceManager
import com.rosan.installer.ext.util.InputEventUtil
import kotlinx.coroutines.runBlocking
import kotlin.math.pow

class InputManagerService @Keep constructor(
    serviceManager: ServiceManager,
    private val clickDuration: Long = 100,
    private val clickInterval: Long = 100,
    private val longClickDuration: Long = 1000,
    private val swipeDuration: Long = 1000
) : IInputManager.Stub() {
    companion object {
        const val INJECT_INPUT_EVENT_MODE_WAIT_FOR_FINISH = 2
    }

    private val manager by lazy<android.hardware.input.IInputManager> {
        runBlocking {
            val binder = android.os.ServiceManager.getService(Context.INPUT_SERVICE) as IBinder
            val wrapper = serviceManager.binderWrapper(binder)
            android.hardware.input.IInputManager.Stub.asInterface(wrapper)
        }
    }

    override fun injectEvent(event: InputEvent?, displayId: Int) {
        event?.let { injectEvent2(event, displayId = displayId) }
    }

    private val setDisplayIdMethod by lazy {
        try {
            InputEvent::class.java.getMethod("setDisplayId", Int::class.javaPrimitiveType)
        } catch (e: Exception) {
            null
        }
    }

    private fun injectEvent2(
        ev: InputEvent,
        mode: Int = INJECT_INPUT_EVENT_MODE_WAIT_FOR_FINISH,
        uid: Int = Process.INVALID_UID,
        displayId: Int = Display.DEFAULT_DISPLAY,
        strict: Boolean = false,
        explicitMain: Boolean = false
    ): Boolean {
        if (strict && (if (explicitMain) displayId != Display.DEFAULT_DISPLAY else displayId <= 0)) return false
        if (displayId != 0 || explicitMain) {
            try {
                val setter = setDisplayIdMethod
                if (strict && setter == null) return false
                setter?.invoke(ev, displayId)
                if (strict && ev.javaClass.getMethod("getDisplayId").invoke(ev) != displayId) return false
            } catch (e: Exception) {
                if (strict) return false
                Log.e("InputManager", "Set displayId failed", e)
            }
        }
        if (ev is MotionEvent) ev.offsetLocation(0f, 0f)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) manager.injectInputEventToTarget(
                ev,
                mode,
                uid
            )
            else manager.injectInputEvent(ev, mode)
    }

    fun dotGesture(displayId: Int, gesture: String, x: Int, y: Int, endX: Int, endY: Int,
                   stillValid: () -> Boolean): Boolean {
        if (displayId <= 0) return false
        return performGesture(displayId, gesture, x, y, endX, endY, false, stillValid)
    }

    internal fun mainGesture(gesture: String, x: Int, y: Int, endX: Int, endY: Int, stillValid: () -> Boolean) =
        performGesture(Display.DEFAULT_DISPLAY, gesture, x, y, endX, endY, true, stillValid)

    private fun performGesture(displayId: Int, gesture: String, x: Int, y: Int, endX: Int, endY: Int,
                               main: Boolean, stillValid: () -> Boolean): Boolean {
        if (!stillValid()) return false
        if (gesture == "double_tap") {
            if (!performGesture(displayId, "tap", x, y, x, y, main, stillValid)) return false
            Thread.sleep(clickInterval)
            return performGesture(displayId, "tap", x, y, x, y, main, stillValid)
        }
        if (gesture !in setOf("tap", "long_press", "swipe")) return false
        val startTime = SystemClock.uptimeMillis()
        fun event(action: Int, px: Float, py: Float): Boolean {
            val e = MotionEvent.obtain(startTime, SystemClock.uptimeMillis(), action, px, py, 0)
            e.source = InputDevice.SOURCE_TOUCHSCREEN
            return try { injectEvent2(e, displayId = displayId, strict = true, explicitMain = main) } finally { e.recycle() }
        }
        if (!event(MotionEvent.ACTION_DOWN, x.toFloat(), y.toFloat())) return false
        var dx = x.toFloat()
        var dy = y.toFloat()
        var released = false
        try {
            if (gesture == "swipe") {
                for (n in 1..12) {
                    Thread.sleep(24)
                    if (!stillValid()) return false
                    dx = x + (endX - x) * (n / 12f)
                    dy = y + (endY - y) * (n / 12f)
                    if (!event(MotionEvent.ACTION_MOVE, dx, dy)) return false
                }
            } else if (gesture == "long_press") {
                var remaining = longClickDuration
                while (remaining > 0) {
                    if (!stillValid()) return false
                    val slice = minOf(remaining, 50)
                    Thread.sleep(slice)
                    remaining -= slice
                }
            } else Thread.sleep(65)
            if (!stillValid()) return false
            released = event(MotionEvent.ACTION_UP, dx, dy)
            return released
        } finally {
            if (!released && (main || stillValid())) runCatching { event(MotionEvent.ACTION_CANCEL, dx, dy) }
        }
    }

    private fun sendTouchEvent(
        x: Float,
        y: Float,
        action: Int,
        displayId: Int,
        downTime: Long = SystemClock.uptimeMillis()
    ): Long {
        val eventTime = SystemClock.uptimeMillis()
        val event = MotionEvent.obtain(
            downTime, eventTime, action, x, y, 0
        )
        event.source = InputDevice.SOURCE_TOUCHSCREEN
        try {
            injectEvent2(event, displayId = displayId)
            return downTime
        } finally {
            event.recycle()
        }
    }

    override fun click(p: PointF, displayId: Int) {
        val downTime = sendTouchEvent(p.x, p.y, MotionEvent.ACTION_DOWN, displayId)
        Thread.sleep(clickDuration)
        sendTouchEvent(p.x, p.y, MotionEvent.ACTION_UP, displayId, downTime)
    }

    override fun doubleClick(p: PointF, displayId: Int) {
        click(p, displayId)
        Thread.sleep(clickInterval)
        click(p, displayId)
    }

    override fun longClick(p: PointF, displayId: Int) {
        val downTime = sendTouchEvent(p.x, p.y, MotionEvent.ACTION_DOWN, displayId)
        Thread.sleep(longClickDuration)
        sendTouchEvent(p.x, p.y, MotionEvent.ACTION_UP, displayId, downTime)
    }

    override fun swipe(
        start: PointF, end: PointF, displayId: Int
    ) {
        // 按住
        val downTime = sendTouchEvent(start.x, start.y, MotionEvent.ACTION_DOWN, displayId)

        val t1 = swipeDuration / 11 * 9
        fun interpolator(x: Double, k: Double = 1.toDouble()): Double {
            return 3 * x.pow(2 * k) - 2 * x.pow(3 * k)
        }

        do {
            val x = (SystemClock.uptimeMillis() - downTime).toDouble() / t1
            if (x >= 1) {
                sendTouchEvent(end.x, end.y, MotionEvent.ACTION_MOVE, displayId, downTime)
                continue
            }
            val y = interpolator(x)
            val sx = start.x + (end.x - start.x) * y
            val sy = start.y + (end.y - start.y) * y
            sendTouchEvent(sx.toFloat(), sy.toFloat(), MotionEvent.ACTION_MOVE, displayId, downTime)
        } while (downTime + swipeDuration > SystemClock.uptimeMillis())

        // 抬起
        sendTouchEvent(end.x, end.y, MotionEvent.ACTION_UP, displayId, downTime)
    }

    fun dotNavigate(displayId: Int, kind: String, stillValid: () -> Boolean): Boolean {
        if (displayId <= 0) return false
        return performNavigation(displayId, kind, false, stillValid)
    }

    internal fun mainNavigate(kind: String, stillValid: () -> Boolean) =
        performNavigation(Display.DEFAULT_DISPLAY, kind, true, stillValid)

    private fun performNavigation(displayId: Int, kind: String, main: Boolean, stillValid: () -> Boolean): Boolean {
        val keycode = when (kind) {
            "back" -> KeyEvent.KEYCODE_BACK
            "home" -> KeyEvent.KEYCODE_HOME
            else -> return false
        }
        if (!stillValid()) return false
        val downTime = SystemClock.uptimeMillis()
        if (!sendKeyEvent(keycode, KeyEvent.ACTION_DOWN, displayId, downTime, strict = true, explicitMain = main)) return false
        var released = false
        try {
            Thread.sleep(clickDuration)
            if (!stillValid()) return false
            released = sendKeyEvent(keycode, KeyEvent.ACTION_UP, displayId, downTime, strict = true, explicitMain = main)
            return released
        } finally {
            if (main && !released) runCatching {
                val cancel = KeyEvent(downTime, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, keycode,
                    0, 0, -1, 0, KeyEvent.FLAG_CANCELED, InputDevice.SOURCE_KEYBOARD)
                injectEvent2(cancel, displayId = displayId, strict = true, explicitMain = true)
            }
        }
    }

    private fun sendKeyEvent(
        keycode: Int,
        action: Int,
        displayId: Int,
        downTime: Long = SystemClock.uptimeMillis(),
        strict: Boolean = false,
        explicitMain: Boolean = false
    ): Boolean {
        val eventTime = SystemClock.uptimeMillis()
        val util = InputEventUtil(downTime, eventTime, action, keycode, 0)
        util.event.source = InputDevice.SOURCE_KEYBOARD

        try {
            return injectEvent2(util.event, displayId = displayId, strict = strict, explicitMain = explicitMain)
        } finally {
            util.recycle()
        }
    }

    private fun clickKey(keycode: Int, displayId: Int) {
        val downTime = SystemClock.uptimeMillis()
        sendKeyEvent(keycode, KeyEvent.ACTION_DOWN, displayId, downTime)
        Thread.sleep(clickDuration)
        sendKeyEvent(keycode, KeyEvent.ACTION_UP, displayId, downTime)
    }

    override fun clickBack(displayId: Int) {
        clickKey(KeyEvent.KEYCODE_BACK, displayId)
    }

    override fun clickHome(displayId: Int) {
        clickKey(KeyEvent.KEYCODE_HOME, displayId)
    }
}