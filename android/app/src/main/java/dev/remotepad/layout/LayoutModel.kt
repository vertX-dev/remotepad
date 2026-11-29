package dev.remotepad.layout

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.util.UUID

/**
 * A custom screen of controls. Positions and sizes are fractions (0..1) of
 * the landscape control area, so a layout fits any phone.
 */
@Serializable
data class Layout(
    val id: String = newId(),
    val name: String,
    val controls: List<Control> = emptyList(),
)

@Serializable
enum class ControlType { Button, Stick, DPad, Touchpad }

/** What a stick does. */
@Serializable
enum class StickMode { LeftStick, RightStick, Mouse, Wasd, Arrows }

/** What a D-pad does. */
@Serializable
enum class DPadMode { Gamepad, Arrows, Wasd }

@Serializable
data class Control(
    val id: String = newId(),
    val type: ControlType,
    val x: Float,
    val y: Float,
    val w: Float,
    val h: Float,
    val label: String = "",
    /** Button: what pressing it does. */
    val action: ButtonAction = ButtonAction.None,
    /** Button: tap to switch on, tap again to switch off (instead of hold). */
    val toggle: Boolean = false,
    /** Button: circle instead of rounded rectangle. */
    val round: Boolean = false,
    val stick: StickMode = StickMode.LeftStick,
    val dpad: DPadMode = DPadMode.Gamepad,
    /** Stick in Mouse mode: pointer speed multiplier. */
    val speed: Float = 1f,
)

@Serializable
sealed interface ButtonAction {
    @Serializable
    @SerialName("none")
    data object None : ButtonAction

    /** Hold these keys (HID usages), modifiers first, e.g. Ctrl+Shift+T. */
    @Serializable
    @SerialName("keys")
    data class Keys(val usages: List<Int>) : ButtonAction

    /** [button] is the protocol's mouse button number (0 left ... 4 forward). */
    @Serializable
    @SerialName("mouse")
    data class Mouse(val button: Int) : ButtonAction

    /** A controller button bit from [dev.remotepad.protocol.Pad]. */
    @Serializable
    @SerialName("pad")
    data class Pad(val button: Int) : ButtonAction

    @Serializable
    @SerialName("trigger")
    data class Trigger(val left: Boolean) : ButtonAction

    /** Types this text when tapped. */
    @Serializable
    @SerialName("text")
    data class Text(val text: String) : ButtonAction
}

fun newId(): String = UUID.randomUUID().toString()
