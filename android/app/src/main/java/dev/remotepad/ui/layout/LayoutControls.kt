package dev.remotepad.ui.layout

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraintsScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.remotepad.gamepad.DPad
import dev.remotepad.gamepad.EightWay
import dev.remotepad.gamepad.Stick
import dev.remotepad.gamepad.trackPointer
import dev.remotepad.layout.ButtonAction
import dev.remotepad.layout.Control
import dev.remotepad.layout.ControlSink
import dev.remotepad.layout.ControlType
import dev.remotepad.layout.DPadMode
import dev.remotepad.layout.HeldKeys
import dev.remotepad.layout.MouseStick
import dev.remotepad.layout.StickMode
import dev.remotepad.layout.ZoneTracker
import dev.remotepad.layout.applyAction
import dev.remotepad.layout.dirKeys
import dev.remotepad.layout.displayLabel
import dev.remotepad.layout.dpadKeys
import dev.remotepad.protocol.MouseButton
import dev.remotepad.touchpad.TouchpadSettings
import dev.remotepad.ui.Touchpad
import kotlin.math.roundToInt

/** Places [content] at a control's position inside a layout area. */
@Composable
fun BoxWithConstraintsScope.AtControl(c: Control, content: @Composable BoxScope.() -> Unit) {
    val density = LocalDensity.current
    val w = constraints.maxWidth.toFloat()
    val h = constraints.maxHeight.toFloat()
    Box(
        Modifier
            .offset { IntOffset((c.x * w).roundToInt(), (c.y * h).roundToInt()) }
            .size(with(density) { (c.w * w).toDp() }, with(density) { (c.h * h).toDp() }),
    ) { content() }
}

/** Lets layout buttons show and hide the phone keyboard, which the screen owns. */
class KeyboardToggle(val isOpen: Boolean, val toggle: () -> Unit)

val LocalKeyboardToggle = compositionLocalOf { KeyboardToggle(isOpen = false) {} }

/** A working control: touches become input sent to [sink]. */
@Composable
fun PlayControl(
    c: Control,
    sink: ControlSink,
    settings: TouchpadSettings,
    haptic: () -> Unit,
    modifier: Modifier = Modifier,
) {
    when (c.type) {
        ControlType.Button -> PlayButton(c, sink, haptic, modifier)
        ControlType.Stick -> PlayStick(c, sink, modifier)
        ControlType.DPad -> PlayDPad(c, sink, haptic, modifier)
        ControlType.Touchpad -> Touchpad(
            settings = settings,
            onMove = sink::mouseMove,
            onScroll = sink::scroll,
            onClick = { b: MouseButton ->
                haptic()
                sink.mouseButton(b, true)
                sink.mouseButton(b, false)
            },
            modifier = modifier,
            hint = c.displayLabel(),
        )
    }
}

@Composable
fun ButtonFace(label: String, round: Boolean, active: Boolean, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Box(
        modifier
            .clip(if (round) CircleShape else RoundedCornerShape(14.dp))
            .background(if (active) colors.primary else colors.surfaceContainerHighest),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            color = if (active) colors.onPrimary else colors.onSurface,
            fontSize = 15.sp,
            textAlign = TextAlign.Center,
            maxLines = 2,
            modifier = Modifier.padding(4.dp),
        )
    }
}

@Composable
private fun PlayButton(c: Control, sink: ControlSink, haptic: () -> Unit, modifier: Modifier) {
    var pressed by remember { mutableStateOf(false) }
    // Toggle buttons stay on between taps.
    var latched by remember { mutableStateOf(false) }
    val control by rememberUpdatedState(c)
    val keyboard by rememberUpdatedState(LocalKeyboardToggle.current)
    DisposableEffect(Unit) {
        onDispose { if (latched) applyAction(control.action, false, sink) }
    }
    ButtonFace(
        c.displayLabel(),
        c.round,
        active = pressed || latched || (c.action == ButtonAction.OpenKeyboard && keyboard.isOpen),
        modifier = modifier.pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                down.consume()
                val action = control.action
                if (action == ButtonAction.OpenKeyboard) {
                    haptic()
                    keyboard.toggle()
                    pressed = true
                    try {
                        trackPointer(down.id) {}
                    } finally {
                        pressed = false
                    }
                    return@awaitEachGesture
                }
                val isToggle = control.toggle && action !is ButtonAction.Text
                pressed = true
                haptic()
                if (isToggle) {
                    latched = !latched
                    applyAction(action, latched, sink)
                } else {
                    applyAction(action, true, sink)
                }
                try {
                    trackPointer(down.id) {}
                } finally {
                    pressed = false
                    if (!isToggle) applyAction(action, false, sink)
                }
            }
        },
    )
}

@Composable
private fun PlayStick(c: Control, sink: ControlSink, modifier: Modifier) {
    val held = remember { HeldKeys(sink) }
    val eightWay = remember { EightWay() }
    val zoneTracker = remember { ZoneTracker() }
    val control by rememberUpdatedState(c)
    var deflection by remember { mutableStateOf(Offset.Zero) }
    val mode = c.stick
    val measurer = rememberTextMeasurer()
    val zoneFill = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
    val zoneLabel = TextStyle(fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f))
    DisposableEffect(mode) {
        onDispose {
            held.releaseAll()
            when (mode) {
                StickMode.LeftStick -> sink.padStick(true, 0f, 0f)
                StickMode.RightStick -> sink.padStick(false, 0f, 0f)
                else -> {}
            }
        }
    }
    // Mouse mode: while deflected, move the pointer every frame.
    val moving = mode == StickMode.Mouse && deflection != Offset.Zero
    LaunchedEffect(moving, c.speed) {
        if (!moving) return@LaunchedEffect
        val stick = MouseStick()
        var last = 0L
        while (true) {
            withFrameNanos { now ->
                if (last != 0L) {
                    val d = deflection
                    val (dx, dy) = stick.step(d.x, d.y, (now - last) / 1e9f, c.speed)
                    if (dx != 0 || dy != 0) sink.mouseMove(dx, dy)
                }
                last = now
            }
        }
    }
    Stick(
        c.displayLabel(),
        { x, y ->
            when (mode) {
                StickMode.LeftStick -> sink.padStick(true, x, y)
                StickMode.RightStick -> sink.padStick(false, x, y)
                StickMode.Mouse -> deflection = Offset(x, y)
                StickMode.Wasd, StickMode.Arrows -> held.set(dpadKeys(eightWay.update(x, y), mode.dirKeys()!!))
                StickMode.Custom -> held.set(zoneTracker.update(x, y, control.zones))
            }
        },
        modifier,
        floating = c.floating,
        locks = c.locks,
        decoration = if (mode == StickMode.Custom) {
            { center, radius -> drawZones(control.zones, center, radius, zoneFill, measurer, zoneLabel) }
        } else {
            null
        },
    )
}

@Composable
private fun PlayDPad(c: Control, sink: ControlSink, haptic: () -> Unit, modifier: Modifier) {
    val held = remember { HeldKeys(sink) }
    val mode = c.dpad
    DisposableEffect(mode) {
        onDispose {
            held.releaseAll()
            if (mode == DPadMode.Gamepad) sink.padDpad(0)
        }
    }
    DPad(
        { bits ->
            when (mode) {
                DPadMode.Gamepad -> sink.padDpad(bits)
                else -> held.set(dpadKeys(bits, mode.dirKeys()!!))
            }
        },
        haptic,
        modifier,
    )
}

/** For the editor: draws controls without sending anything. */
object NoopSink : ControlSink {
    override fun key(usage: Int, pressed: Boolean) {}
    override fun mouseButton(button: MouseButton, pressed: Boolean) {}
    override fun mouseMove(dx: Int, dy: Int) {}
    override fun scroll(dx: Int, dy: Int) {}
    override fun text(text: String) {}
    override fun padButton(bit: Int, pressed: Boolean) {}
    override fun padTrigger(left: Boolean, pressed: Boolean) {}
    override fun padStick(left: Boolean, x: Float, y: Float) {}
    override fun padDpad(bits: Int) {}
}

/** Fills a control's box with its working (or, in the editor, inert) control. */
@Composable
fun ControlBody(c: Control, sink: ControlSink, settings: TouchpadSettings, haptic: () -> Unit) {
    PlayControl(c, sink, settings, haptic, Modifier.fillMaxSize())
}
