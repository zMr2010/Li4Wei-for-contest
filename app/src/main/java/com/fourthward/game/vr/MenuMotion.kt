package com.fourthward.game.vr

import com.fourthward.game.core.InputControllerState
import com.fourthward.game.core.Vec3
import kotlin.math.abs
import kotlin.math.hypot

/** A fresh stick push can dismiss a misplaced menu. It must never also move the player. */
internal class MenuMotion {
    private var held = false
    private var start: Vec3? = null
    private var anchor: Vec3? = null

    /** Head tracking stays live. A glance or a lean toward the menu must not count as leaving. */
    fun walkedAway(head: VrTrackingMath.Pose?, panel: Vec3?): Boolean {
        if (head == null || panel == null || panel != anchor) {
            anchor = panel
            start = head?.position
            return false
        }
        val origin = start ?: head.position.also { start = it }
        val step = head.position - origin
        if (hypot(step.x, step.z) < .40) return false
        val toward = panel - head.position
        return toward.dot(head.normal * -1.0) < .5 * toward.length()
    }

    var waitingForRelease = false
        private set

    fun update(pad: InputControllerState?, menuOpen: Boolean, canDismiss: Boolean): Boolean {
        if (pad == null || !pad.leftConnected && !pad.rightConnected) return false
        val active = pad.leftConnected && hypot(pad.leftX, pad.leftY) > .18 ||
            pad.rightConnected && abs(pad.rightX) > .18
        val dismiss = active && !held && menuOpen && canDismiss
        held = active
        if (!active) waitingForRelease = false
        else if (menuOpen) waitingForRelease = true
        return dismiss
    }
}
