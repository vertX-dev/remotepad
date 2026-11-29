package dev.remotepad.layout

import dev.remotepad.protocol.Keys

/** Short display names for keys (HID usages), grouped for the key picker. */
object KeyNames {
    data class Key(val usage: Int, val label: String)

    val groups: List<Pair<String, List<Key>>> = listOf(
        "Letters" to ('A'..'Z').mapIndexed { i, c -> Key(Keys.A + i, "$c") },
        "Numbers" to (1..9).map { Key(Keys.DIGIT_1 + it - 1, "$it") } + Key(Keys.DIGIT_0, "0"),
        "Common" to listOf(
            Key(Keys.ESC, "Esc"), Key(Keys.TAB, "Tab"), Key(Keys.ENTER, "Enter"),
            Key(Keys.SPACE, "Space"), Key(Keys.BACKSPACE, "Bksp"), Key(Keys.DELETE, "Del"),
            Key(Keys.INSERT, "Ins"), Key(Keys.CAPS_LOCK, "Caps"),
        ),
        "Arrows & navigation" to listOf(
            Key(Keys.LEFT, "←"), Key(Keys.RIGHT, "→"), Key(Keys.UP, "↑"), Key(Keys.DOWN, "↓"),
            Key(Keys.HOME, "Home"), Key(Keys.END, "End"),
            Key(Keys.PAGE_UP, "PgUp"), Key(Keys.PAGE_DOWN, "PgDn"),
        ),
        "Modifiers" to listOf(
            Key(Keys.LEFT_CTRL, "Ctrl"), Key(Keys.LEFT_SHIFT, "Shift"), Key(Keys.LEFT_ALT, "Alt"),
            Key(Keys.LEFT_SUPER, "Win"), Key(Keys.RIGHT_CTRL, "RCtrl"), Key(Keys.RIGHT_SHIFT, "RShift"),
            Key(Keys.RIGHT_ALT, "AltGr"), Key(Keys.RIGHT_SUPER, "RWin"),
        ),
        "Function" to (1..12).map { Key(Keys.F1 + it - 1, "F$it") } +
            (13..24).map { Key(0x68 + it - 13, "F$it") },
        "Symbols" to listOf(
            Key(Keys.MINUS, "-"), Key(Keys.EQUAL, "="), Key(Keys.LEFT_BRACKET, "["),
            Key(Keys.RIGHT_BRACKET, "]"), Key(Keys.BACKSLASH, "\\"), Key(Keys.SEMICOLON, ";"),
            Key(Keys.APOSTROPHE, "'"), Key(Keys.GRAVE, "`"), Key(Keys.COMMA, ","),
            Key(Keys.DOT, "."), Key(Keys.SLASH, "/"),
        ),
        "Numpad" to (1..9).map { Key(0x59 + it - 1, "Num$it") } + listOf(
            Key(0x62, "Num0"), Key(0x63, "Num."), Key(0x54, "Num/"), Key(0x55, "Num*"),
            Key(0x56, "Num-"), Key(0x57, "Num+"), Key(Keys.KP_ENTER, "NumEnter"), Key(Keys.NUM_LOCK, "NumLk"),
        ),
        "Media & system" to listOf(
            Key(0x7F, "Mute"), Key(0x81, "Vol-"), Key(0x80, "Vol+"),
            Key(Keys.PRINT_SCREEN, "PrtSc"), Key(Keys.SCROLL_LOCK, "ScrLk"),
            Key(Keys.PAUSE, "Pause"), Key(Keys.MENU, "Menu"),
        ),
    )

    private val byUsage: Map<Int, String> = groups.flatMap { it.second }.associate { it.usage to it.label }

    fun label(usage: Int): String = byUsage[usage] ?: "0x%02X".format(usage)

    /** "Ctrl+Shift+T". */
    fun comboLabel(usages: List<Int>): String = usages.joinToString("+") { label(it) }
}
