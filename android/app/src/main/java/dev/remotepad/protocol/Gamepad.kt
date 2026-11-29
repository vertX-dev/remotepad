package dev.remotepad.protocol

/**
 * Complete state of the virtual Xbox 360 controller.
 * Sticks: -32768..32767 with +x right and +y UP. Triggers: 0..255.
 */
data class GamepadState(
    val buttons: Int = 0,
    val lx: Int = 0,
    val ly: Int = 0,
    val rx: Int = 0,
    val ry: Int = 0,
    val lt: Int = 0,
    val rt: Int = 0,
) {
    fun pressed(button: Int) = buttons and button != 0

    fun withButton(button: Int, pressed: Boolean) =
        copy(buttons = if (pressed) buttons or button else buttons and button.inv())

    companion object {
        val NEUTRAL = GamepadState()
    }
}

/** Button bits: the same as XInput's, and as `pad` in the Rust protocol. */
object Pad {
    const val DPAD_UP = 0x0001
    const val DPAD_DOWN = 0x0002
    const val DPAD_LEFT = 0x0004
    const val DPAD_RIGHT = 0x0008
    const val DPAD_ALL = DPAD_UP or DPAD_DOWN or DPAD_LEFT or DPAD_RIGHT
    const val START = 0x0010
    const val BACK = 0x0020
    const val LEFT_STICK = 0x0040
    const val RIGHT_STICK = 0x0080
    const val LB = 0x0100
    const val RB = 0x0200
    const val GUIDE = 0x0400
    const val A = 0x1000
    const val B = 0x2000
    const val X = 0x4000
    const val Y = 0x8000
    const val FACE_ALL = A or B or X or Y
}
