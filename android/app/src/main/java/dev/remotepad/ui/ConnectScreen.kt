package dev.remotepad.ui

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import dev.remotepad.AppViewModel
import dev.remotepad.net.ConnectionState
import dev.remotepad.net.FoundServer
import dev.remotepad.net.PairedServer
import dev.remotepad.net.PairingLink
import dev.remotepad.protocol.Crypto
import dev.remotepad.touchpad.TouchpadSettings

@Composable
fun ConnectScreen(vm: AppViewModel, state: ConnectionState) {
    val context = LocalContext.current
    val connecting = state is ConnectionState.Connecting
    val error = (state as? ConnectionState.Disconnected)?.error
    var codeDialogHost by remember { mutableStateOf<String?>(null) }
    var permissionAsked by remember { mutableStateOf(false) }

    // Permission can change in Settings while we're away.
    LifecycleResumeEffect(Unit) {
        vm.refreshLocalNetworkPermission()
        onPauseOrDispose {}
    }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        permissionAsked = true
        vm.refreshLocalNetworkPermission()
    }

    fun scanQr() {
        val options = GmsBarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build()
        GmsBarcodeScanning.getClient(context, options).startScan()
            .addOnSuccessListener { barcode ->
                val link = barcode.rawValue?.let(PairingLink::parse)
                if (link == null) vm.message = "That QR code isn't a RemotePad pairing code."
                else vm.pair(link)
            }
            .addOnFailureListener { e ->
                vm.message = "Couldn't open the scanner (${e.message}). Use Enter code instead."
            }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(Modifier.widthIn(max = 520.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("RemotePad", style = MaterialTheme.typography.headlineMedium)

            if (!vm.localNetworkAllowed) {
                Card {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Allow local network access", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "RemotePad needs it to find your PC and connect to it. It only talks to " +
                                "devices on your Wi-Fi or hotspot.",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button({ permissionLauncher.launch(Manifest.permission.ACCESS_LOCAL_NETWORK) }) { Text("Allow") }
                            if (permissionAsked) {
                                // After two refusals Android stops asking; only Settings can change it.
                                OutlinedButton({
                                    context.startActivity(
                                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)),
                                    )
                                }) { Text("Open settings") }
                            }
                        }
                    }
                }
            }

            Text("Your PCs", style = MaterialTheme.typography.titleMedium)
            if (vm.servers.isEmpty()) {
                Text(
                    "No PC paired yet. Start remotepad-server on your PC: it shows a QR code. " +
                        "Then tap Scan QR code below.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            for (server in vm.servers) {
                ServerCard(
                    server = server,
                    seen = vm.found[server.serverId],
                    enabled = !connecting && vm.localNetworkAllowed,
                    onConnect = { vm.connectTo(server) },
                    onForget = { vm.forget(server) },
                )
            }

            // PCs answering on the network that this phone hasn't paired with.
            val unpaired = vm.found.values.filter { f -> vm.servers.none { it.serverId == f.serverId } }
            for (f in unpaired.sortedBy { it.name }) {
                OutlinedCard(Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(f.name, style = MaterialTheme.typography.titleSmall)
                            Text(
                                "On the network at ${f.host} · not paired",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        TextButton({ codeDialogHost = hostPort(f) }) { Text("Pair") }
                    }
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(::scanQr, enabled = !connecting && vm.localNetworkAllowed) { Text("Scan QR code") }
                OutlinedButton({ codeDialogHost = "" }, enabled = !connecting && vm.localNetworkAllowed) { Text("Enter code") }
                if (connecting) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 3.dp)
            }
            (vm.message ?: error)?.let { Text(it, color = MaterialTheme.colorScheme.error) }

            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Connect automatically")
                    Text(
                        "When the last-used PC is found on the network",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(checked = vm.autoConnect, onCheckedChange = vm::changeAutoConnect)
            }

            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            TouchpadSettingsEditor(vm.settings, vm::updateSettings)
            Spacer(Modifier.height(24.dp))
        }
    }

    codeDialogHost?.let { initialHost ->
        CodeDialog(
            initialHost = initialHost,
            onDismiss = { codeDialogHost = null },
            onPair = { host, code ->
                codeDialogHost = null
                vm.pairManually(host, code)
            },
        )
    }
}

private fun hostPort(f: FoundServer) = if (f.port == dev.remotepad.protocol.Protocol.DEFAULT_PORT) f.host else "${f.host}:${f.port}"

@Composable
private fun ServerCard(
    server: PairedServer,
    seen: FoundServer?,
    enabled: Boolean,
    onConnect: () -> Unit,
    onForget: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    var confirmForget by remember { mutableStateOf(false) }
    Card(Modifier.fillMaxWidth()) {
        Row(Modifier.padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(10.dp)
                    .clip(CircleShape)
                    .background(if (seen != null) Color(0xFF4CAF50) else MaterialTheme.colorScheme.outline),
            )
            Spacer(Modifier.size(12.dp))
            Column(Modifier.weight(1f)) {
                Text(server.name, style = MaterialTheme.typography.titleMedium)
                Text(
                    when {
                        seen != null -> "On the network at ${seen.host}"
                        server.hosts.isNotEmpty() -> "Looking for it… (last at ${server.hosts.first()})"
                        else -> "Looking for it…"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Button(onConnect, enabled = enabled) { Text("Connect") }
            Box {
                TextButton({ menu = true }) { Text("⋮") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text("Forget this PC") }, onClick = { menu = false; confirmForget = true })
                }
            }
        }
    }
    if (confirmForget) {
        AlertDialog(
            onDismissRequest = { confirmForget = false },
            title = { Text("Forget “${server.name}”?") },
            text = {
                Text(
                    "You'll need to pair again to use it. To also remove this phone from the PC, run " +
                        "remotepad-server devices and remotepad-server unpair there.",
                )
            },
            confirmButton = { TextButton({ confirmForget = false; onForget() }) { Text("Forget") } },
            dismissButton = { TextButton({ confirmForget = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun CodeDialog(initialHost: String, onDismiss: () -> Unit, onPair: (String, String) -> Unit) {
    var host by remember { mutableStateOf(initialHost) }
    var code by remember { mutableStateOf("") }
    val valid = Crypto.normalizePairingCode(code) != null && host.isNotBlank()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Pair with a code") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Type what the PC shows under the QR code.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = host,
                    onValueChange = { host = it.trim() },
                    label = { Text("PC address") },
                    placeholder = { Text("192.168.1.23") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                )
                OutlinedTextField(
                    value = code,
                    onValueChange = { code = it.uppercase().take(19) },
                    label = { Text("Pairing code") },
                    placeholder = { Text("XXXX-XXXX-XXXX-XXXX") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Ascii,
                        capitalization = KeyboardCapitalization.Characters,
                        autoCorrectEnabled = false,
                    ),
                )
            }
        },
        confirmButton = { TextButton({ onPair(host, code) }, enabled = valid) { Text("Pair") } },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
    )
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
