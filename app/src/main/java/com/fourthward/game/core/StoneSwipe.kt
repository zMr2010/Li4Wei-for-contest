package com.fourthward.game.core

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sign

/**
 * In the stone galleries a long, natural swipe easily crosses an entire side passage.
 * Stop at a quarter turn only if that very swipe crosses it. Never start, advance or
 * complete a turn for the player. A release or deliberate reversal frees the hand.
 */
internal class StoneSwipe {
    private var held = .0
    private var retreat = .0
    private var liftedSeconds = .0
    private var origin: Double? = null

    fun reset() {
        held = .0
        retreat = .0
        liftedSeconds = .0
        origin = null
    }

    fun step(angle: Double, swipe: HandSwipeRotationState, dt: Double): Double {
        if (!swipe.active) {
            liftedSeconds += dt
            if (held == .0 || liftedSeconds > .45) reset()
            return .0
        }
        val delta = swipe.deltaRadians
        if (delta == .0) return .0
        // On release the lowered palm can briefly re-enter tracking in reverse.
        // Continue in the same direction with a fresh stroke immediately. Ignore a
        // return of less than 3 cm, and never apply that slack to an ordinary short swipe.
        if (liftedSeconds > .0 && held * delta > .0 && retreat == .0) reset()
        if (held != .0) {
            retreat = (retreat - held * delta).coerceAtLeast(.0)
            val slack = PI * .075
            if (retreat <= slack) return .0
            val rest = -held * (retreat - slack)
            reset()
            return rest
        }
        val start = origin ?: angle.also { origin = it }
        val quadrant = PI * .5
        var remainder = (-sign(delta) * angle) % quadrant
        if (remainder <= 1e-9) remainder += quadrant
        // A left swipe can start with a short wind-up to the right (and vice versa).
        // Crossing back over the starting cut must not consume the stroke.
        val target = angle + sign(delta) * remainder
        val fromStart = abs(Math.IEEEremainder(target - start, 2 * PI))
        if (remainder <= abs(delta) + 1e-9 && fromStart > 1e-6) {
            held = sign(delta)
            return held * remainder
        }
        return delta
    }
}
