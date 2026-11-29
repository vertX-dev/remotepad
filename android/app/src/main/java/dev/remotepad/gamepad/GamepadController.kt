package dev.remotepad.gamepad

import dev.remotepad.protocol.GamepadState
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.roundToInt

/**
 * Holds the controller state the on-screen controls edit, and streams it to
 * the PC while [run] is active: immediately on change (at most every
 * [MIN_INTERVAL_MS]), and every [KEEPALIVE_MS] when nothing changes so the PC
 * knows the phone is still there.
 *
 * [send] gets each snapshot and whether it must arrive reliably (TCP).
 */
class GamepadController(private val send: (GamepadState, reliable: Boolean) -> Unit) {
    private val _state = MutableStateFlow(GamepadState.NEUTRAL)
    val state: StateFlow<GamepadState> = _state.asStateFlow()

    /** Sets the bits in [mask] to exactly [pressed] (the rest are untouched). */
    fun setButtons(mask: Int, pressed: Int) {
        _state.update { it.copy(buttons = (it.buttons and mask.inv()) or (pressed and mask)) }
    }

    fun setButton(button: Int, pressed: Boolean) = _state.update { it.withButton(button, pressed) }

    /** [x], [y] in -1..1, +y = up. */
    fun setStick(left: Boolean, x: Float, y: Float) {
        val ix = toAxis(x)
        val iy = toAxis(y)
        _state.update { if (left) it.copy(lx = ix, ly = iy) else it.copy(rx = ix, ry = iy) }
    }

    fun setTrigger(left: Boolean, pressed: Boolean) = setTriggerValue(left, if (pressed) 1f else 0f)

    /** Analog trigger, [value] 0..1. */
    fun setTriggerValue(left: Boolean, value: Float) {
        val v = (value.coerceIn(0f, 1f) * 255f).roundToInt()
        _state.update { if (left) it.copy(lt = v) else it.copy(rt = v) }
    }

    /**
     * Streams the state until cancelled, then centers the controller and sends
     * that reliably, so nothing stays pressed when the controller screen closes.
     */
    suspend fun run() {
        try {
            var sent: GamepadState? = null
            while (true) {
                val next = withTimeoutOrNull(KEEPALIVE_MS) { _state.first { it != sent } } ?: _state.value
                send(next, false)
                sent = next
                delay(MIN_INTERVAL_MS)
            }
        } finally {
            _state.value = GamepadState.NEUTRAL
            send(GamepadState.NEUTRAL, true)
        }
    }

    companion object {
        /** ~125 updates/s at most: faster than games read input, light on Wi-Fi. */
        const val MIN_INTERVAL_MS = 8L
        /** Well inside the server's 1 s "phone went quiet" limit. */
        const val KEEPALIVE_MS = 100L

        fun toAxis(v: Float): Int = (v.coerceIn(-1f, 1f) * 32767f).roundToInt()
    }
}
