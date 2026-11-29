package dev.remotepad.ui.layout

import android.content.ClipData
import android.content.ClipboardManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.runtime.collectAsState
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.remotepad.AppViewModel
import dev.remotepad.Screen
import dev.remotepad.layout.Layout
import dev.remotepad.layout.LayoutJson
import dev.remotepad.layout.Templates
import dev.remotepad.layout.newId
import dev.remotepad.layout.usesGamepad

@Composable
fun LayoutsScreen(vm: AppViewModel) {
    BackHandler { vm.screen = Screen.Touchpad }
    val context = LocalContext.current
    val clipboard = remember { context.getSystemService(ClipboardManager::class.java) }
    var newMenu by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<Layout?>(null) }
    var deleting by remember { mutableStateOf<Layout?>(null) }
    var editingApps by remember { mutableStateOf<Layout?>(null) }
    val activeApp by vm.activeApp.collectAsState()
    var message by remember { mutableStateOf<String?>(null) }

    Column(
        Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton({ vm.screen = Screen.Touchpad }) { Text("← Touchpad") }
            Spacer(Modifier.weight(1f))
            TextButton({ vm.settingsOpen = true }) { Text("Settings") }
            TextButton({
                val text = clipboard?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()
                message = try {
                    requireNotNull(text) { "clipboard is empty" }
                    val layout = vm.addLayout(LayoutJson.decodeShared(text))
                    "Imported “${layout.name}”"
                } catch (e: Exception) {
                    "Couldn't import: the clipboard doesn't hold a RemotePad layout"
                }
            }) { Text("Import") }
            Box {
                Button({ newMenu = true }) { Text("+ New") }
                DropdownMenu(expanded = newMenu, onDismissRequest = { newMenu = false }) {
                    for ((label, make) in Templates.all) {
                        DropdownMenuItem(text = { Text(label) }, onClick = {
                            newMenu = false
                            val layout = vm.addLayout(make())
                            vm.editLayout(layout.id)
                        })
                    }
                }
            }
        }
        Text("Layouts", style = MaterialTheme.typography.headlineSmall)
        Text(
            "Screens of buttons, sticks and touchpads you arrange yourself. Open one to use it, " +
                "or edit it to move things around and change what each control does.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        message?.let { Text(it, color = MaterialTheme.colorScheme.primary) }

        LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            items(vm.layouts, key = { it.id }) { layout ->
                LayoutCard(
                    layout,
                    onOpen = { vm.openLayout(layout.id) },
                    onEdit = { vm.editLayout(layout.id) },
                    onRename = { renaming = layout },
                    onDuplicate = {
                        vm.addLayout(layout.copy(id = newId(), name = "${layout.name} (copy)", controls = layout.controls.map { it.copy(id = newId()) }))
                    },
                    onShare = {
                        clipboard?.setPrimaryClip(ClipData.newPlainText("RemotePad layout", LayoutJson.encode(layout)))
                        message = "Copied “${layout.name}” to the clipboard. Paste it anywhere to share; Import adds it back."
                    },
                    onDelete = { deleting = layout },
                    onApps = { editingApps = layout },
                    // Controls keep their place as fractions of the screen; rearrange them in the editor.
                    onFlip = { vm.saveLayout(layout.copy(portrait = !layout.portrait)) },
                )
            }
        }
    }

    renaming?.let { layout ->
        var name by remember(layout.id) { mutableStateOf(layout.name) }
        AlertDialog(
            onDismissRequest = { renaming = null },
            title = { Text("Rename layout") },
            text = { OutlinedTextField(name, { name = it }, singleLine = true) },
            confirmButton = {
                TextButton(
                    {
                        vm.saveLayout(layout.copy(name = name.trim().ifEmpty { layout.name }))
                        renaming = null
                    },
                ) { Text("Rename") }
            },
            dismissButton = { TextButton({ renaming = null }) { Text("Cancel") } },
        )
    }
    editingApps?.let { layout ->
        AppsDialog(
            layout = layout,
            activeApp = activeApp,
            onDismiss = { editingApps = null },
            onSave = { apps ->
                vm.setLayoutApps(layout.id, apps)
                editingApps = null
            },
        )
    }
    deleting?.let { layout ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete “${layout.name}”?") },
            text = { Text("This can't be undone. Share it to the clipboard first if you might want it back.") },
            confirmButton = {
                TextButton({ vm.deleteLayout(layout.id); deleting = null }) { Text("Delete") }
            },
            dismissButton = { TextButton({ deleting = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun LayoutCard(
    layout: Layout,
    onOpen: () -> Unit,
    onEdit: () -> Unit,
    onRename: () -> Unit,
    onDuplicate: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit,
    onApps: () -> Unit,
    onFlip: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    Card(onClick = onOpen, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(start = 16.dp, top = 12.dp, end = 8.dp, bottom = 4.dp)) {
            Text(layout.name, style = MaterialTheme.typography.titleMedium)
            Text(
                buildString {
                    append("${layout.controls.size} controls")
                    if (layout.portrait) append(" · vertical")
                    if (layout.usesGamepad()) append(" · uses a controller")
                    if (layout.apps.isNotEmpty()) append(" · opens for ${layout.apps.joinToString(", ")}")
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onOpen) { Text("Open") }
                TextButton(onEdit) { Text("Edit") }
                Spacer(Modifier.weight(1f))
                Box {
                    TextButton({ menu = true }) { Text("More") }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(text = { Text("Rename") }, onClick = { menu = false; onRename() })
                        DropdownMenuItem(text = { Text("Duplicate") }, onClick = { menu = false; onDuplicate() })
                        DropdownMenuItem(text = { Text("Auto-open for apps…") }, onClick = { menu = false; onApps() })
                        DropdownMenuItem(
                            text = { Text(if (layout.portrait) "Make horizontal" else "Make vertical") },
                            onClick = { menu = false; onFlip() },
                        )
                        DropdownMenuItem(text = { Text("Copy to clipboard (share)") }, onClick = { menu = false; onShare() })
                        DropdownMenuItem(text = { Text("Delete") }, onClick = { menu = false; onDelete() })
                    }
                }
            }
        }
    }
}

/** Which PC apps open this layout by themselves. */
@Composable
private fun AppsDialog(layout: Layout, activeApp: String?, onDismiss: () -> Unit, onSave: (List<String>) -> Unit) {
    var apps by remember(layout.id) { mutableStateOf(layout.apps) }
    var typed by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Open “${layout.name}” for") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "When an app whose name contains one of these comes to the front on the PC, this layout " +
                        "opens. Needs “Switch layouts by app” in Settings → General.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (activeApp != null) {
                    OutlinedButton({ if (activeApp !in apps) apps = apps + activeApp }) { Text("Add “$activeApp” (in front now)") }
                } else {
                    Text("Connect to see which app is in front on the PC.", style = MaterialTheme.typography.bodySmall)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(typed, { typed = it }, label = { Text("App name") }, singleLine = true, modifier = Modifier.weight(1f))
                    TextButton({
                        if (typed.isNotBlank()) apps = apps + typed.trim()
                        typed = ""
                    }) { Text("Add") }
                }
                for (app in apps) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(app, Modifier.weight(1f))
                        TextButton({ apps = apps - app }) { Text("Remove") }
                    }
                }
            }
        },
        confirmButton = { TextButton({ onSave(apps) }) { Text("Save") } },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
    )
}
