package com.rosan.ruto.service

import android.app.ActivityManager
import android.app.ActivityOptions
import android.os.Build
import android.view.Display
import android.content.Context
import android.content.Intent
import android.hardware.display.DisplayManager
import android.hardware.display.DisplayManagerGlobal
import androidx.annotation.Keep
import androidx.core.content.getSystemService
import com.rosan.installer.ext.util.pendingActivity

class ActivityManagerService @Keep constructor(private val context: Context) :
    IActivityManager.Stub() {
    // package manager func
    private val packageManager by lazy {
        context.packageManager
    }

    override fun startLabel(label: String, displayId: Int) {
        val allApps = packageManager.getInstalledApplications(0)

        // 使用 Sequence 避免内存抖动，提升大量 App 时的解析速度
        val targetApp = allApps.asSequence()
            .map { app ->
                // 预先获取 Label 避免多次 IPC 调用
                val appName = app.loadLabel(packageManager).toString()
                app to appName
            }
            .mapNotNull { (app, name) ->
                // 计算匹配权重：值越小，优先级越高
                val weight = when {
                    // 1. 包名完全一致（最高优先级）
                    app.packageName.equals(label, ignoreCase = true) -> 1
                    // 2. 名称完全一致
                    name.equals(label, ignoreCase = true) -> 2
                    // 3. 名称以输入词开头（例如输入"抖音"，匹配"抖音极速版"）
                    name.startsWith(label, ignoreCase = true) -> 3
                    // 4. 名称包含输入词
                    name.contains(label, ignoreCase = true) -> 4
                    // 5. 包名包含输入词 (例如输入"tencent"，匹配所有腾讯系 App)
                    app.packageName.contains(label, ignoreCase = true) -> 5
                    else -> null // 完全不相关
                }
                if (weight != null) Triple(app, name, weight) else null
            }
            // 按权重排序，权重相同时按名称长度排序（越短越精准）
            .sortedWith(compareBy({ it.third }, { it.second.length }))
            .firstOrNull()?.first

        targetApp?.let { startApp(it.packageName, displayId) }
    }

    override fun startApp(packageName: String, displayId: Int) {
        val intent = packageManager.getLaunchIntentForPackage(packageName) ?: return
        startActivity(intent, displayId)
    }

    override fun startDotApp(packageName: String, displayId: Int, expectedUniqueId: String): Boolean {
        if (displayId <= Display.DEFAULT_DISPLAY || expectedUniqueId.isBlank() ||
            Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
        val manager = context.getSystemService<DisplayManager>() ?: return false
        val display = manager.getDisplay(displayId)?.takeIf {
            it.isValid && DisplayManagerGlobal.getInstance().getDisplayInfo(displayId)?.uniqueId == expectedUniqueId
        } ?: return false
        val intent = packageManager.getLaunchIntentForPackage(packageName) ?: return false
        if (intent.component?.packageName != packageName) return false
        intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK
        if (context.getSystemService<ActivityManager>()?.isActivityStartAllowedOnDisplay(context, displayId, intent) != true) return false
        if (!display.isValid || DisplayManagerGlobal.getInstance().getDisplayInfo(displayId)?.uniqueId != expectedUniqueId) return false
        // Use the same launch plumbing as the preview; do not reuse a main-display task
        // deliberately, or retry to display 0 if Android rejects the request.
        launchOnDisplay(intent, display, displayId)
        return true
    }

    override fun startDotMainApp(packageName: String, expectedUniqueId: String): Boolean {
        val id = Display.DEFAULT_DISPLAY
        val display = context.getSystemService<DisplayManager>()?.getDisplay(id) ?: return false
        val intent = packageManager.getLaunchIntentForPackage(packageName) ?: return false
        if (intent.component?.packageName != packageName || expectedUniqueId.isBlank() || !display.isValid ||
            DisplayManagerGlobal.getInstance().getDisplayInfo(id)?.uniqueId != expectedUniqueId) return false
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        launchOnDisplay(intent, display, id)
        return true
    }

    override fun startActivity(intent: Intent, displayId: Int) {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        intent.addFlags(Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT)
        val display = context.getSystemService<DisplayManager>()!!.getDisplay(displayId)
        launchOnDisplay(intent, display, displayId)
    }

    private fun launchOnDisplay(intent: Intent, display: Display, displayId: Int) {
        val options = ActivityOptions.makeBasic()
        options.launchDisplayId = displayId
        intent.pendingActivity(
            context.createDisplayContext(display),
            requestCode = intent.hashCode(),
            options = options.toBundle()
        ).send()
    }
}