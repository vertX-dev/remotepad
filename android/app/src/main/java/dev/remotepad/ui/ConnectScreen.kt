package dev.remotepad.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.OutlinedButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.remotepad.AppViewModel
import dev.remotepad.net.ConnectionState
import dev.remotepad.touchpad.TouchpadSettings

/** Android 17+ blocks local-network connections unless this runtime permission is granted. */
private fun needsLocalNetworkPermission(context: Context): Boolean =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.CINNAMON_BUN &&
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_LOCAL_NETWORK) !=
        PackageManager.PERMISSION_GRANTED

@Composable
fun ConnectScreen(vm: AppViewModel, state: ConnectionState) {
    val context = LocalContext.current
    val connecting = state is ConnectionState.Connecting
    var permissionDenied by remember { mutableStateOf(false) }
    val error = if (permissionDenied) null else (state as? ConnectionState.Disconnected)?.error

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        permissionDenied = !granted
        if (granted) vm.connect()
    }
    val connect = {
        permissionDenied = false
        if (needsLocalNetworkPermission(context)) {
            permissionLauncher.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
        } else {
            vm.connect()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(Modifier.widthIn(max = 480.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("RemotePad", style = MaterialTheme.typography.headlineMedium)
            Text(
                "Start remotepad-server on your PC, then enter the address and token it prints. " +
                    "The phone and PC must be on the same Wi-Fi.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            OutlinedTextField(
                value = vm.host,
                onValueChange = { vm.host = it },
                label = { Text("PC address") },
                placeholder = { Text("192.168.1.23") },
                singleLine = true,
                enabled = !connecting,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = vm.port,
                onValueChange = { vm.port = it.filter(Char::isDigit).take(5) },
                label = { Text("Port") },
                singleLine = true,
                enabled = !connecting,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Next),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = vm.token,
                onValueChange = { vm.token = it },
                label = { Text("Token") },
                singleLine = true,
                enabled = !connecting,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Ascii,
                    capitalization = KeyboardCapitalization.None,
                    autoCorrectEnabled = false,
                    imeAction = ImeAction.Done,
                ),
                modifier = Modifier.fillMaxWidth(),
            )

            Row(verticalAlignment = Alignment.CenterVertically) {
                Button(
                    onClick = connect,
                    enabled = !connecting && vm.host.isNotBlank() && vm.token.isNotBlank(),
                ) { Text(if (connecting) "Connecting…" else "Connect") }
                if (connecting) {
                    Spacer(Modifier.size(16.dp))
                    CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 3.dp)
                }
            }
            if (error != null) {
                Text(error, color = MaterialTheme.colorScheme.error)
            }
            if (permissionDenied) {
                Text(
                    "RemotePad needs the Nearby devices / local network permission to reach your PC.",
                    color = MaterialTheme.colorScheme.error,
                )
                // After "Don't allow" twice, Android stops showing the prompt;
                // the setting can only be changed from the app's settings page.
                OutlinedButton(onClick = {
                    context.startActivity(
                        Intent(
                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.fromParts("package", context.packageName, null),
                        ),
                    )
                }) { Text("Open app settings") }
            }

            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            TouchpadSettingsEditor(vm.settings, vm::updateSettings)
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun TouchpadSettingsEditor(s: TouchpadSettings, onChange: (TouchpadSettings) -> Unit) {
    Text("Touchpad", style = MaterialTheme.typography.titleMedium)
    SliderRow("Pointer speed", s.sensitivity, 0.3f..3f) { onChange(s.copy(sensitivity = it)) }
    SliderRow("Acceleration", s.acceleration, 0f..2f) { onChange(s.copy(acceleration = it)) }
    SliderRow("Scroll speed", s.scrollSpeed, 0.3f..3f) { onChange(s.copy(scrollSpeed = it)) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Natural scrolling")
            Text(
                "Content follows your fingers",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked = s.naturalScroll, onCheckedChange = { onChange(s.copy(naturalScroll = it)) })
    }
}

@Composable
private fun SliderRow(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit,
) {
    Column {
        Row {
            Text(label, Modifier.weight(1f))
            Text("%.1f×".format(value), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Slider(value = value, onValueChange = onChange, valueRange = range)
    }
}
