package dev.remotepad.keyboard

import android.view.KeyEvent
import dev.remotepad.protocol.Keys

/**
 * Android key code → protocol key (HID usage), for key events from the phone
 * keyboard (Backspace, Enter) and from a hardware keyboard paired with the phone.
 * Returns null for keys that should stay on the phone (volume, back, ...).
 */
fun androidKeyToHid(keyCode: Int): Int? = when (keyCode) {
    in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z -> Keys.A + (keyCode - KeyEvent.KEYCODE_A)
    in KeyEvent.KEYCODE_1..KeyEvent.KEYCODE_9 -> Keys.DIGIT_1 + (keyCode - KeyEvent.KEYCODE_1)
    KeyEvent.KEYCODE_0 -> Keys.DIGIT_0
    in KeyEvent.KEYCODE_F1..KeyEvent.KEYCODE_F12 -> Keys.F1 + (keyCode - KeyEvent.KEYCODE_F1)
    KeyEvent.KEYCODE_ENTER -> Keys.ENTER
    KeyEvent.KEYCODE_NUMPAD_ENTER -> Keys.KP_ENTER
    KeyEvent.KEYCODE_ESCAPE -> Keys.ESC
    KeyEvent.KEYCODE_DEL -> Keys.BACKSPACE
    KeyEvent.KEYCODE_FORWARD_DEL -> Keys.DELETE
    KeyEvent.KEYCODE_TAB -> Keys.TAB
    KeyEvent.KEYCODE_SPACE -> Keys.SPACE
    KeyEvent.KEYCODE_MINUS -> Keys.MINUS
    KeyEvent.KEYCODE_EQUALS -> Keys.EQUAL
    KeyEvent.KEYCODE_LEFT_BRACKET -> Keys.LEFT_BRACKET
    KeyEvent.KEYCODE_RIGHT_BRACKET -> Keys.RIGHT_BRACKET
    KeyEvent.KEYCODE_BACKSLASH -> Keys.BACKSLASH
    KeyEvent.KEYCODE_SEMICOLON -> Keys.SEMICOLON
    KeyEvent.KEYCODE_APOSTROPHE -> Keys.APOSTROPHE
    KeyEvent.KEYCODE_GRAVE -> Keys.GRAVE
    KeyEvent.KEYCODE_COMMA -> Keys.COMMA
    KeyEvent.KEYCODE_PERIOD -> Keys.DOT
    KeyEvent.KEYCODE_SLASH -> Keys.SLASH
    KeyEvent.KEYCODE_CAPS_LOCK -> Keys.CAPS_LOCK
    KeyEvent.KEYCODE_SYSRQ -> Keys.PRINT_SCREEN
    KeyEvent.KEYCODE_SCROLL_LOCK -> Keys.SCROLL_LOCK
    KeyEvent.KEYCODE_BREAK -> Keys.PAUSE
    KeyEvent.KEYCODE_INSERT -> Keys.INSERT
    KeyEvent.KEYCODE_MOVE_HOME -> Keys.HOME
    KeyEvent.KEYCODE_PAGE_UP -> Keys.PAGE_UP
    KeyEvent.KEYCODE_MOVE_END -> Keys.END
    KeyEvent.KEYCODE_PAGE_DOWN -> Keys.PAGE_DOWN
    KeyEvent.KEYCODE_DPAD_RIGHT -> Keys.RIGHT
    KeyEvent.KEYCODE_DPAD_LEFT -> Keys.LEFT
    KeyEvent.KEYCODE_DPAD_DOWN -> Keys.DOWN
    KeyEvent.KEYCODE_DPAD_UP -> Keys.UP
    KeyEvent.KEYCODE_NUM_LOCK -> Keys.NUM_LOCK
    KeyEvent.KEYCODE_MENU -> Keys.MENU
    KeyEvent.KEYCODE_CTRL_LEFT -> Keys.LEFT_CTRL
    KeyEvent.KEYCODE_SHIFT_LEFT -> Keys.LEFT_SHIFT
    KeyEvent.KEYCODE_ALT_LEFT -> Keys.LEFT_ALT
    KeyEvent.KEYCODE_META_LEFT -> Keys.LEFT_SUPER
    KeyEvent.KEYCODE_CTRL_RIGHT -> Keys.RIGHT_CTRL
    KeyEvent.KEYCODE_SHIFT_RIGHT -> Keys.RIGHT_SHIFT
    KeyEvent.KEYCODE_ALT_RIGHT -> Keys.RIGHT_ALT
    KeyEvent.KEYCODE_META_RIGHT -> Keys.RIGHT_SUPER
    else -> null
}
