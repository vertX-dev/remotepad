package dev.remotepad.ui.layout

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.remotepad.layout.Arrange.Edge
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** What the arrange panel can do with the current selection. */
class ArrangeActions(
    val nudge: (dx: Int, dy: Int) -> Unit,
    val align: (Edge) -> Unit,
    val center: (horizontal: Boolean) -> Unit,
    val distribute: (horizontal: Boolean) -> Unit,
    val sameSize: (width: Boolean, height: Boolean) -> Unit,
    val group: () -> Unit,
    val ungroup: () -> Unit,
    val selectAll: () -> Unit,
)

/**
 * Precise placement for the selected controls: a pad that nudges them by a
 * grid step (or 1 dp), aligning, centering, even spacing, matching sizes and
 * grouping. Sits beside the canvas so you see the result as you tap.
 */
@Composable
fun ArrangePanel(
    /** Selected units (a group counts once) and controls. */
    units: Int,
    controls: Int,
    /** Position and size of the selection, for display. */
    info: String,
    /** Label of the control "same size" copies (the one tapped last). */
    modelLabel: String,
    canGroup: Boolean,
    canUngroup: Boolean,
    fine: Boolean,
    onFine: (Boolean) -> Unit,
    actions: ArrangeActions,
    onSwapSide: () -> Unit,
    onClose: () -> Unit,
    portrait: Boolean,
    modifier: Modifier = Modifier,
) {
    Surface(
        if (portrait) modifier.fillMaxWidth().heightIn(max = 300.dp) else modifier.fillMaxHeight().width(272.dp),
        shape = RoundedCornerShape(16.dp),
        tonalElevation = 6.dp,
        shadowElevation = 8.dp,
    ) {
        Column {
            Row(Modifier.padding(start = 14.dp, end = 2.dp, top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Arrange", style = MaterialTheme.typography.titleMedium)
                    Text(
                        if (controls == 0) "Nothing selected" else info,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                TextButton(onSwapSide, contentPadding = PaddingValues(horizontal = 8.dp)) { Text(if (portrait) "⇅" else "⇄") }
                TextButton(onClose, contentPadding = PaddingValues(horizontal = 8.dp)) { Text("✕") }
            }
            if (controls == 0) {
                Text(
                    "Tap a control to select it. Drag across the empty grid to select several, " +
                        "or turn on “Select many” and tap them one by one.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                )
                TextButton(actions.selectAll, Modifier.padding(horizontal = 6.dp)) { Text("Select all") }
                return@Column
            }
            if (portrait) {
                Row(Modifier.padding(start = 10.dp, end = 4.dp, bottom = 8.dp)) {
                    NudgePad(fine, onFine, actions.nudge)
                    Column(
                        Modifier.weight(1f).padding(start = 10.dp).verticalScroll(rememberScrollState()),
                    ) { Tools(units, controls, modelLabel, canGroup, canUngroup, actions) }
                }
            } else {
                Column(
                    Modifier.padding(horizontal = 12.dp).padding(bottom = 8.dp).verticalScroll(rememberScrollState()),
                ) {
                    NudgePad(fine, onFine, actions.nudge, Modifier.align(Alignment.CenterHorizontally))
                    Tools(units, controls, modelLabel, canGroup, canUngroup, actions)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ColumnScope.Tools(
    units: Int,
    controls: Int,
    modelLabel: String,
    canGroup: Boolean,
    canUngroup: Boolean,
    a: ArrangeActions,
) {
    Header(if (units == 1) "Align to screen" else "Align to each other")
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        for (e in listOf(Edge.Left, Edge.CenterH, Edge.Right)) AlignButton(e, a.align)
        Spacer(Modifier.width(6.dp))
        for (e in listOf(Edge.Top, Edge.CenterV, Edge.Bottom)) AlignButton(e, a.align)
    }

    Header("Center on screen")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        SmallButton("↔ Across") { a.center(true) }
        SmallButton("↕ Up–down") { a.center(false) }
    }

    if (units >= 3) {
        Header("Space evenly")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            SmallButton("↔ Across") { a.distribute(true) }
            SmallButton("↕ Up–down") { a.distribute(false) }
        }
    }

    if (controls >= 2) {
        Header("Same size as “$modelLabel”")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            SmallButton("Width") { a.sameSize(true, false) }
            SmallButton("Height") { a.sameSize(false, true) }
            SmallButton("Both") { a.sameSize(true, true) }
        }
    }

    Header("Group")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        SmallButton("Group", enabled = canGroup, onClick = a.group)
        SmallButton("Ungroup", enabled = canUngroup, onClick = a.ungroup)
        SmallButton("Select all", onClick = a.selectAll)
    }
}

@Composable
private fun Header(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(top = 10.dp, bottom = 4.dp),
    )
}

@Composable
private fun SmallButton(text: String, enabled: Boolean = true, onClick: () -> Unit) {
    OutlinedButton(onClick, enabled = enabled, contentPadding = PaddingValues(horizontal = 12.dp), modifier = Modifier.height(36.dp)) {
        Text(text, maxLines = 1)
    }
}

/** Arrows that nudge by one step, repeating while held; the middle switches grid / 1 dp steps. */
@Composable
private fun NudgePad(fine: Boolean, onFine: (Boolean) -> Unit, nudge: (Int, Int) -> Unit, modifier: Modifier = Modifier) {
    val cell = 46.dp
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            Spacer(Modifier.size(cell))
            RepeatButton("▲", cell) { nudge(0, -1) }
            Spacer(Modifier.size(cell))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            RepeatButton("◀", cell) { nudge(-1, 0) }
            FilledTonalButton(
                { onFine(!fine) },
                Modifier.size(cell),
                shape = RoundedCornerShape(10.dp),
                contentPadding = PaddingValues(0.dp),
            ) { Text(if (fine) "1 dp" else "Grid", style = MaterialTheme.typography.labelMedium) }
            RepeatButton("▶", cell) { nudge(1, 0) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            Spacer(Modifier.size(cell))
            RepeatButton("▼", cell) { nudge(0, 1) }
            Spacer(Modifier.size(cell))
        }
    }
}

/** Steps once on press, then repeats (faster after a moment) until released. */
@Composable
private fun RepeatButton(text: String, size: androidx.compose.ui.unit.Dp, onStep: () -> Unit) {
    val step by rememberUpdatedState(onStep)
    Box(
        Modifier
            .size(size)
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.secondaryContainer)
            .pointerInput(Unit) {
                detectTapGestures(onPress = {
                    coroutineScope {
                        val repeat = launch {
                            step()
                            delay(400)
                            var n = 0
                            while (true) {
                                step()
                                delay(if (n++ < 10) 90 else 40)
                            }
                        }
                        tryAwaitRelease()
                        repeat.cancel()
                    }
                })
            },
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = MaterialTheme.colorScheme.onSecondaryContainer, style = MaterialTheme.typography.titleMedium)
    }
}

/** A button with a little drawing of the alignment: a guide line and two bars lined up on it. */
@Composable
private fun AlignButton(edge: Edge, onAlign: (Edge) -> Unit) {
    val ink = MaterialTheme.colorScheme.onSurface
    val guide = MaterialTheme.colorScheme.primary
    OutlinedButton({ onAlign(edge) }, Modifier.size(40.dp), contentPadding = PaddingValues(0.dp), shape = RoundedCornerShape(10.dp)) {
        Canvas(Modifier.size(22.dp)) { alignIcon(edge, ink, guide) }
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.alignIcon(edge: Edge, ink: Color, guide: Color) {
    val s = size.width
    val t = s * 0.09f // line thickness
    val long = s * 0.8f
    val short = s * 0.5f
    val bar = s * 0.24f
    val vertical = edge == Edge.Left || edge == Edge.CenterH || edge == Edge.Right
    if (vertical) {
        // Guide is a vertical line; bars run across.
        val gx = when (edge) { Edge.Left -> t; Edge.Right -> s - t; else -> s / 2 }
        fun barX(len: Float) = when (edge) { Edge.Left -> gx; Edge.Right -> gx - len; else -> gx - len / 2 }
        drawRect(ink, Offset(barX(long), s * 0.16f), Size(long, bar))
        drawRect(ink, Offset(barX(short), s * 0.6f), Size(short, bar))
        drawRect(guide, Offset(gx - t / 2, 0f), Size(t, s))
    } else {
        val gy = when (edge) { Edge.Top -> t; Edge.Bottom -> s - t; else -> s / 2 }
        fun barY(len: Float) = when (edge) { Edge.Top -> gy; Edge.Bottom -> gy - len; else -> gy - len / 2 }
        drawRect(ink, Offset(s * 0.16f, barY(long)), Size(bar, long))
        drawRect(ink, Offset(s * 0.6f, barY(short)), Size(bar, short))
        drawRect(guide, Offset(0f, gy - t / 2), Size(s, t))
    }
}
