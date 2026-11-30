package dev.remotepad.ui

import androidx.compose.foundation.layout.width
import androidx.compose.foundation.clickable
import android.view.HapticFeedbackConstants
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import dev.remotepad.AppViewModel
import dev.remotepad.Screen
import dev.remotepad.keyboard.KeyCaptureView
import dev.remotepad.protocol.Keys
import dev.remotepad.net.ConnectionState
import dev.remotepad.protocol.MouseButton
import dev.remotepad.touchpad.PointerMapper
import dev.remotepad.touchpad.TouchpadSettings
import kotlin.math.hypot

private val COMPACT = PaddingValues(horizontal = 8.dp)

/** A touch counts as a tap if it ends within this time without moving past touch slop. */
private const val TAP_MAX_MS = 250L

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TouchpadScreen(vm: AppViewModel, state: ConnectionState.Connected) {
    val view = LocalView.current
    DisposableEffect(Unit) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
    var keyboardOn by rememberSaveable { mutableStateOf(false) }
    var captureView by remember { mutableStateOf<KeyCaptureView?>(null) }
    val imeVisible = WindowInsets.isImeVisible

    BackHandler { vm.disconnect() }
    // Registered later, so it wins: Back closes the keys before disconnecting.
    BackHandler(enabled = keyboardOn) { keyboardOn = false }

    LaunchedEffect(keyboardOn, captureView) {
        val v = captureView ?: return@LaunchedEffect
        if (keyboardOn) {
            v.showKeyboard()
        } else {
            v.hideKeyboard()
            vm.keyboard.releaseAll()
        }
    }
    DisposableEffect(Unit) { onDispose { vm.keyboard.releaseAll() } }

    val haptic: () -> Unit = { view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY) }

    // Invisible; the phone keyboard types into it. 1 dp because Android only
    // shows the keyboard for a view that's laid out.
    AndroidView(
        factory = { context ->
            KeyCaptureView(context).apply {
                bind(vm.keyboard, vm.client::key)
                captureView = this
            }
        },
        modifier = Modifier.size(1.dp),
    )

    Column(
        Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        StatusBar(
            state,
            keyboardOn = keyboardOn,
            onToggleKeyboard = { keyboardOn = !keyboardOn },
            onGamepad = { vm.screen = Screen.Gamepad },
            onLayouts = { vm.screen = Screen.Layouts },
            onDisconnect = vm::disconnect,
            onLatency = { vm.latencyOpen = true },
        )
        Row(
            Modifier
                .weight(1f)
                .fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Touchpad(
                settings = vm.settings,
                onMove = vm.client::move,
                onScroll = vm.client::scroll,
                onClick = { button ->
                    haptic()
                    vm.client.click(button)
                },
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight(),
            )
            if (vm.settings.scrollStrip) {
                ScrollStrip(
                    settings = vm.settings,
                    onScroll = vm.client::scroll,
                    modifier = Modifier
                        .width(44.dp)
                        .fillMaxHeight(),
                )
            }
        }
        if (keyboardOn) {
            SpecialKeys(
                keyboard = vm.keyboard,
                imeVisible = imeVisible,
                onToggleIme = {
                    val v = captureView ?: return@SpecialKeys
                    if (imeVisible) v.hideKeyboard() else v.showKeyboard()
                },
                haptic = haptic,
            )
        }
        Row(
            Modifier
                .fillMaxWidth()
                .height(if (keyboardOn) 52.dp else 72.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val press = { button: MouseButton, down: Boolean ->
                if (down) haptic()
                vm.client.button(button, down)
            }
            HoldButton("Left", { press(MouseButton.Left, it) }, Modifier.weight(1f))
            HoldButton("Middle", { press(MouseButton.Middle, it) }, Modifier.weight(0.6f))
            HoldButton("Right", { press(MouseButton.Right, it) }, Modifier.weight(1f))
        }
    }
}

@Composable
private fun StatusBar(
    state: ConnectionState.Connected,
    keyboardOn: Boolean,
    onToggleKeyboard: () -> Unit,
    onGamepad: () -> Unit,
    onLayouts: () -> Unit,
    onDisconnect: () -> Unit,
    onLatency: () -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        val rtt = state.rttMs
        val dotColor = latencyColor(rtt, MaterialTheme.colorScheme.outline)
        Box(
            Modifier
                .size(10.dp)
                .clip(CircleShape)
                .background(dotColor),
        )
        Spacer(Modifier.size(8.dp))
        Text(
            state.serverName,
            style = MaterialTheme.typography.titleMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        Spacer(Modifier.size(8.dp))
        Text(
            if (rtt == null) "" else "%.0f ms".format(rtt),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .clip(RoundedCornerShape(6.dp))
                .clickable(onClick = onLatency)
                .padding(horizontal = 6.dp, vertical = 4.dp),
        )
        Spacer(Modifier.weight(1f))
        TextButton(onClick = onToggleKeyboard, contentPadding = COMPACT) {
            Text(if (keyboardOn) "Hide keys" else "Keys")
        }
        TextButton(onClick = onGamepad, contentPadding = COMPACT) { Text("Gamepad") }
        TextButton(onClick = onLayouts, contentPadding = COMPACT) { Text("Layouts") }
        TextButton(
            onClick = onDisconnect,
            modifier = Modifier.semantics { contentDescription = "Disconnect" },
        ) { Text("✕") }
    }
}

/**
 * The touch surface.
 * - 1 finger drag: move pointer
 * - 1 / 2 / 3 finger tap: left / right / middle click
 * - 2 finger drag: scroll
 */
@Composable
fun Touchpad(
    settings: TouchpadSettings,
    onMove: (Int, Int) -> Unit,
    onScroll: (Int, Int) -> Unit,
    onClick: (MouseButton) -> Unit,
    modifier: Modifier = Modifier,
    hint: String = "Drag to move · Tap to click\nTwo fingers: scroll · Two-finger tap: right click",
) {
    val density = LocalDensity.current.density
    val mapper = remember(density) { PointerMapper(density) }
    mapper.settings = settings
    val move by rememberUpdatedState(onMove)
    val scroll by rememberUpdatedState(onScroll)
    val click by rememberUpdatedState(onClick)

    Box(
        modifier
            .clip(RoundedCornerShape(20.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .pointerInput(mapper) {
                val slop = viewConfiguration.touchSlop
                awaitEachGesture {
                    val first = awaitFirstDown(requireUnconsumed = false)
                    mapper.reset()
                    val startMs = first.uptimeMillis
                    var endMs = startMs
                    var maxFingers = 1
                    var travel = 0f
                    var moving = false

                    while (true) {
                        val event = awaitPointerEvent()
                        val down = event.changes.filter { it.pressed }
                        maxFingers = maxOf(maxFingers, down.size)
                        endMs = event.changes.maxOf { it.uptimeMillis }

                        // Fingers that were already down last time; a finger
                        // that just landed has no meaningful delta yet.
                        val tracked = down.filter { it.previousPressed }
                        if (tracked.isNotEmpty()) {
                            val dx = tracked.map { it.positionChange().x }.average().toFloat()
                            val dy = tracked.map { it.positionChange().y }.average().toFloat()
                            val dt = tracked[0].uptimeMillis - tracked[0].previousUptimeMillis
                            travel += hypot(dx, dy)
                            if (travel > slop) moving = true
                            if (moving) {
                                when {
                                    // Only a gesture that has been one finger
                                    // all along moves the pointer, so lifting
                                    // one finger after scrolling doesn't jump it.
                                    maxFingers == 1 -> mapper.move(dx, dy, dt).let { (x, y) -> move(x, y) }
                                    down.size == 2 -> mapper.scroll(dx, dy).let { (x, y) -> scroll(x, y) }
                                }
                            }
                        }
                        event.changes.forEach { it.consume() }
                        if (down.isEmpty()) break
                    }

                    if (!moving && endMs - startMs <= TAP_MAX_MS) {
                        when (maxFingers) {
                            1 -> click(MouseButton.Left)
                            2 -> click(MouseButton.Right)
                            3 -> click(MouseButton.Middle)
                        }
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            hint,
            textAlign = TextAlign.Center,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
        )
    }
}

/**
 * A mouse button you can hold: pressed while any finger is on it. Hold Left
 * with your thumb and move with another finger on the touchpad to drag.
 */
@Composable
private fun HoldButton(label: String, onPress: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    var pressed by remember { mutableStateOf(false) }
    val press by rememberUpdatedState(onPress)
    val colors = MaterialTheme.colorScheme

    Box(
        modifier
            .fillMaxHeight()
            .clip(RoundedCornerShape(16.dp))
            .background(if (pressed) colors.primaryContainer else colors.surfaceContainerHighest)
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false).consume()
                    pressed = true
                    press(true)
                    try {
                        // Stay pressed until every finger lifts, even if the
                        // thumb slides off the button while dragging.
                        do {
                            val event = awaitPointerEvent()
                            event.changes.forEach { it.consume() }
                        } while (event.changes.any { it.pressed })
                    } finally {
                        // Also runs if the screen goes away mid-press.
                        pressed = false
                        press(false)
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = if (pressed) colors.onPrimaryContainer else colors.onSurface)
    }
}
