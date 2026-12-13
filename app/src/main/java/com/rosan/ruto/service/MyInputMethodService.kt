package com.rosan.ruto.service

import android.inputmethodservice.InputMethodService
import android.os.IBinder
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection

class MyInputMethodService : InputMethodService(), IImeManager {
    companion object {
        var INSTANCE: MyInputMethodService? = null
            private set
    }

    var editorInfo: EditorInfo? = null
        private set

    var inputConnection: InputConnection? = null
        private set

    override fun onCreate() {
        INSTANCE = this
        super.onCreate()
    }

    override fun onStartInputView(editorInfo: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(editorInfo, restarting)
        this.editorInfo = editorInfo
        this.inputConnection = currentInputConnection
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        super.onFinishInputView(finishingInput)
        this.editorInfo = null
        this.inputConnection = null
    }

    private fun commitText(text: String, newCursorPosition: Int) =
        inputConnection?.commitText(text, newCursorPosition)

    // Use the same Unicode commit as the local Ruto text command. Android can
    // show the IME on the default display as a fallback; do not use that connection remotely.
    internal fun commitOnDisplay(displayId: Int, text: String?, expected: InputConnection? = null): Pair<InputConnection, Boolean>? {
        val output = runCatching { display }.getOrNull() ?: return null
        if (displayId <= 0 || output.displayId != displayId) return null
        val connection = inputConnection ?: return null
        if (connection !== currentInputConnection || editorInfo == null ||
            (expected != null && connection !== expected)) return null
        return connection to (if (text == null) clearText() else commitText(text, 1) == true)
    }

    override fun onDestroy() {
        if (INSTANCE === this) INSTANCE = null
        super.onDestroy()
    }

    private fun clearText() = inputConnection?.let {
        it.setSelection(0, Int.MAX_VALUE) && it.commitText("", 0)
    } == true

    override fun readyInput() {
        TODO("Not yet implemented")
    }

    override fun finishInput() {
        TODO("Not yet implemented")
    }

    override fun text(text: String) {
        commitText(text, 1)
    }

    override fun print(code: String) {
        for (c in code) {
            commitText(c.toString(), 1)
            Thread.sleep(50)
        }
    }

    override fun clear() {
        clearText()
    }

    override fun asBinder(): IBinder {
        TODO("Not yet implemented")
    }
}