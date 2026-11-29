package dev.remotepad.ui.layout

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import dev.remotepad.layout.KeyNames
import dev.remotepad.layout.StickZone
import kotlin.math.cos
import kotlin.math.sin

/**
 * Draws a custom stick's zones as ring segments around [center] (stick
 * radius [radius]), with each zone's keys as a label. Overlaps come out
 * darker, which shows where diagonals are.
 */
fun DrawScope.drawZones(
    zones: List<StickZone>,
    center: Offset,
    radius: Float,
    fill: Color,
    measurer: TextMeasurer?,
    labelStyle: TextStyle,
    highlight: Int = -1,
    highlightColor: Color = fill,
) {
    zones.forEachIndexed { i, z ->
        val inner = z.minDist * radius
        val outer = z.maxDist.coerceAtLeast(z.minDist + 0.01f) * radius
        val mid = (inner + outer) / 2f
        val sweep = z.width.coerceIn(1f, 360f)
        drawArc(
            color = if (i == highlight) highlightColor else fill,
            // Compose measures clockwise from 3 o'clock; zones counter-clockwise.
            startAngle = -(z.angle + sweep / 2f),
            sweepAngle = sweep,
            useCenter = false,
            topLeft = center - Offset(mid, mid),
            size = Size(mid * 2f, mid * 2f),
            style = Stroke(width = outer - inner),
        )
    }
    if (measurer == null) return
    for (z in zones) {
        val mid = (z.minDist + z.maxDist) / 2f * radius
        val rad = Math.toRadians(z.angle.toDouble())
        val p = center + Offset((cos(rad) * mid).toFloat(), (-sin(rad) * mid).toFloat())
        val text = measurer.measure(KeyNames.comboLabel(z.usages), labelStyle)
        drawText(text, topLeft = p - Offset(text.size.width / 2f, text.size.height / 2f))
    }
}
