package com.rosan.ruto.service

import android.inputmethodservice.InputMethodService
import android.text.InputType
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection

class MyInputMethodService : InputMethodService() {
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
    internal fun commitOnDisplay(
        displayId: Int, text: String?, expected: InputConnection? = null, mainPackage: String? = null
    ): Pair<InputConnection, Boolean>? {
        val output = runCatching { display }.getOrNull() ?: return null
        if (output.displayId != displayId) return null
        if (mainPackage == null) {
            if (displayId <= 0) return null
        } else {
            val info = editorInfo ?: return null
            if (displayId != android.view.Display.DEFAULT_DISPLAY || mainPackage.isBlank() ||
                info.packageName != mainPackage || info !== currentInputEditorInfo) return null
            val type = info.inputType and (InputType.TYPE_MASK_CLASS or InputType.TYPE_MASK_VARIATION)
            if (type in setOf(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
                    InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
                    InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
                    InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD)) return null
        }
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

    fun text(text: String) {
        commitText(text, 1)
    }

    fun print(code: String) {
        for (c in code) {
            commitText(c.toString(), 1)
            Thread.sleep(50)
        }
    }

    fun clear() {
        clearText()
    }
}
