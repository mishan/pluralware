package org.foggyden.pluralware.wear.ui

import android.content.Context
import android.media.AudioAttributes
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator

private val LOGGED = longArrayOf(0, 60)
private val NOT_LOGGED = longArrayOf(0, 150, 100, 150, 100, 150)

/**
 * Says by feel whether a switch was logged. Once the wrist is down the app is in the
 * background, where Android drops a touch's vibration, and Wear OS mutes a notification's.
 */
internal fun Context.buzz(logged: Boolean) {
    val vibrator = getSystemService(Vibrator::class.java)
    val effect = VibrationEffect.createWaveform(if (logged) LOGGED else NOT_LOGGED, -1)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        vibrator.vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_HARDWARE_FEEDBACK))
    } else {
        @Suppress("DEPRECATION")
        vibrator.vibrate(effect, AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION).build())
    }
}
