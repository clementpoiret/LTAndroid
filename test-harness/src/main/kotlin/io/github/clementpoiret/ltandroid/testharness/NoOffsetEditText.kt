package io.github.clementpoiret.ltandroid.testharness

import android.annotation.SuppressLint
import android.content.Context
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import android.view.inputmethod.SurroundingText
import android.view.inputmethod.TextSnapshot
import android.widget.EditText

/** Behaves like editors that expose their text but report neither where it starts nor where the caret is. */
@SuppressLint("AppCompatCustomView")
class NoOffsetEditText(
    context: Context,
) : EditText(context) {
    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? {
        val base = super.onCreateInputConnection(outAttrs) ?: return null
        outAttrs.initialSelStart = -1
        outAttrs.initialSelEnd = -1
        // A batch edit that never ends keeps the platform from reporting any selection.
        base.beginBatchEdit()
        return object : InputConnectionWrapper(base, false) {
            override fun getSurroundingText(
                beforeLength: Int,
                afterLength: Int,
                flags: Int,
            ): SurroundingText? =
                super.getSurroundingText(beforeLength, afterLength, flags)?.let {
                    SurroundingText(it.text, it.selectionStart, it.selectionEnd, -1)
                }

            /** The platform would announce the caret in it whenever the whole text is replaced. */
            override fun takeSnapshot(): TextSnapshot? = null
        }
    }
}
