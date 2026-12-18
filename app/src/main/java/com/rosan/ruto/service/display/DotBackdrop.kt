package com.rosan.ruto.service.display

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.view.DisplayInfo
import android.view.Surface
import android.view.SurfaceControl
import android.view.SurfaceTransaction_Hidden
import androidx.annotation.RequiresApi
import kotlin.math.roundToInt

/** One static layer behind the temporary display's windows. Never paint into a captured frame. */
@RequiresApi(Build.VERSION_CODES.Q)
internal object DotBackdrop {
    fun create(context: Context, info: DisplayInfo): SurfaceControl? {
        // Only use the display owner's existing compositor access. Never attach to the default stack.
        if (info.displayId <= 0 || info.layerStack != info.displayId ||
            context.checkSelfPermission("android.permission.ACCESS_SURFACE_FLINGER") !=
                PackageManager.PERMISSION_GRANTED) return null
        val width = info.logicalWidth
        val height = info.logicalHeight
        if (width <= 0 || height <= 0) return null
        // Bound the artwork's buffer independently of the app and capture resolution.
        val scale = minOf(1f, 1024f / maxOf(width, height))
        val w = (width * scale).roundToInt().coerceAtLeast(1)
        val h = (height * scale).roundToInt().coerceAtLeast(1)
        val layer = SurfaceControl.Builder().setName("Dot backdrop").setHidden(true)
            .setBufferSize(w, h).build()
        var attached = false
        try {
            val surface = Surface(layer)
            try {
                val canvas = surface.lockCanvas(null)
                try { draw(canvas) } finally { surface.unlockCanvasAndPost(canvas) }
            } finally { surface.release() }
            SurfaceControl.Transaction().use { tx ->
                // Select the destination, place it below apps and show it atomically.
                @Suppress("CAST_NEVER_SUCCEEDS")
                (tx as SurfaceTransaction_Hidden).setLayerStack(layer, info.layerStack)
                @Suppress("DEPRECATION")
                tx.setGeometry(layer, Rect(0, 0, w, h), Rect(0, 0, width, height), Surface.ROTATION_0)
                    .setLayer(layer, -1).setVisibility(layer, true).apply()
            }
            attached = true
            return layer
        } finally {
            if (!attached) layer.release()
        }
    }

    fun remove(layer: SurfaceControl) {
        try {
            SurfaceControl.Transaction().use {
                it.setVisibility(layer, false).reparent(layer, null).apply()
            }
        } finally { layer.release() }
    }

    private fun draw(canvas: Canvas) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        canvas.drawColor(0xfff5f2ff.toInt())
        val size = minOf(canvas.width, canvas.height) / 360f
        canvas.translate(canvas.width / 2f, canvas.height / 2f)
        canvas.scale(size, size)

        // The Dot face, a soft scalloped edge and two small glints. No status or touch targets.
        canvas.save()
        canvas.translate(0f, -18f)
        paint.color = 0xffd5c7ff.toInt()
        canvas.drawCircle(0f, 0f, 51f, paint)
        repeat(12) {
            canvas.drawCircle(0f, -39f, 18f, paint)
            canvas.rotate(30f)
        }
        paint.color = 0xff41336f.toInt()
        for (x in listOf(-15f, 15f)) canvas.drawOval(x - 4f, -10f, x + 4f, 3f, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 3.8f
        paint.strokeCap = Paint.Cap.ROUND
        canvas.drawArc(-9f, 0f, 9f, 15f, 25f, 130f, false, paint)
        paint.style = Paint.Style.FILL
        val glint = Path().apply {
            moveTo(0f, -1f)
            quadTo(0.1f, -0.1f, 1f, 0f)
            quadTo(0.1f, 0.1f, 0f, 1f)
            quadTo(-0.1f, 0.1f, -1f, 0f)
            quadTo(-0.1f, -0.1f, 0f, -1f)
        }
        fun sparkle(x: Float, y: Float, radius: Float, color: Int) {
            canvas.save()
            canvas.translate(x, y)
            canvas.scale(radius, radius)
            paint.color = color
            canvas.drawPath(glint, paint)
            canvas.restore()
        }
        sparkle(65f, -41f, 15f, 0xff8f76de.toInt())
        sparkle(-67f, 25f, 11f, 0xffdf9170.toInt())
        canvas.restore()

        // The display service can run without Android's font map. Draw a small Dot wordmark.
        paint.color = 0xff504667.toInt()
        paint.style = Paint.Style.STROKE
        paint.strokeJoin = Paint.Join.ROUND
        canvas.drawPath(Path().apply {
            moveTo(-23f, 61f)
            lineTo(-18f, 61f)
            cubicTo(-5f, 61f, -5f, 80f, -18f, 80f)
            lineTo(-23f, 80f)
            close()
        }, paint)
        canvas.drawCircle(2.5f, 73.5f, 6.5f, paint)
        canvas.drawPath(Path().apply {
            moveTo(17f, 63f)
            lineTo(17f, 75f)
            quadTo(17f, 81f, 22f, 80f)
            moveTo(13.5f, 67f)
            lineTo(22f, 67f)
        }, paint)
    }
}
