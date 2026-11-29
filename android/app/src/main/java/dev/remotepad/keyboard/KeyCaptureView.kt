package dev.remotepad.keyboard

import android.content.Context
import android.text.InputType
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import dev.remotepad.protocol.Keys

/**
 * An invisible view that the phone keyboard types into. Nothing is stored
 * here: every character, backspace and key press is passed straight on (to
 * the PC). Also receives keys from a hardware keyboard paired with the phone.
 */
class KeyCaptureView(context: Context) : View(context) {
    /** Characters typed on the phone keyboard. */
    var onText: (String) -> Unit = {}
    /** Delete this many characters before / after the cursor. */
    var onBackspace: (Int) -> Unit = {}
    var onForwardDelete: (Int) -> Unit = {}
    /** A non-character key went down or up (Enter, arrows, hardware keys). */
    var onKey: (usage: Int, pressed: Boolean) -> Unit = { _, _ -> }

    private val imm = context.getSystemService(InputMethodManager::class.java)

    init {
        isFocusable = true
        isFocusableInTouchMode = true
    }

    /**
     * Sends typing to [keyboard] (which also releases its one-shot modifiers);
     * modifier keys from a hardware keyboard go straight to [rawKey].
     */
    fun bind(keyboard: KeyboardController, rawKey: (usage: Int, pressed: Boolean) -> Unit) {
        onText = { keyboard.type(it) }
        onBackspace = { n -> repeat(n) { keyboard.tapKey(Keys.BACKSPACE) } }
        onForwardDelete = { n -> repeat(n) { keyboard.tapKey(Keys.DELETE) } }
        onKey = { usage, pressed ->
            when {
                Keys.isModifier(usage) -> rawKey(usage, pressed)
                pressed -> keyboard.keyDown(usage)
                else -> keyboard.keyUp(usage)
            }
        }
    }

    fun showKeyboard() {
        requestFocus()
        post { imm?.showSoftInput(this, 0) }
    }

    fun hideKeyboard() {
        imm?.hideSoftInputFromWindow(windowToken, 0)
    }

    override fun onCheckIsTextEditor() = true

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection {
        // "Visible password" + no suggestions: most keyboards then send each
        // character immediately instead of composing whole words.
        outAttrs.inputType = InputType.TYPE_CLASS_TEXT or
            InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or
            InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        outAttrs.imeOptions = EditorInfo.IME_ACTION_NONE or
            EditorInfo.IME_FLAG_NO_EXTRACT_UI or
            EditorInfo.IME_FLAG_NO_FULLSCREEN or
            EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        outAttrs.initialSelStart = 0
        outAttrs.initialSelEnd = 0
        return Connection()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean =
        handleKey(event) || super.dispatchKeyEvent(event)

    /** Returns false for keys that should stay on the phone (Back, volume). */
    private fun handleKey(event: KeyEvent): Boolean {
        val usage = androidKeyToHid(event.keyCode) ?: return false
        when (event.action) {
            // The PC repeats held keys itself, so skip Android's repeats.
            KeyEvent.ACTION_DOWN -> if (event.repeatCount == 0) onKey(usage, true)
            KeyEvent.ACTION_UP -> onKey(usage, false)
            else -> return false
        }
        return true
    }

    private inner class Connection : BaseInputConnection(this@KeyCaptureView, false) {
        /** Text the keyboard is still composing, already sent to the PC. */
        private var composing = ""

        override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
            replaceComposing(text?.toString().orEmpty())
            composing = ""
            return true
        }

        override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
            val t = text?.toString().orEmpty()
            replaceComposing(t)
            composing = t
            return true
        }

        override fun finishComposingText(): Boolean {
            composing = ""
            return true
        }

        override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
            if (beforeLength > 0) onBackspace(beforeLength)
            if (afterLength > 0) onForwardDelete(afterLength)
            return true
        }

        override fun deleteSurroundingTextInCodePoints(beforeLength: Int, afterLength: Int) =
            deleteSurroundingText(beforeLength, afterLength)

        override fun sendKeyEvent(event: KeyEvent): Boolean {
            handleKey(event)
            return true
        }

        override fun performEditorAction(actionCode: Int): Boolean {
            onKey(Keys.ENTER, true)
            onKey(Keys.ENTER, false)
            return true
        }

        private fun replaceComposing(new: String) {
            val (backspaces, added) = composeDiff(composing, new)
            if (backspaces > 0) onBackspace(backspaces)
            if (added.isNotEmpty()) onText(added)
        }
    }
}
