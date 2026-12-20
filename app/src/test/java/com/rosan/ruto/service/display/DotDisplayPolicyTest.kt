package com.rosan.ruto.service.display

import android.hardware.display.DisplayManager
import android.view.Display
import org.junit.Assert.*
import org.junit.Test

class DotDisplayPolicyTest {
    @Test fun onlyNewTemporaryDisplaysUseCompatibilityFromAndroid12() {
        assertFalse(DotDisplayPolicy.useCompatibility(true, 30))
        assertTrue(DotDisplayPolicy.useCompatibility(true, 31))
        assertTrue(DotDisplayPolicy.useCompatibility(true, 35))
        assertFalse(DotDisplayPolicy.useCompatibility(false, 35))
    }

    @Test fun defaultsStayPrivateAndCompatibilityNeverEnablesMirroring() {
        assertEquals(0, DotDisplayPolicy.flags(false, 26))
        assertEquals(0, DotDisplayPolicy.flags(false, 34))
        val flags = DotDisplayPolicy.flags(true, 34)
        assertEquals(0, flags and (DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC or
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR))
        assertNotEquals(0, flags and DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY)
        assertNotEquals(0, flags and (1 shl 10))
    }

    @Test(expected = UnsupportedOperationException::class)
    fun cannotRequestCompatibilityOnOlderAndroid() {
        DotDisplayPolicy.flags(true, 30)
    }

    @Test fun checkTheResultBeforePublishingOrCapturing() {
        val trusted = 1 shl 7
        assertTrue(DotDisplayPolicy.matches(false, Display.FLAG_PRIVATE))
        assertFalse(DotDisplayPolicy.matches(false, 0))
        assertFalse(DotDisplayPolicy.matches(true, trusted))
        assertFalse(DotDisplayPolicy.matches(true, Display.FLAG_PRIVATE))
        assertTrue(DotDisplayPolicy.matches(true, Display.FLAG_PRIVATE or trusted))
    }
}
