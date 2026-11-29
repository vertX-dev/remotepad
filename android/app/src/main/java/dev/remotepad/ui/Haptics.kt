package dev.remotepad.ui

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import dev.remotepad.layout.Vibration

/** Short vibrations for controls, at the strength each control asks for. */
class Haptics(context: Context) {
    private val vibrator: Vibrator? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Vibrator::class.java)
        }

    /** The master switch from Settings. */
    @Volatile
    var enabled = true

    fun play(level: Vibration) = play(level, 0, 1f)

    /**
     * [durationMs] 0 = a short click effect; otherwise a buzz that long.
     * [scale] (0..1) weakens it, e.g. for a half-pressed trigger.
     */
    fun play(level: Vibration, durationMs: Int, scale: Float = 1f) {
        if (!enabled || level == Vibration.Off || scale <= 0f) return
        val v = vibrator?.takeIf { it.hasVibrator() } ?: return
        if (durationMs > 0 || scale < 1f) {
            val base = when (level) {
                Vibration.Light -> 90
                Vibration.Medium -> 170
                else -> 255
            }
            val amplitude = if (v.hasAmplitudeControl()) (base * scale.coerceIn(0f, 1f)).toInt().coerceIn(1, 255) else VibrationEffect.DEFAULT_AMPLITUDE
            v.vibrate(VibrationEffect.createOneShot(durationMs.coerceAtLeast(15).toLong(), amplitude))
            return
        }
        val effect = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            VibrationEffect.createPredefined(
                when (level) {
                    Vibration.Light -> VibrationEffect.EFFECT_TICK
                    Vibration.Medium -> VibrationEffect.EFFECT_CLICK
                    else -> VibrationEffect.EFFECT_HEAVY_CLICK
                },
            )
        } else {
            when (level) {
                Vibration.Light -> VibrationEffect.createOneShot(12, 90)
                Vibration.Medium -> VibrationEffect.createOneShot(20, 170)
                else -> VibrationEffect.createOneShot(35, 255)
            }
        }
        v.vibrate(effect)
    }

    /** Game rumble: a continuous buzz at [strength] 0..1, or stop at 0. */
    fun rumble(strength: Float) {
        val v = vibrator?.takeIf { it.hasVibrator() } ?: return
        if (strength <= 0f) {
            v.cancel()
            return
        }
        val amplitude = if (v.hasAmplitudeControl()) (strength * 255).toInt().coerceIn(1, 255) else VibrationEffect.DEFAULT_AMPLITUDE
        // Long enough to cover the effect; the server sends a stop when it ends.
        v.vibrate(VibrationEffect.createOneShot(RUMBLE_MAX_MS, amplitude))
    }

    companion object {
        /** Safety limit if a stop never arrives. */
        const val RUMBLE_MAX_MS = 5000L
    }
}
