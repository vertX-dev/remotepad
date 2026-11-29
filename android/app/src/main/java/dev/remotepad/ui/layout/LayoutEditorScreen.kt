package dev.remotepad.ui.layout

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import kotlin.math.hypot
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import dev.remotepad.AppViewModel
import dev.remotepad.gamepad.trackPointer
import dev.remotepad.layout.ButtonAction
import dev.remotepad.layout.Control
import dev.remotepad.layout.ControlType
import dev.remotepad.layout.DPadMode
import dev.remotepad.layout.KeyNames
import dev.remotepad.layout.Layout
import dev.remotepad.layout.PAD_NAMES
import dev.remotepad.layout.LockPoint
import dev.remotepad.layout.StickMode
import dev.remotepad.layout.StickPresets
import dev.remotepad.layout.StickZone
import dev.remotepad.layout.angleDiff
import dev.remotepad.layout.angleOf
import dev.remotepad.layout.position
import dev.remotepad.layout.displayLabel
import dev.remotepad.layout.newId
import dev.remotepad.layout.snap
import dev.remotepad.protocol.Keys
import dev.remotepad.protocol.MouseButton
import dev.remotepad.ui.LandscapeFullscreen
import kotlin.math.roundToInt

private val GRID = 8.dp
private val MIN_CONTROL = 40.dp
private val HANDLE = 28.dp

@Composable
fun LayoutEditorScreen(vm: AppViewModel, original: Layout) {
    LandscapeFullscreen()
    var draft by remember(original.id) { mutableStateOf(original) }
    var selectedId by remember { mutableStateOf<String?>(null) }
    var showProps by remember { mutableStateOf(false) }
    var addMenu by remember { mutableStateOf(false) }
    var confirmDiscard by remember { mutableStateOf(false) }
    val selected = draft.controls.find { it.id == selectedId }

    fun update(c: Control) {
        draft = draft.copy(controls = draft.controls.map { if (it.id == c.id) c else it })
    }
    fun remove(id: String) {
        draft = draft.copy(controls = draft.controls.filterNot { it.id == id })
        selectedId = null
        showProps = false
    }
    fun add(c: Control) {
        draft = draft.copy(controls = draft.controls + c)
        selectedId = c.id
        showProps = true
    }
    fun done() {
        vm.saveLayout(draft)
        vm.openLayout(draft.id)
    }

    BackHandler {
        when {
            showProps -> showProps = false
            else -> done()
        }
    }

    Column(Modifier.fillMaxSize()) {
        // Toolbar.
        Row(
            Modifier
                .fillMaxWidth()
                .height(LAYOUT_BAR_HEIGHT)
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                "Editing: ${draft.name}",
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            Spacer(Modifier.weight(1f))
            Box {
                TextButton({ addMenu = true }, contentPadding = BAR_BUTTON_PADDING) { Text("+ Add") }
                DropdownMenu(expanded = addMenu, onDismissRequest = { addMenu = false }) {
                    for ((label, type) in listOf(
                        "Button" to ControlType.Button,
                        "Stick" to ControlType.Stick,
                        "D-pad" to ControlType.DPad,
                        "Touchpad area" to ControlType.Touchpad,
                    )) {
                        DropdownMenuItem(text = { Text(label) }, onClick = {
                            addMenu = false
                            add(newControl(type))
                        })
                    }
                }
            }
            TextButton({ showProps = true }, enabled = selected != null, contentPadding = BAR_BUTTON_PADDING) { Text("Settings") }
            TextButton(
                { selected?.let { add(it.copy(id = newId(), x = (it.x + 0.03f).coerceAtMost(1f - it.w), y = (it.y + 0.05f).coerceAtMost(1f - it.h))) } },
                enabled = selected != null,
                contentPadding = BAR_BUTTON_PADDING,
            ) { Text("Duplicate") }
            TextButton({ selected?.let { remove(it.id) } }, enabled = selected != null, contentPadding = BAR_BUTTON_PADDING) {
                Text("Delete")
            }
            TextButton({ if (draft == original) vm.openLayout(original.id) else confirmDiscard = true }, contentPadding = BAR_BUTTON_PADDING) {
                Text("Discard")
            }
            TextButton(::done, contentPadding = BAR_BUTTON_PADDING) { Text("Done") }
        }

        BoxWithConstraints(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(start = 12.dp, end = 12.dp, bottom = 10.dp),
        ) {
            val density = LocalDensity.current
            val w = constraints.maxWidth.toFloat()
            val h = constraints.maxHeight.toFloat()
            val stepX = with(density) { GRID.toPx() } / w
            val stepY = with(density) { GRID.toPx() } / h
            val minW = with(density) { MIN_CONTROL.toPx() } / w
            val minH = with(density) { MIN_CONTROL.toPx() } / h
            val gridColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
            val outline = MaterialTheme.colorScheme.outline
            val accent = MaterialTheme.colorScheme.tertiary

            // Background: dot grid; tapping it deselects.
            Canvas(
                Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) { detectTapGestures { selectedId = null; showProps = false } },
            ) {
                val step = GRID.toPx() * 4
                var x = 0f
                while (x <= size.width) {
                    var y = 0f
                    while (y <= size.height) {
                        drawCircle(gridColor, radius = 1.5f, center = Offset(x, y))
                        y += step
                    }
                    x += step
                }
            }

            for (c in draft.controls) {
                key(c.id) {
                    AtControl(c) {
                        ControlBody(c, NoopSink, vm.settings) {}
                        val isSelected = c.id == selectedId
                        // On top of the control, so the control itself never gets touches.
                        Box(
                            Modifier
                                .matchParentSize()
                                .border(
                                    if (isSelected) 3.dp else 1.dp,
                                    if (isSelected) accent else outline,
                                    if (c.round) CircleShape else RoundedCornerShape(14.dp),
                                )
                                .pointerInput(c.id, w, h) {
                                    awaitEachGesture {
                                        val down = awaitFirstDown(requireUnconsumed = false)
                                        down.consume()
                                        val wasSelected = selectedId == c.id
                                        selectedId = c.id
                                        val start = draft.controls.find { it.id == c.id } ?: return@awaitEachGesture
                                        var raw = Offset(start.x * w, start.y * h)
                                        var travel = 0f
                                        trackPointer(down.id) { change ->
                                            val d = change.positionChange()
                                            raw += d
                                            travel += d.getDistance()
                                            if (travel > viewConfiguration.touchSlop) {
                                                val cur = draft.controls.find { it.id == c.id } ?: return@trackPointer
                                                update(
                                                    cur.copy(
                                                        x = snap(raw.x / w, stepX).coerceIn(0f, 1f - cur.w),
                                                        y = snap(raw.y / h, stepY).coerceIn(0f, 1f - cur.h),
                                                    ),
                                                )
                                            }
                                        }
                                        // Tapping an already-selected control opens its settings.
                                        if (travel <= viewConfiguration.touchSlop && wasSelected) showProps = true
                                    }
                                },
                        )
                    }
                }
            }

            // Resize handle on the selected control's bottom-right corner.
            selected?.let { c ->
                val handlePx = with(density) { HANDLE.toPx() }
                Box(
                    Modifier
                        .offset {
                            IntOffset(
                                ((c.x + c.w) * w - handlePx / 2).roundToInt(),
                                ((c.y + c.h) * h - handlePx / 2).roundToInt(),
                            )
                        }
                        .size(HANDLE)
                        .clip(CircleShape)
                        .background(accent)
                        .pointerInput(c.id, w, h) {
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                down.consume()
                                val start = draft.controls.find { it.id == c.id } ?: return@awaitEachGesture
                                var raw = Offset(start.w * w, start.h * h)
                                trackPointer(down.id) { change ->
                                    raw += change.positionChange()
                                    val cur = draft.controls.find { it.id == c.id } ?: return@trackPointer
                                    update(
                                        cur.copy(
                                            w = snap(raw.x / w, stepX).coerceIn(minW, 1f - cur.x),
                                            h = snap(raw.y / h, stepY).coerceIn(minH, 1f - cur.y),
                                        ),
                                    )
                                }
                            }
                        },
                )
            }

            if (draft.controls.isEmpty()) {
                Text(
                    "Tap “+ Add” to place your first control.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.align(Alignment.Center),
                )
            }

            if (showProps && selected != null) {
                PropertiesPanel(
                    c = selected,
                    onChange = ::update,
                    onClose = { showProps = false },
                    onDelete = { remove(selected.id) },
                    modifier = Modifier.align(Alignment.CenterEnd),
                )
            }
        }
    }

    if (confirmDiscard) {
        AlertDialog(
            onDismissRequest = { confirmDiscard = false },
            title = { Text("Discard changes?") },
            text = { Text("Your edits to “${original.name}” will be lost.") },
            confirmButton = {
                TextButton({ confirmDiscard = false; vm.openLayout(original.id) }) { Text("Discard") }
            },
            dismissButton = { TextButton({ confirmDiscard = false }) { Text("Keep editing") } },
        )
    }
}

/** A sensible new control in the middle of the screen. */
private fun newControl(type: ControlType): Control = when (type) {
    ControlType.Button -> Control(
        type = type, x = 0.45f, y = 0.4f, w = 0.1f, h = 0.2f,
        action = ButtonAction.Keys(listOf(Keys.SPACE)),
    )
    ControlType.Stick -> Control(type = type, stick = StickMode.Wasd, x = 0.38f, y = 0.25f, w = 0.24f, h = 0.5f)
    ControlType.DPad -> Control(type = type, dpad = DPadMode.Arrows, x = 0.42f, y = 0.3f, w = 0.16f, h = 0.36f)
    ControlType.Touchpad -> Control(type = type, x = 0.3f, y = 0.25f, w = 0.4f, h = 0.5f)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PropertiesPanel(
    c: Control,
    onChange: (Control) -> Unit,
    onClose: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier
            .fillMaxHeight()
            .width(380.dp),
        shape = RoundedCornerShape(16.dp),
        tonalElevation = 6.dp,
        shadowElevation = 8.dp,
    ) {
        Column(
            Modifier
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    when (c.type) {
                        ControlType.Button -> "Button"
                        ControlType.Stick -> "Stick"
                        ControlType.DPad -> "D-pad"
                        ControlType.Touchpad -> "Touchpad area"
                    },
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClose) { Text("Close") }
            }
            OutlinedTextField(
                value = c.label,
                onValueChange = { onChange(c.copy(label = it)) },
                label = { Text("Label") },
                placeholder = { Text(c.copy(label = "").displayLabel().ifBlank { "(none)" }) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            when (c.type) {
                ControlType.Button -> ButtonSettings(c, onChange)
                ControlType.Stick -> {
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
                        // Start a custom stick from the WASD zones rather than empty.
                        val zones = if (mode == StickMode.Custom && c.zones.isEmpty()) StickPresets.wasd() else c.zones
                        onChange(c.copy(stick = mode, zones = zones))
                    }
                    if (c.stick == StickMode.Mouse) {
                        Text("Mouse speed: %.1f×".format(c.speed))
                        Slider(value = c.speed, onValueChange = { onChange(c.copy(speed = it)) }, valueRange = 0.3f..3f)
                    }
                    Section("Center")
                    Chips(listOf("Follows your thumb" to true, "Fixed in the middle" to false), c.floating) {
                        onChange(c.copy(floating = it))
                    }
                    if (c.stick == StickMode.Custom) ZoneEditor(c, onChange)
                    LockEditor(c, onChange)
                }
                ControlType.DPad -> {
                    Section("Does")
                    Chips(
                        listOf(
                            "Controller D-pad" to DPadMode.Gamepad,
                            "Arrow keys" to DPadMode.Arrows,
                            "WASD keys" to DPadMode.Wasd,
                        ),
                        c.dpad,
                    ) { onChange(c.copy(dpad = it)) }
                }
                ControlType.Touchpad -> Text(
                    "Works like the main touchpad: drag to move the mouse, tap to click, two fingers to scroll. " +
                        "Speed comes from the touchpad settings on the connect screen.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            HorizontalDivider()
            OutlinedButton(onDelete) { Text("Delete control") }
        }
    }
}

@Composable
private fun Section(title: String) {
    Text(title, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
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

private enum class ActionKind { Key, Mouse, Controller, Text, Keyboard }

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ButtonSettings(c: Control, onChange: (Control) -> Unit) {
    val kind = when (c.action) {
        is ButtonAction.Keys, ButtonAction.None -> ActionKind.Key
        is ButtonAction.Mouse -> ActionKind.Mouse
        is ButtonAction.Pad, is ButtonAction.Trigger -> ActionKind.Controller
        is ButtonAction.Text -> ActionKind.Text
        ButtonAction.OpenKeyboard -> ActionKind.Keyboard
    }
    Section("Does")
    Chips(
        listOf(
            "Key" to ActionKind.Key,
            "Mouse" to ActionKind.Mouse,
            "Controller" to ActionKind.Controller,
            "Type text" to ActionKind.Text,
            "Phone keyboard" to ActionKind.Keyboard,
        ),
        kind,
    ) { k ->
        if (k != kind) onChange(
            c.copy(
                action = when (k) {
                    ActionKind.Key -> ButtonAction.Keys(listOf(Keys.SPACE))
                    ActionKind.Mouse -> ButtonAction.Mouse(MouseButton.Left.wire)
                    ActionKind.Controller -> ButtonAction.Pad(dev.remotepad.protocol.Pad.A)
                    ActionKind.Text -> ButtonAction.Text("")
                    ActionKind.Keyboard -> ButtonAction.OpenKeyboard
                },
            ),
        )
    }

    when (val a = c.action) {
        is ButtonAction.Keys, ButtonAction.None -> {
            val usages = (a as? ButtonAction.Keys)?.usages.orEmpty()
            KeyComboPicker(usages) { onChange(c.copy(action = ButtonAction.Keys(it))) }
        }
        ButtonAction.OpenKeyboard -> Text(
            "Tap to show or hide the phone keyboard. Whatever you type goes to the PC. " +
                "The keyboard covers the bottom of the layout while it's open.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        is ButtonAction.Mouse -> {
            Chips(MouseButton.entries.map { it.name to it.wire }, a.button) { onChange(c.copy(action = ButtonAction.Mouse(it))) }
        }
        is ButtonAction.Pad, is ButtonAction.Trigger -> {
            val current: Any = if (a is ButtonAction.Trigger) (if (a.left) "LT" else "RT") else (a as ButtonAction.Pad).button
            val options: List<Pair<String, Any>> =
                PAD_NAMES.map { (bit, name) -> name to (bit as Any) } + listOf("LT" to "LT", "RT" to "RT")
            Chips(options, current) { v ->
                onChange(
                    c.copy(
                        action = when (v) {
                            "LT" -> ButtonAction.Trigger(left = true)
                            "RT" -> ButtonAction.Trigger(left = false)
                            else -> ButtonAction.Pad(v as Int)
                        },
                    ),
                )
            }
        }
        is ButtonAction.Text -> {
            OutlinedTextField(
                value = a.text,
                onValueChange = { onChange(c.copy(action = ButtonAction.Text(it))) },
                label = { Text("Text to type") },
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                "Typed once per tap. End with a new line to press Enter too.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    if (kind != ActionKind.Text && kind != ActionKind.Keyboard) {
        Section("When touched")
        Chips(listOf("Hold" to false, "Toggle on / off" to true), c.toggle) { onChange(c.copy(toggle = it)) }
    }
    Section("Shape")
    Chips(listOf("Rounded" to false, "Circle" to true), c.round) { onChange(c.copy(round = it)) }
}

private val MOD_ORDER = listOf(Keys.LEFT_CTRL, Keys.LEFT_SHIFT, Keys.LEFT_ALT, Keys.LEFT_SUPER)

/**
 * Picks a key, optionally with held modifiers. The last usage is the main
 * key; anything before it is a modifier held with it.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun KeyComboPicker(usages: List<Int>, onChange: (List<Int>) -> Unit) {
    val main = usages.lastOrNull()
    val mods = usages.dropLast(1)
    fun set(newMods: List<Int>, newMain: Int?) = onChange(newMods + listOfNotNull(newMain))
    Text(
        "Sends: " + if (usages.isEmpty()) "nothing yet" else KeyNames.comboLabel(usages),
        style = MaterialTheme.typography.bodyLarge,
    )
    Section("Hold with")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for ((label, usage) in listOf("Ctrl" to Keys.LEFT_CTRL, "Shift" to Keys.LEFT_SHIFT, "Alt" to Keys.LEFT_ALT, "Win" to Keys.LEFT_SUPER)) {
            FilterChip(
                selected = usage in mods,
                onClick = {
                    val next = if (usage in mods) mods - usage else (mods + usage).sortedBy { MOD_ORDER.indexOf(it) }
                    set(next, main)
                },
                label = { Text(label) },
            )
        }
    }
    Section("Key")
    for ((group, keys) in KeyNames.groups) {
        Text(group, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            for (k in keys) {
                FilterChip(selected = k.usage == main, onClick = { set(mods, k.usage) }, label = { Text(k.label) })
            }
        }
    }
}

/** "↑ up (90°)" style name for an angle. */
private fun directionName(angle: Float): String {
    val names = listOf("→ right", "↗ up-right", "↑ up", "↖ up-left", "← left", "↙ down-left", "↓ down", "↘ down-right")
    val a = ((angle % 360f) + 360f) % 360f
    val nearest = ((a + 22.5f) / 45f).toInt() % 8
    return if (angleDiff(a, nearest * 45f) < 0.5f) names[nearest] else "${names[nearest]} (${a.roundToInt()}°)"
}

private fun roundTo(v: Float, step: Float) = (v / step).roundToInt() * step

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ZoneEditor(c: Control, onChange: (Control) -> Unit) {
    var selected by remember(c.id) { mutableIntStateOf(0) }
    val zones = c.zones
    fun setZones(z: List<StickZone>) = onChange(c.copy(zones = z))

    Section("Key zones")
    Text(
        "Each zone is a slice of the stick with its own keys. Where zones overlap, both " +
            "zones' keys are held. Tap the circle to pick a zone.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    ZonePreview(zones, c.locks, selected, onSelect = { selected = it })
    Text("Start from", style = MaterialTheme.typography.labelMedium)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for ((name, make) in StickPresets.all) {
            FilterChip(selected = false, onClick = { setZones(make()); selected = 0 }, label = { Text(name) })
        }
    }

    zones.forEachIndexed { i, z ->
        val isSelected = i == selected
        Surface(
            onClick = { selected = i },
            shape = RoundedCornerShape(12.dp),
            tonalElevation = if (isSelected) 4.dp else 0.dp,
            border = if (isSelected) androidx.compose.foundation.BorderStroke(2.dp, MaterialTheme.colorScheme.tertiary) else null,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    "Zone ${i + 1}: ${if (z.usages.isEmpty()) "no key" else KeyNames.comboLabel(z.usages)}",
                    style = MaterialTheme.typography.titleSmall,
                )
                Text(
                    "${directionName(z.angle)}, ${z.width.roundToInt()}° wide, " +
                        "${(z.minDist * 100).roundToInt()}–${(z.maxDist * 100).roundToInt()}% push",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (isSelected) {
                    fun set(nz: StickZone) = setZones(zones.toMutableList().also { it[i] = nz })
                    Text("Direction: ${directionName(z.angle)}")
                    Slider(z.angle, { set(z.copy(angle = roundTo(it, 5f) % 360f)) }, valueRange = 0f..355f)
                    Text("Width: ${z.width.roundToInt()}°")
                    Slider(z.width, { set(z.copy(width = roundTo(it, 5f))) }, valueRange = 10f..360f)
                    Text("Push distance: ${(z.minDist * 100).roundToInt()}% to ${(z.maxDist * 100).roundToInt()}%")
                    RangeSlider(
                        value = z.minDist..z.maxDist,
                        onValueChange = { r ->
                            val lo = roundTo(r.start, 0.05f)
                            set(z.copy(minDist = lo, maxDist = roundTo(r.endInclusive, 0.05f).coerceAtLeast(lo + 0.05f)))
                        },
                        valueRange = 0f..1f,
                    )
                    KeyComboPicker(z.usages) { set(z.copy(usages = it)) }
                    TextButton({
                        setZones(zones.filterIndexed { j, _ -> j != i })
                        selected = (i - 1).coerceAtLeast(0)
                    }) { Text("Remove zone") }
                }
            }
        }
    }
    OutlinedButton({
        setZones(zones + StickZone(listOf(Keys.SPACE), angle = 90f, width = 90f))
        selected = zones.size
    }) { Text("+ Add zone") }
}

/** The stick's zones and lock points as a circle; tap to select a zone. */
@Composable
private fun ZonePreview(zones: List<StickZone>, locks: List<LockPoint>, selected: Int, onSelect: (Int) -> Unit) {
    val measurer = rememberTextMeasurer()
    val colors = MaterialTheme.colorScheme
    val fill = colors.primary.copy(alpha = 0.22f)
    val pick = colors.tertiary.copy(alpha = 0.55f)
    val ring = colors.outline
    val lockColor = colors.tertiary
    val labelStyle = TextStyle(fontSize = 11.sp, color = colors.onSurface)
    val currentZones by rememberUpdatedState(zones)
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Canvas(
            Modifier
                .size(200.dp)
                .pointerInput(Unit) {
                    detectTapGestures { p ->
                        val r = size.width / 2f * 0.92f
                        val x = (p.x - size.width / 2f) / r
                        val y = -(p.y - size.height / 2f) / r
                        val d = hypot(x, y)
                        val a = angleOf(x, y)
                        val z = currentZones
                        // The zone under the finger, else the one pointing closest.
                        val hit = z.indices.filter {
                            d >= z[it].minDist && d <= z[it].maxDist && angleDiff(a, z[it].angle) <= z[it].width / 2f
                        }.minByOrNull { angleDiff(a, z[it].angle) }
                            ?: z.indices.minByOrNull { angleDiff(a, z[it].angle) }
                        hit?.let(onSelect)
                    }
                },
        ) {
            val r = size.width / 2f * 0.92f
            val c = Offset(size.width / 2f, size.height / 2f)
            drawCircle(ring, radius = r, center = c, style = Stroke(1.5.dp.toPx()))
            drawZones(zones, c, r, fill, measurer, labelStyle, highlight = selected, highlightColor = pick)
            for (lock in locks) {
                val (lx, ly) = lock.position()
                drawCircle(lockColor, radius = lock.radius * r, center = c + Offset(lx * r, -ly * r), style = Stroke(2.dp.toPx()))
            }
            drawCircle(ring, radius = 3.dp.toPx(), center = c)
        }
    }
}

@Composable
private fun LockEditor(c: Control, onChange: (Control) -> Unit) {
    fun setLocks(l: List<LockPoint>) = onChange(c.copy(locks = l))
    Section("Lock points")
    Text(
        "While dragging, the stick snaps to a lock point when it gets close. Let go there and it " +
            "stays (keys or stick held) until you touch it again. Push up to lock = auto-run.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    c.locks.forEachIndexed { i, l ->
        fun set(nl: LockPoint) = setLocks(c.locks.toMutableList().also { it[i] = nl })
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Lock ${i + 1}", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                TextButton({ setLocks(c.locks.filterIndexed { j, _ -> j != i }) }) { Text("Remove") }
            }
            Text("Direction: ${directionName(l.angle)}")
            Slider(l.angle, { set(l.copy(angle = roundTo(it, 5f) % 360f)) }, valueRange = 0f..355f)
            Text("Distance: ${(l.distance * 100).roundToInt()}% push")
            Slider(l.distance, { set(l.copy(distance = roundTo(it, 0.05f))) }, valueRange = 0.3f..1f)
            Text("Snap area: ${(l.radius * 100).roundToInt()}%")
            Slider(l.radius, { set(l.copy(radius = roundTo(it, 0.05f))) }, valueRange = 0.05f..0.4f)
        }
    }
    OutlinedButton({ setLocks(c.locks + LockPoint(angle = 90f)) }) { Text("+ Add lock point") }
}
