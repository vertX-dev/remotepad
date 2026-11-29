package dev.remotepad.ui

import android.content.pm.ActivityInfo
import android.view.HapticFeedbackConstants
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import dev.remotepad.AppViewModel
import dev.remotepad.Screen
import dev.remotepad.gamepad.DPad
import dev.remotepad.gamepad.FaceButtons
import dev.remotepad.gamepad.HoldPill
import dev.remotepad.gamepad.Stick
import dev.remotepad.net.ConnectionState
import dev.remotepad.protocol.Pad

/** Landscape, full-screen virtual Xbox controller. */
@Composable
fun GamepadScreen(vm: AppViewModel, state: ConnectionState.Connected) {
    val activity = LocalActivity.current
    val view = LocalView.current
    DisposableEffect(Unit) {
        activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        val bars = activity?.window?.let { WindowCompat.getInsetsController(it, view) }
        bars?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        bars?.hide(WindowInsetsCompat.Type.systemBars())
        view.keepScreenOn = true
        onDispose {
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            bars?.show(WindowInsetsCompat.Type.systemBars())
            view.keepScreenOn = false
        }
    }
    // Streams the controller to the PC while this screen is open; centers it on close.
    LaunchedEffect(Unit) { vm.gamepad.run() }
    BackHandler { vm.screen = Screen.Touchpad }

    val pad = vm.gamepad
    val haptic: () -> Unit = { view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY) }
    val shoulder = Modifier.height(46.dp)

    Row(
        Modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // Left: LT LB, left stick, D-pad.
        Column(
            Modifier
                .weight(1f)
                .fillMaxHeight(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                HoldPill("LT", { pad.setTrigger(true, it) }, haptic, shoulder.weight(1f))
                HoldPill("LB", { pad.setButton(Pad.LB, it) }, haptic, shoulder.weight(1f))
            }
            Stick(
                "Left stick",
                { x, y -> pad.setStick(true, x, y) },
                Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            )
            Row(verticalAlignment = Alignment.Bottom) {
                DPad({ pad.setButtons(Pad.DPAD_ALL, it) }, haptic, Modifier.size(128.dp))
                Spacer(Modifier.weight(1f))
                HoldPill("L3", { pad.setButton(Pad.LEFT_STICK, it) }, haptic, Modifier.size(58.dp, 40.dp))
            }
        }

        // Middle: Back / Guide / Start, connection status, back to touchpad.
        Column(
            Modifier
                .width(150.dp)
                .fillMaxHeight(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                HoldPill("Back", { pad.setButton(Pad.BACK, it) }, haptic, Modifier.size(48.dp, 36.dp))
                HoldPill("⊙", { pad.setButton(Pad.GUIDE, it) }, haptic, Modifier.size(36.dp, 36.dp))
                HoldPill("Start", { pad.setButton(Pad.START, it) }, haptic, Modifier.size(48.dp, 36.dp))
            }
            ConnectionBadge(state)
            Spacer(Modifier.weight(1f))
            TextButton(onClick = { vm.screen = Screen.Touchpad }) { Text("Touchpad") }
        }

        // Right: RB RT, A/B/X/Y, right stick.
        Column(
            Modifier
                .weight(1f)
                .fillMaxHeight(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                HoldPill("RB", { pad.setButton(Pad.RB, it) }, haptic, shoulder.weight(1f))
                HoldPill("RT", { pad.setTrigger(false, it) }, haptic, shoulder.weight(1f))
            }
            FaceButtons(
                { pad.setButtons(Pad.FACE_ALL, it) },
                haptic,
                Modifier
                    .size(170.dp)
                    .align(Alignment.End),
            )
            Row(Modifier.weight(1f), verticalAlignment = Alignment.Bottom) {
                HoldPill("R3", { pad.setButton(Pad.RIGHT_STICK, it) }, haptic, Modifier.size(58.dp, 40.dp))
                Spacer(Modifier.width(10.dp))
                Stick(
                    "Right stick",
                    { x, y -> pad.setStick(false, x, y) },
                    Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                )
            }
        }
    }
}

@Composable
private fun ConnectionBadge(state: ConnectionState.Connected) {
    val rtt = state.rttMs
    val dot = when {
        rtt == null -> MaterialTheme.colorScheme.outline
        rtt < 15 -> Color(0xFF4CAF50)
        rtt < 40 -> Color(0xFFFFC107)
        else -> Color(0xFFF44336)
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(dot),
        )
        Spacer(Modifier.width(6.dp))
        Text(
            if (rtt == null) state.serverName else "%s · %.0f ms".format(state.serverName, rtt),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
