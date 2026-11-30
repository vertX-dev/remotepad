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
    /** PC apps this layout opens for (matched against the app name, any case). */
    val apps: List<String> = emptyList(),
    /** Shown upright (portrait) instead of sideways. */
    val portrait: Boolean = false,
)

@Serializable
enum class ControlType { Button, Stick, DPad, Touchpad, Trigger, Gyro, Scroll }

/** Gyro: what tilting the phone moves. */
@Serializable
enum class GyroTarget { Mouse, RightStick, LeftStick }

/** Gyro: when it's on. */
@Serializable
enum class GyroActivation { Hold, Toggle, Always }

/** How strongly a control vibrates the phone when used. */
@Serializable
enum class Vibration { Off, Light, Medium, Strong }

/** Trigger: the direction your finger moves to press harder. */
@Serializable
enum class PullDirection { Down, Up, Right, Left }

/** Trigger: [Position] follows the finger along the bar; [Charge] builds up the longer it's held. */
@Serializable
enum class TriggerMode { Position, Charge }

/** What a stick does. [Custom] uses the control's [Control.zones]. */
@Serializable
enum class StickMode { LeftStick, RightStick, Mouse, Wasd, Arrows, Custom }

/**
 * Part of a custom stick: while the stick points into this slice of the
 * circle, [usages] are held. Angles in degrees, 0 = right, 90 = up.
 * Distances are 0 (center) to 1 (full push). Zones may overlap; then the
 * keys of all of them are held (that's how diagonals work).
 */
@Serializable
data class StickZone(
    val usages: List<Int>,
    val angle: Float,
    val width: Float,
    val minDist: Float = 0.25f,
    val maxDist: Float = 1f,
    /** Action name for Settings → Keybinds (e.g. "Forward"). */
    val name: String = "",
)

/**
 * A spot the stick snaps to when dragged within [radius] of it, and stays at
 * (locked) if released there. Touching the stick again unlocks it.
 */
@Serializable
data class LockPoint(
    val angle: Float,
    val distance: Float = 1f,
    val radius: Float = 0.2f,
)

/** What a D-pad does. [Custom] uses [Control.dpadKeys]. */
@Serializable
enum class DPadMode { Gamepad, Arrows, Wasd, Custom }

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
    /** Stick in Custom mode: the key zones. */
    val zones: List<StickZone> = emptyList(),
    /** Stick: points it snaps and locks to. */
    val locks: List<LockPoint> = emptyList(),
    /** Stick: the center goes where the thumb lands (else it's fixed in the middle). */
    val floating: Boolean = true,
    /** D-pad in Custom mode: keys for up, down, left, right. */
    val dpadKeys: List<Int> = emptyList(),
    /** Trigger: LT (true) or RT. */
    val leftTrigger: Boolean = true,
    /** Trigger: which way the finger moves to press harder. */
    val pull: PullDirection = PullDirection.Down,
    val triggerMode: TriggerMode = TriggerMode.Position,
    /** Charge mode: ms from released to fully pressed while held (0 = at once). */
    val chargeMs: Int = 600,
    /** Charge mode: ms from fully pressed back to released after letting go (0 = at once). */
    val dropMs: Int = 300,
    /** Charge mode: ms the value stays put after letting go before it starts dropping. */
    val dropDelayMs: Int = 0,
    val vibration: Vibration = Vibration.Light,
    /** Buttons: vibrate when released too. */
    val vibrateOnRelease: Boolean = false,
    /** Vibration length in ms; 0 = a short click. */
    val vibrationMs: Int = 0,
    /** Trigger: also pulse at this many steps along the bar, stronger as it's pressed harder (0 = off). */
    val triggerSteps: Int = 0,
    /** Action name for Settings → Keybinds; controls with the same name change together. */
    val name: String = "",
    val gyroTarget: GyroTarget = GyroTarget.Mouse,
    val gyroActivation: GyroActivation = GyroActivation.Hold,
    val gyroSpeed: Float = 1f,
    val gyroInvertX: Boolean = false,
    val gyroInvertY: Boolean = false,
    /** Gyro: left/right comes from tilting the phone like a steering wheel instead of turning it. */
    val gyroRoll: Boolean = false,
    /** Scroll strip: scrolls sideways instead of up and down. */
    val scrollHorizontal: Boolean = false,
    /** Scroll strip: a flick keeps scrolling and slows down. */
    val scrollFling: Boolean = true,
    /** Editor only: controls sharing a group id are selected, moved and aligned together. */
    val group: String? = null,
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

    /** Shows or hides the phone keyboard; typing goes to the PC. */
    @Serializable
    @SerialName("keyboard")
    data object OpenKeyboard : ButtonAction
}

fun newId(): String = UUID.randomUUID().toString()
