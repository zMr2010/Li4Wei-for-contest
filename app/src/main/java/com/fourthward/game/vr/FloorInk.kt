package com.fourthward.game.vr

import com.fourthward.game.core.HandContactGesture
import com.fourthward.game.core.HandLandmarks
import com.fourthward.game.core.Vec3

/** Shared by the game and the annotation app. Keep the live tip independent of path decimation. */
internal object FloorInk {
    const val STEP = .020
    const val TRACKING_GRACE = .40
    const val RESUME = .20
    const val SNAP = .13
    const val MAX_POINTS = 2048

    data class Tip(val position: Vec3, val down: Boolean)

    fun tip(detector: HandContactGesture, hand: HandLandmarks?, dt: Double): Tip? {
        // Require real thumb/index data. Occluded unrelated fingers do not break the trace.
        val contact = detector.update(hand, dt, allowPartial = true) ?: return null
        if (contact.gripping) return null
        return Tip(contact.hand.index.tip, contact.pinching)
    }
}
