package dev.remotepad.ui.layout

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.SecondaryScrollableTabRow
import androidx.compose.material3.SecondaryTabRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.remotepad.layout.ButtonAction
import dev.remotepad.layout.Control
import dev.remotepad.layout.ControlType
import dev.remotepad.layout.DPadMode
import dev.remotepad.layout.DirKeys
import dev.remotepad.layout.GyroActivation
import dev.remotepad.layout.GyroTarget
import dev.remotepad.layout.KeyNames
import dev.remotepad.layout.LockPoint
import dev.remotepad.layout.PAD_NAMES
import dev.remotepad.layout.PullDirection
import dev.remotepad.layout.TriggerMode
import dev.remotepad.layout.StickMode
import dev.remotepad.layout.StickPresets
import dev.remotepad.layout.StickZone
import dev.remotepad.layout.Vibration
import dev.remotepad.layout.angleDiff
import dev.remotepad.layout.angleOf
import dev.remotepad.layout.displayLabel
import dev.remotepad.layout.dpadDirKeys
import dev.remotepad.layout.position
import dev.remotepad.protocol.Keys
import dev.remotepad.protocol.MouseButton
import dev.remotepad.protocol.Pad
import kotlin.math.hypot
import kotlin.math.roundToInt

/** A category in a control's settings. */
private enum class Tab(val label: String) {
    Action("Action"), Mode("Mode"), DPadKeys("Keys"), Zones("Zones"), Locks("Lock points"),
    Trigger("Trigger"), Gyro("Gyro"), Scroll("Scroll"), Feel("Feel"), Look("Look"), About("About"),
}

private fun tabsFor(c: Control): List<Tab> = when (c.type) {
    ControlType.Button -> listOf(Tab.Action, Tab.Feel, Tab.Look)
    ControlType.Stick -> listOfNotNull(Tab.Mode, Tab.Zones.takeIf { c.stick == StickMode.Custom }, Tab.Locks, Tab.Feel, Tab.Look)
    ControlType.DPad -> listOfNotNull(Tab.Mode, Tab.DPadKeys.takeIf { c.dpad == DPadMode.Custom }, Tab.Feel, Tab.Look)
    ControlType.Trigger -> listOf(Tab.Trigger, Tab.Feel, Tab.Look)
    ControlType.Touchpad -> listOf(Tab.About, Tab.Feel, Tab.Look)
    ControlType.Gyro -> listOf(Tab.Gyro, Tab.Feel, Tab.Look)
    ControlType.Scroll -> listOf(Tab.Scroll, Tab.Feel, Tab.Look)
}

internal fun typeName(t: ControlType) = when (t) {
    ControlType.Button -> "Button"
    ControlType.Stick -> "Stick"
    ControlType.DPad -> "D-pad"
    ControlType.Touchpad -> "Touchpad area"
    ControlType.Trigger -> "Analog trigger"
    ControlType.Gyro -> "Gyro aim"
    ControlType.Scroll -> "Scroll strip"
}

/**
 * A control's settings: categories on the left, the chosen category on the
 * right. Lists (zones, lock points, D-pad keys) get their own side list.
 * [preview] plays a vibration level (for "Try it").
 */
@Composable
fun PropertiesPanel(
    c: Control,
    onChange: (Control) -> Unit,
    onClose: () -> Unit,
    onDelete: () -> Unit,
    preview: Vibrate,
    modifier: Modifier = Modifier,
    /** Upright layouts: a panel across the bottom instead of down the side. */
    portrait: Boolean = false,
) {
    val tabs = tabsFor(c)
    var tab by remember(c.id) { mutableStateOf(tabs.first()) }
    val current = if (tab in tabs) tab else tabs.first()

    Surface(
        if (portrait) {
            modifier.fillMaxWidth().fillMaxHeight(0.62f)
        } else {
            modifier.fillMaxHeight().fillMaxWidth(0.68f).widthIn(max = 640.dp)
        },
        shape = RoundedCornerShape(16.dp),
        tonalElevation = 6.dp,
        shadowElevation = 8.dp,
    ) {
        Column {
            Row(Modifier.padding(start = 16.dp, end = 4.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    typeName(c.type) + c.displayLabel().takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty(),
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onDelete) { Text("Delete") }
                TextButton(onClose) { Text("Close") }
            }
            HorizontalDivider()
            Row(Modifier.fillMaxSize()) {
                SideList(
                    items = tabs.map { it.label },
                    selected = tabs.indexOf(current),
                    onSelect = { tab = tabs[it] },
                    modifier = Modifier.width(100.dp),
                )
                VerticalDivider()
                Box(Modifier.weight(1f).fillMaxHeight()) {
                    when (current) {
                        Tab.Action -> Scrolling { ButtonActionTab(c, onChange) }
                        Tab.Mode -> Scrolling { if (c.type == ControlType.Stick) StickModeTab(c, onChange) else DPadModeTab(c, onChange) }
                        Tab.DPadKeys -> DPadKeysTab(c, onChange)
                        Tab.Zones -> ZonesTab(c, onChange)
                        Tab.Locks -> LocksTab(c, onChange)
                        Tab.Trigger -> Scrolling { TriggerTab(c, onChange) }
                        Tab.Gyro -> Scrolling { GyroTab(c, onChange) }
                        Tab.Scroll -> Scrolling { ScrollTab(c, onChange) }
                        Tab.Feel -> Scrolling { FeelTab(c, onChange, preview) }
                        Tab.Look -> Scrolling { LookTab(c, onChange) }
                        Tab.About -> Scrolling {
                            Text(
                                "Works like the main touchpad: drag to move the mouse, tap to click, two fingers to " +
                                    "scroll. Its speed comes from Settings → Touchpad.",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Scrolling(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        content = content,
    )
}

/** A vertical list of choices, the chosen one highlighted; optionally an add button. */
@Composable
private fun SideList(
    items: List<String>,
    selected: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    addLabel: String? = null,
    onAdd: () -> Unit = {},
) {
    Column(
        modifier
            .fillMaxHeight()
            .verticalScroll(rememberScrollState())
            .padding(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        items.forEachIndexed { i, label ->
            val isSelected = i == selected
            Surface(
                onClick = { onSelect(i) },
                shape = RoundedCornerShape(10.dp),
                color = if (isSelected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface.copy(alpha = 0f),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    label,
                    color = if (isSelected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurface,
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
                )
            }
        }
        if (addLabel != null) {
            OutlinedButton(onAdd, contentPadding = PaddingValues(horizontal = 8.dp), modifier = Modifier.fillMaxWidth()) { Text(addLabel) }
        }
    }
}

@Composable
private fun Section(title: String) {
    Text(title, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
}

@Composable
private fun Hint(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> Chips(options: List<Pair<String, T>>, selected: T?, onSelect: (T) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for ((label, value) in options) {
            FilterChip(selected = value == selected, onClick = { onSelect(value) }, label = { Text(label) })
        }
    }
}

// --- Keys --------------------------------------------------------------------

/** One key, picked from tabs of key groups. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun KeyPicker(selected: Int?, onPick: (Int) -> Unit) {
    val groups = KeyNames.groups
    var group by remember { mutableIntStateOf(groups.indexOfFirst { g -> g.second.any { it.usage == selected } }.coerceAtLeast(0)) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SecondaryScrollableTabRow(selectedTabIndex = group, edgePadding = 0.dp) {
            groups.forEachIndexed { i, (name, _) ->
                Tab(selected = i == group, onClick = { group = i }, text = { Text(name, maxLines = 1) })
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            for (k in groups[group].second) {
                FilterChip(selected = k.usage == selected, onClick = { onPick(k.usage) }, label = { Text(k.label) })
            }
        }
    }
}

private val MOD_ORDER = listOf(Keys.LEFT_CTRL, Keys.LEFT_SHIFT, Keys.LEFT_ALT, Keys.LEFT_SUPER)

/** A key plus optional held modifiers. The last usage is the main key. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun KeyComboPicker(usages: List<Int>, onChange: (List<Int>) -> Unit) {
    val main = usages.lastOrNull()
    val mods = usages.dropLast(1)
    Text("Sends: " + if (usages.isEmpty()) "nothing yet" else KeyNames.comboLabel(usages), style = MaterialTheme.typography.bodyLarge)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Hold with", style = MaterialTheme.typography.labelMedium)
        for ((label, usage) in listOf("Ctrl" to Keys.LEFT_CTRL, "Shift" to Keys.LEFT_SHIFT, "Alt" to Keys.LEFT_ALT, "Win" to Keys.LEFT_SUPER)) {
            FilterChip(
                selected = usage in mods,
                onClick = {
                    val next = if (usage in mods) mods - usage else (mods + usage).sortedBy { MOD_ORDER.indexOf(it) }
                    onChange(next + listOfNotNull(main))
                },
                label = { Text(label) },
            )
        }
    }
    KeyPicker(main) { onChange(mods + it) }
}

// --- Button ------------------------------------------------------------------

private enum class ActionKind { Key, Mouse, Controller, Text, Keyboard }

@Composable
private fun ButtonActionTab(c: Control, onChange: (Control) -> Unit) {
    val kind = when (c.action) {
        is ButtonAction.Keys, ButtonAction.None -> ActionKind.Key
        is ButtonAction.Mouse -> ActionKind.Mouse
        is ButtonAction.Pad, is ButtonAction.Trigger -> ActionKind.Controller
        is ButtonAction.Text -> ActionKind.Text
        ButtonAction.OpenKeyboard -> ActionKind.Keyboard
    }
    Chips(
        listOf("Key" to ActionKind.Key, "Mouse" to ActionKind.Mouse, "Controller" to ActionKind.Controller,
            "Type text" to ActionKind.Text, "Phone keyboard" to ActionKind.Keyboard),
        kind,
    ) { k ->
        if (k != kind) onChange(
            c.copy(
                action = when (k) {
                    ActionKind.Key -> ButtonAction.Keys(listOf(Keys.SPACE))
                    ActionKind.Mouse -> ButtonAction.Mouse(MouseButton.Left.wire)
                    ActionKind.Controller -> ButtonAction.Pad(Pad.A)
                    ActionKind.Text -> ButtonAction.Text("")
                    ActionKind.Keyboard -> ButtonAction.OpenKeyboard
                },
            ),
        )
    }
    HorizontalDivider()
    when (val a = c.action) {
        is ButtonAction.Keys, ButtonAction.None -> {
            ActionNameField(c.name) { onChange(c.copy(name = it)) }
            KeyComboPicker((a as? ButtonAction.Keys)?.usages.orEmpty()) { onChange(c.copy(action = ButtonAction.Keys(it))) }
        }
        is ButtonAction.Mouse ->
            Chips(MouseButton.entries.map { it.name to it.wire }, a.button) { onChange(c.copy(action = ButtonAction.Mouse(it))) }
        is ButtonAction.Pad, is ButtonAction.Trigger -> {
            val current: Any = if (a is ButtonAction.Trigger) (if (a.left) "LT" else "RT") else (a as ButtonAction.Pad).button
            val options: List<Pair<String, Any>> = PAD_NAMES.map { (bit, name) -> name to (bit as Any) } + listOf("LT" to "LT", "RT" to "RT")
            Chips(options, current) { v ->
                onChange(c.copy(action = when (v) {
                    "LT" -> ButtonAction.Trigger(left = true)
                    "RT" -> ButtonAction.Trigger(left = false)
                    else -> ButtonAction.Pad(v as Int)
                }))
            }
            Hint("LT / RT here are on-off. For a trigger you can press partly, add an Analog trigger control.")
        }
        is ButtonAction.Text -> {
            OutlinedTextField(
                value = a.text,
                onValueChange = { onChange(c.copy(action = ButtonAction.Text(it))) },
                label = { Text("Text to type") },
                modifier = Modifier.fillMaxWidth(),
            )
            Hint("Typed once per tap. End with a new line to press Enter too.")
        }
        ButtonAction.OpenKeyboard ->
            Hint("Tap to show or hide the phone keyboard; whatever you type goes to the PC. It covers the bottom of the layout while open.")
    }
    if (kind != ActionKind.Text && kind != ActionKind.Keyboard) {
        HorizontalDivider()
        Section("When touched")
        Chips(listOf("Hold" to false, "Toggle on / off" to true), c.toggle) { onChange(c.copy(toggle = it)) }
    }
}

// --- Stick ---------------------------------------------------------------------

@Composable
private fun StickModeTab(c: Control, onChange: (Control) -> Unit) {
    Section("Does")
    Chips(
        listOf(
            "Controller left stick" to StickMode.LeftStick,
            "Controller right stick" to StickMode.RightStick,
            "Moves mouse" to StickMode.Mouse,
            "WASD keys" to StickMode.Wasd,
            "Arrow keys" to StickMode.Arrows,
            "Custom keys" to StickMode.Custom,
        ),
        c.stick,
    ) { mode ->
        val zones = if (mode == StickMode.Custom && c.zones.isEmpty()) StickPresets.wasd() else c.zones
        onChange(c.copy(stick = mode, zones = zones))
    }
    if (c.stick == StickMode.Custom) Hint("Set up the keys in the Zones tab.")
    if (c.stick == StickMode.Mouse) {
        Text("Mouse speed: %.1f×".format(c.speed))
        Slider(value = c.speed, onValueChange = { onChange(c.copy(speed = it)) }, valueRange = 0.3f..3f)
    }
    Section("Center")
    Chips(listOf("Follows your thumb" to true, "Fixed in the middle" to false), c.floating) { onChange(c.copy(floating = it)) }
    Hint("Fixed makes lock points easier to aim for.")
}

/** "↑ up (90°)" style name for an angle. */
private fun directionName(angle: Float): String {
    val names = listOf("→ right", "↗ up-right", "↑ up", "↖ up-left", "← left", "↙ down-left", "↓ down", "↘ down-right")
    val a = ((angle % 360f) + 360f) % 360f
    val nearest = ((a + 22.5f) / 45f).toInt() % 8
    return if (angleDiff(a, nearest * 45f) < 0.5f) names[nearest] else "${names[nearest]} (${a.roundToInt()}°)"
}

private fun arrowOf(angle: Float): String {
    val arrows = listOf("→", "↗", "↑", "↖", "←", "↙", "↓", "↘")
    return arrows[((((angle % 360f) + 360f) % 360f + 22.5f) / 45f).toInt() % 8]
}

private fun roundTo(v: Float, step: Float) = (v / step).roundToInt() * step

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ZonesTab(c: Control, onChange: (Control) -> Unit) {
    var selected by remember(c.id) { mutableIntStateOf(0) }
    var sub by remember(c.id) { mutableIntStateOf(0) } // 0 = key, 1 = area
    val zones = c.zones
    val i = selected.coerceIn(0, (zones.size - 1).coerceAtLeast(0))
    fun setZones(z: List<StickZone>) = onChange(c.copy(zones = z))

    Row(Modifier.fillMaxSize()) {
        SideList(
            items = zones.mapIndexed { n, z -> "${arrowOf(z.angle)} ${if (z.usages.isEmpty()) "–" else KeyNames.comboLabel(z.usages)}".let { "${n + 1}. $it" } },
            selected = i,
            onSelect = { selected = it },
            modifier = Modifier.width(118.dp),
            addLabel = "+ Zone",
            onAdd = {
                setZones(zones + StickZone(listOf(Keys.SPACE), angle = 90f, width = 90f))
                selected = zones.size
            },
        )
        VerticalDivider()
        Column(
            Modifier
                .weight(1f)
                .fillMaxHeight()
                .verticalScroll(rememberScrollState())
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Start from", style = MaterialTheme.typography.labelMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    for ((name, make) in StickPresets.all) {
                        FilterChip(selected = false, onClick = { setZones(make()); selected = 0 }, label = { Text(name) })
                    }
                }
            }
            if (zones.isEmpty()) {
                Hint("No zones yet. Pick a starting point above, or add a zone.")
                return@Column
            }
            val z = zones[i]
            fun set(nz: StickZone) = setZones(zones.toMutableList().also { it[i] = nz })
            SecondaryTabRow(selectedTabIndex = sub) {
                Tab(selected = sub == 0, onClick = { sub = 0 }, text = { Text("Key") })
                Tab(selected = sub == 1, onClick = { sub = 1 }, text = { Text("Area") })
            }
            if (sub == 0) {
                ActionNameField(z.name) { set(z.copy(name = it)) }
                KeyComboPicker(z.usages) { set(z.copy(usages = it)) }
            } else {
                BoxWithConstraints {
                    val narrow = maxWidth < 330.dp
                    val sliders: @Composable () -> Unit = {
                        Text("Direction: ${directionName(z.angle)}")
                        Slider(z.angle, { set(z.copy(angle = roundTo(it, 5f) % 360f)) }, valueRange = 0f..355f)
                        Text("Width: ${z.width.roundToInt()}°")
                        Slider(z.width, { set(z.copy(width = roundTo(it, 5f))) }, valueRange = 10f..360f)
                        Text("Push: ${(z.minDist * 100).roundToInt()}–${(z.maxDist * 100).roundToInt()}%")
                        RangeSlider(
                            value = z.minDist..z.maxDist,
                            onValueChange = { r ->
                                val lo = roundTo(r.start, 0.05f)
                                set(z.copy(minDist = lo, maxDist = roundTo(r.endInclusive, 0.05f).coerceAtLeast(lo + 0.05f)))
                            },
                            valueRange = 0f..1f,
                        )
                    }
                    if (narrow) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            ZonePreview(zones, c.locks, i, onSelect = { selected = it }, Modifier.size(130.dp).align(Alignment.CenterHorizontally))
                            sliders()
                        }
                    } else {
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            ZonePreview(zones, c.locks, i, onSelect = { selected = it }, Modifier.size(150.dp))
                            Column(Modifier.weight(1f)) { sliders() }
                        }
                    }
                }
                Hint("Where zones overlap, both zones' keys are held. Tap the circle to pick a zone.")
            }
            TextButton({
                setZones(zones.filterIndexed { j, _ -> j != i })
                selected = (i - 1).coerceAtLeast(0)
            }) { Text("Remove this zone") }
        }
    }
}

/** The stick's zones and lock points as a circle; tap to pick a zone. */
@Composable
private fun ZonePreview(
    zones: List<StickZone>,
    locks: List<LockPoint>,
    selected: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val measurer = rememberTextMeasurer()
    val colors = MaterialTheme.colorScheme
    val fill = colors.primary.copy(alpha = 0.22f)
    val pick = colors.tertiary.copy(alpha = 0.55f)
    val ring = colors.outline
    val lockColor = colors.tertiary
    val labelStyle = TextStyle(fontSize = 10.sp, color = colors.onSurface)
    val currentZones by rememberUpdatedState(zones)
    Canvas(
        modifier.pointerInput(Unit) {
            detectTapGestures { p ->
                val r = size.width / 2f * 0.92f
                val x = (p.x - size.width / 2f) / r
                val y = -(p.y - size.height / 2f) / r
                val d = hypot(x, y)
                val a = angleOf(x, y)
                val z = currentZones
                val hit = z.indices.filter {
                    d >= z[it].minDist && d <= z[it].maxDist && angleDiff(a, z[it].angle) <= z[it].width / 2f
                }.minByOrNull { angleDiff(a, z[it].angle) } ?: z.indices.minByOrNull { angleDiff(a, z[it].angle) }
                hit?.let(onSelect)
            }
        },
    ) {
        val r = size.width / 2f * 0.92f
        val center = Offset(size.width / 2f, size.height / 2f)
        drawCircle(ring, radius = r, center = center, style = Stroke(1.5.dp.toPx()))
        drawZones(zones, center, r, fill, measurer, labelStyle, highlight = selected, highlightColor = pick)
        for (lock in locks) {
            val (lx, ly) = lock.position()
            drawCircle(lockColor, radius = lock.radius * r, center = center + Offset(lx * r, -ly * r), style = Stroke(2.dp.toPx()))
        }
        drawCircle(ring, radius = 3.dp.toPx(), center = center)
    }
}

@Composable
private fun LocksTab(c: Control, onChange: (Control) -> Unit) {
    var selected by remember(c.id) { mutableIntStateOf(0) }
    val locks = c.locks
    val i = selected.coerceIn(0, (locks.size - 1).coerceAtLeast(0))
    fun setLocks(l: List<LockPoint>) = onChange(c.copy(locks = l))

    Row(Modifier.fillMaxSize()) {
        SideList(
            items = locks.mapIndexed { n, l -> "${n + 1}. ${arrowOf(l.angle)} ${(l.distance * 100).roundToInt()}%" },
            selected = i,
            onSelect = { selected = it },
            modifier = Modifier.width(118.dp),
            addLabel = "+ Lock",
            onAdd = {
                setLocks(locks + LockPoint(angle = 90f))
                selected = locks.size
            },
        )
        VerticalDivider()
        Column(
            Modifier
                .weight(1f)
                .fillMaxHeight()
                .verticalScroll(rememberScrollState())
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Hint(
                "While dragging, the stick snaps to a lock point when it gets close. Let go there and it stays " +
                    "(keys or stick held) until you touch it again. A lock straight up = auto-run.",
            )
            if (locks.isEmpty()) return@Column
            val l = locks[i]
            fun set(nl: LockPoint) = setLocks(locks.toMutableList().also { it[i] = nl })
            Text("Direction: ${directionName(l.angle)}")
            Slider(l.angle, { set(l.copy(angle = roundTo(it, 5f) % 360f)) }, valueRange = 0f..355f)
            Text("Distance: ${(l.distance * 100).roundToInt()}% push")
            Slider(l.distance, { set(l.copy(distance = roundTo(it, 0.05f))) }, valueRange = 0.3f..1f)
            Text("Snap area: ${(l.radius * 100).roundToInt()}%")
            Slider(l.radius, { set(l.copy(radius = roundTo(it, 0.05f))) }, valueRange = 0.05f..0.4f)
            TextButton({
                setLocks(locks.filterIndexed { j, _ -> j != i })
                selected = (i - 1).coerceAtLeast(0)
            }) { Text("Remove this lock point") }
        }
    }
}

// --- D-pad ---------------------------------------------------------------------

@Composable
private fun DPadModeTab(c: Control, onChange: (Control) -> Unit) {
    Section("Does")
    Chips(
        listOf("Controller D-pad" to DPadMode.Gamepad, "Arrow keys" to DPadMode.Arrows, "WASD keys" to DPadMode.Wasd, "Custom keys" to DPadMode.Custom),
        c.dpad,
    ) { mode ->
        // Custom starts from whatever keys it pressed before (or the arrows).
        val keys = if (mode == DPadMode.Custom && c.dpadKeys.size != 4) {
            (c.dpadDirKeys() ?: DirKeys.ARROWS).let { listOf(it.up, it.down, it.left, it.right) }
        } else {
            c.dpadKeys
        }
        onChange(c.copy(dpad = mode, dpadKeys = keys))
    }
    if (c.dpad == DPadMode.Custom) Hint("Pick the four keys in the Keys tab.")
}

@Composable
private fun DPadKeysTab(c: Control, onChange: (Control) -> Unit) {
    var selected by remember(c.id) { mutableIntStateOf(0) }
    val keys = c.dpadKeys.takeIf { it.size == 4 } ?: listOf(Keys.UP, Keys.DOWN, Keys.LEFT, Keys.RIGHT)
    val names = listOf("↑ Up", "↓ Down", "← Left", "→ Right")
    Row(Modifier.fillMaxSize()) {
        SideList(
            items = names.mapIndexed { n, label -> "$label: ${KeyNames.label(keys[n])}" },
            selected = selected,
            onSelect = { selected = it },
            modifier = Modifier.width(118.dp),
        )
        VerticalDivider()
        Column(
            Modifier
                .weight(1f)
                .fillMaxHeight()
                .verticalScroll(rememberScrollState())
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("${names[selected]} presses: ${KeyNames.label(keys[selected])}", style = MaterialTheme.typography.bodyLarge)
            KeyPicker(keys[selected]) { k ->
                onChange(c.copy(dpadKeys = keys.toMutableList().also { it[selected] = k }))
            }
        }
    }
}

// --- Trigger, feel, look ---------------------------------------------------------

@Composable
private fun TriggerTab(c: Control, onChange: (Control) -> Unit) {
    Section("Trigger")
    Chips(listOf("LT (left)" to true, "RT (right)" to false), c.leftTrigger) { onChange(c.copy(leftTrigger = it)) }
    Section("How it presses")
    Chips(listOf("Finger position" to TriggerMode.Position, "Hold to charge" to TriggerMode.Charge), c.triggerMode) {
        onChange(c.copy(triggerMode = it))
    }
    val charge = c.triggerMode == TriggerMode.Charge
    Section(if (charge) "Bar fills toward" else "Press harder by moving")
    Chips(
        listOf("↓ Down" to PullDirection.Down, "↑ Up" to PullDirection.Up, "→ Right" to PullDirection.Right, "← Left" to PullDirection.Left),
        c.pull,
    ) { onChange(c.copy(pull = it)) }
    if (!charge) {
        Hint(
            "Touch the bar: the further along it your finger is, the harder the trigger presses (0–100%). " +
                "The first few % count as released and the last few as fully pressed. Make it long for fine control.",
        )
        return
    }
    TimeSlider("Time to charge", c.chargeMs, "at once") { onChange(c.copy(chargeMs = it)) }
    TimeSlider("Wait before dropping", c.dropDelayMs, "none") { onChange(c.copy(dropDelayMs = it)) }
    TimeSlider("Time to drop", c.dropMs, "at once") { onChange(c.copy(dropMs = it)) }
    Hint(
        "Touch anywhere on the bar and hold: the trigger presses harder the longer you hold, reaching 100% after " +
            "the charge time. Let go and it stays where it got to for the wait time, then drops back to 0 over the " +
            "drop time (counted from 100%). Touch again before it's empty to charge on from there.",
    )
}

/** A 0–3 s duration in 50 ms steps; [zero] names 0. */
@Composable
private fun TimeSlider(title: String, ms: Int, zero: String, onChange: (Int) -> Unit) {
    Text("$title: " + when {
        ms == 0 -> zero
        ms < 1000 -> "$ms ms"
        else -> "%.2f s".format(ms / 1000f)
    })
    Slider(
        value = ms.toFloat(),
        onValueChange = { onChange((it / 50f).roundToInt() * 50) },
        valueRange = 0f..3000f,
    )
}

@Composable
private fun FeelTab(c: Control, onChange: (Control) -> Unit, preview: Vibrate) {
    Section("Vibration")
    Chips(
        listOf("Off" to Vibration.Off, "Light" to Vibration.Light, "Medium" to Vibration.Medium, "Strong" to Vibration.Strong),
        c.vibration,
    ) {
        onChange(c.copy(vibration = it))
        preview(it, c.vibrationMs, 1f)
    }
    if (c.vibration != Vibration.Off) {
        Text("Length: " + if (c.vibrationMs == 0) "short click" else "${c.vibrationMs} ms")
        Slider(
            value = c.vibrationMs.toFloat(),
            onValueChange = { v -> onChange(c.copy(vibrationMs = if (v < 15f) 0 else (v / 10f).roundToInt() * 10)) },
            onValueChangeFinished = { preview(c.vibration, c.vibrationMs, 1f) },
            valueRange = 0f..300f,
        )
    }
    Hint(
        when (c.type) {
            ControlType.Button -> "Vibrates when pressed."
            ControlType.Stick -> "Vibrates when a key goes down (key sticks), when touched (other sticks), and on snapping to a lock point."
            ControlType.DPad -> "Vibrates when the direction changes."
            ControlType.Trigger -> "Vibrates when touched, and again on reaching a full press."
            ControlType.Touchpad -> "Vibrates on taps (clicks)."
            ControlType.Gyro -> "Vibrates when you touch it."
            ControlType.Scroll -> "Ticks once per wheel notch as you drag, like a notched mouse wheel."
        },
    )
    if (c.type == ControlType.Button) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Also when released", Modifier.weight(1f))
            Switch(checked = c.vibrateOnRelease, onCheckedChange = { onChange(c.copy(vibrateOnRelease = it)) })
        }
    }
    if (c.type == ControlType.Trigger && c.vibration != Vibration.Off) {
        HorizontalDivider()
        Section("Pulses while pressing")
        Text(if (c.triggerSteps == 0) "Off" else "${c.triggerSteps} steps")
        Slider(
            value = c.triggerSteps.toFloat(),
            onValueChange = { onChange(c.copy(triggerSteps = it.roundToInt())) },
            valueRange = 0f..10f,
            steps = 9,
        )
        Hint("A pulse each time the trigger passes another step, stronger the harder it's pressed.")
    }
    OutlinedButton({ preview(c.vibration, c.vibrationMs, 1f) }, enabled = c.vibration != Vibration.Off) { Text("Try it") }
    Hint("Settings → General has a switch for all vibration.")
}

@Composable
private fun LookTab(c: Control, onChange: (Control) -> Unit) {
    OutlinedTextField(
        value = c.label,
        onValueChange = { onChange(c.copy(label = it)) },
        label = { Text("Label") },
        placeholder = { Text(c.copy(label = "").displayLabel().ifBlank { "(none)" }) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
    Hint("Leave empty to show what it does.")
    if (c.type == ControlType.Button) {
        Section("Shape")
        Chips(listOf("Rounded" to false, "Circle" to true), c.round) { onChange(c.copy(round = it)) }
    }
    if (c.type == ControlType.Stick || c.type == ControlType.Trigger) {
        Hint("Drag the corner handle in the editor to change its size.")
    }
}

/** Action name: what Settings → Keybinds lists this key under. */
@Composable
private fun ActionNameField(name: String, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = name,
        onValueChange = onChange,
        label = { Text("Action name (optional)") },
        placeholder = { Text("e.g. Jump, Reload") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
    Hint("Named keys are listed in Settings → Keybinds. Everything with the same name, in any layout, changes together.")
}

@Composable
private fun ScrollTab(c: Control, onChange: (Control) -> Unit) {
    Section("Scrolls")
    Chips(listOf("↕ Up and down" to false, "↔ Sideways" to true), c.scrollHorizontal) { onChange(c.copy(scrollHorizontal = it)) }
    Text("Speed: %.1f×".format(c.speed))
    Slider(value = c.speed, onValueChange = { onChange(c.copy(speed = (it * 10).roundToInt() / 10f)) }, valueRange = 0.3f..3f)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Keep scrolling after a flick")
            Hint("Like scrolling on the phone: flick and it glides to a stop. Touch the strip to stop it.")
        }
        Switch(checked = c.scrollFling, onCheckedChange = { onChange(c.copy(scrollFling = it)) })
    }
    Hint(
        "Drag along the strip with one finger to turn the mouse wheel. Direction and base speed come from " +
            "Settings → Touchpad (natural scrolling, scroll speed); the speed here multiplies it.",
    )
}

@Composable
private fun GyroTab(c: Control, onChange: (Control) -> Unit) {
    Section("Tilting the phone moves")
    Chips(
        listOf("Mouse" to GyroTarget.Mouse, "Controller right stick" to GyroTarget.RightStick, "Controller left stick" to GyroTarget.LeftStick),
        c.gyroTarget,
    ) { onChange(c.copy(gyroTarget = it)) }
    Section("On")
    Chips(
        listOf("While held" to GyroActivation.Hold, "Tap on / off" to GyroActivation.Toggle, "Always" to GyroActivation.Always),
        c.gyroActivation,
    ) { onChange(c.copy(gyroActivation = it)) }
    Text("Speed: %.1f×".format(c.gyroSpeed))
    Slider(value = c.gyroSpeed, onValueChange = { onChange(c.copy(gyroSpeed = it)) }, valueRange = 0.2f..4f)
    Section("Left / right comes from")
    Chips(listOf("Turning the phone" to false, "Tilting like a wheel" to true), c.gyroRoll) { onChange(c.copy(gyroRoll = it)) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Invert left / right", Modifier.weight(1f))
        Switch(checked = c.gyroInvertX, onCheckedChange = { onChange(c.copy(gyroInvertX = it)) })
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Invert up / down", Modifier.weight(1f))
        Switch(checked = c.gyroInvertY, onCheckedChange = { onChange(c.copy(gyroInvertY = it)) })
    }
    Hint(
        if (c.gyroTarget == GyroTarget.Mouse) "The mouse moves as you turn; stop turning and it stops."
        else "The stick leans further the faster you turn, and centers when you stop.",
    )
}
