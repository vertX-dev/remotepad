package dev.remotepad.ui.layout

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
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
import dev.remotepad.layout.EditHistory
import dev.remotepad.layout.Layout
import dev.remotepad.layout.PAD_NAMES
import dev.remotepad.layout.LockPoint
import dev.remotepad.layout.StickMode
import dev.remotepad.layout.StickPresets
import dev.remotepad.layout.StickZone
import dev.remotepad.layout.Vibration
import dev.remotepad.layout.angleDiff
import dev.remotepad.layout.angleOf
import dev.remotepad.layout.position
import dev.remotepad.layout.displayLabel
import dev.remotepad.layout.newId
import dev.remotepad.layout.snap
import dev.remotepad.protocol.Keys
import dev.remotepad.protocol.MouseButton
import dev.remotepad.ui.ControlFullscreen
import kotlin.math.roundToInt

private val GRID = 8.dp
private val MIN_CONTROL = 40.dp
private val HANDLE = 28.dp

@Composable
fun LayoutEditorScreen(vm: AppViewModel, original: Layout) {
    ControlFullscreen(original.portrait)
    val history = remember(original.id) { EditHistory(original) }
    var draft by remember(original.id) { mutableStateOf(original) }
    var canUndo by remember(original.id) { mutableStateOf(false) }
    var canRedo by remember(original.id) { mutableStateOf(false) }
    var selectedId by remember { mutableStateOf<String?>(null) }
    var showProps by remember { mutableStateOf(false) }
    var addMenu by remember { mutableStateOf(false) }
    var confirmDiscard by remember { mutableStateOf(false) }
    val selected = draft.controls.find { it.id == selectedId }

    fun sync() {
        draft = history.current
        canUndo = history.canUndo
        canRedo = history.canRedo
        if (draft.controls.none { it.id == selectedId }) {
            selectedId = null
            showProps = false
        }
    }
    /** [key]: changes with the same key close together undo as one step. */
    fun commit(next: Layout, key: String?) {
        history.change(next, key)
        sync()
    }
    fun update(c: Control, key: String = "settings:${c.id}") {
        commit(draft.copy(controls = draft.controls.map { if (it.id == c.id) c else it }), key)
    }
    fun remove(id: String) {
        commit(draft.copy(controls = draft.controls.filterNot { it.id == id }), null)
    }
    fun add(c: Control) {
        commit(draft.copy(controls = draft.controls + c), null)
        selectedId = c.id
        showProps = true
    }
    fun undo() {
        history.undo()
        sync()
    }
    fun redo() {
        history.redo()
        sync()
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
                // Upright the buttons don't fit: let the bar scroll sideways.
                .then(if (draft.portrait) Modifier.horizontalScroll(rememberScrollState()) else Modifier)
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (!draft.portrait) {
                Text(
                    "Editing: ${draft.name}",
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Spacer(Modifier.weight(1f))
            }
            TextButton(::undo, enabled = canUndo, contentPadding = BAR_BUTTON_PADDING) { Text("↶ Undo") }
            TextButton(::redo, enabled = canRedo, contentPadding = BAR_BUTTON_PADDING) { Text("↷ Redo") }
            Box {
                TextButton({ addMenu = true }, contentPadding = BAR_BUTTON_PADDING) { Text("+ Add") }
                DropdownMenu(expanded = addMenu, onDismissRequest = { addMenu = false }) {
                    for ((label, type) in listOf(
                        "Button" to ControlType.Button,
                        "Stick" to ControlType.Stick,
                        "D-pad" to ControlType.DPad,
                        "Touchpad area" to ControlType.Touchpad,
                        "Analog trigger" to ControlType.Trigger,
                        "Gyro aim" to ControlType.Gyro,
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
                        ControlBody(c, NoopSink, vm.settings) { _, _, _ -> }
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
                                        history.newStep() // each drag is its own undo step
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
                                                    key = "move:${c.id}",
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
                                history.newStep()
                                var raw = Offset(start.w * w, start.h * h)
                                trackPointer(down.id) { change ->
                                    raw += change.positionChange()
                                    val cur = draft.controls.find { it.id == c.id } ?: return@trackPointer
                                    update(
                                        cur.copy(
                                            w = snap(raw.x / w, stepX).coerceIn(minW, 1f - cur.x),
                                            h = snap(raw.y / h, stepY).coerceIn(minH, 1f - cur.y),
                                        ),
                                        key = "resize:${c.id}",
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
                    onChange = { update(it) },
                    onClose = { showProps = false },
                    onDelete = { remove(selected.id) },
                    preview = { level, ms, scale -> vm.haptics.play(level, ms, scale) },
                    portrait = draft.portrait,
                    modifier = Modifier.align(if (draft.portrait) Alignment.BottomCenter else Alignment.CenterEnd),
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
        action = ButtonAction.Keys(listOf(Keys.SPACE)), vibration = Vibration.Off,
    )
    ControlType.Stick -> Control(type = type, stick = StickMode.Wasd, x = 0.38f, y = 0.25f, w = 0.24f, h = 0.5f)
    ControlType.DPad -> Control(type = type, dpad = DPadMode.Arrows, x = 0.42f, y = 0.3f, w = 0.16f, h = 0.36f)
    ControlType.Touchpad -> Control(type = type, x = 0.3f, y = 0.25f, w = 0.4f, h = 0.5f)
    ControlType.Trigger -> Control(type = type, x = 0.46f, y = 0.2f, w = 0.08f, h = 0.6f)
    ControlType.Gyro -> Control(type = type, x = 0.44f, y = 0.4f, w = 0.12f, h = 0.2f, round = true)
}
