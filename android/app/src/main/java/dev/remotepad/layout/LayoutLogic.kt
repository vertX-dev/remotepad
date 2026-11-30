package dev.remotepad.layout

import dev.remotepad.protocol.Keys
import dev.remotepad.protocol.MouseButton
import dev.remotepad.protocol.Pad
import kotlin.math.abs
import kotlin.math.round

/** Where layout controls send their input (the network client, or a fake in tests). */
interface ControlSink {
    fun key(usage: Int, pressed: Boolean)
    fun mouseButton(button: MouseButton, pressed: Boolean)
    fun mouseMove(dx: Int, dy: Int)
    fun scroll(dx: Int, dy: Int)
    fun text(text: String)
    fun padButton(bit: Int, pressed: Boolean)
    fun padTrigger(left: Boolean, pressed: Boolean)
    /** Analog trigger, 0..1. */
    fun padTriggerValue(left: Boolean, value: Float)
    fun padStick(left: Boolean, x: Float, y: Float)
    /** Sets all four D-pad bits at once. */
    fun padDpad(bits: Int)
}

/** Presses or releases what a button does. Text is typed on press only. */
fun applyAction(action: ButtonAction, pressed: Boolean, sink: ControlSink) {
    when (action) {
        is ButtonAction.Keys ->
            if (pressed) action.usages.forEach { sink.key(it, true) }
            else action.usages.asReversed().forEach { sink.key(it, false) }
        is ButtonAction.Mouse ->
            MouseButton.entries.firstOrNull { it.wire == action.button }?.let { sink.mouseButton(it, pressed) }
        is ButtonAction.Pad -> sink.padButton(action.button, pressed)
        is ButtonAction.Trigger -> sink.padTrigger(action.left, pressed)
        is ButtonAction.Text -> if (pressed) sink.text(action.text)
        // Handled by the screen (it owns the phone keyboard), not sent anywhere.
        ButtonAction.OpenKeyboard, ButtonAction.None -> {}
    }
}

/** The four keys a stick or D-pad presses for up / down / left / right. */
data class DirKeys(val up: Int, val down: Int, val left: Int, val right: Int) {
    companion object {
        val WASD = DirKeys(Keys.A + ('W' - 'A'), Keys.A + ('S' - 'A'), Keys.A, Keys.A + ('D' - 'A'))
        val ARROWS = DirKeys(Keys.UP, Keys.DOWN, Keys.LEFT, Keys.RIGHT)
    }
}

fun StickMode.dirKeys(): DirKeys? = when (this) {
    StickMode.Wasd -> DirKeys.WASD
    StickMode.Arrows -> DirKeys.ARROWS
    else -> null
}

/** The keys a D-pad presses, or null when it's the controller's D-pad. */
fun Control.dpadDirKeys(): DirKeys? = when (dpad) {
    DPadMode.Wasd -> DirKeys.WASD
    DPadMode.Arrows -> DirKeys.ARROWS
    DPadMode.Custom -> dpadKeys.takeIf { it.size == 4 }?.let { DirKeys(it[0], it[1], it[2], it[3]) }
    DPadMode.Gamepad -> null
}

/**
 * Analog trigger: how far along the bar the finger is (0..1) → how hard
 * it's pressed. The first [DEAD]% counts as released and the last
 * [FULL]% as fully pressed, so both ends are easy to hit.
 */
fun triggerValue(fraction: Float): Float {
    val f = fraction.coerceIn(0f, 1f)
    return when {
        f <= TRIGGER_DEAD -> 0f
        f >= TRIGGER_FULL -> 1f
        else -> (f - TRIGGER_DEAD) / (TRIGGER_FULL - TRIGGER_DEAD)
    }
}

const val TRIGGER_DEAD = 0.06f
const val TRIGGER_FULL = 0.94f

/**
 * Charge-mode trigger: the value [dtMs] later. While [held] it climbs to 1
 * over [chargeMs]. After letting go ([msSinceRelease] ago) it stays put for
 * [dropDelayMs], then falls to 0 over [dropMs]. Pressing again mid-drop
 * charges on from wherever it is.
 */
fun chargeStep(
    value: Float,
    held: Boolean,
    msSinceRelease: Float,
    dtMs: Float,
    chargeMs: Int,
    dropMs: Int,
    dropDelayMs: Int,
): Float {
    if (held) return if (chargeMs <= 0) 1f else (value + dtMs / chargeMs).coerceAtMost(1f)
    // Only the part of this frame after the wait counts as dropping.
    val dropping = minOf(dtMs, msSinceRelease - dropDelayMs)
    if (dropping <= 0f) return value
    return if (dropMs <= 0) 0f else (value - dropping / dropMs).coerceAtLeast(0f)
}

/** Where a touch at ([x], [y]) is along a trigger of size [w] x [h], as 0..1. */
fun PullDirection.fraction(x: Float, y: Float, w: Float, h: Float): Float = when (this) {
    PullDirection.Down -> y / h
    PullDirection.Up -> 1f - y / h
    PullDirection.Right -> x / w
    PullDirection.Left -> 1f - x / w
}

/** Keys held for D-pad bits (sticks turn their push into bits with [dev.remotepad.gamepad.EightWay]). */
fun dpadKeys(bits: Int, keys: DirKeys): Set<Int> = buildSet {
    if (bits and Pad.DPAD_UP != 0) add(keys.up)
    if (bits and Pad.DPAD_DOWN != 0) add(keys.down)
    if (bits and Pad.DPAD_LEFT != 0) add(keys.left)
    if (bits and Pad.DPAD_RIGHT != 0) add(keys.right)
}

/** Holds a set of keys, pressing and releasing only what changes. */
class HeldKeys(private val sink: ControlSink) {
    private var held: Set<Int> = emptySet()

    /** Returns true if a key was newly pressed (worth a vibration). */
    fun set(keys: Set<Int>): Boolean {
        val pressed = keys - held
        (held - keys).forEach { sink.key(it, false) }
        pressed.forEach { sink.key(it, true) }
        held = keys
        return pressed.isNotEmpty()
    }

    fun releaseAll() {
        set(emptySet())
    }
}

/**
 * A stick that moves the mouse: deflection sets the pointer's speed. Squared
 * response, so small deflections allow precise aiming.
 */
class MouseStick {
    private var restX = 0f
    private var restY = 0f

    /** Pixels to move for one frame of [dtSeconds] at deflection ([x], [y], +y = up). */
    fun step(x: Float, y: Float, dtSeconds: Float, speed: Float): Pair<Int, Int> {
        val scale = MAX_SPEED_PX_PER_S * speed * dtSeconds
        val fx = x * abs(x) * scale + restX
        val fy = -y * abs(y) * scale + restY // screen y grows downward
        val ix = fx.toInt()
        val iy = fy.toInt()
        restX = fx - ix
        restY = fy - iy
        return ix to iy
    }

    companion object {
        const val MAX_SPEED_PX_PER_S = 1800f
    }
}

/** Whether a layout needs a virtual controller on the PC. */
fun Layout.usesGamepad(): Boolean = controls.any { c ->
    when (c.type) {
        ControlType.Stick -> c.stick == StickMode.LeftStick || c.stick == StickMode.RightStick
        ControlType.DPad -> c.dpad == DPadMode.Gamepad
        ControlType.Button -> c.action is ButtonAction.Pad || c.action is ButtonAction.Trigger
        ControlType.Trigger -> true
        ControlType.Gyro -> c.gyroTarget != GyroTarget.Mouse
        ControlType.Touchpad, ControlType.Scroll -> false
    }
}

/** Rounds [v] to the nearest multiple of [step]. */
fun snap(v: Float, step: Float): Float = if (step <= 0f) v else round(v / step) * step

/** A label to show when the user hasn't typed one. */
fun Control.displayLabel(): String = label.ifBlank {
    when (type) {
        ControlType.Button -> when (val a = action) {
            is ButtonAction.Keys -> KeyNames.comboLabel(a.usages)
            is ButtonAction.Mouse -> MouseButton.entries.firstOrNull { it.wire == a.button }?.name ?: "Mouse"
            is ButtonAction.Pad -> PAD_NAMES[a.button] ?: "Pad"
            is ButtonAction.Trigger -> if (a.left) "LT" else "RT"
            is ButtonAction.Text -> "“${a.text.take(12)}”"
            ButtonAction.OpenKeyboard -> "⌨"
            ButtonAction.None -> "?"
        }
        ControlType.Stick -> when (stick) {
            StickMode.LeftStick -> "Left stick"
            StickMode.RightStick -> "Right stick"
            StickMode.Mouse -> "Mouse"
            StickMode.Wasd -> "WASD"
            StickMode.Arrows -> "Arrows"
            StickMode.Custom -> ""
        }
        ControlType.DPad -> ""
        ControlType.Touchpad -> "Touchpad"
        ControlType.Trigger -> if (leftTrigger) "LT" else "RT"
        ControlType.Gyro -> "Gyro"
        ControlType.Scroll -> ""
    }
}

val PAD_NAMES: Map<Int, String> = linkedMapOf(
    Pad.A to "A", Pad.B to "B", Pad.X to "X", Pad.Y to "Y",
    Pad.LB to "LB", Pad.RB to "RB", Pad.BACK to "Back", Pad.START to "Start",
    Pad.GUIDE to "Guide", Pad.LEFT_STICK to "L3", Pad.RIGHT_STICK to "R3",
    Pad.DPAD_UP to "D-pad ↑", Pad.DPAD_DOWN to "D-pad ↓", Pad.DPAD_LEFT to "D-pad ←", Pad.DPAD_RIGHT to "D-pad →",
)
