package dev.remotepad.ui.layout

import dev.remotepad.ui.ScrollStrip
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
import androidx.compose.runtime.withFrameMillis
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.foundation.Canvas
import androidx.compose.ui.geometry.Size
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
import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.view.View
import android.view.WindowManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import dev.remotepad.layout.GyroActivation
import dev.remotepad.layout.GyroMapper
import dev.remotepad.layout.GyroMath
import dev.remotepad.layout.GyroTarget
import dev.remotepad.layout.PullDirection
import dev.remotepad.layout.StickMode
import dev.remotepad.layout.Vibration
import dev.remotepad.layout.dpadDirKeys
import dev.remotepad.layout.triggerValue
import dev.remotepad.layout.TriggerMode
import dev.remotepad.layout.chargeStep
import dev.remotepad.layout.fraction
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

/** Plays a vibration: level, length in ms (0 = click), strength scale 0..1. */
typealias Vibrate = (level: Vibration, ms: Int, scale: Float) -> Unit

/** Vibrates the way control [c] is set to. */
fun Vibrate.feel(c: Control, scale: Float = 1f) = this(c.vibration, c.vibrationMs, scale)

/** Lets layout buttons show and hide the phone keyboard, which the screen owns. */
class KeyboardToggle(val isOpen: Boolean, val toggle: () -> Unit)

val LocalKeyboardToggle = compositionLocalOf { KeyboardToggle(isOpen = false) {} }

/** A working control: touches become input sent to [sink]. */
@Composable
fun PlayControl(
    c: Control,
    sink: ControlSink,
    settings: TouchpadSettings,
    vibrate: Vibrate,
    modifier: Modifier = Modifier,
) {
    when (c.type) {
        ControlType.Button -> PlayButton(c, sink, vibrate, modifier)
        ControlType.Stick -> PlayStick(c, sink, vibrate, modifier)
        ControlType.DPad -> PlayDPad(c, sink, vibrate, modifier)
        ControlType.Trigger -> PlayTrigger(c, sink, vibrate, modifier)
        ControlType.Gyro -> PlayGyro(c, sink, vibrate, modifier)
        ControlType.Scroll -> ScrollStrip(
            settings = settings,
            onScroll = sink::scroll,
            modifier = modifier,
            horizontal = c.scrollHorizontal,
            speed = c.speed,
            fling = c.scrollFling,
            onNotch = { vibrate.feel(c) },
        )
        ControlType.Touchpad -> Touchpad(
            settings = settings,
            onMove = sink::mouseMove,
            onScroll = sink::scroll,
            onClick = { b: MouseButton ->
                vibrate.feel(c)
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
private fun PlayButton(c: Control, sink: ControlSink, vibrate: Vibrate, modifier: Modifier) {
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
                    vibrate.feel(control)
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
                vibrate.feel(control)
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
                    if (control.vibrateOnRelease) vibrate.feel(control)
                }
            }
        },
    )
}

@Composable
private fun PlayStick(c: Control, sink: ControlSink, vibrate: Vibrate, modifier: Modifier) {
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
                StickMode.Wasd, StickMode.Arrows ->
                    if (held.set(dpadKeys(eightWay.update(x, y), mode.dirKeys()!!))) vibrate.feel(control)
                StickMode.Custom ->
                    if (held.set(zoneTracker.update(x, y, control.zones))) vibrate.feel(control)
            }
        },
        modifier,
        floating = c.floating,
        locks = c.locks,
        // Key sticks vibrate when a key goes down; the others when touched.
        onTouch = { if (mode.dirKeys() == null && mode != StickMode.Custom) vibrate.feel(control) },
        onSnap = { vibrate.feel(control) },
        decoration = if (mode == StickMode.Custom) {
            { center, radius -> drawZones(control.zones, center, radius, zoneFill, measurer, zoneLabel) }
        } else {
            null
        },
    )
}

@Composable
private fun PlayDPad(c: Control, sink: ControlSink, vibrate: Vibrate, modifier: Modifier) {
    val held = remember { HeldKeys(sink) }
    val mode = c.dpad
    val keys = c.dpadDirKeys()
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
                else -> keys?.let { held.set(dpadKeys(bits, it)) }
            }
        },
        { vibrate.feel(c) },
        modifier,
    )
}

/** Trigger vibration: a pulse per step passed (if set), else a second tap on reaching a full press. */
private class TriggerFeel {
    private var atFull = false
    private var step = 0

    fun update(v: Float, c: Control, vibrate: Vibrate) {
        val steps = c.triggerSteps
        if (steps > 0) {
            // A pulse each time it passes another step, stronger the further it's pressed.
            val now = (v * steps).toInt().coerceAtMost(steps)
            if (now > step) vibrate.feel(c, scale = v.coerceAtLeast(0.15f))
            step = now
        } else {
            if (v >= 1f && !atFull) vibrate.feel(c)
            atFull = v >= 1f || (atFull && v > 0.9f)
        }
    }
}

/**
 * Analog trigger.
 * - Position mode: the further the finger is along the bar (in the pull
 *   direction), the harder LT/RT is pressed.
 * - Charge mode: touching anywhere charges it up over time and letting go
 *   lets it drop back (see [chargeStep]).
 */
@Composable
private fun PlayTrigger(c: Control, sink: ControlSink, vibrate: Vibrate, modifier: Modifier) {
    var value by remember { mutableFloatStateOf(0f) }
    var held by remember { mutableStateOf(false) }
    val control by rememberUpdatedState(c)
    DisposableEffect(c.leftTrigger) {
        val left = c.leftTrigger
        onDispose { sink.padTriggerValue(left, 0f) }
    }
    // Charge mode: step the value every frame while held or still dropping.
    LaunchedEffect(held) {
        if (!held && value <= 0f) return@LaunchedEffect
        val feel = TriggerFeel()
        var last = withFrameMillis { it }
        val releasedAt = last
        while (held || value > 0f) {
            val now = withFrameMillis { it }
            val cc = control
            val v = chargeStep(value, held, (now - releasedAt).toFloat(), (now - last).toFloat(), cc.chargeMs, cc.dropMs, cc.dropDelayMs)
            last = now
            if (v != value) {
                if (v > value) feel.update(v, cc, vibrate)
                value = v
                sink.padTriggerValue(cc.leftTrigger, v)
            }
        }
    }
    TriggerBar(
        c.displayLabel(),
        value,
        c.pull,
        modifier.pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                down.consume()
                vibrate.feel(control)
                if (control.triggerMode == TriggerMode.Charge) {
                    held = true
                    try {
                        trackPointer(down.id) {}
                    } finally {
                        held = false
                    }
                    return@awaitEachGesture
                }
                val feel = TriggerFeel()
                fun update(p: Offset) {
                    val v = triggerValue(control.pull.fraction(p.x, p.y, size.width.toFloat(), size.height.toFloat()))
                    value = v
                    sink.padTriggerValue(control.leftTrigger, v)
                    feel.update(v, control, vibrate)
                }
                update(down.position)
                try {
                    trackPointer(down.id) { update(it.position) }
                } finally {
                    value = 0f
                    sink.padTriggerValue(control.leftTrigger, 0f)
                }
            }
        },
        charge = c.triggerMode == TriggerMode.Charge,
    )
}

/** The trigger's bar: fills from the start edge in the pull direction. */
@Composable
fun TriggerBar(label: String, value: Float, pull: PullDirection, modifier: Modifier = Modifier, charge: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    val fill = colors.primary
    Box(
        modifier
            .clip(RoundedCornerShape(14.dp))
            .background(colors.surfaceContainerHighest),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val (w, h) = size.width to size.height
            val (topLeft, sz) = when (pull) {
                PullDirection.Down -> Offset.Zero to Size(w, h * value)
                PullDirection.Up -> Offset(0f, h * (1 - value)) to Size(w, h * value)
                PullDirection.Right -> Offset.Zero to Size(w * value, h)
                PullDirection.Left -> Offset(w * (1 - value), 0f) to Size(w * value, h)
            }
            drawRect(fill, topLeft, sz)
        }
        val arrow = when (pull) {
            PullDirection.Down -> "▼"
            PullDirection.Up -> "▲"
            PullDirection.Right -> "▶"
            PullDirection.Left -> "◀"
        }
        Text(
            if (value > 0f) "$label ${(value * 100).roundToInt()}%" else if (charge) "$label hold" else "$label $arrow",
            color = if (value > 0.5f) colors.onPrimary else colors.onSurface,
            fontSize = 14.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(4.dp),
        )
    }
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
    override fun padTriggerValue(left: Boolean, value: Float) {}
    override fun padStick(left: Boolean, x: Float, y: Float) {}
    override fun padDpad(bits: Int) {}
}

/** Fills a control's box with its working (or, in the editor, inert) control. */
@Composable
fun ControlBody(c: Control, sink: ControlSink, settings: TouchpadSettings, vibrate: Vibrate) {
    PlayControl(c, sink, settings, vibrate, Modifier.fillMaxSize())
}

/** The screen's rotation (quarter turns), to turn gyro axes into screen axes. */
private fun displayRotation(context: Context, view: View): Int =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        view.display?.rotation ?: 0
    } else {
        @Suppress("DEPRECATION")
        context.getSystemService(WindowManager::class.java)?.defaultDisplay?.rotation ?: 0
    }

/**
 * Gyro aiming: while active, turning / tilting the phone moves the mouse or
 * a controller stick. Hold, toggle, or always on.
 */
@Composable
private fun PlayGyro(c: Control, sink: ControlSink, vibrate: Vibrate, modifier: Modifier) {
    val context = LocalContext.current
    val view = LocalView.current
    val control by rememberUpdatedState(c)
    var held by remember { mutableStateOf(false) }
    var toggled by remember { mutableStateOf(false) }
    val sensors = remember { context.getSystemService(SensorManager::class.java) }
    val gyro = remember { sensors?.getDefaultSensor(Sensor.TYPE_GYROSCOPE) }
    val active = gyro != null && when (c.gyroActivation) {
        GyroActivation.Hold -> held
        GyroActivation.Toggle -> toggled
        GyroActivation.Always -> true
    }

    DisposableEffect(active, c.gyroTarget) {
        if (!active || sensors == null) return@DisposableEffect onDispose {}
        val target = c.gyroTarget
        val mapper = GyroMapper()
        var lastNs = 0L
        val listener = object : SensorEventListener {
            override fun onSensorChanged(e: SensorEvent) {
                val dt = if (lastNs == 0L) 0f else (e.timestamp - lastNs) / 1e9f
                lastNs = e.timestamp
                val (sx, sy, sz) = GyroMath.toScreen(e.values[0], e.values[1], e.values[2], displayRotation(context, view))
                val (right, up) = mapper.aim(sx, sy, sz, control)
                when (target) {
                    GyroTarget.Mouse -> if (dt in 0f..0.1f) {
                        val (dx, dy) = mapper.mouse(right, up, dt, control.gyroSpeed)
                        if (dx != 0 || dy != 0) sink.mouseMove(dx, dy)
                    }
                    GyroTarget.RightStick, GyroTarget.LeftStick -> {
                        val (x, y) = mapper.stick(right, up, control.gyroSpeed)
                        sink.padStick(target == GyroTarget.LeftStick, x, y)
                    }
                }
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
        }
        sensors.registerListener(listener, gyro, 5000) // 200 samples/s
        onDispose {
            sensors.unregisterListener(listener)
            if (target != GyroTarget.Mouse) sink.padStick(target == GyroTarget.LeftStick, 0f, 0f)
        }
    }

    val label = when {
        gyro == null -> "No gyroscope"
        c.gyroActivation == GyroActivation.Always -> "${c.displayLabel()} (on)"
        else -> c.displayLabel()
    }
    ButtonFace(
        label,
        c.round,
        active = active,
        modifier = modifier.pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                down.consume()
                vibrate.feel(control)
                when (control.gyroActivation) {
                    GyroActivation.Hold -> {
                        held = true
                        try {
                            trackPointer(down.id) {}
                        } finally {
                            held = false
                        }
                    }
                    GyroActivation.Toggle -> {
                        toggled = !toggled
                        trackPointer(down.id) {}
                    }
                    GyroActivation.Always -> trackPointer(down.id) {}
                }
            }
        },
    )
}
