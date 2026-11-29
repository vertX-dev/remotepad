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

    fun play(level: Vibration) {
        if (!enabled || level == Vibration.Off) return
        val v = vibrator?.takeIf { it.hasVibrator() } ?: return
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
}
