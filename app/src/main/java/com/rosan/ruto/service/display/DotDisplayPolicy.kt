package com.rosan.ruto.service.display

import android.hardware.display.DisplayManager
import android.os.Build
import android.view.Display

/** Fixed profiles for a phone-authorized temporary display. Never accept flags from a tool. */
internal object DotDisplayPolicy {
    // Android uses different constants in the creation request and the resulting DisplayInfo.
    private const val VIRTUAL_DISPLAY_FLAG_TRUSTED = 1 shl 10
    private const val FLAG_TRUSTED = 1 shl 7

    fun useCompatibility(temporary: Boolean, sdk: Int) = temporary && sdk >= Build.VERSION_CODES.S

    fun flags(compatibility: Boolean, sdk: Int): Int {
        if (!compatibility) return 0
        if (sdk < Build.VERSION_CODES.S) throw UnsupportedOperationException()
        // Android checks the creating service's existing permission. Do not request PUBLIC,
        // auto-mirror, system decorations or any exemption from the lock screen.
        return DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY or VIRTUAL_DISPLAY_FLAG_TRUSTED
    }

    fun matches(compatibility: Boolean, displayFlags: Int): Boolean =
        displayFlags and Display.FLAG_PRIVATE != 0 &&
            (!compatibility || displayFlags and FLAG_TRUSTED != 0)
}
