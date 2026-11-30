package dev.remotepad.ui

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
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.remotepad.gamepad.trackPointer
import dev.remotepad.touchpad.PointerMapper
import dev.remotepad.touchpad.TouchpadSettings
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.exp

/** A flick keeps scrolling with this time constant (s): it travels about velocity × this. */
private const val FLING_DECAY_S = 0.35f
/** Slower than this (px/s) and a flick isn't a flick. */
private const val FLING_MIN_PX_S = 250f

/**
 * One-finger scrolling: drag along the strip to turn the mouse wheel, like
 * the edge of a laptop touchpad. Follows the touchpad's scroll speed and
 * natural-scrolling settings, times [speed]. With [fling], a flick keeps
 * scrolling and slows down; touching the strip stops it.
 * [onNotch] fires for each wheel notch scrolled by the finger (for vibration).
 */
@Composable
fun ScrollStrip(
    settings: TouchpadSettings,
    onScroll: (Int, Int) -> Unit,
    modifier: Modifier = Modifier,
    horizontal: Boolean = false,
    speed: Float = 1f,
    fling: Boolean = true,
    onTouch: () -> Unit = {},
    onNotch: () -> Unit = {},
) {
    val density = LocalDensity.current.density
    val mapper = remember(density) { PointerMapper(density) }
    mapper.settings = settings
    val scroll by rememberUpdatedState(onScroll)
    val touch by rememberUpdatedState(onTouch)
    val notch by rememberUpdatedState(onNotch)
    val k by rememberUpdatedState(speed)
    val flick by rememberUpdatedState(fling)
    val across by rememberUpdatedState(horizontal)
    val scope = rememberCoroutineScope()
    var flingJob by remember { mutableStateOf<Job?>(null) }
    // How far the grip lines have moved, so they follow the finger.
    var travel by remember { mutableFloatStateOf(0f) }

    /** Scrolls by [d] px along the strip; returns the wheel units sent. */
    fun send(d: Float): Int {
        val (ux, uy) = if (across) mapper.scroll(d * k, 0f) else mapper.scroll(0f, d * k)
        if (ux != 0 || uy != 0) scroll(ux, uy)
        travel += d
        return if (across) ux else uy
    }

    val colors = MaterialTheme.colorScheme
    Box(
        modifier
            .clip(RoundedCornerShape(14.dp))
            .background(colors.surfaceContainerHighest)
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    down.consume()
                    flingJob?.cancel()
                    mapper.reset()
                    touch()
                    val velocity = VelocityTracker()
                    velocity.addPosition(down.uptimeMillis, down.position)
                    var units = 0
                    trackPointer(down.id) { change ->
                        velocity.addPosition(change.uptimeMillis, change.position)
                        val d = change.positionChange().let { if (across) it.x else it.y }
                        val before = units / 120
                        units += send(d)
                        if (units / 120 != before) notch()
                    }
                    if (!flick) return@awaitEachGesture
                    val v = velocity.calculateVelocity().let { if (across) it.x else it.y }
                    if (abs(v) < FLING_MIN_PX_S) return@awaitEachGesture
                    flingJob = scope.launch {
                        var vel = v
                        var last = withFrameNanos { it }
                        while (abs(vel) > FLING_MIN_PX_S / 4) {
                            val now = withFrameNanos { it }
                            val dt = (now - last) / 1e9f
                            last = now
                            send(vel * dt)
                            vel *= exp(-dt / FLING_DECAY_S)
                        }
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        val tick = colors.onSurfaceVariant.copy(alpha = 0.45f)
        Canvas(Modifier.fillMaxSize().padding(if (horizontal) 22.dp else 6.dp, if (horizontal) 6.dp else 22.dp)) {
            // Grip lines across the strip that slide with the scroll, like a wheel's ridges.
            val gap = 12.dp.toPx()
            val len = if (horizontal) size.width else size.height
            val shift = ((travel % gap) + gap) % gap
            var p = shift
            val inset = (if (horizontal) size.height else size.width) * 0.22f
            while (p <= len) {
                if (horizontal) {
                    drawLine(tick, Offset(p, inset), Offset(p, size.height - inset), strokeWidth = 2.dp.toPx())
                } else {
                    drawLine(tick, Offset(inset, p), Offset(size.width - inset, p), strokeWidth = 2.dp.toPx())
                }
                p += gap
            }
        }
        val arrow = colors.onSurfaceVariant
        if (horizontal) {
            Text("◀", Modifier.align(Alignment.CenterStart).padding(start = 4.dp), color = arrow, fontSize = 12.sp)
            Text("▶", Modifier.align(Alignment.CenterEnd).padding(end = 4.dp), color = arrow, fontSize = 12.sp)
        } else {
            Text("▲", Modifier.align(Alignment.TopCenter).padding(top = 4.dp), color = arrow, fontSize = 12.sp)
            Text("▼", Modifier.align(Alignment.BottomCenter).padding(bottom = 4.dp), color = arrow, fontSize = 12.sp)
        }
    }
}
