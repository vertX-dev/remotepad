package dev.remotepad.ui.layout

import dev.remotepad.ui.controlSafe
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.WindowInsets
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
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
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
import dev.remotepad.layout.Arrange
import dev.remotepad.layout.Guide
import dev.remotepad.layout.copy
import dev.remotepad.layout.paste
import dev.remotepad.layout.snapToGuides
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
/** How close (on screen) an edge or middle must come to another to snap to it. */
private val GUIDE_SNAP = 6.dp
private val GUIDE_COLOR = Color(0xFFFF4FA3)

@Composable
fun LayoutEditorScreen(vm: AppViewModel, original: Layout) {
    ControlFullscreen(original.portrait)
    val history = remember(original.id) { EditHistory(original) }
    var draft by remember(original.id) { mutableStateOf(original) }
    var canUndo by remember(original.id) { mutableStateOf(false) }
    var canRedo by remember(original.id) { mutableStateOf(false) }
    /** Selected controls (a group is always selected whole). */
    var selection by remember { mutableStateOf(emptySet<String>()) }
    /** The one tapped last: its settings open, it gets the resize handle, others copy its size. */
    var primaryId by remember { mutableStateOf<String?>(null) }
    var selectMany by remember { mutableStateOf(false) }
    var showProps by remember { mutableStateOf(false) }
    var showArrange by remember { mutableStateOf(false) }
    /** Arrange panel on the other side (left / top), out of the way of the selection. */
    var arrangeFlipped by remember { mutableStateOf(false) }
    var fineSteps by remember { mutableStateOf(false) }
    /** Drag-to-select rectangle, in screen fractions. */
    var marquee by remember { mutableStateOf<Arrange.Bounds?>(null) }
    /** Snap guide lines shown while dragging. */
    var guides by remember { mutableStateOf(emptyList<Guide>()) }
    /** The canvas size in px, for copying and pasting at the same size on screen. */
    var canvasPx by remember { mutableStateOf(Size.Zero) }
    var addMenu by remember { mutableStateOf(false) }
    var confirmDiscard by remember { mutableStateOf(false) }
    val primary = draft.controls.find { it.id == primaryId }
    val selectedControls = draft.controls.filter { it.id in selection }

    fun sync() {
        draft = history.current
        canUndo = history.canUndo
        canRedo = history.canRedo
        val ids = draft.controls.map { it.id }.toSet()
        selection = selection intersect ids
        if (primaryId !in selection) primaryId = selection.firstOrNull()
        if (primaryId == null) showProps = false
    }
    /** [key]: changes with the same key close together undo as one step. */
    fun commit(next: Layout, key: String?) {
        history.change(next, key)
        sync()
    }
    fun arrange(key: String? = null, f: (List<Control>) -> List<Control>) {
        commit(draft.copy(controls = f(draft.controls)), key)
    }
    fun update(c: Control, key: String = "settings:${c.id}") {
        arrange(key) { cs -> cs.map { if (it.id == c.id) c else it } }
    }
    fun select(ids: Set<String>, primary: String? = ids.firstOrNull()) {
        selection = ids
        primaryId = primary
        if (primary == null) showProps = false
    }
    fun add(c: Control) {
        arrange { it + c }
        select(setOf(c.id))
        if (!showArrange) showProps = true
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
    fun openArrange() {
        showProps = false
        showArrange = true
        // Start on the side away from what's selected.
        if (selectedControls.isNotEmpty()) {
            val b = Arrange.bounds(selectedControls)
            arrangeFlipped = if (draft.portrait) b.centerY > 0.55f else b.centerX > 0.6f
        }
    }

    BackHandler {
        when {
            showProps -> showProps = false
            showArrange -> showArrange = false
            selectMany -> selectMany = false
            else -> done()
        }
    }

    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.controlSafe)) {
        // Toolbar: the title gives way first; the buttons scroll sideways if they still don't fit.
        Row(
            Modifier
                .fillMaxWidth()
                .height(LAYOUT_BAR_HEIGHT)
                .padding(start = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "Editing: ${draft.name}",
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Row(
                Modifier.horizontalScroll(rememberScrollState()).padding(end = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                TextButton(::undo, enabled = canUndo, contentPadding = BAR_BUTTON_PADDING) { Text("↶", style = MaterialTheme.typography.titleLarge) }
                TextButton(::redo, enabled = canRedo, contentPadding = BAR_BUTTON_PADDING) { Text("↷", style = MaterialTheme.typography.titleLarge) }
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
                            "Scroll strip" to ControlType.Scroll,
                        )) {
                            DropdownMenuItem(text = { Text(label) }, onClick = {
                                addMenu = false
                                add(newControl(type))
                            })
                        }
                    }
                }
                FilterChip(selectMany, { selectMany = !selectMany }, label = { Text("Select many") })
                FilterChip(showArrange, { if (showArrange) showArrange = false else openArrange() }, label = { Text("Arrange") })
                TextButton(
                    { showArrange = false; showProps = true },
                    enabled = primary != null,
                    contentPadding = BAR_BUTTON_PADDING,
                ) { Text("Settings") }
                TextButton(
                    {
                        val (next, copies) = Arrange.duplicate(draft.controls, selection, 0.03f, 0.05f)
                        arrange { next }
                        select(copies)
                    },
                    enabled = selection.isNotEmpty(),
                    contentPadding = BAR_BUTTON_PADDING,
                ) { Text("Duplicate") }
                TextButton(
                    { vm.controlClip = Arrange.copy(draft.controls, selection, canvasPx.width, canvasPx.height) },
                    enabled = selection.isNotEmpty(),
                    contentPadding = BAR_BUTTON_PADDING,
                ) { Text("Copy") }
                TextButton(
                    {
                        vm.controlClip?.let { clip ->
                            val (next, pasted) = Arrange.paste(draft.controls, clip, canvasPx.width, canvasPx.height)
                            arrange { next }
                            select(pasted)
                        }
                    },
                    enabled = vm.controlClip != null,
                    contentPadding = BAR_BUTTON_PADDING,
                ) { Text(vm.controlClip?.controls?.size?.takeIf { it > 1 }?.let { "Paste $it" } ?: "Paste") }
                TextButton(
                    { val gone = selection; arrange { cs -> cs.filterNot { it.id in gone } } },
                    enabled = selection.isNotEmpty(),
                    contentPadding = BAR_BUTTON_PADDING,
                ) { Text(if (selection.size > 1) "Delete ${selection.size}" else "Delete") }
                TextButton({ if (draft == original) vm.openLayout(original.id) else confirmDiscard = true }, contentPadding = BAR_BUTTON_PADDING) {
                    Text("Discard")
                }
                TextButton(::done, contentPadding = BAR_BUTTON_PADDING) { Text("Done") }
            }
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
            val dpX = with(density) { 1.dp.toPx() } / w
            val dpY = with(density) { 1.dp.toPx() } / h
            val minW = with(density) { MIN_CONTROL.toPx() } / w
            val guideTolX = with(density) { GUIDE_SNAP.toPx() } / w
            val guideTolY = with(density) { GUIDE_SNAP.toPx() } / h
            SideEffect { canvasPx = Size(w, h) }
            val minH = with(density) { MIN_CONTROL.toPx() } / h
            val gridColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
            val outline = MaterialTheme.colorScheme.outline
            val accent = MaterialTheme.colorScheme.tertiary

            // Background: dot grid. Tapping it deselects; dragging across it selects what the rectangle touches.
            Canvas(
                Modifier
                    .fillMaxSize()
                    .pointerInput(w, h) {
                        awaitEachGesture {
                            val down = awaitFirstDown()
                            val from = down.position
                            var dragged = false
                            trackPointer(down.id) { change ->
                                val to = change.position
                                if (!dragged && (to - from).getDistance() > viewConfiguration.touchSlop) dragged = true
                                if (dragged) {
                                    marquee = Arrange.Bounds(
                                        minOf(from.x, to.x) / w, minOf(from.y, to.y) / h,
                                        maxOf(from.x, to.x) / w, maxOf(from.y, to.y) / h,
                                    )
                                }
                            }
                            val rect = marquee
                            marquee = null
                            if (rect == null) {
                                if (!selectMany) select(emptySet())
                            } else {
                                val hit = Arrange.withGroups(draft.controls, Arrange.inside(draft.controls, rect))
                                val next = if (selectMany) selection + hit else hit
                                select(next, primaryId?.takeIf { it in next } ?: hit.firstOrNull())
                            }
                            showProps = false
                        }
                    },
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
                        val isSelected = c.id in selection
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
                                        val wasSelected = c.id in selection
                                        val mine = Arrange.withGroups(draft.controls, setOf(c.id))
                                        if (!wasSelected) select(if (selectMany) selection + mine else mine, c.id)
                                        history.newStep() // each drag is its own undo step
                                        val moving = selection
                                        val start = draft.controls.find { it.id == c.id } ?: return@awaitEachGesture
                                        var raw = Offset(start.x * w, start.y * h)
                                        var travel = 0f
                                        try {
                                            trackPointer(down.id) { change ->
                                                val d = change.positionChange()
                                                raw += d
                                                travel += d.getDistance()
                                                if (travel > viewConfiguration.touchSlop) {
                                                    val cur = draft.controls.find { it.id == c.id } ?: return@trackPointer
                                                    // Lining up with another control (or the middle) wins; otherwise the
                                                    // dragged control snaps to the grid. The rest of the selection keeps its distance.
                                                    val g = Arrange.snapToGuides(
                                                        draft.controls, moving, raw.x / w - cur.x, raw.y / h - cur.y, guideTolX, guideTolY,
                                                    )
                                                    val dx = g.dx ?: (snap(raw.x / w, stepX) - cur.x)
                                                    val dy = g.dy ?: (snap(raw.y / h, stepY) - cur.y)
                                                    guides = g.guides
                                                    arrange("move") { Arrange.moveBy(it, moving, dx, dy) }
                                                }
                                            }
                                        } finally {
                                            guides = emptyList()
                                        }
                                        if (travel > viewConfiguration.touchSlop) {
                                            primaryId = c.id
                                        } else if (wasSelected && selectMany) {
                                            // Select many: tapping a selected control takes it (and its group) out.
                                            select(selection - mine, primaryId?.takeIf { it !in mine } ?: (selection - mine).firstOrNull())
                                        } else if (wasSelected) {
                                            primaryId = c.id
                                            // Tapping a selected control again opens its settings (not while arranging).
                                            if (!showArrange) showProps = true
                                        }
                                    }
                                },
                        )
                    }
                }
            }

            // Dashed outline around each selected group, and the drag-to-select rectangle.
            val groupsShown = selectedControls.filter { it.group != null }.groupBy { it.group }.values
            val pad = with(density) { 5.dp.toPx() }
            val dash = remember { PathEffect.dashPathEffect(floatArrayOf(18f, 12f)) }
            Canvas(Modifier.fillMaxSize()) {
                for (g in groupsShown) {
                    val b = Arrange.bounds(g)
                    drawRoundRect(
                        accent,
                        topLeft = Offset(b.left * w - pad, b.top * h - pad),
                        size = Size(b.width * w + 2 * pad, b.height * h + 2 * pad),
                        cornerRadius = CornerRadius(pad * 3),
                        style = Stroke(width = 2.dp.toPx(), pathEffect = dash),
                    )
                }
                for (g in guides) {
                    if (g.vertical) {
                        drawLine(GUIDE_COLOR, Offset(g.at * w, 0f), Offset(g.at * w, h), strokeWidth = 1.5.dp.toPx())
                    } else {
                        drawLine(GUIDE_COLOR, Offset(0f, g.at * h), Offset(w, g.at * h), strokeWidth = 1.5.dp.toPx())
                    }
                }
                marquee?.let { r ->
                    val tl = Offset(r.left * w, r.top * h)
                    val sz = Size(r.width * w, r.height * h)
                    drawRect(accent.copy(alpha = 0.12f), tl, sz)
                    drawRect(accent, tl, sz, style = Stroke(width = 1.5.dp.toPx(), pathEffect = dash))
                }
            }

            // Resize handle on the bottom-right corner, when one control is selected.
            primary?.takeIf { selection.size == 1 }?.let { c ->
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

            if (showProps && primary != null) {
                PropertiesPanel(
                    c = primary,
                    onChange = { update(it) },
                    onClose = { showProps = false },
                    onDelete = { val id = primary.id; arrange { cs -> cs.filterNot { it.id == id } } },
                    preview = { level, ms, scale -> vm.haptics.play(level, ms, scale) },
                    portrait = draft.portrait,
                    modifier = Modifier.align(if (draft.portrait) Alignment.BottomCenter else Alignment.CenterEnd),
                )
            }

            if (showArrange) {
                val units = Arrange.units(draft.controls, selection)
                val info = if (selectedControls.isEmpty()) "" else {
                    val b = Arrange.bounds(selectedControls)
                    fun dpOf(px: Float) = with(density) { px.toDp().value.roundToInt() }
                    (if (selectedControls.size > 1) "${selectedControls.size} selected · " else "") +
                        "x ${dpOf(b.left * w)}  y ${dpOf(b.top * h)}  ·  ${dpOf(b.width * w)} × ${dpOf(b.height * h)} dp"
                }
                val ids = selection
                ArrangePanel(
                    units = units.size,
                    controls = selectedControls.size,
                    info = info,
                    modelLabel = primary?.let { p -> p.displayLabel().ifBlank { typeName(p.type) } } ?: "",
                    canGroup = units.size >= 2,
                    canUngroup = selectedControls.any { it.group != null },
                    fine = fineSteps,
                    onFine = { fineSteps = it },
                    actions = ArrangeActions(
                        nudge = { dx, dy ->
                            val (sx, sy) = if (fineSteps) dpX to dpY else stepX to stepY
                            arrange("nudge") { Arrange.moveBy(it, ids, dx * sx, dy * sy) }
                        },
                        align = { edge -> arrange { Arrange.align(it, ids, edge) } },
                        center = { across -> arrange { Arrange.center(it, ids, across) } },
                        distribute = { across -> arrange { Arrange.distribute(it, ids, across) } },
                        sameSize = { sw, sh -> primary?.let { p -> arrange { Arrange.matchSize(it, ids, p, sw, sh) } } },
                        group = { arrange { Arrange.group(it, ids) } },
                        ungroup = { arrange { Arrange.ungroup(it, ids) } },
                        selectAll = { select(draft.controls.map { it.id }.toSet(), primaryId ?: draft.controls.firstOrNull()?.id) },
                    ),
                    onSwapSide = { arrangeFlipped = !arrangeFlipped },
                    onClose = { showArrange = false },
                    portrait = draft.portrait,
                    modifier = Modifier.align(
                        when {
                            draft.portrait && arrangeFlipped -> Alignment.TopCenter
                            draft.portrait -> Alignment.BottomCenter
                            arrangeFlipped -> Alignment.CenterStart
                            else -> Alignment.CenterEnd
                        },
                    ),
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
    ControlType.Scroll -> Control(type = type, x = 0.47f, y = 0.2f, w = 0.06f, h = 0.6f)
}
