package dev.remotepad.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.remotepad.AppViewModel
import dev.remotepad.net.ConnectionState
import dev.remotepad.net.LatencyStats

/** Colors for a round-trip time: green / amber / red. */
fun latencyColor(ms: Double?, none: Color): Color = when {
    ms == null -> none
    ms < 15 -> Color(0xFF4CAF50)
    ms < 40 -> Color(0xFFFFC107)
    else -> Color(0xFFF44336)
}

/**
 * Round-trip time to the PC, live: a graph of the last half minute, the
 * typical value, spikes and jitter, and the settings that affect it.
 * Pings 4× a second while open.
 */
@Composable
fun LatencyDialog(vm: AppViewModel, state: ConnectionState.Connected) {
    DisposableEffect(Unit) {
        vm.client.fastPing = true
        onDispose { vm.client.fastPing = false }
    }
    val history by vm.client.rttHistory.collectAsStateWithLifecycle()
    val stats = LatencyStats.of(history.takeLast(60))
    val close = { vm.latencyOpen = false }

    AlertDialog(
        onDismissRequest = close,
        confirmButton = { TextButton(close) { Text("Close") } },
        title = { Text("Latency to ${state.serverName}") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        state.rttMs?.let { "%.0f".format(it) } ?: "–",
                        style = MaterialTheme.typography.displaySmall,
                        color = latencyColor(state.rttMs, MaterialTheme.colorScheme.onSurface),
                    )
                    Text(" ms round trip", Modifier.padding(bottom = 6.dp, start = 4.dp))
                }
                RttGraph(history, Modifier.fillMaxWidth().height(110.dp))
                if (stats != null) {
                    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        Stat("Typical", stats.median)
                        Stat("Spikes", stats.p95)
                        Stat("Jitter", stats.jitter)
                    }
                    Text(verdict(stats), style = MaterialTheme.typography.bodyMedium)
                }
                Text(
                    "Round trip = phone → PC → phone. Your input reaches the PC in about half of it. " +
                        "Typical is the middle value of the last 15 s; spikes: 1 in 20 is slower than that.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Low-latency touch")
                        Text(
                            "Sends each touch as soon as the screen reports it instead of once per frame. " +
                                "Up to a frame quicker; uses a little more battery.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(vm.lowLatencyTouch, vm::changeLowLatencyTouch)
                }
                Text(
                    "Always on while connected: Wi-Fi low-latency mode (no power-saving naps), and no " +
                        "buffering delay on the connection.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
    )
}

private fun verdict(s: LatencyStats): String = when {
    s.median < 10 && s.p95 < 25 -> "Excellent: you won't feel it."
    s.median < 20 && s.p95 < 50 -> "Good for the touchpad and most games."
    s.p95 > 3 * s.median + 20 ->
        "Mostly fine, with spikes. Spikes usually come from Wi-Fi: use 5 GHz, keep the phone near the router, " +
            "plug the PC into the router with a cable, and keep other big downloads off the network."
    else ->
        "Slow. Check that the phone is on the same network as the PC (not mobile data or a guest network), " +
            "prefer 5 GHz Wi-Fi, and plug the PC into the router with a cable."
}

@Composable
private fun Stat(label: String, ms: Double) {
    Column {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text("%.0f ms".format(ms), style = MaterialTheme.typography.titleMedium, color = latencyColor(ms, Color.Unspecified))
    }
}

/** Line graph of round-trip times with dashed marks at 15 and 40 ms. */
@Composable
private fun RttGraph(samples: List<Double>, modifier: Modifier) {
    val line = MaterialTheme.colorScheme.primary
    val mark = MaterialTheme.colorScheme.outline
    val dash = PathEffect.dashPathEffect(floatArrayOf(10f, 8f))
    Canvas(modifier) {
        val top = maxOf(60.0, (samples.maxOrNull() ?: 0.0) * 1.15)
        fun y(ms: Double) = (size.height * (1 - ms / top)).toFloat()
        for (ms in listOf(15.0, 40.0)) {
            drawLine(mark, Offset(0f, y(ms)), Offset(size.width, y(ms)), strokeWidth = 1.dp.toPx(), pathEffect = dash)
        }
        if (samples.size < 2) return@Canvas
        val n = maxOf(samples.size - 1, 1)
        val path = Path()
        samples.forEachIndexed { i, ms ->
            val x = size.width * i / n
            if (i == 0) path.moveTo(x, y(ms)) else path.lineTo(x, y(ms))
        }
        drawPath(path, line, style = Stroke(width = 2.dp.toPx()))
    }
}
