package com.rosan.ruto.service;

import android.os.IBinder;
import android.view.DisplayInfo;
import android.view.Surface;
import com.rosan.ruto.display.BitmapWrapper;

interface IDisplayManager {
    void onDestroy() = 16711679;

    int[] getDisplayIds() = 1;

    List<DisplayInfo> getDisplays() = 2;

    DisplayInfo getDisplayInfo(int displayId) = 3;

    int createDisplay(in String name, int width, int height, int density, in @nullable Surface surface) = 4;

    int mirrorDisplay(int displayId, in @nullable Surface surface) = 5;

    boolean isMyDisplay(int displayId) = 6;

    BitmapWrapper capture(int displayId) = 7;

    void setSurface(int displayId, in @nullable Surface surface) = 8;

    void release(int displayId) = 9;

    int createDisplay2(in Surface surface) = 10;

    @nullable BitmapWrapper captureDotDisplay(int displayId, in String expectedUniqueId) = 11;

    boolean isDotShareDisplay(int displayId) = 12;

    boolean resizeDotDisplay(int displayId, in String expectedUniqueId, int width, int height, int density) = 13;

    // A temporary display is released by its creator's handle, never by a recycled display ID.
    @nullable DisplayInfo createDotDisplay(in IBinder owner, in String name, int width, int height, int density,
                                           boolean compatibilityMode) = 14;
    boolean releaseDotDisplay(in IBinder owner) = 15;

    @nullable BitmapWrapper captureDotFrame(int displayId, in String expectedUniqueId,
        int sourceWidth, int sourceHeight, int maxEdge) = 16;
}
