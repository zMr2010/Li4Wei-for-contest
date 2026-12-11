package com.fourthward.game.vr

/** Peripheral feedback for the closest tracked hand or head to a physical boundary. */
internal class PlayArea {
    data class Feedback(val strength: Float, val pulse: Boolean)

    private var pulseLatched = false

    fun resetPulse() { pulseLatched = false }

    fun feedback(clearance: Double?): Feedback {
        if (clearance == null || !clearance.isFinite()) {
            resetPulse()
            return Feedback(0f, false)
        }
        val pulse = !pulseLatched && clearance <= .22
        if (pulse) pulseLatched = true
        else if (clearance >= .32) resetPulse()
        val t = (1.0 - clearance / .35).coerceIn(0.0, 1.0)
        return Feedback((t * t * (3.0 - 2.0 * t)).toFloat(), pulse)
    }
}
