package dev.remotepad.ui.layout

import android.view.HapticFeedbackConstants
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.remotepad.AppViewModel
import dev.remotepad.Screen
import dev.remotepad.layout.Layout
import dev.remotepad.layout.usesGamepad
import dev.remotepad.net.ConnectionState
import dev.remotepad.ui.ConnectionBadge
import dev.remotepad.ui.LandscapeFullscreen

/** Height of the bar above a layout's control area (player and editor). */
val LAYOUT_BAR_HEIGHT = 36.dp
val BAR_BUTTON_PADDING = PaddingValues(horizontal = 10.dp)

@Composable
fun LayoutPlayerScreen(vm: AppViewModel, layout: Layout, state: ConnectionState.Connected) {
    LandscapeFullscreen()
    BackHandler { vm.screen = Screen.Layouts }
    val view = LocalView.current
    val haptic: () -> Unit = { view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY) }

    // Only layouts with controller parts plug a controller into the PC.
    if (layout.usesGamepad()) {
        LaunchedEffect(layout.id) { vm.gamepad.run() }
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier
                .fillMaxWidth()
                .height(LAYOUT_BAR_HEIGHT)
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                layout.name,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            ConnectionBadge(state)
            Spacer(Modifier.weight(1f))
            TextButton({ vm.editLayout(layout.id) }, contentPadding = BAR_BUTTON_PADDING) { Text("Edit") }
            TextButton({ vm.screen = Screen.Layouts }, contentPadding = BAR_BUTTON_PADDING) { Text("Layouts") }
            TextButton({ vm.screen = Screen.Touchpad }, contentPadding = BAR_BUTTON_PADDING) { Text("Touchpad") }
            Spacer(Modifier.width(4.dp))
        }
        BoxWithConstraints(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(start = 12.dp, end = 12.dp, bottom = 10.dp),
        ) {
            if (layout.controls.isEmpty()) {
                Text(
                    "This layout is empty. Tap Edit to add controls.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.align(Alignment.Center),
                )
            }
            for (c in layout.controls) {
                key(c.id) {
                    AtControl(c) { ControlBody(c, vm.controlSink, vm.settings, haptic) }
                }
            }
        }
    }
}
