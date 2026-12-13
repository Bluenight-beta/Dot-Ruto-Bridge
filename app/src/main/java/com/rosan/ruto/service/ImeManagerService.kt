package com.rosan.ruto.service

import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import android.util.Log
import androidx.annotation.Keep
import com.rosan.installer.ext.service.ServiceManager
import com.rosan.installer.ext.util.IInputMethodManagerUtil
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

class ImeManagerService @Keep constructor(
    private val context: Context,
    serviceManager: ServiceManager
) : IImeManager.Stub() {
    private val manager: IInputMethodManagerUtil by lazy {
        runBlocking {
            val binder = android.os.ServiceManager.getService(Context.INPUT_METHOD_SERVICE)
            val binderWrapper = serviceManager.binderWrapper(binder)
            IInputMethodManagerUtil(binderWrapper)
        }
    }

    private val myImeId =
        ComponentName(context, MyInputMethodService::class.java).flattenToShortString()

    private var originalImeId: String = myImeId

    private fun getCurrentImeId(): String {
        val str =
            Settings.Secure.getString(context.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
        return ComponentName.unflattenFromString(str)!!.flattenToShortString()
    }

    override fun readyInput() {
        val curImeId =
            getCurrentImeId()
        if (curImeId == myImeId) return
        originalImeId = curImeId
        Log.e("r0s", "back $originalImeId $this")

        manager.setImeEnabled(myImeId, true)
        manager.switchToTargetIme(myImeId)
    }

    override fun finishInput() {
        val curImeId = getCurrentImeId()
        Log.e("r0s", "back $originalImeId, cur $curImeId $this")
        if (curImeId == originalImeId) return

        manager.setImeEnabled(originalImeId, true)
        manager.switchToTargetIme(originalImeId)
        manager.setImeEnabled(myImeId, false)
    }

    private fun <T> requireIme(action: (MyInputMethodService) -> T): T {
        val curImeId = getCurrentImeId()
//        require(curImeId == myImeId) { "The input method must be ready first" }
//        return action.invoke(MyInputMethodService.INSTANCE!!)
        try {
            if (curImeId != myImeId) {
                readyInput()
                for (i in 0 until 150) {
                    Thread.sleep(500)
                    if (MyInputMethodService.INSTANCE != null) break
                }
            }

            return action.invoke(MyInputMethodService.INSTANCE!!)
        } finally {
            if (curImeId != myImeId) finishInput()
        }
    }

    override fun text(text: String) {
        requireIme {
            it.text(text)
        }
    }

    internal suspend fun textOnDisplay(
        displayId: Int, kind: String, text: String, stillAllowed: () -> Boolean
    ): Boolean {
        if (!stillAllowed()) return false
        val switched = getCurrentImeId() != myImeId
        try {
            if (switched) readyInput()
            // Existing Ruto distinguishes a single commit, paced typing and clearing.
            // Keep paced input on the same editor connection for the whole call.
            val parts = when (kind) {
                "insert" -> listOf(text)
                "type" -> text.codePoints().toArray().map { String(Character.toChars(it)) }
                "clear" -> listOf(null)
                else -> return false
            }
            if (parts.isEmpty()) return false
            var editor: android.view.inputmethod.InputConnection? = null
            for (part in parts) {
                if (editor != null) delay(50)
                var accepted = false
                for (attempt in 0 until if (switched && editor == null) 20 else 1) {
                    if (!stillAllowed()) return false
                    val result = if (getCurrentImeId() == myImeId) withContext(Dispatchers.Main) {
                        if (stillAllowed()) MyInputMethodService.INSTANCE?.commitOnDisplay(displayId, part, editor) else null
                    } else null
                    if (result != null) {
                        if (!result.second) return false
                        editor = result.first
                        accepted = true
                        break
                    }
                    delay(50)
                }
                if (!accepted) return false
            }
            return true
        } finally {
            if (switched && getCurrentImeId() == myImeId) finishInput()
        }
    }

    override fun clear() {
        requireIme { it.clear() }
    }

    override fun print(code: String) {
        requireIme {
            it.print(code)
        }
    }
}