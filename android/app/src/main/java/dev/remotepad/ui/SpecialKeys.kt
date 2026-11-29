package dev.remotepad.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.remotepad.keyboard.KeyboardController
import dev.remotepad.keyboard.Latch
import dev.remotepad.protocol.Keys

private val KEY_HEIGHT = 42.dp
private val KEY_SHAPE = RoundedCornerShape(10.dp)

/**
 * Keys the phone keyboard doesn't have. Rows 1-2 are fixed and can be held
 * (arrows repeat); row 3 scrolls sideways and its keys are taps.
 */
@Composable
fun SpecialKeys(
    keyboard: KeyboardController,
    imeVisible: Boolean,
    onToggleIme: () -> Unit,
    haptic: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val mods by keyboard.modifiers.collectAsState()
    val latch = { usage: Int -> mods[usage] ?: Latch.Off }

    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        KeyRow {
            HoldKey("Esc", Keys.ESC, keyboard, haptic)
            HoldKey("Tab", Keys.TAB, keyboard, haptic)
            ModifierKey("Ctrl", Keys.LEFT_CTRL, latch(Keys.LEFT_CTRL), keyboard, haptic)
            ModifierKey("Alt", Keys.LEFT_ALT, latch(Keys.LEFT_ALT), keyboard, haptic)
            ModifierKey("Shift", Keys.LEFT_SHIFT, latch(Keys.LEFT_SHIFT), keyboard, haptic)
            ModifierKey("Win", Keys.LEFT_SUPER, latch(Keys.LEFT_SUPER), keyboard, haptic)
            TapKeyCap(
                label = if (imeVisible) "⌨ ▾" else "⌨ ▴",
                onTap = { haptic(); onToggleIme() },
                modifier = Modifier.weight(1.2f),
                active = imeVisible,
            )
        }
        KeyRow {
            HoldKey("←", Keys.LEFT, keyboard, haptic)
            HoldKey("↓", Keys.DOWN, keyboard, haptic)
            HoldKey("↑", Keys.UP, keyboard, haptic)
            HoldKey("→", Keys.RIGHT, keyboard, haptic)
            HoldKey("Home", Keys.HOME, keyboard, haptic)
            HoldKey("End", Keys.END, keyboard, haptic)
            HoldKey("Del", Keys.DELETE, keyboard, haptic)
        }
        Row(
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            val tap = { usage: Int -> { haptic(); keyboard.tapKey(usage) } }
            val shortcut = { key: Int, mods: IntArray -> { haptic(); keyboard.combo(key, *mods) } }
            val ctrl = intArrayOf(Keys.LEFT_CTRL)
            ScrollKey("Copy", shortcut(Keys.C, ctrl))
            ScrollKey("Paste", shortcut(Keys.V, ctrl))
            ScrollKey("Cut", shortcut(Keys.X, ctrl))
            ScrollKey("Undo", shortcut(Keys.Z, ctrl))
            ScrollKey("Redo", shortcut(Keys.Z, intArrayOf(Keys.LEFT_CTRL, Keys.LEFT_SHIFT)))
            ScrollKey("Select all", shortcut(Keys.A, ctrl))
            ScrollKey("Alt+Tab", shortcut(Keys.TAB, intArrayOf(Keys.LEFT_ALT)))
            ScrollKey("PgUp", tap(Keys.PAGE_UP))
            ScrollKey("PgDn", tap(Keys.PAGE_DOWN))
            for (n in 1..12) ScrollKey("F$n", tap(Keys.f(n)))
            ScrollKey("PrtSc", tap(Keys.PRINT_SCREEN))
            ScrollKey("Ins", tap(Keys.INSERT))
            ScrollKey("Menu", tap(Keys.MENU))
        }
    }
}

@Composable
private fun KeyRow(content: @Composable RowScope.() -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .height(KEY_HEIGHT),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        content = content,
    )
}

@Composable
private fun KeyCap(
    label: String,
    modifier: Modifier,
    background: Color,
    textColor: Color,
) {
    Box(
        modifier
            .height(KEY_HEIGHT)
            .clip(KEY_SHAPE)
            .background(background),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            color = textColor,
            fontSize = 14.sp,
            maxLines = 1,
            overflow = TextOverflow.Clip,
            modifier = Modifier.padding(horizontal = 6.dp),
        )
    }
}

/** Pressed while touched, so holding an arrow repeats on the PC. */
@Composable
private fun RowScope.HoldKey(label: String, usage: Int, keyboard: KeyboardController, haptic: () -> Unit) {
    var pressed by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    KeyCap(
        label,
        Modifier
            .weight(1f)
            .pointerInput(usage) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false).consume()
                    pressed = true
                    haptic()
                    keyboard.keyDown(usage)
                    try {
                        do {
                            val event = awaitPointerEvent()
                            event.changes.forEach { it.consume() }
                        } while (event.changes.any { it.pressed })
                    } finally {
                        pressed = false
                        keyboard.keyUp(usage)
                    }
                }
            },
        background = if (pressed) colors.primaryContainer else colors.surfaceContainerHighest,
        textColor = if (pressed) colors.onPrimaryContainer else colors.onSurface,
    )
}

/** Tap: applies to the next key. Tap again: locked. Tap again: off. */
@Composable
private fun RowScope.ModifierKey(
    label: String,
    usage: Int,
    latch: Latch,
    keyboard: KeyboardController,
    haptic: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val (bg, fg) = when (latch) {
        Latch.Off -> colors.surfaceContainerHighest to colors.onSurface
        Latch.OneShot -> colors.primaryContainer to colors.onPrimaryContainer
        Latch.Locked -> colors.primary to colors.onPrimary
    }
    KeyCap(
        if (latch == Latch.Locked) "$label 🔒" else label,
        Modifier
            .weight(1.1f)
            .pointerInput(usage) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false).consume()
                    haptic()
                    keyboard.tapModifier(usage)
                }
            },
        background = bg,
        textColor = fg,
    )
}

@Composable
private fun TapKeyCap(label: String, onTap: () -> Unit, modifier: Modifier, active: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    val tap by rememberUpdatedState(onTap)
    KeyCap(
        label,
        modifier.clickable { tap() },
        background = if (active) colors.secondaryContainer else colors.surfaceContainerHighest,
        textColor = if (active) colors.onSecondaryContainer else colors.onSurface,
    )
}

/** For the scrolling row: fires on release, and not at all if the finger scrolled. */
@Composable
private fun ScrollKey(label: String, onTap: () -> Unit) {
    TapKeyCap(label, onTap, Modifier.widthIn(min = 52.dp))
}
