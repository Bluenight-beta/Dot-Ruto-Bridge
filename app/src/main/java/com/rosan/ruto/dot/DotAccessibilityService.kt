package com.rosan.ruto.dot

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.os.Build
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import org.json.JSONArray
import org.json.JSONObject

class DotAccessibilityService : AccessibilityService() {
    companion object {
        @Volatile internal var active: DotAccessibilityService? = null
            private set
    }

    override fun onServiceConnected() { active = this }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() = Unit
    override fun onDestroy() {
        if (active === this) active = null
        super.onDestroy()
    }

    private fun window(displayId: Int): AccessibilityWindowInfo? {
        if (displayId <= 0 || Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        return windowsOnAllDisplays[displayId]?.filter {
            it.displayId == displayId && it.type == AccessibilityWindowInfo.TYPE_APPLICATION
        }?.maxWithOrNull(compareBy<AccessibilityWindowInfo> { it.isFocused || it.isActive }.thenBy { it.layer })
    }

    // Called only for an approved main-screen control turn. Check the focused window's
    // identity locally. Never walk its nodes or return their contents over MCP.
    internal fun mainForeground(): DotWindow? {
        val list = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
            windowsOnAllDisplays[android.view.Display.DEFAULT_DISPLAY] else windows
        val win = list?.singleOrNull { it.isFocused } ?: return null
        if (win.type != AccessibilityWindowInfo.TYPE_APPLICATION) return null
        val pkg = win.root?.packageName?.toString()?.takeIf { it.isNotBlank() } ?: return null
        return DotWindow(win.id, pkg)
    }

    internal fun foreground(displayId: Int): DotWindow? {
        val win = window(displayId) ?: return null
        return DotWindow(win.id, win.root?.packageName?.toString())
    }

    internal fun read(displayId: Int, width: Int, height: Int, expected: DotWindow): JSONObject? {
        val win = window(displayId)?.takeIf { it.id == expected.id } ?: return null
        val content = win.root ?: return null
        if (content.packageName?.toString() != expected.packageName) return null
        val list = JSONArray()
        var visited = 0
        fun visit(node: AccessibilityNodeInfo, depth: Int) {
            if (visited >= 250 || list.length() >= 60 || depth > 12 ||
                !node.isVisibleToUser || node.isPassword ||
                (Build.VERSION.SDK_INT >= 34 && node.isAccessibilityDataSensitive)) return
            visited++
            val box = Rect()
            node.getBoundsInScreen(box)
            if (!box.intersect(0, 0, width, height)) return
            val label = (node.text?.toString()?.takeIf { it.isNotBlank() }
                ?: node.contentDescription?.toString().orEmpty()).take(120)
            if (label.isNotBlank() || node.isClickable || node.isScrollable) {
                list.put(JSONObject().put("text", label)
                    .put("box", JSONArray(listOf(box.left, box.top, box.right, box.bottom)))
                    .put("clickable", node.isClickable).put("scrollable", node.isScrollable))
            }
            for (i in 0 until node.childCount.coerceAtMost(40)) {
                if (visited >= 250 || list.length() >= 60) break
                node.getChild(i)?.let { visit(it, depth + 1) }
            }
        }
        visit(content, 0)
        if (list.length() == 0) return null
        return JSONObject().put("window", win.id).put("display", displayId).put("width", width).put("height", height)
            .put("coordinate_space", "original_display_pixels").put("nodes", list)
    }
}
