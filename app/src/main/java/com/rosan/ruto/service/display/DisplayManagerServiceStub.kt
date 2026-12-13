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
import android.view.PixelCopy
import android.view.Display
import android.view.DisplayAddress
import android.view.DisplayInfo
import android.view.Surface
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

    private val shareableDisplays = ConcurrentHashMap.newKeySet<Int>()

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
        shareableDisplays.clear()
        for (display in displayMap.values) {
            try {
                display.release()
            } catch (_: Throwable) {
            }
        }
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
        val flags = 0
        val requireSurface = requireSurface(width, height, surface)
        val display =
            manager.createVirtualDisplay(name, width, height, density, requireSurface, flags)
        val displayId = display.display.displayId
        displayMap[displayId] = display
        shareableDisplays.add(displayId)
        return displayId
    }

    override fun isMyDisplay(displayId: Int): Boolean {
        return displayMap.containsKey(displayId)
    }

    override fun capture(displayId: Int): BitmapWrapper? {
        return BitmapWrapper(captureBitmap(displayId))
    }

    override fun isDotShareDisplay(displayId: Int): Boolean =
        displayId > 0 && shareableDisplays.contains(displayId) &&
            displayMap[displayId]?.display?.isValid == true

    override fun captureDotDisplay(displayId: Int, expectedUniqueId: String): BitmapWrapper? {
        if (!isDotShareDisplay(displayId) || expectedUniqueId.isBlank()) return null
        val display = displayMap[displayId] ?: return null
        val target = display.display
        if (!target.isValid || getDisplayInfo(displayId).uniqueId != expectedUniqueId) return null
        val surface = display.surface?.takeIf { it.isValid } ?: return null
        val info = getDisplayInfo(displayId)
        val width = info.logicalWidth
        val height = info.logicalHeight
        if (width <= 0 || height <= 0 || width.toLong() * height > 8_000_000L) return null
        val bitmap = copyDotSurface(surface, width, height) ?: return null
        if (!isDotShareDisplay(displayId) || displayMap[displayId] !== display || !target.isValid || !surface.isValid ||
            getDisplayInfo(displayId).uniqueId != expectedUniqueId || display.surface != surface
        ) {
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

            releaseSurface(display.surface)

            val requireSurface = requireSurface(width, height, surface)
            display.surface = requireSurface
            return@computeIfPresent display
        }
    }

    override fun release(displayId: Int) {
        shareableDisplays.remove(displayId)
        displayMap.computeIfPresent(displayId) { _, display ->
            releaseSurface(display.surface)
            display.release()
            return@computeIfPresent null
        }
    }

    private fun releaseSurface(surface: Surface) {
        imageReaders.removeIf {
            it.surface == surface
        }
    }
}