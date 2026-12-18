package com.rosan.ruto.service.display

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.DisplayManagerGlobal
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.view.PixelCopy
import android.view.Display
import android.view.DisplayAddress
import android.view.DisplayInfo
import android.view.Surface
import android.view.SurfaceControl
import androidx.annotation.Keep
import androidx.core.content.getSystemService
import com.rosan.installer.ext.util.graphics.pixelCopy
import com.rosan.ruto.display.BitmapWrapper
import com.rosan.ruto.dot.DotDisplayPreset
import com.rosan.ruto.dot.DotDisplaySize
import com.rosan.ruto.service.IDisplayManager
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

abstract class DisplayManagerServiceStub @Keep constructor(private val context: Context) :
    IDisplayManager.Stub() {
    protected val manager = context.getSystemService<DisplayManager>()!!

    protected val imageReaders = CopyOnWriteArrayList<ImageReader>()

    protected val displayMap = ConcurrentHashMap<Int, VirtualDisplay>()

    private val shareableDisplays = ConcurrentHashMap<Int, VirtualDisplay>()
    private val temporary = ConcurrentHashMap<IBinder, VirtualDisplay>()
    private val deaths = ConcurrentHashMap<IBinder, IBinder.DeathRecipient>()
    private val backdrops = ConcurrentHashMap<VirtualDisplay, SurfaceControl>()

    val global: DisplayManagerGlobal
        get() = DisplayManagerGlobal.getInstance()

    protected fun createNewName() =
        "ruto-display:${System.currentTimeMillis()}"

    protected fun createNewSurface(width: Int, height: Int): Surface {
        val imageReader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 1)
        imageReaders.add(imageReader)
        return imageReader.surface
    }

    protected fun requireSurface(width: Int, height: Int, surface: Surface? = null): Surface =
        surface ?: createNewSurface(width, height)

    override fun onDestroy() {
        temporary.keys.forEach { releaseDotDisplay(it) }
        backdrops.keys.forEach { removeBackdrop(it) }
        shareableDisplays.clear()
        for (display in displayMap.values) {
            try {
                display.release()
            } catch (_: Throwable) {
            }
        }
        imageReaders.forEach { it.close() }
        imageReaders.clear()
    }

    override fun getDisplayIds(): IntArray = global.displayIds

    // Android's public enumeration can omit the private virtual displays we own.
    override fun getDisplays(): List<DisplayInfo> =
        (displayIds.toList() + displayMap.values.mapNotNull { entry ->
            entry.display.takeIf { it.isValid }?.displayId
        }).distinct().mapNotNull { id -> global.getDisplayInfo(id) }

    override fun getDisplayInfo(displayId: Int): DisplayInfo = global.getDisplayInfo(displayId)

    override fun createDisplay2(surface: Surface?): Int {
        val displayInfo = getDisplayInfo(Display.DEFAULT_DISPLAY)
        val name = createNewName()
        val width = displayInfo.logicalWidth
        val height = displayInfo.logicalHeight
        val density = displayInfo.logicalDensityDpi

        return createDisplay(name, width, height, density, surface)
    }

    override fun createDisplay(
        name: String,
        width: Int,
        height: Int,
        density: Int,
        surface: Surface?
    ): Int {
        return newDisplay(name, width, height, density, surface).display.displayId
    }

    private fun newDisplay(name: String, width: Int, height: Int, density: Int, surface: Surface?,
                           compatibilityMode: Boolean = false): VirtualDisplay {
        val flags = DotDisplayPolicy.flags(compatibilityMode, Build.VERSION.SDK_INT)
        val output = requireSurface(width, height, surface)
        val display = try {
            checkNotNull(manager.createVirtualDisplay(name, width, height, density, output, flags))
        } catch (e: Exception) {
            if (surface == null) releaseSurface(output)
            throw e
        }
        val id = display.display.displayId
        displayMap[id] = display
        shareableDisplays[id] = display
        return display
    }

    override fun createDotDisplay(owner: IBinder, name: String, width: Int, height: Int, density: Int,
                                  compatibilityMode: Boolean): DisplayInfo? {
        if (temporary.containsKey(owner)) return null
        val display = newDisplay(name, width, height, density, null, compatibilityMode)
        if (temporary.putIfAbsent(owner, display) != null) {
            dispose(display)
            return null
        }
        var published = false
        try {
            val death = IBinder.DeathRecipient { releaseDotDisplay(owner) }
            deaths[owner] = death
            owner.linkToDeath(death, 0)
            val id = display.display.displayId
            // Display registration and the first buffer can arrive independently.
            for (wait in longArrayOf(0, 25, 50, 100)) {
                if (wait > 0) Thread.sleep(wait)
                if (displayMap[id] !== display || temporary[owner] !== display) return null
                val info = global.getDisplayInfo(id) ?: continue
                if (info.displayId == id && !info.uniqueId.isNullOrBlank() && isDotShareDisplay(id)) {
                    if (!DotDisplayPolicy.matches(compatibilityMode, info.flags)) {
                        throw SecurityException("Secondary display policy not applied")
                    }
                    updateBackdrop(display, info)
                    published = true
                    return info
                }
            }
            return null
        } catch (_: LinkageError) {
            // Only exceptions supported by Binder can be delivered back to the caller.
            throw UnsupportedOperationException("Secondary display identity unavailable")
        } finally {
            if (!published) releaseDotDisplay(owner)
        }
    }

    override fun releaseDotDisplay(owner: IBinder): Boolean {
        val display = temporary[owner] ?: return true
        // A failed release retains the handle so the caller can retry cleanup.
        if (runCatching { dispose(display) }.isFailure) return false
        temporary.remove(owner, display)
        deaths.remove(owner)?.let { runCatching { owner.unlinkToDeath(it, 0) } }
        return true
    }

    private fun updateBackdrop(display: VirtualDisplay, info: DisplayInfo) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        removeBackdrop(display)
        // A restricted compositor must not prevent normal sharing or replace the readiness probe.
        val layer = runCatching { DotBackdrop.create(context, info) }.getOrNull() ?: return
        backdrops[display] = layer
        if (displayMap[info.displayId] !== display) removeBackdrop(display)
    }

    private fun removeBackdrop(display: VirtualDisplay) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        val layer = backdrops.remove(display) ?: return
        runCatching { DotBackdrop.remove(layer) }
    }

    private fun dispose(display: VirtualDisplay) {
        val id = display.display.displayId
        val surface = display.surface
        removeBackdrop(display)
        display.release()
        displayMap.remove(id, display)
        shareableDisplays.remove(id, display)
        if (surface != null) releaseSurface(surface)
    }

    override fun isMyDisplay(displayId: Int): Boolean {
        return displayMap.containsKey(displayId)
    }

    override fun capture(displayId: Int): BitmapWrapper? {
        return BitmapWrapper(captureBitmap(displayId))
    }

    override fun isDotShareDisplay(displayId: Int): Boolean =
        displayId > 0 && displayMap[displayId]?.let {
            shareableDisplays[displayId] === it && it.display.isValid
        } == true

    override fun captureDotDisplay(displayId: Int, expectedUniqueId: String): BitmapWrapper? {
        if (!isDotShareDisplay(displayId) || expectedUniqueId.isBlank()) return null
        val info = global.getDisplayInfo(displayId) ?: return null
        return captureDotFrame(displayId, expectedUniqueId, info.logicalWidth, info.logicalHeight, 0)
    }

    override fun captureDotFrame(displayId: Int, expectedUniqueId: String, sourceWidth: Int,
                                 sourceHeight: Int, maxEdge: Int): BitmapWrapper? {
        if (displayId <= 0 || expectedUniqueId.isBlank() || sourceWidth <= 0 || sourceHeight <= 0 ||
            sourceWidth.toLong() * sourceHeight > 8_000_000L || maxEdge !in setOf(0, 640, 1280)) return null
        val display = displayMap[displayId] ?: return null
        val surface = display.surface?.takeIf { it.isValid } ?: return null
        fun matches(): Boolean {
            val info = global.getDisplayInfo(displayId) ?: return false
            return isDotShareDisplay(displayId) && displayMap[displayId] === display &&
                surface.isValid && display.surface == surface && info.uniqueId == expectedUniqueId &&
                info.logicalWidth == sourceWidth && info.logicalHeight == sourceHeight
        }
        if (!matches()) return null
        // PixelCopy scales into the destination. Only those pixels cross Binder.
        val edge = maxOf(sourceWidth, sourceHeight)
        val scale = if (maxEdge in 1 until edge) maxEdge.toDouble() / edge else 1.0
        val bitmap = copyDotSurface(surface, (sourceWidth * scale).toInt().coerceAtLeast(1),
            (sourceHeight * scale).toInt().coerceAtLeast(1)) ?: return null
        if (!matches()) {
            bitmap.recycle()
            return null
        }
        return BitmapWrapper(bitmap)
    }

    private fun copyDotSurface(surface: Surface, width: Int, height: Int): Bitmap? {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val ready = CountDownLatch(1)
        var copied = false
        val thread = HandlerThread("Dot surface copy").apply { start() }
        try {
            PixelCopy.request(surface, bitmap, { status ->
                copied = status == PixelCopy.SUCCESS
                ready.countDown()
            }, Handler(thread.looper))
            // Do not reuse or recycle a bitmap while PixelCopy may still own it.
            if (!ready.await(2, TimeUnit.SECONDS)) return null
            if (copied) return bitmap
            bitmap.recycle()
            return null
        } finally {
            thread.quitSafely()
        }
    }

    open fun captureBitmap(displayId: Int): Bitmap {
        val display = displayMap[displayId] ?: return shellCapture(displayId)
        val surface = display.surface
        val displayInfo = getDisplayInfo(displayId)
        val width = displayInfo.logicalWidth
        val height = displayInfo.logicalHeight

        return surface.pixelCopy(width, height)
    }

    private fun getDisplayPhysicalId(displayId: Int): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return displayId.toString()

        val address = getDisplayInfo(displayId).address as? DisplayAddress.Physical ?: return null

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            val clazz = DisplayAddress.Physical::class.java

            @SuppressLint("BlockedPrivateApi") val method =
                clazz.getDeclaredField("mPhysicalDisplayId")
            method.isAccessible = true
            return method.get(address)?.toString().toString()
        }

        return address.physicalDisplayId.toString()
    }

    protected fun shellCapture(displayId: Int): Bitmap {
        val process =
            ProcessBuilder("screencap", "-d", getDisplayPhysicalId(displayId), "-p").start()
        val bitmap = BitmapFactory.decodeStream(process.inputStream.buffered())
        process.waitFor()
        return bitmap
    }

    override fun resizeDotDisplay(displayId: Int, expectedUniqueId: String, width: Int, height: Int, density: Int): Boolean {
        if (expectedUniqueId.isBlank()) return false
        val primary = global.getDisplayInfo(Display.DEFAULT_DISPLAY) ?: return false
        if (DotDisplayPreset.entries.none { it.resolve(context, primary) == DotDisplaySize(width, height, density) }) return false
        var resized = false
        displayMap.computeIfPresent(displayId) { _, display ->
            if (!isDotShareDisplay(displayId)) return@computeIfPresent display
            val info = global.getDisplayInfo(displayId) ?: return@computeIfPresent display
            if (info.uniqueId != expectedUniqueId) return@computeIfPresent display
            if (info.logicalWidth == width && info.logicalHeight == height && info.logicalDensityDpi == density) {
                resized = true
                return@computeIfPresent display
            }
            val oldSurface = display.surface
            // Don't swap out a Surface actively used by a native preview or recording.
            val oldReader = imageReaders.firstOrNull { it.surface == oldSurface } ?: return@computeIfPresent display
            val newReader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 1)
            try {
                display.resize(width, height, density)
                display.surface = newReader.surface
                repeat(15) {
                    if (!resized) {
                        val updated = global.getDisplayInfo(displayId)
                        resized = updated?.uniqueId == expectedUniqueId &&
                            updated.logicalWidth == width && updated.logicalHeight == height &&
                            updated.logicalDensityDpi == density
                        if (resized && backdrops.containsKey(display)) updateBackdrop(display, updated)
                        if (!resized) Thread.sleep(20)
                    }
                }
                if (resized) {
                    imageReaders.add(newReader)
                    imageReaders.remove(oldReader)
                    oldReader.close()
                }
            } finally {
                if (!resized) {
                    runCatching { display.resize(info.logicalWidth, info.logicalHeight, info.logicalDensityDpi) }
                    runCatching { display.surface = oldSurface }
                    newReader.close()
                }
            }
            display
        }
        return resized
    }

    override fun setSurface(displayId: Int, surface: Surface?) {
        displayMap.computeIfPresent(displayId) { _, display ->
            val width = display.display.width
            val height = display.display.height

            val old = display.surface
            val next = requireSurface(width, height, surface)
            try {
                display.surface = next
            } catch (e: Exception) {
                if (surface == null) releaseSurface(next)
                throw e
            }
            if (old != null && old != next) releaseSurface(old)
            return@computeIfPresent display
        }
    }

    override fun release(displayId: Int) {
        displayMap[displayId]?.let(::dispose)
    }

    private fun releaseSurface(surface: Surface) {
        val reader = imageReaders.firstOrNull { it.surface == surface } ?: return
        if (imageReaders.remove(reader)) reader.close()
    }
}
