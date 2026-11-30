package dev.remotepad.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.remotepad.AppViewModel
import dev.remotepad.layout.KeyNames
import dev.remotepad.layout.KeyUse
import dev.remotepad.layout.keyUses
import dev.remotepad.layout.namedBindings
import dev.remotepad.ui.layout.KeyComboPicker
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import dev.remotepad.protocol.Protocol
import dev.remotepad.touchpad.TouchpadSettings
import dev.remotepad.ui.layout.KeyPicker

@Composable
fun SettingsScreen(vm: AppViewModel) {
    BackHandler { vm.settingsOpen = false }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val tabs = listOf("Touchpad", "Keybinds", "General")

    Column(
        Modifier
            .fillMaxSize()
            .safeDrawingPadding(),
    ) {
        Row(Modifier.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton({ vm.settingsOpen = false }) { Text("← Back") }
            Text("Settings", style = MaterialTheme.typography.titleLarge)
        }
        PrimaryTabRow(selectedTabIndex = tab) {
            tabs.forEachIndexed { i, name -> Tab(selected = tab == i, onClick = { tab = i }, text = { Text(name) }) }
        }
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            Box(Modifier.widthIn(max = 640.dp).fillMaxSize()) {
                when (tab) {
                    0 -> TouchpadTab(vm.settings, vm::updateSettings)
                    1 -> KeybindsTab(vm)
                    else -> GeneralTab(vm)
                }
            }
        }
    }
}

@Composable
private fun TouchpadTab(s: TouchpadSettings, onChange: (TouchpadSettings) -> Unit) {
    Column(
        Modifier
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SliderRow("Pointer speed", s.sensitivity, 0.3f..3f) { onChange(s.copy(sensitivity = it)) }
        SliderRow("Acceleration", s.acceleration, 0f..2f) { onChange(s.copy(acceleration = it)) }
        SliderRow("Scroll speed", s.scrollSpeed, 0.3f..3f) { onChange(s.copy(scrollSpeed = it)) }
        SwitchRow("Natural scrolling", "Content follows your fingers", s.naturalScroll) { onChange(s.copy(naturalScroll = it)) }
        SwitchRow("Scroll strip", "A strip beside the touchpad: drag it with one finger to scroll", s.scrollStrip) { onChange(s.copy(scrollStrip = it)) }
        Text(
            "These apply to the touchpad screen and to touchpad areas in layouts.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun GeneralTab(vm: AppViewModel) {
    Column(
        Modifier
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SwitchRow("Connect automatically", "When the last-used PC is found on the network", vm.autoConnect, vm::changeAutoConnect)
        SwitchRow("Vibration", "Lets layout controls vibrate (each control sets its own strength)", vm.vibrationEnabled, vm::changeVibration)
        SwitchRow(
            "Low-latency touch",
            "Send touches as soon as the screen reports them, not once per frame (up to a frame quicker, a little more battery)",
            vm.lowLatencyTouch,
            vm::changeLowLatencyTouch,
        )
        SwitchRow("Rumble from games", "When a game vibrates the controller, the phone vibrates", vm.rumbleEnabled, vm::changeRumble)
        SwitchRow(
            "Switch layouts by app",
            "Open a layout when its app comes to the front on the PC (set apps per layout under Layouts → More)",
            vm.autoLayouts,
            vm::changeAutoLayouts,
        )
        HorizontalDivider()
        Text(
            "RemotePad · protocol ${Protocol.VERSION}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** Keybinds: by action name, or by key. */
@Composable
private fun KeybindsTab(vm: AppViewModel) {
    var byAction by rememberSaveable { mutableStateOf(true) }
    Column {
        SingleChoiceSegmentedButtonRow(Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp).fillMaxWidth()) {
            SegmentedButton(selected = byAction, onClick = { byAction = true }, shape = SegmentedButtonDefaults.itemShape(0, 2)) { Text("By action") }
            SegmentedButton(selected = !byAction, onClick = { byAction = false }, shape = SegmentedButtonDefaults.itemShape(1, 2)) { Text("By key") }
        }
        if (byAction) ActionBinds(vm) else KeyBinds(vm)
    }
}

/** Named buttons and stick zones; changing one changes every control with that name. */
@Composable
private fun ActionBinds(vm: AppViewModel) {
    val named = namedBindings(vm.layouts)
    var editing by remember { mutableStateOf<String?>(null) }
    Column(Modifier.padding(horizontal = 16.dp)) {
        Text(
            "Actions you named in the layout editor (Action tab, or a stick zone's Key tab). Everything " +
                "with the same name changes together.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(vertical = 12.dp),
        )
        if (named.isEmpty()) {
            Text("No named actions yet. Give a button or stick zone an action name, e.g. Jump.")
            return@Column
        }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(named.entries.toList(), key = { it.key }) { (name, bindings) ->
                val combos = bindings.map { it.usages }.distinct()
                Card(Modifier.fillMaxWidth().clickable { editing = name }) {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(name, style = MaterialTheme.typography.titleMedium)
                            Text(
                                bindings.map { it.layoutName }.distinct().joinToString(", "),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        KeyCap(if (combos.size == 1) KeyNames.comboLabel(combos[0]).ifEmpty { "–" } else "mixed")
                        TextButton({ editing = name }) { Text("Change") }
                    }
                }
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }
    editing?.let { name ->
        val bindings = named[name].orEmpty()
        RebindDialog(
            name = name,
            current = bindings.map { it.usages }.distinct().singleOrNull().orEmpty(),
            layouts = bindings.map { it.layoutId to it.layoutName }.distinct(),
            onDismiss = { editing = null },
            onApply = { usages, ids ->
                vm.rebind(name, usages, ids)
                editing = null
            },
        )
    }
}

@Composable
private fun RebindDialog(
    name: String,
    current: List<Int>,
    layouts: List<Pair<String, String>>,
    onDismiss: () -> Unit,
    onApply: (List<Int>, Set<String>) -> Unit,
) {
    var usages by remember { mutableStateOf(current) }
    var chosen by remember { mutableStateOf(layouts.map { it.first }.toSet()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Keys for “$name”") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                KeyComboPicker(usages) { usages = it }
                HorizontalDivider()
                Text("In these layouts", style = MaterialTheme.typography.labelLarge)
                for ((id, layoutName) in layouts) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = id in chosen, onCheckedChange = { on -> chosen = if (on) chosen + id else chosen - id })
                        Text(layoutName)
                    }
                }
            }
        },
        confirmButton = {
            TextButton({ onApply(usages, chosen) }, enabled = usages.isNotEmpty() && chosen.isNotEmpty()) { Text("Apply") }
        },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
    )
}

/** Every key the layouts send; change one to change it everywhere it's used. */
@Composable
private fun KeyBinds(vm: AppViewModel) {
    val uses = keyUses(vm.layouts)
    var remapping by remember { mutableStateOf<Int?>(null) }

    Column(Modifier.padding(horizontal = 16.dp)) {
        Text(
            "Keys your layouts press. Change one here to change it in every layout that uses it, or just " +
                "the ones you pick.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(vertical = 12.dp),
        )
        if (uses.isEmpty()) {
            Text("No layout uses keyboard keys yet.")
            return@Column
        }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(uses.entries.sortedBy { KeyNames.label(it.key) }.toList(), key = { it.key }) { (usage, list) ->
                Card(Modifier.fillMaxWidth().clickable { remapping = usage }) {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        KeyCap(KeyNames.label(usage))
                        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                            for ((layout, inLayout) in list.groupBy { it.layoutName }) {
                                Text(
                                    "$layout: " + inLayout.joinToString(", ") { it.where },
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        }
                        TextButton({ remapping = usage }) { Text("Change") }
                    }
                }
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }

    remapping?.let { from ->
        RemapDialog(
            from = from,
            uses = uses[from].orEmpty(),
            allUses = uses,
            onDismiss = { remapping = null },
            onApply = { to, layoutIds ->
                vm.remapKey(from, to, layoutIds)
                remapping = null
            },
        )
    }
}

@Composable
private fun KeyCap(label: String) {
    Surface(shape = RoundedCornerShape(8.dp), color = MaterialTheme.colorScheme.secondaryContainer) {
        Text(
            label,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
        )
    }
}

@Composable
private fun RemapDialog(
    from: Int,
    uses: List<KeyUse>,
    allUses: Map<Int, List<KeyUse>>,
    onDismiss: () -> Unit,
    onApply: (to: Int, layoutIds: Set<String>) -> Unit,
) {
    var to by remember { mutableStateOf<Int?>(null) }
    val layouts = uses.distinctBy { it.layoutId }
    var chosen by remember { mutableStateOf(layouts.map { it.layoutId }.toSet()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Replace ${KeyNames.label(from)}") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("New key: " + (to?.let { KeyNames.label(it) } ?: "pick one"), style = MaterialTheme.typography.bodyLarge)
                KeyPicker(to) { to = it }
                val alsoUsed = to?.let { allUses[it] }?.map { "${it.layoutName}: ${it.where}" }
                if (!alsoUsed.isNullOrEmpty() && to != from) {
                    Text(
                        "${KeyNames.label(to!!)} is already used by " + alsoUsed.take(3).joinToString("; ") +
                            if (alsoUsed.size > 3) "…" else "",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.tertiary,
                    )
                }
                HorizontalDivider()
                Text("In these layouts", style = MaterialTheme.typography.labelLarge)
                for (l in layouts) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(
                            checked = l.layoutId in chosen,
                            onCheckedChange = { on -> chosen = if (on) chosen + l.layoutId else chosen - l.layoutId },
                        )
                        Text(l.layoutName)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                { to?.let { onApply(it, chosen) } },
                enabled = to != null && to != from && chosen.isNotEmpty(),
            ) { Text("Replace") }
        },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun SwitchRow(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun SliderRow(label: String, value: Float, range: ClosedFloatingPointRange<Float>, onChange: (Float) -> Unit) {
    Column {
        Row {
            Text(label, Modifier.weight(1f))
            Text("%.1f×".format(value), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Slider(value = value, onValueChange = onChange, valueRange = range)
    }
}
