package dev.remotepad.ui

import android.content.pm.ActivityInfo
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.systemBarsIgnoringVisibility
import androidx.compose.foundation.layout.union
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

/** Landscape full screen (see [ControlFullscreen]). */
@Composable
fun LandscapeFullscreen() = ControlFullscreen(portrait = false)

/**
 * While in composition: landscape (or portrait), system bars hidden (swipe to
 * peek), screen kept on. Restores everything when it leaves.
 */
@Composable
fun ControlFullscreen(portrait: Boolean) {
    val activity = LocalActivity.current
    val view = LocalView.current
    DisposableEffect(portrait) {
        activity?.requestedOrientation =
            if (portrait) ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT else ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        val bars = activity?.window?.let { WindowCompat.getInsetsController(it, view) }
        bars?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        bars?.hide(WindowInsetsCompat.Type.systemBars())
        view.keepScreenOn = true
        onDispose {
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            bars?.show(WindowInsetsCompat.Type.systemBars())
            view.keepScreenOn = false
        }
    }
}

/**
 * Room to leave around full-screen controls: the camera cutout and the system
 * bars. The bars count even while hidden, because a swipe brings them back
 * over the controls. Matches the touchpad screen's padding.
 */
@OptIn(ExperimentalLayoutApi::class)
val WindowInsets.Companion.controlSafe: WindowInsets
    @Composable get() = systemBarsIgnoringVisibility.union(displayCutout)
