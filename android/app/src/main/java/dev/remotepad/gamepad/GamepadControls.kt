package dev.remotepad.gamepad

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.remotepad.protocol.Pad
import kotlin.math.hypot
import kotlin.math.min

/**
 * Follows one finger (the one with [id]) until it lifts. [onMove] gets its
 * position; returns when the finger is up or gone.
 */
private suspend fun androidx.compose.ui.input.pointer.AwaitPointerEventScope.trackPointer(
    id: PointerId,
    onMove: (PointerInputChange) -> Unit,
) {
    while (true) {
        val event = awaitPointerEvent()
        val change = event.changes.firstOrNull { it.id == id } ?: return
        if (!change.pressed) return
        onMove(change)
        change.consume()
    }
}

/**
 * A floating analog stick: the stick's center is wherever the thumb lands in
 * this area, and pushing up to [travel] away from it is full deflection.
 * [onMove] gets x, y in -1..1 with +y = up.
 */
@Composable
fun Stick(
    label: String,
    onMove: (Float, Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val travel = 56.dp
    var center by remember { mutableStateOf<Offset?>(null) }
    var knob by remember { mutableStateOf(Offset.Zero) }
    val move by rememberUpdatedState(onMove)
    val colors = MaterialTheme.colorScheme
    val base = colors.onSurface.copy(alpha = 0.10f)
    val ring = colors.onSurface.copy(alpha = 0.25f)
    val knobColor = colors.primary

    Box(
        modifier
            .clip(RoundedCornerShape(24.dp))
            .background(colors.onSurface.copy(alpha = 0.04f))
            .pointerInput(Unit) {
                val r = travel.toPx()
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    down.consume()
                    // Keep the whole stick inside the area.
                    val c = Offset(
                        down.position.x.coerceIn(min(r, size.width / 2f), maxOf(size.width - r, size.width / 2f)),
                        down.position.y.coerceIn(min(r, size.height / 2f), maxOf(size.height - r, size.height / 2f)),
                    )
                    center = c
                    fun update(p: Offset) {
                        var d = p - c
                        val len = d.getDistance()
                        if (len > r) d *= r / len
                        knob = d
                        move(d.x / r, -d.y / r)
                    }
                    update(down.position)
                    try {
                        trackPointer(down.id) { update(it.position) }
                    } finally {
                        center = null
                        knob = Offset.Zero
                        move(0f, 0f)
                    }
                }
            },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val r = travel.toPx()
            val c = center ?: Offset(size.width / 2f, size.height / 2f)
            drawCircle(base, radius = r, center = c)
            drawCircle(ring, radius = r, center = c, style = androidx.compose.ui.graphics.drawscope.Stroke(2.dp.toPx()))
            drawCircle(knobColor.copy(alpha = if (center != null) 0.9f else 0.45f), radius = r * 0.45f, center = c + knob)
        }
        Text(
            label,
            color = colors.onSurface.copy(alpha = 0.35f),
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(8.dp),
        )
    }
}

/**
 * 8-way D-pad. Slide the thumb to change direction; the middle is neutral.
 * [onChange] gets the pressed [Pad] D-pad bits.
 */
@Composable
fun DPad(onChange: (Int) -> Unit, haptic: () -> Unit, modifier: Modifier = Modifier) {
    var bits by remember { mutableIntStateOf(0) }
    val change by rememberUpdatedState(onChange)
    val buzz by rememberUpdatedState(haptic)
    val colors = MaterialTheme.colorScheme
    val idle = colors.surfaceContainerHighest
    val lit = colors.primary

    Box(
        modifier.pointerInput(Unit) {
            fun dirs(p: Offset): Int {
                val half = min(size.width, size.height) / 2f
                val x = (p.x - size.width / 2f) / half
                val y = (p.y - size.height / 2f) / half
                if (hypot(x, y) < 0.2f) return 0
                var b = 0
                if (y < -0.4f) b = b or Pad.DPAD_UP
                if (y > 0.4f) b = b or Pad.DPAD_DOWN
                if (x < -0.4f) b = b or Pad.DPAD_LEFT
                if (x > 0.4f) b = b or Pad.DPAD_RIGHT
                return b
            }
            fun set(b: Int) {
                if (b == bits) return
                if (b and bits.inv() != 0) buzz()
                bits = b
                change(b)
            }
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                down.consume()
                set(dirs(down.position))
                try {
                    trackPointer(down.id) { set(dirs(it.position)) }
                } finally {
                    set(0)
                }
            }
        },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val s = min(size.width, size.height)
            val arm = s / 3f
            val cx = size.width / 2f
            val cy = size.height / 2f
            val corner = CornerRadius(arm * 0.2f)
            fun arm(bit: Int, x: Float, y: Float) = drawRoundRect(
                if (bits and bit != 0) lit else idle,
                topLeft = Offset(x, y),
                size = Size(arm, arm),
                cornerRadius = corner,
            )
            arm(Pad.DPAD_UP, cx - arm / 2, cy - arm * 1.5f)
            arm(Pad.DPAD_DOWN, cx - arm / 2, cy + arm / 2)
            arm(Pad.DPAD_LEFT, cx - arm * 1.5f, cy - arm / 2)
            arm(Pad.DPAD_RIGHT, cx + arm / 2, cy - arm / 2)
            drawRect(idle, topLeft = Offset(cx - arm / 2, cy - arm / 2), size = Size(arm, arm))
        }
    }
}

private data class Face(val bit: Int, val label: String, val color: Color, val dx: Float, val dy: Float)

private val FACES = listOf(
    Face(Pad.Y, "Y", Color(0xFFE6B800), 0f, -1f),
    Face(Pad.A, "A", Color(0xFF3FA34D), 0f, 1f),
    Face(Pad.X, "X", Color(0xFF2F7BE0), -1f, 0f),
    Face(Pad.B, "B", Color(0xFFD9443B), 1f, 0f),
)

/**
 * A/B/X/Y in the Xbox diamond. Tracks every finger, so you can slide from one
 * button to another, press two with two fingers, or press two adjacent ones
 * with one thumb between them. [onChange] gets the pressed face-button bits.
 */
@Composable
fun FaceButtons(onChange: (Int) -> Unit, haptic: () -> Unit, modifier: Modifier = Modifier) {
    var bits by remember { mutableIntStateOf(0) }
    val change by rememberUpdatedState(onChange)
    val buzz by rememberUpdatedState(haptic)
    val measurer = rememberTextMeasurer()
    val labelStyle = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Color.White)

    Box(
        modifier.pointerInput(Unit) {
            fun hit(p: Offset): Int {
                val s = min(size.width, size.height)
                val spacing = s * 0.32f
                val reach = s * 0.17f * 1.4f
                val cx = size.width / 2f
                val cy = size.height / 2f
                return FACES.filter {
                    hypot(p.x - (cx + it.dx * spacing), p.y - (cy + it.dy * spacing)) < reach
                }.fold(0) { acc, f -> acc or f.bit }
            }
            val fingers = mutableMapOf<PointerId, Offset>()
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent()
                    for (c in event.changes) {
                        if (c.pressed) fingers[c.id] = c.position else fingers.remove(c.id)
                        c.consume()
                    }
                    val b = fingers.values.fold(0) { acc, p -> acc or hit(p) }
                    if (b != bits) {
                        if (b and bits.inv() != 0) buzz()
                        bits = b
                        change(b)
                    }
                }
            }
        },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val s = min(size.width, size.height)
            val spacing = s * 0.32f
            val radius = s * 0.17f
            for (f in FACES) {
                val c = Offset(size.width / 2f + f.dx * spacing, size.height / 2f + f.dy * spacing)
                val pressed = bits and f.bit != 0
                drawCircle(f.color.copy(alpha = if (pressed) 1f else 0.55f), radius = radius, center = c)
                val text = measurer.measure(f.label, labelStyle)
                drawText(text, topLeft = c - Offset(text.size.width / 2f, text.size.height / 2f))
            }
        }
    }
}

/** A pill-shaped button that's pressed while touched (shoulders, triggers, Start...). */
@Composable
fun HoldPill(
    label: String,
    onPress: (Boolean) -> Unit,
    haptic: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var pressed by remember { mutableStateOf(false) }
    val press by rememberUpdatedState(onPress)
    val buzz by rememberUpdatedState(haptic)
    val colors = MaterialTheme.colorScheme
    Box(
        modifier
            .clip(RoundedCornerShape(50))
            .background(if (pressed) colors.primary else colors.surfaceContainerHighest)
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    down.consume()
                    pressed = true
                    buzz()
                    press(true)
                    try {
                        trackPointer(down.id) {}
                    } finally {
                        pressed = false
                        press(false)
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            color = if (pressed) colors.onPrimary else colors.onSurface,
            style = MaterialTheme.typography.labelLarge,
        )
    }
}
