package com.rosan.ruto.dot

import com.rosan.ruto.R
import android.content.Context
import android.hardware.display.DisplayManager
import android.view.Display
import android.view.DisplayInfo
import kotlin.math.roundToInt

internal data class DotDisplaySize(val width: Int, val height: Int, val density: Int)

internal enum class DotDisplayPreset(
    val key: String, val labelRes: Int, private val native: Boolean, private val landscape: Boolean
) {
    PORTRAIT_720("720-portrait", R.string.ruto_preset_720_p, false, false),
    LANDSCAPE_720("720-landscape", R.string.ruto_preset_720_l, false, true),
    PORTRAIT_NATIVE("native-portrait", R.string.ruto_preset_native_p, true, false),
    LANDSCAPE_NATIVE("native-landscape", R.string.ruto_preset_native_l, true, true);

    fun pixels(context: Context): Pair<Int, Int>? {
        val screen = context.getSystemService(DisplayManager::class.java)
            ?.getDisplay(Display.DEFAULT_DISPLAY) ?: return null
        val panel = screen.supportedModes.maxByOrNull { it.physicalWidth.toLong() * it.physicalHeight }
            ?: screen.mode ?: return null
        val short = minOf(panel.physicalWidth, panel.physicalHeight)
        val long = maxOf(panel.physicalWidth, panel.physicalHeight)
        if (short < 1 || long < 1) return null
        val targetShort = if (native) short else 720
        val targetLong = if (native) long else (long * 360.0 / short).roundToInt() * 2
        if (targetShort.toLong() * targetLong > 8_000_000L) return null
        return if (landscape) targetLong to targetShort else targetShort to targetLong
    }

    fun resolve(context: Context, primary: DisplayInfo): DotDisplaySize? {
        val (w, h) = pixels(context) ?: return null
        val base = minOf(primary.logicalWidth, primary.logicalHeight)
        if (base <= 0 || primary.logicalDensityDpi <= 0) return null
        val dpi = (primary.logicalDensityDpi * (minOf(w, h).toDouble() / base)).roundToInt().coerceIn(72, 1000)
        return DotDisplaySize(w, h, dpi)
    }
}
