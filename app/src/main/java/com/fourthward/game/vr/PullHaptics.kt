package com.fourthward.game.vr

import android.content.Context
import android.media.AudioAttributes
import android.os.VibrationEffect
import android.os.VibratorManager
import android.util.Log

/** Prefer the headset motor for optical-hand play. The XR frame carries unhandled pulses. */
internal class PullHaptics(context: Context) {
    private var headset = context.getSystemService(VibratorManager::class.java)?.defaultVibrator
        ?.takeIf { it.hasVibrator() }
    private val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME).build()

    init {
        Log.i("FourthwardXR", "Headset vibrator available=${headset != null}")
    }

    fun transition(previous: VrHandControls.PullPhase, current: VrHandControls.PullPhase): Int {
        if (current == previous) return 0
        val duration = when (current) {
            VrHandControls.PullPhase.READY -> 24
            VrHandControls.PullPhase.PULLING -> 40
            VrHandControls.PullPhase.IDLE -> if (previous == VrHandControls.PullPhase.PULLING) 20 else return 0
        }
        return pulse(duration, 115)
    }

    fun boundaryPulse(): Int = pulse(70, 160)

    private fun pulse(duration: Int, amplitude: Int): Int {
        val motor = headset ?: return duration
        return try {
            @Suppress("DEPRECATION") // AudioAttributes is supported on the Android 12L release target.
            motor.vibrate(VibrationEffect.createOneShot(duration.toLong(),
                if (motor.hasAmplitudeControl()) amplitude else VibrationEffect.DEFAULT_AMPLITUDE), attributes)
            0
        } catch (error: SecurityException) {
            Log.w("FourthwardXR", "Headset vibration denied; using XR controller", error)
            headset = null
            duration
        }
    }
}
